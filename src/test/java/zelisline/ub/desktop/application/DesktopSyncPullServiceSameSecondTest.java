package zelisline.ub.desktop.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;

import org.junit.jupiter.api.Test;

class DesktopSyncPullServiceSameSecondTest {

    @Test
    void aVoidTimeStoredToTheSecondMatchesTheCloudsFractionalOne() {
        Instant cloud = Instant.parse("2026-12-04T13:05:07.123456Z");
        Instant till = Instant.parse("2026-12-04T13:05:07Z");

        assertThat(DesktopSyncPullService.sameSecond(till, cloud)).isTrue();
        assertThat(DesktopSyncPullService.sameSecond(null, null)).isTrue();
        assertThat(DesktopSyncPullService.sameSecond(till, null)).isFalse();
        assertThat(DesktopSyncPullService.sameSecond(till, cloud.plusSeconds(1))).isFalse();
    }

    @Test
    void aSaleStoredElevenHoursOffTakesTheOnlineShopsTime() {
        Instant cloud = Instant.parse("2026-12-03T10:01:00Z");          // 13:01 Nairobi
        Instant tillAfterZoneChange = cloud.plusSeconds(11 * 3600);      // read 11 h late

        assertThat(DesktopSyncPullService.saleTimeDiffers(tillAfterZoneChange, cloud)).isTrue();
        assertThat(DesktopSyncPullService.saleTimeDiffers(cloud.plusSeconds(20), cloud)).isFalse();
        assertThat(DesktopSyncPullService.saleTimeDiffers(null, cloud)).isTrue();
        assertThat(DesktopSyncPullService.saleTimeDiffers(cloud, null)).isFalse();
    }
}
