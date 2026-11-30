package zelisline.ub.identity.api;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import zelisline.ub.identity.api.dto.StaffPhoneRequestResponse;
import zelisline.ub.identity.application.StaffPhoneRequestService;
import zelisline.ub.platform.security.CurrentTenantUser;
import zelisline.ub.tenancy.api.TenantRequestIds;

/** Approvers review phone numbers staff entered for themselves (ADR 0061). */
@RestController
@RequestMapping("/api/v1/staff-phone-requests")
@RequiredArgsConstructor
public class StaffPhoneRequestsController {

    private final StaffPhoneRequestService staffPhoneRequestService;

    @GetMapping
    @PreAuthorize("hasPermission(null, 'users.update')")
    public List<StaffPhoneRequestResponse> listPending(HttpServletRequest request) {
        CurrentTenantUser.requireHuman(request);
        return staffPhoneRequestService.listPending(TenantRequestIds.resolveBusinessId(request)).stream()
                .map(v -> new StaffPhoneRequestResponse(
                        v.id(), v.userId(), v.userName(), v.userEmail(),
                        v.phone(), v.currentPhone(), v.requestedAt()))
                .toList();
    }

    @PostMapping("/{requestId}/approve")
    @PreAuthorize("hasPermission(null, 'users.update')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void approve(@PathVariable String requestId, HttpServletRequest request) {
        var principal = CurrentTenantUser.requireHuman(request);
        staffPhoneRequestService.approve(
                TenantRequestIds.resolveBusinessId(request), requestId.trim(), principal.userId());
    }

    @PostMapping("/{requestId}/decline")
    @PreAuthorize("hasPermission(null, 'users.update')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void decline(@PathVariable String requestId, HttpServletRequest request) {
        var principal = CurrentTenantUser.requireHuman(request);
        staffPhoneRequestService.decline(
                TenantRequestIds.resolveBusinessId(request), requestId.trim(), principal.userId());
    }
}
