package zelisline.ub.identity.api.dto;

import java.time.Instant;
import java.util.Map;

/**
 * Device kinds one tenant used in the window (super-admin businesses list).
 * {@code usersByKind} maps a kind ({@code phone|tablet|computer|mobile_app|
 * desktop_app|unknown}) to how many distinct users signed in with it.
 */
public record SaTenantDeviceSummaryResponse(
        String businessId,
        Map<String, Integer> usersByKind,
        Instant lastSeenAt
) {
}
