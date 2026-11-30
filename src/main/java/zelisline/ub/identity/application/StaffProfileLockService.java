package zelisline.ub.identity.application;

import java.time.Instant;
import java.util.Optional;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import lombok.RequiredArgsConstructor;
import zelisline.ub.identity.domain.StaffPhoneRequest;
import zelisline.ub.identity.domain.User;
import zelisline.ub.identity.domain.UserSession;
import zelisline.ub.identity.repository.UserRepository;
import zelisline.ub.platform.pageseal.api.dto.PageSealSendCodeResponse;
import zelisline.ub.platform.pageseal.application.PageSealService;
import zelisline.ub.platform.security.TenantPrincipal;

/**
 * "My profile" (and the pay data behind it) opens only after an SMS code sent to the staff
 * member's approved phone. The unlock belongs to the sign-in session, so signing out locks it
 * again; it also lapses after 12 hours (ADR 0061).
 */
@Service
@RequiredArgsConstructor
public class StaffProfileLockService {

    private final PageSealService pageSealService;
    private final UserSessionActivity userSessionActivity;
    private final UserRepository userRepository;
    private final StaffPhoneRequestService staffPhoneRequestService;

    /** Dev/test only: hand the code back when no SMS provider is set up. */
    @Value("${app.staff-profile-lock.return-otp-when-stubbed:false}")
    private boolean returnOtpWhenStubbed;

    public record Status(
            boolean unlocked,
            Instant unlockedUntil,
            boolean hasPhone,
            String phoneHint,
            String pendingPhoneHint,
            Instant pendingRequestedAt
    ) {
    }

    @Transactional(readOnly = true)
    public Status status(String businessId, TenantPrincipal principal) {
        User user = requireUser(businessId, principal.userId());
        String phone = approvedPhone(user);
        Optional<Instant> until = pageSealService.staffProfileUnlockedUntil(sessionSubject(principal));
        Optional<StaffPhoneRequest> pending = staffPhoneRequestService.pendingFor(businessId, user.getId());
        return new Status(
                until.isPresent(),
                until.orElse(null),
                phone != null,
                StaffPhoneRequestService.maskPhone(phone),
                pending.map(p -> StaffPhoneRequestService.maskPhone(p.getPhone())).orElse(null),
                pending.map(StaffPhoneRequest::getRequestedAt).orElse(null));
    }

    @Transactional
    public PageSealSendCodeResponse sendCode(String businessId, TenantPrincipal principal) {
        User user = requireUser(businessId, principal.userId());
        String phone = approvedPhone(user);
        if (phone == null) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT, "Add your phone number first. An admin approves it.");
        }
        return pageSealService.sendStaffProfileCode(
                businessId, sessionSubject(principal), phone, returnOtpWhenStubbed);
    }

    /** Wrong codes throw but their attempt count must commit (see PageSealService). */
    @Transactional(noRollbackFor = ResponseStatusException.class)
    public Instant unlock(String businessId, TenantPrincipal principal, String code) {
        requireUser(businessId, principal.userId());
        return pageSealService.unlockStaffProfile(sessionSubject(principal), code);
    }

    /** For data endpoints behind the profile: 423 until this session has entered the code. */
    @Transactional(readOnly = true)
    public void requireUnlocked(TenantPrincipal principal) {
        if (pageSealService.staffProfileUnlockedUntil(sessionSubject(principal)).isEmpty()) {
            throw new ResponseStatusException(
                    HttpStatus.LOCKED, "Enter the code we text you to open your profile");
        }
    }

    /**
     * The session row survives token refresh (only its jti changes), so its id is stable for the
     * whole sign-in. Header-authenticated tests carry no jti and fall back to the user.
     */
    private String sessionSubject(TenantPrincipal principal) {
        if (principal.accessJti() == null || principal.accessJti().isBlank()) {
            return "user:" + principal.userId();
        }
        return userSessionActivity.findLiveSessionForAccessJti(principal.accessJti())
                .filter(s -> principal.userId().equals(s.getUserId()))
                .map(UserSession::getId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Sign in again"));
    }

    private static String approvedPhone(User user) {
        return StaffPhoneRequestService.normalizeLenient(user.getPhone());
    }

    private User requireUser(String businessId, String userId) {
        return userRepository.findById(userId)
                .filter(u -> businessId.equals(u.getBusinessId()) && u.getDeletedAt() == null)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "User not found"));
    }
}
