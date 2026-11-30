package zelisline.ub.identity.api;

import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import zelisline.ub.identity.api.dto.AdminSetPinRequest;
import zelisline.ub.identity.api.dto.MeOAuthLinksResponse;
import zelisline.ub.identity.api.dto.PhoneChangeRequest;
import zelisline.ub.identity.api.dto.PhoneChangeResponse;
import zelisline.ub.identity.api.dto.ProfileLockStatusResponse;
import zelisline.ub.identity.api.dto.ProfileUnlockRequest;
import zelisline.ub.identity.api.dto.ProfileUnlockResponse;
import zelisline.ub.identity.api.dto.UnlinkOAuthRequest;
import zelisline.ub.identity.api.dto.UpdateMeRequest;
import zelisline.ub.identity.api.dto.UserResponse;
import zelisline.ub.identity.application.IdentityService;
import zelisline.ub.identity.application.StaffPhoneRequestService;
import zelisline.ub.identity.application.StaffProfileLockService;
import zelisline.ub.platform.pageseal.api.dto.PageSealSendCodeResponse;
import zelisline.ub.platform.security.CurrentTenantUser;
import zelisline.ub.tenancy.api.TenantRequestIds;

@Validated
@RestController
@RequestMapping("/api/v1/me")
@RequiredArgsConstructor
public class IdentityMeController {

    private final IdentityService identityService;
    private final StaffProfileLockService staffProfileLockService;
    private final StaffPhoneRequestService staffPhoneRequestService;

    @GetMapping
    @PreAuthorize("isAuthenticated()")
    public UserResponse getMe(HttpServletRequest request) {
        var principal = CurrentTenantUser.requireHuman(request);
        return identityService.getMe(TenantRequestIds.resolveBusinessId(request), principal.userId());
    }

    @PatchMapping
    @PreAuthorize("isAuthenticated()")
    public UserResponse updateMe(
            @Valid @RequestBody UpdateMeRequest body,
            HttpServletRequest request
    ) {
        var principal = CurrentTenantUser.requireHuman(request);
        return identityService.updateMe(TenantRequestIds.resolveBusinessId(request), principal.userId(), body);
    }

    /** Self-service till PIN setup (first-login onboarding / change own PIN). */
    @PostMapping("/pin")
    @PreAuthorize("isAuthenticated()")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void setMyPin(
            @Valid @RequestBody AdminSetPinRequest body,
            HttpServletRequest request
    ) {
        var principal = CurrentTenantUser.requireHuman(request);
        identityService.setMyPin(
            TenantRequestIds.resolveBusinessId(request),
            principal.userId(),
            body.pin()
        );
    }

    /** Which social identities are connected to this account (for the profile card). */
    @GetMapping("/oauth")
    @PreAuthorize("isAuthenticated()")
    public MeOAuthLinksResponse oauthLinks(HttpServletRequest request) {
        var principal = CurrentTenantUser.requireHuman(request);
        return new MeOAuthLinksResponse(identityService.googleLinked(
                TenantRequestIds.resolveBusinessId(request), principal.userId()));
    }

    /** Self-service disconnect of the caller's own Google identity. */
    @PostMapping("/oauth/google/unlink")
    @PreAuthorize("isAuthenticated()")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void unlinkGoogle(
            @Valid @RequestBody UnlinkOAuthRequest body,
            HttpServletRequest request
    ) {
        var principal = CurrentTenantUser.requireHuman(request);
        identityService.unlinkGoogle(
            TenantRequestIds.resolveBusinessId(request),
            principal.userId(),
            body.password()
        );
    }

    // —— "My profile" lock: an SMS code to the approved phone, per sign-in (ADR 0061) ——

    @GetMapping("/profile-lock")
    @PreAuthorize("isAuthenticated()")
    public ProfileLockStatusResponse profileLockStatus(HttpServletRequest request) {
        var principal = CurrentTenantUser.requireHuman(request);
        var st = staffProfileLockService.status(TenantRequestIds.resolveBusinessId(request), principal);
        return new ProfileLockStatusResponse(
                st.unlocked(), st.unlockedUntil(), st.hasPhone(), st.phoneHint(),
                st.pendingPhoneHint(), st.pendingRequestedAt());
    }

    @PostMapping("/profile-lock/send-code")
    @PreAuthorize("isAuthenticated()")
    public PageSealSendCodeResponse sendProfileCode(HttpServletRequest request) {
        var principal = CurrentTenantUser.requireHuman(request);
        return staffProfileLockService.sendCode(TenantRequestIds.resolveBusinessId(request), principal);
    }

    @PostMapping("/profile-lock/unlock")
    @PreAuthorize("isAuthenticated()")
    public ProfileUnlockResponse unlockProfile(
            @Valid @RequestBody ProfileUnlockRequest body,
            HttpServletRequest request
    ) {
        var principal = CurrentTenantUser.requireHuman(request);
        var until = staffProfileLockService.unlock(
                TenantRequestIds.resolveBusinessId(request), principal, body.code());
        return new ProfileUnlockResponse(true, until);
    }

    /** Add or change your own phone. It waits for an admin unless nobody else can approve it. */
    @PostMapping("/phone-request")
    @PreAuthorize("isAuthenticated()")
    public PhoneChangeResponse requestPhone(
            @Valid @RequestBody PhoneChangeRequest body,
            HttpServletRequest request
    ) {
        var principal = CurrentTenantUser.requireHuman(request);
        var result = staffPhoneRequestService.request(
                TenantRequestIds.resolveBusinessId(request), principal.userId(), body.phone());
        String phoneHint = result.request() == null
                ? null
                : StaffPhoneRequestService.maskPhone(result.request().getPhone());
        return new PhoneChangeResponse(
                result.outcome().name().toLowerCase(java.util.Locale.ROOT), phoneHint);
    }
}
