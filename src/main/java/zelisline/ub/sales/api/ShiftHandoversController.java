package zelisline.ub.sales.api;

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
import jakarta.validation.constraints.NotBlank;
import lombok.RequiredArgsConstructor;
import zelisline.ub.identity.application.AuthService;
import zelisline.ub.platform.security.CurrentTenantUser;
import zelisline.ub.platform.security.TenantPrincipal;
import zelisline.ub.sales.api.dto.HandoverCandidateResponse;
import zelisline.ub.sales.api.dto.PostAcceptHandoverRequest;
import zelisline.ub.sales.api.dto.PostShiftHandoverRequest;
import zelisline.ub.sales.api.dto.ShiftHandoverResponse;
import zelisline.ub.sales.api.dto.ShiftResponse;
import zelisline.ub.sales.application.ShiftHandoverService;
import zelisline.ub.tenancy.api.TenantRequestIds;
import zelisline.ub.tenancy.application.BranchResolutionService;
import zelisline.ub.till.application.TillDeviceService;

/**
 * Handing a till from one cashier to another at the same counter (ADR 0064). The outgoing
 * cashier asks; the incoming one signs in on that till, counts and confirms with their PIN.
 */
@Validated
@RestController
@RequestMapping("/api/v1/shifts")
@RequiredArgsConstructor
public class ShiftHandoversController {

    private final ShiftHandoverService handoverService;
    private final BranchResolutionService branchResolutionService;
    private final AuthService authService;

    @GetMapping("/handover-candidates")
    @PreAuthorize("hasPermission(null, 'shifts.close')")
    public List<HandoverCandidateResponse> candidates(
            @RequestParam @NotBlank String branchId,
            HttpServletRequest request
    ) {
        TenantPrincipal principal = CurrentTenantUser.requireHuman(request);
        String branch = branchResolutionService.requireBranchForLockedRole(
                principal.roleId(), principal.branchId(), branchId);
        return handoverService.candidates(TenantRequestIds.resolveBusinessId(request), branch, principal.userId());
    }

    @PostMapping("/{shiftId}/handovers")
    @PreAuthorize("hasPermission(null, 'shifts.close')")
    @ResponseStatus(HttpStatus.CREATED)
    public ShiftHandoverResponse requestHandover(
            @PathVariable String shiftId,
            @Valid @RequestBody PostShiftHandoverRequest body,
            HttpServletRequest request
    ) {
        TenantPrincipal principal = CurrentTenantUser.requireHuman(request);
        return handoverService.request(
                TenantRequestIds.resolveBusinessId(request),
                shiftId,
                principal.userId(),
                principal.roleId(),
                principal.branchId(),
                request.getHeader(TillDeviceService.TILL_DEVICE_HEADER),
                body.toUserId());
    }

    @GetMapping("/handovers/incoming")
    @PreAuthorize("hasPermission(null, 'shifts.open')")
    public List<ShiftHandoverResponse> incoming(
            @RequestParam @NotBlank String branchId,
            HttpServletRequest request
    ) {
        TenantPrincipal principal = CurrentTenantUser.requireHuman(request);
        String branch = branchResolutionService.requireBranchForLockedRole(
                principal.roleId(), principal.branchId(), branchId);
        return handoverService.incoming(
                TenantRequestIds.resolveBusinessId(request),
                branch,
                principal.userId(),
                request.getHeader(TillDeviceService.TILL_DEVICE_HEADER));
    }

    @PostMapping("/handovers/{handoverId}/accept")
    @PreAuthorize("hasPermission(null, 'shifts.open')")
    public ShiftResponse accept(
            @PathVariable String handoverId,
            @Valid @RequestBody PostAcceptHandoverRequest body,
            HttpServletRequest request
    ) {
        TenantPrincipal principal = CurrentTenantUser.requireHuman(request);
        String businessId = TenantRequestIds.resolveBusinessId(request);
        handoverService.assertAddressedTo(businessId, handoverId, principal.userId());
        // Its own transaction: a wrong PIN is counted toward the lockout even though the call fails.
        authService.verifyOwnPin(businessId, principal.userId(), body.pin(), request);
        return handoverService.accept(
                businessId,
                handoverId,
                principal.userId(),
                principal.roleId(),
                principal.branchId(),
                request.getHeader(TillDeviceService.TILL_DEVICE_HEADER),
                body);
    }

    @PostMapping("/handovers/{handoverId}/cancel")
    @PreAuthorize("hasPermission(null, 'shifts.open') or hasPermission(null, 'shifts.close')")
    public ShiftHandoverResponse cancel(@PathVariable String handoverId, HttpServletRequest request) {
        TenantPrincipal principal = CurrentTenantUser.requireHuman(request);
        return handoverService.cancel(
                TenantRequestIds.resolveBusinessId(request), handoverId, principal.userId());
    }
}
