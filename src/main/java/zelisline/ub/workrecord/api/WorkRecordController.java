package zelisline.ub.workrecord.api;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import zelisline.ub.identity.application.StaffProfileLockService;
import zelisline.ub.platform.security.CurrentTenantUser;
import zelisline.ub.platform.security.TenantPrincipal;
import zelisline.ub.tenancy.api.TenantRequestIds;
import zelisline.ub.workrecord.api.dto.WorkRecordDtos.IncludeOnCvRequest;
import zelisline.ub.workrecord.api.dto.WorkRecordDtos.MyReferenceResponse;
import zelisline.ub.workrecord.api.dto.WorkRecordDtos.RefereeCandidate;
import zelisline.ub.workrecord.api.dto.WorkRecordDtos.ReferenceRequestResponse;
import zelisline.ub.workrecord.api.dto.WorkRecordDtos.RequestReferenceRequest;
import zelisline.ub.workrecord.api.dto.WorkRecordDtos.UpdateWorkProfileRequest;
import zelisline.ub.workrecord.api.dto.WorkRecordDtos.WorkProfileResponse;
import zelisline.ub.workrecord.api.dto.WorkRecordDtos.WriteReferenceRequest;
import zelisline.ub.workrecord.application.WorkRecordService;

/**
 * Staff work record + CV data and references (ADR 0063). The staff member's own endpoints sit
 * behind the profile SMS lock (ADR 0061); the referee's live on the Users page.
 */
@Validated
@RestController
@RequiredArgsConstructor
public class WorkRecordController {

    private final WorkRecordService workRecordService;
    private final StaffProfileLockService staffProfileLockService;

    // —— Mine ——

    @GetMapping("/api/v1/me/work-profile")
    @PreAuthorize("isAuthenticated()")
    public WorkProfileResponse getWorkProfile(HttpServletRequest request) {
        TenantPrincipal me = unlocked(request);
        return workRecordService.getWorkProfile(TenantRequestIds.resolveBusinessId(request), me.userId());
    }

    @PutMapping("/api/v1/me/work-profile")
    @PreAuthorize("isAuthenticated()")
    public WorkProfileResponse updateWorkProfile(
            @Valid @RequestBody UpdateWorkProfileRequest body,
            HttpServletRequest request
    ) {
        TenantPrincipal me = unlocked(request);
        return workRecordService.updateWorkProfile(TenantRequestIds.resolveBusinessId(request), me.userId(), body);
    }

    @GetMapping("/api/v1/me/references")
    @PreAuthorize("isAuthenticated()")
    public List<MyReferenceResponse> myReferences(HttpServletRequest request) {
        TenantPrincipal me = unlocked(request);
        return workRecordService.myReferences(TenantRequestIds.resolveBusinessId(request), me.userId());
    }

    @GetMapping("/api/v1/me/references/referees")
    @PreAuthorize("isAuthenticated()")
    public List<RefereeCandidate> referees(HttpServletRequest request) {
        TenantPrincipal me = unlocked(request);
        return workRecordService.refereeCandidates(TenantRequestIds.resolveBusinessId(request), me.userId());
    }

    @PostMapping("/api/v1/me/references")
    @PreAuthorize("isAuthenticated()")
    public MyReferenceResponse requestReference(
            @Valid @RequestBody RequestReferenceRequest body,
            HttpServletRequest request
    ) {
        TenantPrincipal me = unlocked(request);
        return workRecordService.requestReference(
                TenantRequestIds.resolveBusinessId(request), me.userId(), body.refereeUserId(), body.note());
    }

    @PatchMapping("/api/v1/me/references/{referenceId}")
    @PreAuthorize("isAuthenticated()")
    public MyReferenceResponse setIncludeOnCv(
            @PathVariable String referenceId,
            @RequestBody IncludeOnCvRequest body,
            HttpServletRequest request
    ) {
        TenantPrincipal me = unlocked(request);
        return workRecordService.setIncludeOnCv(
                TenantRequestIds.resolveBusinessId(request), me.userId(), referenceId.trim(), Boolean.TRUE.equals(body.includeOnCv()));
    }

    @PostMapping("/api/v1/me/references/{referenceId}/withdraw")
    @PreAuthorize("isAuthenticated()")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void withdraw(@PathVariable String referenceId, HttpServletRequest request) {
        TenantPrincipal me = unlocked(request);
        workRecordService.withdraw(TenantRequestIds.resolveBusinessId(request), me.userId(), referenceId.trim());
    }

    // —— Asked of me as referee ——

    @GetMapping("/api/v1/reference-requests")
    @PreAuthorize("hasPermission(null, 'users.update')")
    public List<ReferenceRequestResponse> requestsForMe(HttpServletRequest request) {
        TenantPrincipal me = CurrentTenantUser.requireHuman(request);
        return workRecordService.requestsForReferee(TenantRequestIds.resolveBusinessId(request), me.userId());
    }

    @PostMapping("/api/v1/reference-requests/{referenceId}/write")
    @PreAuthorize("hasPermission(null, 'users.update')")
    public ReferenceRequestResponse write(
            @PathVariable String referenceId,
            @Valid @RequestBody WriteReferenceRequest body,
            HttpServletRequest request
    ) {
        TenantPrincipal me = CurrentTenantUser.requireHuman(request);
        return workRecordService.write(
                TenantRequestIds.resolveBusinessId(request), me.userId(), referenceId.trim(),
                body.text(), body.refereeTitle(), Boolean.TRUE.equals(body.shareContact()));
    }

    @PostMapping("/api/v1/reference-requests/{referenceId}/decline")
    @PreAuthorize("hasPermission(null, 'users.update')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void decline(@PathVariable String referenceId, HttpServletRequest request) {
        TenantPrincipal me = CurrentTenantUser.requireHuman(request);
        workRecordService.decline(TenantRequestIds.resolveBusinessId(request), me.userId(), referenceId.trim());
    }

    private TenantPrincipal unlocked(HttpServletRequest request) {
        TenantPrincipal me = CurrentTenantUser.requireHuman(request);
        staffProfileLockService.requireUnlocked(me);
        return me;
    }
}
