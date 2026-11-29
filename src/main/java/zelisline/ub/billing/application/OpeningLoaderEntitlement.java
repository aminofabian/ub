package zelisline.ub.billing.application;

import java.util.Map;

import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;
import zelisline.ub.billing.domain.PlatformSubscriptionPlan;
import zelisline.ub.tenancy.domain.Business;

/**
 * Loads the shop's plan and answers whether its opening screen may leave the
 * Kiosk sign.
 */
@Component
@RequiredArgsConstructor
public class OpeningLoaderEntitlement {

    private final SubscriptionBillingSettingsService settingsService;

    public boolean allowed(Business business) {
        if (business == null) {
            return false;
        }
        var settings = settingsService.loadSingleton();
        PlatformSubscriptionPlan plan = settingsService.planOrNull(business.getSubscriptionTier());
        return OpeningLoaderAccess.allowed(
                business.getSubscriptionBillingStatus(),
                business.getSubscriptionTier(),
                plan == null ? null : plan.getMonthlyPriceKes(),
                business.getCurrentPeriodEnd(),
                settings.isBillingEnabled()
        );
    }

    public Map<String, Boolean> visibleFlags(Business business, Map<String, Boolean> flags) {
        return OpeningLoaderAccess.visibleFlags(flags, allowed(business));
    }
}
