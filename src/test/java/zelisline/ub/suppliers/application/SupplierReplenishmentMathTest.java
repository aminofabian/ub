package zelisline.ub.suppliers.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.Optional;

import org.junit.jupiter.api.Test;

import zelisline.ub.suppliers.application.SupplierReplenishmentMath.Result;

class SupplierReplenishmentMathTest {

    private static Optional<Result> compute(
            String onHand, String inbound, String reorderLevel, String reorderQty,
            String typicalQty, String packSize, String minOrderQty) {
        return SupplierReplenishmentMath.compute(
                decimal(onHand), decimal(inbound), decimal(reorderLevel), decimal(reorderQty),
                decimal(typicalQty), decimal(packSize), decimal(minOrderQty));
    }

    private static BigDecimal decimal(String value) {
        return value == null ? null : new BigDecimal(value);
    }

    @Test
    void noReorderLevelMeansNoAutomaticSuggestion() {
        assertThat(compute("0", "0", null, "20", null, null, null)).isEmpty();
    }

    @Test
    void stockAboveTheReorderLevelIsLeftAlone() {
        assertThat(compute("6", "0", "5", "20", null, null, null)).isEmpty();
    }

    @Test
    void bringsStockBackToTheConfiguredOrderQuantity() {
        Result result = compute("4", "0", "5", "20", null, null, null).orElseThrow();
        assertThat(result.targetLevel()).isEqualByComparingTo("20");
        assertThat(result.suggestedQty()).isEqualByComparingTo("16");
        assertThat(result.evidence()).contains("4 on hand").contains("target 20");
    }

    @Test
    void withoutAnOrderQuantityItTargetsTwiceTheReorderLevel() {
        Result result = compute("4", "0", "5", null, null, null, null).orElseThrow();
        assertThat(result.targetLevel()).isEqualByComparingTo("10");
        assertThat(result.suggestedQty()).isEqualByComparingTo("6");
    }

    @Test
    void theUsualPurchaseSizeRaisesTheTargetWhenThereIsNoOrderQuantity() {
        Result result = compute("4", "0", "5", null, "30", null, null).orElseThrow();
        assertThat(result.targetLevel()).isEqualByComparingTo("30");
        assertThat(result.suggestedQty()).isEqualByComparingTo("26");
    }

    @Test
    void theUsualPurchaseSizeDoesNotOverrideAnExplicitOrderQuantity() {
        Result result = compute("4", "0", "5", "12", "30", null, null).orElseThrow();
        assertThat(result.targetLevel()).isEqualByComparingTo("12");
        assertThat(result.suggestedQty()).isEqualByComparingTo("8");
    }

    @Test
    void openOrdersCountAsCover() {
        assertThat(compute("4", "20", "5", "20", null, null, null)).isEmpty();
    }

    @Test
    void roundsUpToTheSuppliersPackSize() {
        Result result = compute("4", "0", "5", "20", null, "12", null).orElseThrow();
        assertThat(result.suggestedQty()).isEqualByComparingTo("24");
    }

    @Test
    void respectsTheSuppliersMinimumOrderQuantity() {
        Result result = compute("4", "0", "5", "20", null, null, "30").orElseThrow();
        assertThat(result.suggestedQty()).isEqualByComparingTo("30");
    }

    @Test
    void alreadyAtOrAboveTheTargetNeedsNothing() {
        assertThat(compute("20", "0", "20", "20", null, null, null)).isEmpty();
    }
}
