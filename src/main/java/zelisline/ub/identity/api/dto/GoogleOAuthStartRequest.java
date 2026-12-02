package zelisline.ub.identity.api.dto;

import jakarta.validation.constraints.NotBlank;

public record GoogleOAuthStartRequest(
        @NotBlank String intent,
        String next,
        String businessId,
        /** Optional browser host to return to after OAuth (custom domain / tenant subdomain). */
        String returnHost,
        /**
         * One-time token from {@code POST /public/host/onboard}. Required for a sign_up
         * start at a shop that has no users yet (ADR 0069).
         */
        @jakarta.validation.constraints.Size(max = 512) String ownerClaimToken
) {
    public GoogleOAuthStartRequest(String intent, String next, String businessId, String returnHost) {
        this(intent, next, businessId, returnHost, null);
    }
}
