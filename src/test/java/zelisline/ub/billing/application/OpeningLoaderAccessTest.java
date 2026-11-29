package zelisline.ub.billing.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;

import org.junit.jupiter.api.Test;

import zelisline.ub.billing.domain.SubscriptionBillingStatus;
import zelisline.ub.tenancy.application.FeatureFlagService;

class OpeningLoaderAccessTest {

    private static final Instant PERIOD = Instant.parse("2026-12-01T00:00:00Z");
    private static final BigDecimal PRICE = new BigDecimal("300.00");

    @Test
    void aPaidPeriodOnAPricedPlanMayChangeTheSign() {
        assertThat(OpeningLoaderAccess.allowed(
                SubscriptionBillingStatus.ACTIVE, "starter", PRICE, PERIOD, true))
                .isTrue();
    }

    @Test
    void graceAfterAPaidPlanKeepsTheSign() {
        assertThat(OpeningLoaderAccess.allowed(
                SubscriptionBillingStatus.GRACE, "growth", PRICE, null, true))
                .isTrue();
    }

    @Test
    void anUnpaidStarterShopStillShowsKiosk() {
        assertThat(OpeningLoaderAccess.allowed(
                SubscriptionBillingStatus.ACTIVE, "starter", PRICE, null, true))
                .isFalse();
    }

    @Test
    void aSuspendedShopLosesTheSign() {
        assertThat(OpeningLoaderAccess.allowed(
                SubscriptionBillingStatus.SUSPENDED, "starter", PRICE, PERIOD, true))
                .isFalse();
    }

    @Test
    void aFreePlanCannotChangeTheSign() {
        assertThat(OpeningLoaderAccess.allowed(
                SubscriptionBillingStatus.ACTIVE, "free", BigDecimal.ZERO, PERIOD, true))
                .isFalse();
        assertThat(OpeningLoaderAccess.allowed(
                SubscriptionBillingStatus.ACTIVE, "demo-shop", PRICE, PERIOD, true))
                .isFalse();
    }

    @Test
    void billingSwitchedOffLeavesTheSignWithTheShop() {
        assertThat(OpeningLoaderAccess.allowed(
                SubscriptionBillingStatus.ACTIVE, "free", BigDecimal.ZERO, null, false))
                .isTrue();
    }

    @Test
    void visitorsOfAnUnpaidShopSeeTheKioskSign() {
        Map<String, Boolean> stored = Map.of(
                FeatureFlagService.FLAG_UI_OPENING_LOADER, false,
                FeatureFlagService.FLAG_UI_OPENING_LOADER_NAMED, true,
                "pos.cashier_drawout", true);

        Map<String, Boolean> shown = OpeningLoaderAccess.visibleFlags(stored, false);

        assertThat(shown.get(FeatureFlagService.FLAG_UI_OPENING_LOADER)).isTrue();
        assertThat(shown.get(FeatureFlagService.FLAG_UI_OPENING_LOADER_NAMED)).isFalse();
        assertThat(shown.get("pos.cashier_drawout")).isTrue();
        assertThat(stored.get(FeatureFlagService.FLAG_UI_OPENING_LOADER)).isFalse();
    }

    @Test
    void aPayingShopKeepsTheChoiceItStored() {
        Map<String, Boolean> stored = Map.of(
                FeatureFlagService.FLAG_UI_OPENING_LOADER, false,
                FeatureFlagService.FLAG_UI_OPENING_LOADER_NAMED, true);

        assertThat(OpeningLoaderAccess.visibleFlags(stored, true)).isSameAs(stored);
    }
}
