package zelisline.ub.storefront.api;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import zelisline.ub.platform.security.CurrentTenantUser;
import zelisline.ub.storefront.api.dto.SendWebOrderMessageRequest;
import zelisline.ub.storefront.api.dto.UpdateWebOrderFulfillmentRequest;
import zelisline.ub.storefront.api.dto.WebOrderClearResponse;
import zelisline.ub.storefront.api.dto.WebOrderDetailResponse;
import zelisline.ub.storefront.api.dto.WebOrderMessageResponse;
import zelisline.ub.storefront.api.dto.WebOrderStkPushResponse;
import zelisline.ub.storefront.api.dto.WebOrderPickupTicketClaimResponse;
import zelisline.ub.storefront.api.dto.WebOrderSummaryResponse;
import zelisline.ub.storefront.application.WebOrderAdminService;
import zelisline.ub.storefront.application.WebOrderClearService;
import zelisline.ub.storefront.application.WebOrderCustomerMessageService;
import zelisline.ub.storefront.application.WebOrderFulfillmentService;
import zelisline.ub.storefront.application.WebOrderPaymentService;
import zelisline.ub.storefront.application.WebOrderReceiptService;
import zelisline.ub.integrations.pickupmtaani.application.PickupMtaaniBookingService;
import zelisline.ub.integrations.pickupmtaani.application.PickupMtaaniPoller;
import zelisline.ub.tenancy.api.TenantRequestIds;

@Validated
@RestController
@RequestMapping("/api/v1/web-orders")
@RequiredArgsConstructor
public class WebOrdersController {

    private final WebOrderAdminService webOrderAdminService;
    private final WebOrderClearService webOrderClearService;
    private final WebOrderFulfillmentService webOrderFulfillmentService;
    private final WebOrderPaymentService webOrderPaymentService;
    private final WebOrderCustomerMessageService webOrderCustomerMessageService;
    private final WebOrderReceiptService webOrderReceiptService;
    private final PickupMtaaniBookingService pickupMtaaniBookingService;
    private final PickupMtaaniPoller pickupMtaaniPoller;

    /**
     * Cashiers with {@code sales.sell} can list and open orders from the in-POS web-orders
     * panel, matching the fulfilment/receipt bargain below. Money and void actions stay
     * behind {@code storefront.orders.read}.
     */
    @GetMapping
    @PreAuthorize("hasPermission(null, 'sales.sell') or hasPermission(null, 'storefront.orders.read')")
    public Page<WebOrderSummaryResponse> list(
            @PageableDefault(size = 50) Pageable pageable,
            HttpServletRequest request
    ) {
        CurrentTenantUser.require(request);
        return webOrderAdminService.pageOrders(TenantRequestIds.resolveBusinessId(request), pageable);
    }

    /**
     * Void every open web order for this business. Completed pickups are left
     * as they are. Optional {@code branchId} limits the clear to the branch
     * the desk is showing.
     */
    @PostMapping("/clear")
    @PreAuthorize("hasPermission(null, 'storefront.orders.read')")
    public WebOrderClearResponse clearOpenOrders(
            @RequestParam(required = false) String branchId,
            HttpServletRequest request
    ) {
        CurrentTenantUser.require(request);
        return webOrderClearService.clearOpenOrders(
                TenantRequestIds.resolveBusinessId(request),
                branchId);
    }

    @GetMapping("/{orderId}")
    @PreAuthorize("hasPermission(null, 'sales.sell') or hasPermission(null, 'storefront.orders.read')")
    public WebOrderDetailResponse detail(@PathVariable String orderId, HttpServletRequest request) {
        CurrentTenantUser.require(request);
        return webOrderAdminService.getOrder(TenantRequestIds.resolveBusinessId(request), orderId.trim());
    }

    /**
     * ESC/POS pickup ticket for thermal printers. Cashiers with {@code sales.sell} can print
     * without needing storefront admin read permission.
     */
    @GetMapping("/{orderId}/receipt/thermal")
    @PreAuthorize("hasPermission(null, 'sales.sell') or hasPermission(null, 'storefront.orders.read')")
    public ResponseEntity<byte[]> receiptThermal(
            @PathVariable String orderId,
            @RequestParam(defaultValue = "80") int widthMm,
            HttpServletRequest request
    ) {
        CurrentTenantUser.requireHuman(request);
        byte[] body = webOrderReceiptService.buildEscPos(
                TenantRequestIds.resolveBusinessId(request),
                orderId.trim(),
                widthMm
        );
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=web-order-" + orderId + ".bin")
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .body(body);
    }

    /**
     * Claim a one-time cashier auto-print of the pickup ticket.
     * Returns {@code claimed=false} when already printed or the order is older than 1 hour.
     */
    @PostMapping("/{orderId}/pickup-ticket/claim")
    @PreAuthorize("hasPermission(null, 'sales.sell') or hasPermission(null, 'storefront.orders.read')")
    public WebOrderPickupTicketClaimResponse claimPickupTicket(
            @PathVariable String orderId,
            HttpServletRequest request
    ) {
        CurrentTenantUser.requireHuman(request);
        return webOrderReceiptService.claimPickupTicketPrint(
                TenantRequestIds.resolveBusinessId(request),
                orderId.trim()
        );
    }

    /**
     * Advance pickup fulfilment. Cashiers with {@code sales.sell} can drive this from the
     * in-POS web-orders panel (scope P2 #17) without needing storefront admin read — the
     * same bargain {@code sales.sell} already gets for the receipt and pickup-ticket paths.
     */
    @PatchMapping("/{orderId}/fulfillment")
    @PreAuthorize("hasPermission(null, 'sales.sell') or hasPermission(null, 'storefront.orders.read')")
    public WebOrderDetailResponse updateFulfillment(
            @PathVariable String orderId,
            @Valid @RequestBody UpdateWebOrderFulfillmentRequest body,
            HttpServletRequest request
    ) {
        CurrentTenantUser.require(request);
        return webOrderFulfillmentService.advance(
                TenantRequestIds.resolveBusinessId(request),
                orderId.trim(),
                body.fulfillmentStatus());
    }

    /**
     * Merchant records that payment was received off-platform (cash on pickup,
     * send-money, till) — the missing lever that let a {@code pending_payment}
     * order be voided but never fulfilled.
     */
    @PostMapping("/{orderId}/payment/mark-paid")
    @PreAuthorize("hasPermission(null, 'storefront.orders.read')")
    public WebOrderDetailResponse markPaid(
            @PathVariable String orderId,
            HttpServletRequest request
    ) {
        CurrentTenantUser.require(request);
        return webOrderPaymentService.recordManualPayment(
                TenantRequestIds.resolveBusinessId(request),
                orderId.trim());
    }

    /**
     * Send an M-Pesa prompt for this order. The push is registered as
     * {@code WEB_ORDER}, so a successful PIN marks the order paid.
     */
    @PostMapping("/{orderId}/payment/stk")
    @PreAuthorize("hasPermission(null, 'storefront.orders.read')")
    public WebOrderStkPushResponse requestStk(
            @PathVariable String orderId,
            HttpServletRequest request
    ) {
        CurrentTenantUser.require(request);
        return webOrderPaymentService.requestMerchantStk(
                TenantRequestIds.resolveBusinessId(request),
                orderId.trim());
    }

    /**
     * Merchant-initiated customer message (payment nudge or free text). WhatsApp
     * first, SMS fallback; works for every channel, not only WhatsApp orders.
     */
    @PostMapping("/{orderId}/message")
    @PreAuthorize("hasPermission(null, 'storefront.orders.read')")
    public WebOrderMessageResponse message(
            @PathVariable String orderId,
            @Valid @RequestBody SendWebOrderMessageRequest body,
            HttpServletRequest request
    ) {
        CurrentTenantUser.require(request);
        return webOrderCustomerMessageService.send(
                TenantRequestIds.resolveBusinessId(request),
                orderId.trim(),
                body.kind(),
                body.text());
    }

    @PostMapping("/{orderId}/void")
    @PreAuthorize("hasPermission(null, 'storefront.orders.read')")
    public WebOrderDetailResponse voidOrder(
            @PathVariable String orderId,
            HttpServletRequest request
    ) {
        CurrentTenantUser.require(request);
        return webOrderFulfillmentService.voidOrder(
                TenantRequestIds.resolveBusinessId(request),
                orderId.trim());
    }

    /** Manual booking of a paid order's Pickup Mtaani parcel (scope §8, step 5). */
    @PostMapping("/{orderId}/shipments/pickup-mtaani")
    @PreAuthorize("hasPermission(null, 'storefront.orders.read')")
    public WebOrderDetailResponse bookPickupMtaani(
            @PathVariable String orderId,
            HttpServletRequest request
    ) {
        CurrentTenantUser.require(request);
        String businessId = TenantRequestIds.resolveBusinessId(request);
        pickupMtaaniBookingService.book(businessId, orderId.trim());
        return webOrderAdminService.getOrder(businessId, orderId.trim());
    }

    /** Poll the parcel now and return the refreshed order (scope §8, §12). */
    @PostMapping("/{orderId}/shipments/pickup-mtaani/refresh")
    @PreAuthorize("hasPermission(null, 'storefront.orders.read')")
    public WebOrderDetailResponse refreshPickupMtaani(
            @PathVariable String orderId,
            HttpServletRequest request
    ) {
        CurrentTenantUser.require(request);
        String businessId = TenantRequestIds.resolveBusinessId(request);
        pickupMtaaniPoller.refresh(businessId, orderId.trim());
        return webOrderAdminService.getOrder(businessId, orderId.trim());
    }

    /** Cancel the parcel while it is still a request (scope §8, §13). */
    @PostMapping("/{orderId}/shipments/pickup-mtaani/cancel")
    @PreAuthorize("hasPermission(null, 'storefront.orders.read')")
    public WebOrderDetailResponse cancelPickupMtaani(
            @PathVariable String orderId,
            HttpServletRequest request
    ) {
        CurrentTenantUser.require(request);
        String businessId = TenantRequestIds.resolveBusinessId(request);
        pickupMtaaniBookingService.cancel(businessId, orderId.trim());
        return webOrderAdminService.getOrder(businessId, orderId.trim());
    }
}
