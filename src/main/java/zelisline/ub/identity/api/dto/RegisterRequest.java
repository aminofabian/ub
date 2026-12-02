package zelisline.ub.identity.api.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** Payload for {@code POST /api/v1/auth/register}. */
public record RegisterRequest(
        @NotBlank @Email @Size(max = 191) String email,
        @NotBlank @Size(min = 1, max = 255) String name,
        @NotBlank @Size(min = 8, max = 191) String password,
        /** When it matches {@code app.auth.staff-signup-token}, assigns {@code app.auth.staff-signup-role-key}. */
        @Size(max = 512) String staffInviteToken,
        /**
         * One-time token from {@code POST /public/host/onboard}. Required when this is the
         * first registration at the shop (ADR 0069); ignored otherwise.
         */
        @Size(max = 512) String ownerClaimToken
) {
    public RegisterRequest(String email, String name, String password, String staffInviteToken) {
        this(email, name, password, staffInviteToken, null);
    }
}
