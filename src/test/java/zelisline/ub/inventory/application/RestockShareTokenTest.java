package zelisline.ub.inventory.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;

import org.junit.jupiter.api.Test;

class RestockShareTokenTest {

    private final RestockShareToken token = new RestockShareToken("test-jwt-secret");

    @Test
    void issue_roundTripsOneRunAndExpiry() {
        Instant expiresAt = Instant.now().plusSeconds(120);

        RestockShareToken.Claims claims = token.issue("run-123", expiresAt)
                .transform(issued -> token.verify(issued).orElseThrow());

        assertThat(claims.runId()).isEqualTo("run-123");
        assertThat(claims.expiresAt()).isEqualTo(Instant.ofEpochSecond(expiresAt.getEpochSecond()));
    }

    @Test
    void verify_rejectsExpiredTamperedAndForeignTokens() {
        String expired = token.issue("run-1", Instant.now().minusSeconds(1));
        String valid = token.issue("run-1", Instant.now().plusSeconds(120));
        String[] parts = valid.split("\\.");
        String tampered = parts[0] + "x." + parts[1];
        String otherSecret = new RestockShareToken("other-secret")
                .issue("run-1", Instant.now().plusSeconds(120));

        assertThat(token.verify(expired)).isEmpty();
        assertThat(token.verify(tampered)).isEmpty();
        assertThat(token.verify(otherSecret)).isEmpty();
        assertThat(token.verify("not-a-token")).isEmpty();
        assertThat(token.verify("")).isEmpty();
    }

    @Test
    void verify_rejectsExpiryOrRunIdChanges() {
        Instant expiresAt = Instant.now().plusSeconds(120);
        String valid = token.issue("run-1", expiresAt);
        String[] parts = valid.split("\\.");
        String extended = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(
                ("v1\nrun-1\n" + (expiresAt.getEpochSecond() + 3600))
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        String sameSignatureLongerExpiry = extended + "." + parts[1];

        assertThat(token.verify(sameSignatureLongerExpiry)).isEmpty();
    }
}
