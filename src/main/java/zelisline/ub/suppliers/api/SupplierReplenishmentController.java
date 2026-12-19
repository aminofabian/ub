package zelisline.ub.suppliers.api;

import java.util.List;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import zelisline.ub.platform.security.CurrentTenantUser;
import zelisline.ub.platform.security.TenantPrincipal;
import zelisline.ub.purchasing.api.dto.TillPrintDtos.DispatchTillPrintResponse;
import zelisline.ub.suppliers.api.dto.SupplierReplenishmentDtos.AddSupplierReplenishmentOrderLineRequest;
import zelisline.ub.suppliers.api.dto.SupplierReplenishmentDtos.GenerateSupplierReplenishmentOrderRequest;
import zelisline.ub.suppliers.api.dto.SupplierReplenishmentDtos.PrintSupplierReplenishmentOrderRequest;
import zelisline.ub.suppliers.api.dto.SupplierReplenishmentDtos.RecordSupplierOrderActivityRequest;
import zelisline.ub.suppliers.api.dto.SupplierReplenishmentDtos.SupplierOrderActivityResponse;
import zelisline.ub.suppliers.api.dto.SupplierReplenishmentDtos.SupplierReplenishmentGenerateResponse;
import zelisline.ub.suppliers.api.dto.SupplierReplenishmentDtos.SupplierReplenishmentHistoryRow;
import zelisline.ub.suppliers.api.dto.SupplierReplenishmentDtos.SupplierReplenishmentOrderResponse;
import zelisline.ub.suppliers.api.dto.SupplierReplenishmentDtos.UpdateSupplierReplenishmentOrderLineRequest;
import zelisline.ub.suppliers.application.SupplierReplenishmentService;
import zelisline.ub.tenancy.api.TenantRequestIds;
import zelisline.ub.tenancy.application.BranchResolutionService;

/**
 * "Generate Order" for a supplier: the generated draft, the review edits, the
 * history and the downloaded / shared trail. The generated order itself is an
 * ordinary Path A purchase order (source {@code replenishment}).
 *
 * <p>The {@code suppliers.order.generate} permission is the existing
 * {@code purchasing.path_a.write} grant, plus — when the owner switches it on —
 * the cashier roles (see {@code InventoryRoleAccessService}).</p>
 */
@Validated
@RestController
@RequestMapping("/api/v1/suppliers/{supplierId}/replenishment-orders")
@RequiredArgsConstructor
public class SupplierReplenishmentController {

    private final SupplierReplenishmentService supplierReplenishmentService;
    private final BranchResolutionService branchResolutionService;

    @PostMapping
    @PreAuthorize("hasPermission(null, 'suppliers.order.generate')")
    public SupplierReplenishmentGenerateResponse generate(
            @PathVariable String supplierId,
            @Valid @RequestBody GenerateSupplierReplenishmentOrderRequest body,
            HttpServletRequest request
    ) {
        TenantPrincipal principal = CurrentTenantUser.requireHuman(request);
        String businessId = TenantRequestIds.resolveBusinessId(request);
        String branchId = branchResolutionService.requireBranchForLockedRole(
                principal.roleId(), principal.branchId(), body.branchId());
        return supplierReplenishmentService.generateDraft(
                businessId, supplierId, branchId, principal.userId(), body.activityWindowDays());
    }

    @GetMapping
    @PreAuthorize("hasPermission(null, 'suppliers.order.generate')")
    public List<SupplierReplenishmentHistoryRow> history(
            @PathVariable String supplierId,
            HttpServletRequest request
    ) {
        TenantPrincipal principal = CurrentTenantUser.requireHuman(request);
        return supplierReplenishmentService.history(
                TenantRequestIds.resolveBusinessId(request), supplierId, branchScope(principal));
    }

    @GetMapping("/{purchaseOrderId}")
    @PreAuthorize("hasPermission(null, 'suppliers.order.generate')")
    public SupplierReplenishmentOrderResponse get(
            @PathVariable String supplierId,
            @PathVariable String purchaseOrderId,
            HttpServletRequest request
    ) {
        TenantPrincipal principal = CurrentTenantUser.requireHuman(request);
        return supplierReplenishmentService.getOrder(
                TenantRequestIds.resolveBusinessId(request), supplierId, purchaseOrderId,
                branchScope(principal));
    }

    @PostMapping("/{purchaseOrderId}/lines")
    @PreAuthorize("hasPermission(null, 'suppliers.order.generate')")
    @ResponseStatus(HttpStatus.CREATED)
    public SupplierReplenishmentOrderResponse addLine(
            @PathVariable String supplierId,
            @PathVariable String purchaseOrderId,
            @Valid @RequestBody AddSupplierReplenishmentOrderLineRequest body,
            HttpServletRequest request
    ) {
        TenantPrincipal principal = CurrentTenantUser.requireHuman(request);
        return supplierReplenishmentService.addLine(
                TenantRequestIds.resolveBusinessId(request), supplierId, purchaseOrderId,
                body, principal.userId(), branchScope(principal));
    }

    @PatchMapping("/{purchaseOrderId}/lines/{lineId}")
    @PreAuthorize("hasPermission(null, 'suppliers.order.generate')")
    public SupplierReplenishmentOrderResponse updateLine(
            @PathVariable String supplierId,
            @PathVariable String purchaseOrderId,
            @PathVariable String lineId,
            @Valid @RequestBody UpdateSupplierReplenishmentOrderLineRequest body,
            HttpServletRequest request
    ) {
        TenantPrincipal principal = CurrentTenantUser.requireHuman(request);
        return supplierReplenishmentService.updateLine(
                TenantRequestIds.resolveBusinessId(request), supplierId, purchaseOrderId,
                lineId, body, principal.userId(), branchScope(principal));
    }

    @DeleteMapping("/{purchaseOrderId}/lines/{lineId}")
    @PreAuthorize("hasPermission(null, 'suppliers.order.generate')")
    public SupplierReplenishmentOrderResponse deleteLine(
            @PathVariable String supplierId,
            @PathVariable String purchaseOrderId,
            @PathVariable String lineId,
            HttpServletRequest request
    ) {
        TenantPrincipal principal = CurrentTenantUser.requireHuman(request);
        return supplierReplenishmentService.deleteLine(
                TenantRequestIds.resolveBusinessId(request), supplierId, purchaseOrderId,
                lineId, principal.userId(), branchScope(principal));
    }

    @PostMapping("/{purchaseOrderId}/discard")
    @PreAuthorize("hasPermission(null, 'suppliers.order.generate')")
    public SupplierReplenishmentOrderResponse discard(
            @PathVariable String supplierId,
            @PathVariable String purchaseOrderId,
            HttpServletRequest request
    ) {
        TenantPrincipal principal = CurrentTenantUser.requireHuman(request);
        return supplierReplenishmentService.discardDraft(
                TenantRequestIds.resolveBusinessId(request), supplierId, purchaseOrderId,
                principal.userId(), branchScope(principal));
    }

    @PostMapping("/{purchaseOrderId}/print")
    @PreAuthorize("hasPermission(null, 'suppliers.order.generate')")
    public DispatchTillPrintResponse printOrder(
            @PathVariable String supplierId,
            @PathVariable String purchaseOrderId,
            @Valid @RequestBody PrintSupplierReplenishmentOrderRequest body,
            HttpServletRequest request
    ) {
        TenantPrincipal principal = CurrentTenantUser.requireHuman(request);
        return supplierReplenishmentService.printOrder(
                TenantRequestIds.resolveBusinessId(request), supplierId, purchaseOrderId,
                body.targetUserIds(), principal.userId(), branchScope(principal));
    }

    @PostMapping("/{purchaseOrderId}/activity")
    @PreAuthorize("hasPermission(null, 'suppliers.order.generate')")
    public SupplierOrderActivityResponse recordActivity(
            @PathVariable String supplierId,
            @PathVariable String purchaseOrderId,
            @Valid @RequestBody RecordSupplierOrderActivityRequest body,
            HttpServletRequest request
    ) {
        TenantPrincipal principal = CurrentTenantUser.requireHuman(request);
        return supplierReplenishmentService.recordClientActivity(
                TenantRequestIds.resolveBusinessId(request), supplierId, purchaseOrderId,
                body, principal.userId(), branchScope(principal));
    }

    /**
     * A branch-locked role (cashier) sees only generated orders at its assigned
     * branch. Null means the caller may see every branch.
     */
    private String branchScope(TenantPrincipal principal) {
        if (!branchResolutionService.isBranchLockedRole(principal.roleId())) {
            return null;
        }
        String branch = principal.branchId();
        if (branch == null || branch.isBlank()) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "Your account is not assigned to a branch. Contact your administrator.");
        }
        return branch.trim();
    }
}
