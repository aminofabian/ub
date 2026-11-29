package zelisline.ub.payments.api;

import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import zelisline.ub.credits.api.dto.MpesaStkInitiateRequest;
import zelisline.ub.credits.api.dto.MpesaStkIntentResponse;
import zelisline.ub.credits.application.MpesaStkIntentService;
import zelisline.ub.credits.domain.MpesaStkIntent;
import zelisline.ub.payments.api.dto.PosStkPushRequest;
import zelisline.ub.payments.api.dto.PosStkPushResponse;
import zelisline.ub.payments.api.dto.PosStkRailResponse;
import zelisline.ub.payments.api.dto.PosTillAwaitRequest;
import zelisline.ub.payments.api.dto.PosTillAwaitResponse;
import zelisline.ub.payments.api.dto.StkPushStatusResponse;
import zelisline.ub.payments.application.GatewayStkPushService;
import zelisline.ub.payments.application.PaymentGatewayStkService;
import zelisline.ub.payments.application.StkPushRetryHelper;
import zelisline.ub.payments.domain.GatewayStkPush;
import zelisline.ub.payments.domain.GatewayStkPushStatuses;
import zelisline.ub.payments.domain.GatewayType;
import zelisline.ub.payments.domain.StkPushContextType;
import zelisline.ub.platform.security.CurrentTenantUser;
import zelisline.ub.tenancy.api.TenantRequestIds;
import zelisline.ub.till.application.TillDeviceService;

@RestController
@RequestMapping("/api/v1/payments/mpesa/stk")
@RequiredArgsConstructor
@Validated
public class MpesaStkIntentApiController {

    private final MpesaStkIntentService mpesaStkIntentService;
    private final GatewayStkPushService gatewayStkPushService;
    private final StkPushRetryHelper stkPushRetryHelper;
    private final PaymentGatewayStkService paymentGatewayStkService;

    @PostMapping("/intents")
    @PreAuthorize("hasPermission(null, 'payments.stk.initiate')")
    @ResponseStatus(HttpStatus.CREATED)
    public MpesaStkIntentResponse initiate(
            @Valid @RequestBody MpesaStkInitiateRequest body,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            HttpServletRequest request
    ) {
        CurrentTenantUser.require(request);
        MpesaStkIntent row =
                mpesaStkIntentService.initiate(TenantRequestIds.resolveBusinessId(request),
                        body.customerId(),
                        body.amount(),
                        idempotencyKey.trim());
        return new MpesaStkIntentResponse(
                row.getId(),
                row.getCheckoutRequestId(),
                row.getStatus(),
                row.getAmount());
    }

    /**
     * POS/cashier STK push: sends M-Pesa prompt to an explicit phone number (sale payment).
     * Does not create a wallet top-up intent.
     */
    @PostMapping("/push")
    @PreAuthorize("hasPermission(null, 'payments.stk.initiate')")
    @ResponseStatus(HttpStatus.CREATED)
    public PosStkPushResponse push(
            @Valid @RequestBody PosStkPushRequest body,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            HttpServletRequest request
    ) {
        CurrentTenantUser.require(request);
        String businessId = TenantRequestIds.resolveBusinessId(request);
        String phone = body.phoneNumber() != null ? body.phoneNumber().trim() : "";
        if (phone.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "phoneNumber is required");
        }
        String reference = idempotencyKey.trim();
        String description = body.description() != null && !body.description().isBlank()
                ? body.description().trim()
                : "POS payment";

        // Match KopoKopo whole-shilling STK charge so sale verification stays aligned.
        java.math.BigDecimal chargedAmount = body.amount()
                .setScale(0, java.math.RoundingMode.HALF_UP);
        PaymentGatewayStkService.StkPushOutcome outcome = stkPushRetryHelper.initiateAfterClearingPhone(
                businessId,
                body.configId(),
                phone,
                chargedAmount,
                reference,
                description);

        if (outcome.accepted() && outcome.checkoutRequestId() != null) {
            GatewayType gatewayType = GatewayType.valueOf(outcome.gatewayType());
            gatewayStkPushService.registerPush(
                    businessId,
                    gatewayType,
                    outcome.configId(),
                    outcome.checkoutRequestId(),
                    reference,
                    StkPushContextType.POS_PAYMENT,
                    null,
                    chargedAmount,
                    phone);
        }
        return new PosStkPushResponse(
                outcome.accepted(),
                outcome.checkoutRequestId(),
                outcome.message(),
                outcome.responseCode());
    }

    /** Active STK / custody rails the cashier can choose before sending a prompt. */
    @GetMapping("/rails")
    @PreAuthorize("hasPermission(null, 'payments.stk.initiate')")
    public java.util.List<PosStkRailResponse> rails(HttpServletRequest request) {
        CurrentTenantUser.require(request);
        return paymentGatewayStkService.listActiveStkRails(TenantRequestIds.resolveBusinessId(request));
    }

    @GetMapping("/push/status")
    @PreAuthorize("hasPermission(null, 'payments.stk.initiate')")
    public StkPushStatusResponse pushStatus(
            @RequestParam("checkoutRequestId") String checkoutRequestId,
            HttpServletRequest request
    ) {
        CurrentTenantUser.require(request);
        String businessId = TenantRequestIds.resolveBusinessId(request);
        GatewayStkPush push = gatewayStkPushService
                .findByBusinessCheckoutId(businessId, checkoutRequestId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "STK push not found"));

        if (GatewayStkPushStatuses.PENDING.equals(push.getStatus())) {
            push = gatewayStkPushService.pollAndUpdate(push).orElse(push);
        }

        return toStatusResponse(push);
    }

    /**
     * Cashier is waiting for a customer to pay the Buy Goods till (no STK prompt).
     * Buygoods webhooks confirm this await by amount (+ optional phone).
     * Soft-fails with {@code accepted=false} when KopoKopo is not ACTIVE (STK still usable once activated).
     */
    @PostMapping("/till-await")
    @PreAuthorize("hasPermission(null, 'payments.stk.initiate')")
    public PosTillAwaitResponse tillAwait(
            @Valid @RequestBody PosTillAwaitRequest body,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            HttpServletRequest request
    ) {
        CurrentTenantUser.require(request);
        String businessId = TenantRequestIds.resolveBusinessId(request);
        return gatewayStkPushService.registerTillAwait(
                        businessId,
                        body.amount(),
                        body.phoneNumber(),
                        idempotencyKey != null ? idempotencyKey.trim() : null,
                        request.getHeader(TillDeviceService.TILL_DEVICE_HEADER),
                        body.slot(),
                        body.liveSlots())
                .map(push -> new PosTillAwaitResponse(
                        true,
                        push.getGatewayCheckoutId(),
                        "Waiting for till payment"))
                .orElseGet(() -> new PosTillAwaitResponse(
                        false,
                        null,
                        "KopoKopo is not ACTIVE — use STK after activating, or activate + Till webhooks for direct till pay"));
    }

    private static StkPushStatusResponse toStatusResponse(GatewayStkPush push) {
        boolean success = GatewayStkPushStatuses.SUCCESS.equals(push.getStatus());
        boolean failed = GatewayStkPushStatuses.FAILED.equals(push.getStatus());
        boolean pending = GatewayStkPushStatuses.PENDING.equals(push.getStatus());
        return new StkPushStatusResponse(
                push.getStatus(),
                push.getGatewayCheckoutId(),
                push.getMerchantReference(),
                push.getContextType().name(),
                push.getContextId(),
                push.getGatewayTransactionId(),
                push.getFailureReason(),
                success,
                failed,
                pending,
                push.getAmount());
    }
}
