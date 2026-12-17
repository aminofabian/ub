package zelisline.ub.inventory.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;

import org.junit.jupiter.api.Test;

class RestockDigestNotificationServiceTest {

    @Test
    void shareMessage_isOneLineOfContextAndOnePdfLink() {
        String message = RestockDigestNotificationService.shareMessage(
                "Westlands",
                LocalDate.of(2026, 12, 17),
                "https://palmart.co.ke/api/v1/public/restock/abc");

        assertThat(message).isEqualTo(
                "Restock PDF · Westlands · 17 Dec\nhttps://palmart.co.ke/api/v1/public/restock/abc");
        assertThat(message).doesNotContain("•").doesNotContain("items · ~");
    }
}
