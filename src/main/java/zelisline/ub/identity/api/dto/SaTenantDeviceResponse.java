package zelisline.ub.identity.api.dto;

import java.time.Instant;

/**
 * One device a tenant user signed in from (super-admin → business → Devices).
 * Worked out from the user agent stored on their sessions; {@code kind} is
 * {@code phone|tablet|computer|mobile_app|desktop_app|unknown}.
 */
public record SaTenantDeviceResponse(
        String userId,
        String userName,
        String kind,
        String os,
        String browser,
        Instant firstSeenAt,
        Instant lastSeenAt,
        long sessionCount
) {
}
