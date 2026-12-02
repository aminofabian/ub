package zelisline.ub.tenancy.support;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import zelisline.ub.tenancy.application.BusinessOwnerClaimService;
import zelisline.ub.tenancy.domain.BusinessOwnerClaim;
import zelisline.ub.tenancy.repository.BusinessOwnerClaimRepository;

/** Test helper: stores an owner claim for a shop seeded straight into the repository (ADR 0069). */
public final class OwnerClaimFixtures {

    private OwnerClaimFixtures() {
    }

    /** @return the raw token to send as {@code ownerClaimToken} */
    public static String issue(BusinessOwnerClaimRepository repository, String businessId) {
        return issue(repository, businessId, Instant.now().plus(Duration.ofHours(1)));
    }

    public static String issue(BusinessOwnerClaimRepository repository, String businessId, Instant expiresAt) {
        String raw = "test-claim-" + UUID.randomUUID();
        BusinessOwnerClaim claim = new BusinessOwnerClaim();
        claim.setBusinessId(businessId);
        claim.setTokenHash(BusinessOwnerClaimService.hashOrNull(raw));
        claim.setExpiresAt(expiresAt);
        repository.save(claim);
        return raw;
    }
}
