package zelisline.ub.identity.api.dto;

import java.time.Instant;

/** Where the caller's "My profile" lock stands. Phones are masked to the last four digits. */
public record ProfileLockStatusResponse(
        boolean unlocked,
        Instant unlockedUntil,
        boolean hasPhone,
        String phoneHint,
        String pendingPhoneHint,
        Instant pendingRequestedAt
) {
}
