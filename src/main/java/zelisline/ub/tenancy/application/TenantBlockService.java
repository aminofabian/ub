package zelisline.ub.tenancy.application;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import lombok.RequiredArgsConstructor;
import zelisline.ub.identity.domain.User;
import zelisline.ub.identity.repository.UserRepository;
import zelisline.ub.identity.repository.UserSessionRepository;
import zelisline.ub.tenancy.api.dto.OnboardingSettingsResponse;
import zelisline.ub.tenancy.domain.Business;
import zelisline.ub.tenancy.repository.BusinessRepository;

/**
 * Irreversible super-admin tenant block. The shop is taken offline, active
 * sessions are revoked, and its name plus owner contact identities become
 * permanent sign-up blacklist entries.
 */
@Service
@RequiredArgsConstructor
public class TenantBlockService {

    private final BusinessRepository businessRepository;
    private final UserRepository userRepository;
    private final UserSessionRepository userSessionRepository;
    private final BusinessOnboardingSettingsService onboardingSettingsService;
    private final SignupBlacklistService signupBlacklistService;

    @Transactional
    public void blockTenant(String businessId, String blockedBy) {
        // Serialises repeated block clicks so the second call is a true no-op.
        Business business = businessRepository.findByIdAndDeletedAtIsNullForUpdate(businessId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Business not found"));

        Instant now = Instant.now();
        if (business.getBlockedAt() == null) {
            List<String> emails = new ArrayList<>();
            List<String> phones = new ArrayList<>();
            for (User owner : userRepository.findOwnersByBusinessIdIn(List.of(businessId))) {
                if (owner.getEmail() != null) {
                    emails.add(owner.getEmail());
                }
                if (owner.getPhone() != null) {
                    phones.add(owner.getPhone());
                }
            }
            OnboardingSettingsResponse onboarding =
                    onboardingSettingsService.readFromSettingsJson(business.getSettings());
            if (onboarding != null && onboarding.answers() != null
                    && onboarding.answers().ownerPhone() != null) {
                phones.add(onboarding.answers().ownerPhone());
            }

            signupBlacklistService.blacklistTenant(
                    businessId, business.getName(), emails, phones, blockedBy);
            business.setBlockedAt(now);
            business.setBlockedBy(blockedBy);
        }

        // Repeat calls still repair the access gate if something reactivated it.
        business.setActive(false);
        business.syncAccessGate();
        businessRepository.save(business);
        userSessionRepository.revokeAllActiveForBusiness(businessId, now);
    }
}
