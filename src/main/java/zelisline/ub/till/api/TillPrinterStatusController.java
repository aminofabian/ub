package zelisline.ub.till.api;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import zelisline.ub.platform.security.CurrentTenantUser;
import zelisline.ub.platform.security.TenantPrincipal;
import zelisline.ub.tenancy.api.TenantRequestIds;
import zelisline.ub.tenancy.application.BranchResolutionService;
import zelisline.ub.till.api.dto.ReportTillPrinterStatusRequest;
import zelisline.ub.till.application.TillDeviceService;
import zelisline.ub.till.application.TillPrinterStatusService;

/**
 * A browser till reports its receipt printer (ADR 0065). Any signed-in till
 * user may report for the till they are on; the business is the session's and
 * the till is the {@code X-Till-Device-Id} header.
 */
@Validated
@RestController
@RequestMapping("/api/v1/till-printer-status")
@RequiredArgsConstructor
public class TillPrinterStatusController {

    private final TillPrinterStatusService service;
    private final BranchResolutionService branchResolutionService;

    @PostMapping
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<Void> report(
            @Valid @RequestBody ReportTillPrinterStatusRequest body,
            HttpServletRequest request
    ) {
        TenantPrincipal principal = CurrentTenantUser.requireHuman(request);
        String businessId = TenantRequestIds.requireMatchingTenant(request, principal.businessId());
        String requested = body.branchId() == null || body.branchId().isBlank() ? null : body.branchId().trim();
        // A branch-locked cashier may omit the branch (their own is used) but not name another.
        String branchId = requested == null
                ? principal.branchId()
                : branchResolutionService.requireBranchForLockedRole(
                        principal.roleId(), principal.branchId(), requested);
        try {
            service.report(
                    businessId,
                    principal.userId(),
                    request.getHeader(TillDeviceService.TILL_DEVICE_HEADER),
                    branchId,
                    body);
        } catch (DataIntegrityViolationException raced) {
            // Two first reports from one till at once: the other insert won, and
            // this report is at most a moment older. Nothing to do.
        }
        return ResponseEntity.noContent().build();
    }
}
