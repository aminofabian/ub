package zelisline.ub.billing.application;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

import zelisline.ub.billing.domain.SubscriptionBillingStatus;
import zelisline.ub.tenancy.application.FeatureFlagService;

/**
 * Who may take the Kiosk name off the opening screen: hide it, or paint their
 * own shop name on the sign. A shop that has not paid still sees the Kiosk sign.
 */
public final class OpeningLoaderAccess {

    private OpeningLoaderAccess() {}

    /**
     * @param billingEnabled when the platform is not charging anyone, the sign
     *                        is the shop's to change
     */
    public static boolean allowed(
            SubscriptionBillingStatus status,
            String tier,
            BigDecimal monthlyPriceKes,
            Instant currentPeriodEnd,
            boolean billingEnabled
    ) {
        if (!billingEnabled) {
            return true;
        }
        if (status == null || status == SubscriptionBillingStatus.SUSPENDED) {
            return false;
        }
        String code = tier == null ? "" : tier.trim().toLowerCase(Locale.ROOT);
        if (code.isEmpty() || "free".equals(code) || code.startsWith("demo")) {
            return false;
        }
        if (monthlyPriceKes == null || monthlyPriceKes.signum() <= 0) {
            return false;
        }
        if (status == SubscriptionBillingStatus.GRACE) {
            return true;
        }
        return currentPeriodEnd != null;
    }

    /**
     * Flags a visitor should see. An unpaid shop keeps a stored choice for the
     * day they pay, but the screen they show today is the Kiosk sign.
     */
    public static Map<String, Boolean> visibleFlags(Map<String, Boolean> flags, boolean allowed) {
        if (flags == null || flags.isEmpty()) {
            return Map.of();
        }
        if (allowed) {
            return flags;
        }
        boolean hidden = Boolean.FALSE.equals(flags.get(FeatureFlagService.FLAG_UI_OPENING_LOADER));
        boolean named = Boolean.TRUE.equals(flags.get(FeatureFlagService.FLAG_UI_OPENING_LOADER_NAMED));
        if (!hidden && !named) {
            return flags;
        }
        // Write false rather than dropping the key. The dashboard merges the
        // business record over the public host flags, and a missing key would
        // let a stale public copy put the shop's name back on the sign.
        Map<String, Boolean> copy = new LinkedHashMap<>(flags);
        if (hidden) {
            copy.put(FeatureFlagService.FLAG_UI_OPENING_LOADER, Boolean.TRUE);
        }
        if (named) {
            copy.put(FeatureFlagService.FLAG_UI_OPENING_LOADER_NAMED, Boolean.FALSE);
        }
        return Map.copyOf(copy);
    }
}
