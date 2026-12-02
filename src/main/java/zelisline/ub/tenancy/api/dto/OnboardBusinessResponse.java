package zelisline.ub.tenancy.api.dto;

import com.fasterxml.jackson.annotation.JsonUnwrapped;

/**
 * Result of {@code POST /public/host/onboard}: the new shop's resolve payload
 * (same top-level fields as before) plus a one-time {@code ownerClaimToken}.
 * The client must send that token with the shop's first registration (ADR 0069).
 */
public record OnboardBusinessResponse(
        @JsonUnwrapped PublicHostResolveResponse tenant,
        /** One-time; expires after {@code app.tenancy.owner-claim-ttl-hours} (default 24). */
        String ownerClaimToken
) {
}
