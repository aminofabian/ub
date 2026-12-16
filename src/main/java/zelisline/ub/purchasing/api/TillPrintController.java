package zelisline.ub.purchasing.api;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import zelisline.ub.identity.application.RequestPermissionService;
import zelisline.ub.platform.security.CurrentTenantUser;
import zelisline.ub.platform.security.TenantPrincipal;
import zelisline.ub.purchasing.api.dto.TillPrintDtos.DispatchTillPrintRequest;
import zelisline.ub.purchasing.api.dto.TillPrintDtos.DispatchTillPrintResponse;
import zelisline.ub.purchasing.api.dto.TillPrintDtos.TillPrintCashierResponse;
import zelisline.ub.purchasing.api.dto.TillPrintDtos.TillPrintClaimResponse;
import zelisline.ub.purchasing.api.dto.TillPrintDtos.TillPrintPendingResponse;
import zelisline.ub.purchasing.application.TillPrintService;
import zelisline.ub.tenancy.api.TenantRequestIds;
import zelisline.ub.tenancy.application.ClerkCounterPolicyService;

@Validated
@RestController
@RequestMapping("/api/v1/purchasing/till-prints")
@RequiredArgsConstructor
public class TillPrintController {

    private static final String PURCHASING_WRITE =
            "hasPermission(null, 'purchasing.path_a.write')"
                    + " or hasPermission(null, 'purchasing.path_b.write')"
                    + " or hasPermission(null, 'purchasing.payment.write')";

    private final TillPrintService tillPrintService;
    private final RequestPermissionService requestPermissionService;
    private final ClerkCounterPolicyService clerkCounterPolicyService;

    @GetMapping("/cashiers")
    @PreAuthorize(
            "hasPermission(null, 'purchasing.path_a.read') or hasPermission(null, 'purchasing.path_a.write')"
                    + " or hasPermission(null, 'purchasing.path_b.read') or hasPermission(null, 'purchasing.path_b.write')"
                    + " or hasPermission(null, 'purchasing.payment.read') or hasPermission(null, 'purchasing.payment.write')"
                    + " or hasPermission(null, 'grocery.invoices.create')"
                    + " or hasPermission(null, 'suppliers.order.generate')")
    public List<TillPrintCashierResponse> listCashiers(
            @RequestParam(required = false) String branchId,
            HttpServletRequest request
    ) {
        CurrentTenantUser.require(request);
        return tillPrintService.listCashiers(TenantRequestIds.resolveBusinessId(request), branchId);
    }

    @PostMapping
    @PreAuthorize(PURCHASING_WRITE + " or hasPermission(null, 'grocery.invoices.create')")
    @ResponseStatus(HttpStatus.CREATED)
    public DispatchTillPrintResponse dispatch(
            @Valid @RequestBody DispatchTillPrintRequest body,
            HttpServletRequest request
    ) {
        TenantPrincipal principal = CurrentTenantUser.requireHuman(request);
        String roleId = principal.roleId();
        boolean purchasingWrite = requestPermissionService.hasPermission(roleId, "purchasing.path_a.write")
                || requestPermissionService.hasPermission(roleId, "purchasing.path_b.write")
                || requestPermissionService.hasPermission(roleId, "purchasing.payment.write");
        boolean groceryCreate = requestPermissionService.hasPermission(roleId, "grocery.invoices.create");
        TillPrintService.assertCallerMayDispatch(body.kind(), purchasingWrite, groceryCreate);
        String businessId = TenantRequestIds.resolveBusinessId(request);
        DispatchTillPrintRequest toSend = body;
        if (body.kind() != null && TillPrintService.KIND_INVOICE.equalsIgnoreCase(body.kind().trim())) {
            toSend = new DispatchTillPrintRequest(
                    body.kind(),
                    body.branchId(),
                    clerkCounterPolicyService.invoiceTill(businessId, body.branchId()),
                    body.slip());
        }
        return tillPrintService.dispatch(businessId, toSend);
    }

    @GetMapping("/pending")
    @PreAuthorize("isAuthenticated()")
    public List<TillPrintPendingResponse> pending(HttpServletRequest request) {
        TenantPrincipal principal = CurrentTenantUser.requireHuman(request);
        return tillPrintService.listPending(TenantRequestIds.resolveBusinessId(request), principal.userId());
    }

    @PostMapping("/{jobId}/claim")
    @PreAuthorize("isAuthenticated()")
    public TillPrintClaimResponse claim(
            @PathVariable String jobId,
            HttpServletRequest request
    ) {
        TenantPrincipal principal = CurrentTenantUser.requireHuman(request);
        return tillPrintService.claim(
                TenantRequestIds.resolveBusinessId(request), principal.userId(), jobId);
    }
}
