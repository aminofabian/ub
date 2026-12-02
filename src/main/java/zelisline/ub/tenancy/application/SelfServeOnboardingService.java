package zelisline.ub.tenancy.application;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import lombok.RequiredArgsConstructor;
import zelisline.ub.tenancy.api.dto.OnboardBusinessResponse;
import zelisline.ub.tenancy.api.dto.PublicHostResolveResponse;

/**
 * Public self-serve shop creation: makes the shop and its one-time owner claim in
 * one transaction (ADR 0069). Other callers of
 * {@link PublicHostResolverService#onboardBusiness} (supplier shops) get no claim,
 * so no one can register as owner there.
 */
@Service
@RequiredArgsConstructor
public class SelfServeOnboardingService {

    private final PublicHostResolverService publicHostResolverService;
    private final BusinessOwnerClaimService businessOwnerClaimService;

    @Transactional
    public OnboardBusinessResponse onboard(String name, String host, String countryCode, String slug) {
        PublicHostResolveResponse tenant =
                publicHostResolverService.onboardBusiness(name, host, countryCode, slug);
        String token = businessOwnerClaimService.issue(tenant.tenantId());
        return new OnboardBusinessResponse(tenant, token);
    }
}
