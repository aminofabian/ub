package zelisline.ub.suppliers.api;

import java.util.List;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import zelisline.ub.marketplace.api.dto.CreateSupplierPortalInviteResponse;
import zelisline.ub.marketplace.application.SupplierConnectionVisibilityService;
import zelisline.ub.marketplace.application.SupplierDuplicateCheckService;
import zelisline.ub.platform.security.CurrentTenantUser;
import zelisline.ub.suppliers.api.dto.CreateSupplierContactRequest;
import zelisline.ub.suppliers.api.dto.CreateSupplierRequest;
import zelisline.ub.suppliers.api.dto.PatchSupplierContactRequest;
import zelisline.ub.suppliers.api.dto.PatchSupplierPortalVisibilityRequest;
import zelisline.ub.suppliers.api.dto.PatchSupplierRequest;
import zelisline.ub.suppliers.api.dto.SendSupplierPayoutPhoneVerificationResponse;
import zelisline.ub.suppliers.api.dto.SupplierContactResponse;
import zelisline.ub.suppliers.api.dto.SupplierDuplicateCheckRequest;
import zelisline.ub.suppliers.api.dto.SupplierDuplicateCheckResponse;
import zelisline.ub.suppliers.api.dto.SupplierPortalVisibilityResponse;
import zelisline.ub.suppliers.api.dto.SupplierPurchaseHistoryResponse;
import zelisline.ub.suppliers.api.dto.SupplierResponse;
import zelisline.ub.suppliers.api.dto.SupplierItemLinkResponse;
import zelisline.ub.suppliers.api.dto.VerifySupplierPayoutPhoneRequest;
import zelisline.ub.suppliers.api.dto.VerifySupplierPayoutPhoneResponse;
import zelisline.ub.suppliers.application.ItemSupplierLinkService;
import zelisline.ub.suppliers.application.SupplierPurchaseHistoryService;
import zelisline.ub.suppliers.application.SupplierPayoutPhoneVerificationService;
import zelisline.ub.suppliers.application.SupplierService;
import zelisline.ub.suppliers.application.TenantSupplierPortalInviteService;
import zelisline.ub.tenancy.api.TenantRequestIds;

@Validated
@RestController
@RequestMapping("/api/v1/suppliers")
@RequiredArgsConstructor
public class SuppliersController {

    private final SupplierService supplierService;
    private final ItemSupplierLinkService itemSupplierLinkService;
    private final SupplierPurchaseHistoryService supplierPurchaseHistoryService;
    private final SupplierDuplicateCheckService supplierDuplicateCheckService;
    private final TenantSupplierPortalInviteService tenantSupplierPortalInviteService;
    private final SupplierPayoutPhoneVerificationService payoutPhoneVerificationService;
    private final SupplierConnectionVisibilityService supplierConnectionVisibilityService;
    private final zelisline.ub.catalog.application.DepartmentScopeService departmentScopeService;

    @PostMapping("/duplicate-check")
    @PreAuthorize("hasPermission(null, 'suppliers.write')")
    public SupplierDuplicateCheckResponse duplicateCheck(
            @Valid @RequestBody SupplierDuplicateCheckRequest body,
            HttpServletRequest request
    ) {
        CurrentTenantUser.require(request);
        return supplierDuplicateCheckService.check(
                TenantRequestIds.resolveBusinessId(request), body);
    }

    @GetMapping
    @PreAuthorize("hasPermission(null, 'suppliers.read')")
    public Page<SupplierResponse> list(
            @RequestParam(required = false) String search,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) List<String> itemTypeIds,
            Pageable pageable,
            HttpServletRequest request) {
        CurrentTenantUser.require(request);
        // A person limited to departments sees the suppliers of those departments, whatever the app asked (ADR 0070).
        List<String> departments = departmentScopeService.currentScope()
                .map(scope -> (List<String>) List.copyOf(scope))
                .orElse(itemTypeIds);
        return supplierService.listSuppliers(
                TenantRequestIds.resolveBusinessId(request),
                search,
                status,
                departments,
                pageable);
    }

    @GetMapping("/{supplierId}")
    @PreAuthorize("hasPermission(null, 'suppliers.read')")
    public SupplierResponse get(
            @PathVariable String supplierId,
            @RequestParam(required = false, defaultValue = "false") boolean includeDeleted,
            HttpServletRequest request
    ) {
        CurrentTenantUser.require(request);
        return supplierService.getSupplier(
                TenantRequestIds.resolveBusinessId(request),
                supplierId,
                includeDeleted
        );
    }

    @PostMapping
    @PreAuthorize("hasPermission(null, 'suppliers.write')")
    @ResponseStatus(HttpStatus.CREATED)
    public SupplierResponse create(@Valid @RequestBody CreateSupplierRequest body, HttpServletRequest request) {
        CurrentTenantUser.require(request);
        return supplierService.createSupplier(
                TenantRequestIds.resolveBusinessId(request), body, CurrentTenantUser.auditActorId(request));
    }

    @PatchMapping("/{supplierId}")
    @PreAuthorize("hasPermission(null, 'suppliers.write')")
    public SupplierResponse patch(
            @PathVariable String supplierId,
            @Valid @RequestBody PatchSupplierRequest body,
            HttpServletRequest request
    ) {
        CurrentTenantUser.require(request);
        return supplierService.patchSupplier(
                TenantRequestIds.resolveBusinessId(request),
                supplierId,
                body,
                CurrentTenantUser.auditActorId(request)
        );
    }

    @DeleteMapping("/{supplierId}")
    @PreAuthorize("hasPermission(null, 'suppliers.write')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(
            @PathVariable String supplierId,
            HttpServletRequest request
    ) {
        CurrentTenantUser.require(request);
        supplierService.deleteSupplier(
                TenantRequestIds.resolveBusinessId(request),
                supplierId,
                CurrentTenantUser.auditActorId(request)
        );
    }

    @PostMapping("/{supplierId}/portal-invite")
    @PreAuthorize("hasPermission(null, 'suppliers.write')")
    @ResponseStatus(HttpStatus.CREATED)
    public CreateSupplierPortalInviteResponse portalInvite(
            @PathVariable String supplierId,
            @RequestParam(defaultValue = "true") boolean sendSms,
            HttpServletRequest request
    ) {
        CurrentTenantUser.require(request);
        return tenantSupplierPortalInviteService.invite(
                TenantRequestIds.resolveBusinessId(request),
                supplierId,
                CurrentTenantUser.auditActorId(request),
                sendSms);
    }

    /**
     * What this connected supplier may see of the shop's records (Phase 2 visibility flags). A supplier with no
     * marketplace connection answers 200 with {@code connected = false}, so the screen can simply hide the panel.
     */
    @GetMapping("/{supplierId}/portal-visibility")
    @PreAuthorize("hasPermission(null, 'suppliers.read')")
    public SupplierPortalVisibilityResponse portalVisibility(
            @PathVariable String supplierId,
            HttpServletRequest request
    ) {
        CurrentTenantUser.require(request);
        return supplierConnectionVisibilityService.get(
                TenantRequestIds.resolveBusinessId(request), supplierId);
    }

    @PatchMapping("/{supplierId}/portal-visibility")
    @PreAuthorize("hasPermission(null, 'suppliers.write')")
    public SupplierPortalVisibilityResponse updatePortalVisibility(
            @PathVariable String supplierId,
            @Valid @RequestBody PatchSupplierPortalVisibilityRequest body,
            HttpServletRequest request
    ) {
        CurrentTenantUser.require(request);
        return supplierConnectionVisibilityService.update(
                TenantRequestIds.resolveBusinessId(request),
                supplierId,
                body);
    }

    @PostMapping("/{supplierId}/payout-phone-verifications")
    @PreAuthorize("hasPermission(null, 'suppliers.write')")
    public SendSupplierPayoutPhoneVerificationResponse sendPayoutPhoneVerification(
            @PathVariable String supplierId,
            HttpServletRequest request
    ) {
        CurrentTenantUser.require(request);
        return payoutPhoneVerificationService.send(
                TenantRequestIds.resolveBusinessId(request), supplierId);
    }

    @PostMapping("/{supplierId}/payout-phone-verifications/verify")
    @PreAuthorize("hasPermission(null, 'suppliers.write')")
    public VerifySupplierPayoutPhoneResponse verifyPayoutPhone(
            @PathVariable String supplierId,
            @Valid @RequestBody VerifySupplierPayoutPhoneRequest body,
            HttpServletRequest request
    ) {
        CurrentTenantUser.require(request);
        return payoutPhoneVerificationService.verify(
                TenantRequestIds.resolveBusinessId(request),
                supplierId,
                body.code());
    }

    @GetMapping("/{supplierId}/item-links")
    @PreAuthorize("hasPermission(null, 'suppliers.read') and hasPermission(null, 'catalog.items.read')")
    public List<SupplierItemLinkResponse> listItemLinks(
            @PathVariable String supplierId,
            @RequestParam(required = false) String branchId,
            HttpServletRequest request
    ) {
        CurrentTenantUser.require(request);
        List<SupplierItemLinkResponse> links = itemSupplierLinkService.listLinksForSupplier(
                TenantRequestIds.resolveBusinessId(request), supplierId, branchId);
        // Only the products of the caller's departments (ADR 0070).
        return departmentScopeService.currentScope()
                .map(scope -> links.stream()
                        .filter(link -> zelisline.ub.catalog.application.DepartmentScopeService.inScope(scope, link.itemTypeId()))
                        .toList())
                .orElse(links);
    }

    @GetMapping("/{supplierId}/purchase-history")
    @PreAuthorize("hasPermission(null, 'suppliers.read')")
    public SupplierPurchaseHistoryResponse purchaseHistory(
            @PathVariable String supplierId,
            @RequestParam(required = false) Integer limit,
            HttpServletRequest request
    ) {
        CurrentTenantUser.require(request);
        return supplierPurchaseHistoryService.purchaseHistory(
                TenantRequestIds.resolveBusinessId(request), supplierId, limit);
    }

    @GetMapping("/{supplierId}/contacts")
    @PreAuthorize("hasPermission(null, 'suppliers.read')")
    public List<SupplierContactResponse> listContacts(
            @PathVariable String supplierId,
            HttpServletRequest request
    ) {
        CurrentTenantUser.require(request);
        return supplierService.listContacts(TenantRequestIds.resolveBusinessId(request), supplierId);
    }

    @PostMapping("/{supplierId}/contacts")
    @PreAuthorize("hasPermission(null, 'suppliers.write')")
    @ResponseStatus(HttpStatus.CREATED)
    public SupplierContactResponse addContact(
            @PathVariable String supplierId,
            @Valid @RequestBody CreateSupplierContactRequest body,
            HttpServletRequest request
    ) {
        CurrentTenantUser.require(request);
        return supplierService.addContact(
                TenantRequestIds.resolveBusinessId(request),
                supplierId,
                body,
                CurrentTenantUser.auditActorId(request)
        );
    }

    @PatchMapping("/{supplierId}/contacts/{contactId}")
    @PreAuthorize("hasPermission(null, 'suppliers.write')")
    public SupplierContactResponse patchContact(
            @PathVariable String supplierId,
            @PathVariable String contactId,
            @Valid @RequestBody PatchSupplierContactRequest body,
            HttpServletRequest request
    ) {
        CurrentTenantUser.require(request);
        return supplierService.patchContact(
                TenantRequestIds.resolveBusinessId(request),
                supplierId,
                contactId,
                body,
                CurrentTenantUser.auditActorId(request)
        );
    }

    @DeleteMapping("/{supplierId}/contacts/{contactId}")
    @PreAuthorize("hasPermission(null, 'suppliers.write')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteContact(
            @PathVariable String supplierId,
            @PathVariable String contactId,
            HttpServletRequest request
    ) {
        CurrentTenantUser.require(request);
        supplierService.deleteContact(
                TenantRequestIds.resolveBusinessId(request),
                supplierId,
                contactId,
                CurrentTenantUser.auditActorId(request)
        );
    }
}
