package zelisline.ub.sales.application;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** The unit saved when a till marks a product weighed, or clears it. */
class PosSetItemWeighedUnitTest {

    @Test
    void markingWeighedSetsKg() {
        assertThat(PosSetItemWeighedService.unitAfterWeighedChange(true, "each")).isEqualTo("kg");
        assertThat(PosSetItemWeighedService.unitAfterWeighedChange(true, null)).isEqualTo("kg");
    }

    @Test
    void clearingWeighedPutsAKgUnitBackToEach() {
        assertThat(PosSetItemWeighedService.unitAfterWeighedChange(false, "kg")).isEqualTo("each");
        assertThat(PosSetItemWeighedService.unitAfterWeighedChange(false, " KG ")).isEqualTo("each");
    }

    @Test
    void clearingWeighedLeavesAnyOtherUnitAlone() {
        assertThat(PosSetItemWeighedService.unitAfterWeighedChange(false, "bottle")).isNull();
        assertThat(PosSetItemWeighedService.unitAfterWeighedChange(false, "each")).isNull();
        assertThat(PosSetItemWeighedService.unitAfterWeighedChange(false, null)).isNull();
    }
}
