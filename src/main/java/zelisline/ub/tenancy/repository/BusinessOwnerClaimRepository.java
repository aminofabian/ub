package zelisline.ub.tenancy.repository;

import java.time.Instant;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import zelisline.ub.tenancy.domain.BusinessOwnerClaim;

public interface BusinessOwnerClaimRepository extends JpaRepository<BusinessOwnerClaim, String> {

    /**
     * Marks the claim used when it belongs to this business, is unused and unexpired.
     * A single conditional UPDATE, so two concurrent sign-ups with the same token
     * cannot both succeed.
     *
     * @return 1 when this call consumed the claim, else 0
     */
    @Modifying(flushAutomatically = true)
    @Query("""
           update BusinessOwnerClaim c
              set c.consumedAt = :now
            where c.businessId = :businessId
              and c.tokenHash = :tokenHash
              and c.consumedAt is null
              and c.expiresAt > :now
           """)
    int consume(
            @Param("businessId") String businessId,
            @Param("tokenHash") String tokenHash,
            @Param("now") Instant now);

    @Query("""
           select count(c) > 0 from BusinessOwnerClaim c
            where c.businessId = :businessId
              and c.tokenHash = :tokenHash
              and c.consumedAt is null
              and c.expiresAt > :now
           """)
    boolean isUsable(
            @Param("businessId") String businessId,
            @Param("tokenHash") String tokenHash,
            @Param("now") Instant now);
}
