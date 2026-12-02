package zelisline.ub.platform.security;

import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * In-memory sliding-window limits for the public self-serve sign-up endpoints
 * (ADR 0069). Same model as {@link LoginIpRateLimiter}: per JVM, reset on restart.
 * Per-IP checks run in {@link SignupRateLimitFilter}; per-email checks run in the
 * identity service, which already has the normalised address.
 */
@Component
public class SignupRateLimiter {

    public enum Bucket { ONBOARD_IP, REGISTER_IP, REGISTER_EMAIL, VERIFY_IP, RESEND_IP, RESEND_EMAIL }

    private static final long HOUR_MS = 60L * 60L * 1000L;

    private final Map<Bucket, Integer> maxPerHour = new EnumMap<>(Bucket.class);
    private final ConcurrentHashMap<String, List<Long>> hits = new ConcurrentHashMap<>();

    public SignupRateLimiter(
            @Value("${app.security.signup.onboard-per-ip-per-hour:10}") int onboardIp,
            @Value("${app.security.signup.register-per-ip-per-hour:20}") int registerIp,
            @Value("${app.security.signup.register-per-email-per-hour:5}") int registerEmail,
            @Value("${app.security.signup.verify-per-ip-per-hour:60}") int verifyIp,
            @Value("${app.security.signup.resend-per-ip-per-hour:10}") int resendIp,
            @Value("${app.security.signup.resend-per-email-per-hour:3}") int resendEmail) {
        maxPerHour.put(Bucket.ONBOARD_IP, Math.max(1, onboardIp));
        maxPerHour.put(Bucket.REGISTER_IP, Math.max(1, registerIp));
        maxPerHour.put(Bucket.REGISTER_EMAIL, Math.max(1, registerEmail));
        maxPerHour.put(Bucket.VERIFY_IP, Math.max(1, verifyIp));
        maxPerHour.put(Bucket.RESEND_IP, Math.max(1, resendIp));
        maxPerHour.put(Bucket.RESEND_EMAIL, Math.max(1, resendEmail));
    }

    /**
     * @return {@code true} if allowed (and counted); {@code false} if over the limit.
     *         A blank key is always allowed.
     */
    public boolean tryConsume(Bucket bucket, String key) {
        if (key == null || key.isBlank()) {
            return true;
        }
        int max = maxPerHour.get(bucket);
        long now = Instant.now().toEpochMilli();
        long windowStart = now - HOUR_MS;
        boolean[] allowed = {true};
        hits.compute(bucket.name() + "|" + key.strip().toLowerCase(Locale.ROOT), (k, list) -> {
            List<Long> ts = list == null ? new ArrayList<>() : new ArrayList<>(list);
            ts.removeIf(t -> t < windowStart);
            if (ts.size() >= max) {
                allowed[0] = false;
                return ts;
            }
            ts.add(now);
            return ts;
        });
        return allowed[0];
    }

    /** Drops keys whose window has emptied, so the map does not grow without bound. */
    @org.springframework.scheduling.annotation.Scheduled(fixedDelay = 15 * 60 * 1000L)
    public void evictIdle() {
        long windowStart = Instant.now().toEpochMilli() - HOUR_MS;
        hits.replaceAll((k, ts) -> {
            List<Long> kept = new ArrayList<>(ts);
            kept.removeIf(t -> t < windowStart);
            return kept;
        });
        hits.values().removeIf(List::isEmpty);
    }
}
