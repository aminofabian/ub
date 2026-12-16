package zelisline.ub.identity.application;

import java.time.Instant;

import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;
import zelisline.ub.identity.domain.StaffPhoneRequest;
import zelisline.ub.identity.domain.User;
import zelisline.ub.identity.repository.StaffPhoneRequestRepository;
import zelisline.ub.payroll.repository.StaffProfileRepository;
import zelisline.ub.tenancy.application.SignupBlacklistService;

/**
 * The one place that changes {@code users.phone}: an admin edit, or an approved staff phone
 * request. Keeps the payroll profile phone in step.
 */
@Component
@RequiredArgsConstructor
public class UserPhoneWriter {

    private final StaffProfileRepository staffProfileRepository;
    private final StaffPhoneRequestRepository staffPhoneRequestRepository;
    private final SignupBlacklistService signupBlacklistService;

    /**
     * Sets the phone on {@code user} (caller saves it), re-syncs the staff profile, and closes
     * any still-pending phone request so an older one cannot later overwrite this number.
     */
    public void apply(String businessId, User user, String newPhone) {
        signupBlacklistService.assertPhoneAllowed(newPhone);
        String previousPhone = user.getPhone();
        user.setPhone(newPhone);
        syncProfilePhone(businessId, user, previousPhone);
        closePendingRequests(businessId, user.getId());
    }

    /** Marks every pending phone request of this user as replaced. */
    public void closePendingRequests(String businessId, String userId) {
        Instant now = Instant.now();
        for (StaffPhoneRequest open : staffPhoneRequestRepository.findByBusinessIdAndUserIdAndStatus(
                businessId, userId, StaffPhoneRequest.STATUS_PENDING)) {
            open.setStatus(StaffPhoneRequest.STATUS_REPLACED);
            open.setResolvedAt(now);
            staffPhoneRequestRepository.save(open);
        }
    }

    /**
     * Staff profiles snapshot the phone at creation, which silently breaks payslip
     * SMS when the account phone changes later. Re-sync when the profile phone is
     * blank or still mirrors the previous account phone; a deliberate HR override
     * (a different number) is left untouched.
     */
    private void syncProfilePhone(String businessId, User user, String previousPhone) {
        String newPhone = user.getPhone();
        staffProfileRepository.findByBusinessIdAndUserId(businessId, user.getId())
                .ifPresent(profile -> {
                    String current = profile.getPhone();
                    if (current == null || current.isBlank() || current.equals(previousPhone)) {
                        profile.setPhone(newPhone);
                        staffProfileRepository.save(profile);
                    }
                });
    }
}
