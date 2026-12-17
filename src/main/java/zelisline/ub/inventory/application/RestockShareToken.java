package zelisline.ub.inventory.application;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.Optional;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Bearer token for the restock list PDF linked from the daily owner message.
 *
 * <p>The link is opened from WhatsApp without a dashboard session, so the
 * token is the credential. It is a signed, expiring capability for one run
 * (and only that run) — not a login token and not an API key. The format is
 * {@code base64url(v1\nrunId\nexpEpochSeconds).base64url(hmac)}. A fresh
 * token is minted for each daily send; the secret is derived from the JWT
 * signing secret so it is never stored in the database or logs.
 */
@Component
public class RestockShareToken {

    private static final String VERSION = "v1";

    private final byte[] secret;

    public RestockShareToken(@Value("${app.jwt.secret:}") String jwtSecret) {
        String seed = jwtSecret == null || jwtSecret.isBlank()
                ? "dev-restock-share-secret"
                : "restock-share:" + jwtSecret;
        this.secret = seed.getBytes(StandardCharsets.UTF_8);
    }

    public String issue(String runId, Instant expiresAt) {
        if (runId == null || runId.isBlank() || expiresAt == null) {
            throw new IllegalArgumentException("runId and expiresAt are required");
        }
        String payload = payload(runId.trim(), expiresAt);
        return encode(payload) + "." + encode(hmac(payload));
    }

    /** Returns the run this token authorises while it is valid and unexpired. */
    public Optional<Claims> verify(String token) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        String[] parts = token.trim().split("\\.", -1);
        if (parts.length != 2 || parts[0].isEmpty() || parts[1].isEmpty()) {
            return Optional.empty();
        }
        String payload = decode(parts[0]);
        byte[] suppliedSignature = decodeBytes(parts[1]);
        if (payload == null || suppliedSignature == null
                || !MessageDigest.isEqual(hmac(payload), suppliedSignature)) {
            return Optional.empty();
        }
        String[] fields = payload.split("\\n", -1);
        if (fields.length != 3 || !VERSION.equals(fields[0]) || fields[1].isBlank()) {
            return Optional.empty();
        }
        long epochSeconds;
        try {
            epochSeconds = Long.parseLong(fields[2]);
        } catch (NumberFormatException ex) {
            return Optional.empty();
        }
        Instant expiresAt = Instant.ofEpochSecond(epochSeconds);
        if (!Instant.now().isBefore(expiresAt)) {
            return Optional.empty();
        }
        return Optional.of(new Claims(fields[1], expiresAt));
    }

    private static String payload(String runId, Instant expiresAt) {
        return VERSION + "\n" + runId + "\n" + expiresAt.getEpochSecond();
    }

    private byte[] hmac(String payload) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            return mac.doFinal(payload.getBytes(StandardCharsets.UTF_8));
        } catch (Exception ex) {
            throw new IllegalStateException("Could not sign restock link", ex);
        }
    }

    private static String encode(String raw) {
        return encode(raw.getBytes(StandardCharsets.UTF_8));
    }

    private static String encode(byte[] raw) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
    }

    private static String decode(String raw) {
        byte[] decoded = decodeBytes(raw);
        return decoded == null ? null : new String(decoded, StandardCharsets.UTF_8);
    }

    private static byte[] decodeBytes(String raw) {
        try {
            return Base64.getUrlDecoder().decode(raw);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    public record Claims(String runId, Instant expiresAt) {}
}
