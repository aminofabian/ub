package zelisline.ub.tenancy.application;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import zelisline.ub.identity.repository.UserRepository;
import zelisline.ub.tenancy.domain.BusinessOwnerClaim;
import zelisline.ub.tenancy.repository.BusinessOwnerClaimRepository;

/**
 * Owner claim tokens for self-serve shops (ADR 0069). {@code onboard} issues one;
 * the first user at an ownerless shop must consume it in the same transaction that
 * creates them. Missing, wrong, expired, reused and other-shop tokens all fail the
 * same way, so the response says nothing about which one it was.
 */
@Service
public class BusinessOwnerClaimService {

    /** Same body for every failure: no oracle on which check failed. */
    public static final String CLAIM_REQUIRED_MESSAGE =
            "Finish signing up on the device you created this shop on, or create a new shop.";

    private static final SecureRandom RANDOM = new SecureRandom();

    private final BusinessOwnerClaimRepository repository;
    private final UserRepository userRepository;
    private final Duration ttl;

    public BusinessOwnerClaimService(
            BusinessOwnerClaimRepository repository,
            UserRepository userRepository,
            @Value("${app.tenancy.owner-claim-ttl-hours:24}") long ttlHours) {
        this.repository = repository;
        this.userRepository = userRepository;
        this.ttl = Duration.ofHours(Math.max(1, ttlHours));
    }

    /** @return the raw token; shown to the caller once and never stored. */
    @Transactional(propagation = Propagation.MANDATORY)
    public String issue(String businessId) {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String raw = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        BusinessOwnerClaim claim = new BusinessOwnerClaim();
        claim.setBusinessId(businessId);
        claim.setTokenHash(hash(raw));
        claim.setExpiresAt(Instant.now().plus(ttl));
        repository.save(claim);
        return raw;
    }

    /**
     * For an already-authenticated creator (supplier portal) coming back to a shop
     * whose owner sign-up never finished.
     *
     * @return a new raw token, or {@code null} once the shop has any user
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public String issueIfOwnerless(String businessId) {
        if (businessId == null || userRepository.countByBusinessIdAndDeletedAtIsNull(businessId) != 0) {
            return null;
        }
        return issue(businessId);
    }

    /**
     * Consumes the claim inside the caller's transaction, so a later failure in the
     * same sign-up rolls the consumption back too. Returns a flag instead of throwing
     * so a caller that catches errors (Google callback) does not get its transaction
     * marked rollback-only; callers throw {@link #claimRequired()} on {@code false}.
     *
     * @return {@code true} only when this call consumed a live claim for this business
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean tryConsume(String businessId, String rawToken) {
        return tryConsumeHash(businessId, hashOrNull(rawToken));
    }

    /** As {@link #tryConsume} for a token whose hash was kept earlier (Google sign-up state). */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean tryConsumeHash(String businessId, String tokenHash) {
        return businessId != null && tokenHash != null
                && repository.consume(businessId, tokenHash, Instant.now()) == 1;
    }

    /** Read-only pre-check, used before sending someone off to Google. */
    @Transactional(readOnly = true)
    public boolean isUsable(String businessId, String rawToken) {
        String h = hashOrNull(rawToken);
        return businessId != null && h != null && repository.isUsable(businessId, h, Instant.now());
    }

    public static String hashOrNull(String rawToken) {
        if (rawToken == null) {
            return null;
        }
        String t = rawToken.strip();
        if (t.isEmpty() || t.length() > 512) {
            return null;
        }
        return hash(t);
    }

    public static ResponseStatusException claimRequired() {
        return new ResponseStatusException(HttpStatus.FORBIDDEN, CLAIM_REQUIRED_MESSAGE);
    }

    private static String hash(String raw) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(raw.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
