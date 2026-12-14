package zelisline.ub.desktop.application;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import zelisline.ub.desktop.api.dto.DesktopConnectRequest;

/**
 * Desktop only: repairs the till's separate online-shop session.
 *
 * <p>The cloud applies its inactivity window to a till's session. A PC switched
 * off over a weekend used to wake up needing the owner's cloud password even
 * though the owner was standing at the till signing in locally. This service
 * turns a local owner/admin sign-in into the repair: first it uses the stored
 * refresh token; only when the cloud explicitly rejects it (401, not an
 * unreachable shop) does it re-authenticate with the same email and password
 * the local owner just used. The password is held in memory per local
 * owner/admin sign-in for as long as that session is alive, so the same repair
 * can also run silently while the owner is already working at the till; it is
 * never stored, logged, or written to cloud-sync.json. A cashier's sign-in
 * stores nothing; a PIN-only owner has no cloud password and only tries the
 * stored token.
 *
 * <p>A failed password re-link starts a cooldown so trying to repair from a
 * local password that has drifted from the cloud password cannot walk the
 * account into its failed-login lockout. The owner can still Reconnect by hand
 * at any time. The first fix (a cloud-side desktop-session flag) remains the
 * long-term answer; this is the safety net for the already-expired case.
 */
@Service
@Profile("desktop")
@RequiredArgsConstructor
public class DesktopCloudSessionRepairService {

    private static final Logger log = LoggerFactory.getLogger(DesktopCloudSessionRepairService.class);

    /** Below the cloud's 5-failures-in-10-minutes soft-lock window. */
    private static final long PASSWORD_RETRY_COOLDOWN_MS = 15 * 60 * 1000L;

    private final CloudSyncSession cloudSyncSession;
    private final DesktopConnectService desktopConnectService;
    private final DesktopSyncScheduler desktopSyncScheduler;
    private final DesktopFullSyncService desktopFullSyncService;
    private final RestClient.Builder restClientBuilder;

    private final AtomicLong lastPasswordAttemptAt = new AtomicLong(0L);

    /**
     * Local owner/admin sign-ins, kept only in this process for the lifetime of
     * their local session. Keyed by user so an owner at the counter and a
     * cashier on a tablet do not overwrite each other; a cashier's sign-in
     * stores no password. Replaced on the next sign-in and dropped on logout.
     */
    private final Map<String, CachedLogin> cachedLogins = new ConcurrentHashMap<>();

    private record CachedLogin(String userId, String email, String password) {
        @Override
        public String toString() {
            return "CachedLogin[userId=" + userId + "]";
        }
    }

    public enum RepairStatus {
        /** The cloud session is valid again. */
        REPAIRED,
        /** A human must enter the online-shop owner/admin credentials. */
        NEEDS_LOGIN,
        /** The shop could not be reached; the stored session may still be fine. */
        UNREACHABLE,
        /** We had credentials but the cloud refused them. The dialog should open. */
        FAILED,
        /** This PC is not linked to an online shop. */
        NOT_CONNECTED
    }

    public record RepairResult(RepairStatus status, String message) {
    }

    /**
     * Remember the current local sign-in so the silent repair endpoint can use
     * it while this user is still working. Call synchronously from the local
     * login so there is no window before the first repair poll.
     */
    public synchronized void rememberLocalLogin(
            String userId, String email, String password, boolean ownerOrAdmin) {
        if (userId == null || email == null || email.isBlank()) {
            return;
        }
        if (!ownerOrAdmin) {
            cachedLogins.remove(userId);
            return;
        }
        cachedLogins.put(userId, new CachedLogin(userId, email, password));
    }

    /** Drop the remembered password when that local user signs out. */
    public synchronized void forgetLocalLogin(String userId) {
        if (userId == null) {
            cachedLogins.clear();
            return;
        }
        cachedLogins.remove(userId);
    }

    /**
     * Run off a login request. Only the connecting user, or an owner/admin,
     * can turn their local credentials into a replacement shop link.
     */
    @Async
    public void repairAfterLocalLogin(String userId, String email, String password, boolean ownerOrAdmin) {
        try {
            if (userId == null || email == null || email.isBlank()) {
                return;
            }
            rememberLocalLogin(userId, email, password, ownerOrAdmin);
            CloudSyncSession.Session session = cloudSyncSession.load().orElse(null);
            if (session == null || session.origin() == null || session.origin().isBlank()) {
                return;
            }
            boolean sessionOwner = userId.equals(session.ownerUserId());
            if (!ownerOrAdmin && !sessionOwner) {
                return;
            }

            RestClient client = restClientBuilder.baseUrl(session.origin().trim()).build();
            CloudSyncSession.RefreshOutcome outcome = cloudSyncSession.refreshChecked(client, session);
            if (outcome.session().isPresent()) {
                log.info("[DesktopConnect] refreshed the online-shop session from a local sign-in");
                triggerSync("local sign-in");
                return;
            }
            if (!outcome.rejected() || password == null || password.isBlank()) {
                // Offline or a server error: a password attempt cannot help,
                // and it would only risk a failed-login count.
                return;
            }
            if (tryPasswordRelink(session.origin(), email, password)) {
                log.info("[DesktopConnect] repaired the online-shop link from a local sign-in");
                triggerSync("local sign-in repair");
            }
        } catch (Exception e) {
            log.debug("[DesktopConnect] local sign-in session check skipped: {}", e.getMessage());
        }
    }

    /**
     * Called by the dashboard when sync health reports an expired session.
     * Silent for a logged-in owner/admin whose local sign-in is remembered;
     * otherwise returns {@link RepairStatus#NEEDS_LOGIN} so the UI opens the
     * shop sign-in dialog. Never attempts a password for a non-owner/admin.
     */
    public RepairResult repairNow(String userId) {
        try {
            CloudSyncSession.Session session = cloudSyncSession.load().orElse(null);
            if (session == null || session.origin() == null || session.origin().isBlank()) {
                return new RepairResult(RepairStatus.NOT_CONNECTED, null);
            }
            CachedLogin login = userId == null ? null : cachedLogins.get(userId);
            if (login == null) {
                return new RepairResult(
                    RepairStatus.NEEDS_LOGIN,
                    "Sign in with the online shop owner or admin account."
                );
            }

            RestClient client = restClientBuilder.baseUrl(session.origin().trim()).build();
            CloudSyncSession.RefreshOutcome outcome = cloudSyncSession.refreshChecked(client, session);
            if (outcome.session().isPresent()) {
                log.info("[DesktopConnect] refreshed the online-shop session for the signed-in owner");
                triggerSync("session repair");
                return new RepairResult(RepairStatus.REPAIRED, null);
            }
            if (!outcome.rejected()) {
                return new RepairResult(RepairStatus.UNREACHABLE, "Could not reach the online shop.");
            }
            if (login.password() == null || login.password().isBlank()) {
                return new RepairResult(
                    RepairStatus.NEEDS_LOGIN,
                    "Enter the online shop owner email and password to reconnect."
                );
            }
            if (tryPasswordRelink(session.origin(), login.email(), login.password())) {
                log.info("[DesktopConnect] repaired the online-shop link for the signed-in owner");
                triggerSync("session repair");
                return new RepairResult(RepairStatus.REPAIRED, null);
            }
            return new RepairResult(
                RepairStatus.FAILED,
                "The online shop did not accept this sign-in. Enter the owner email and password."
            );
        } catch (Exception e) {
            log.debug("[DesktopConnect] automatic session repair skipped: {}", e.getMessage());
            return new RepairResult(RepairStatus.FAILED, null);
        }
    }

    private boolean tryPasswordRelink(String origin, String email, String password) {
        if (password == null || password.isBlank() || email == null || email.isBlank()) {
            return false;
        }
        long now = System.currentTimeMillis();
        long last = lastPasswordAttemptAt.get();
        if (last != 0L && now - last < PASSWORD_RETRY_COOLDOWN_MS) {
            log.debug("[DesktopConnect] skipping online-shop re-link during the retry cooldown");
            return false;
        }
        if (!lastPasswordAttemptAt.compareAndSet(last, now)) {
            return false;
        }
        try {
            desktopConnectService.reconnect(new DesktopConnectRequest(origin, email, password));
            lastPasswordAttemptAt.set(0L);
            return true;
        } catch (Exception e) {
            // The cooldown stays set on purpose. Never log the password or the
            // request body — only the safe error sentence.
            log.warn(
                "[DesktopConnect] could not re-link the online shop: {}",
                e.getMessage()
            );
            return false;
        }
    }

    private void triggerSync(String reason) {
        try {
            // A failed page says "Master data could not be refreshed"; a full
            // sync is what clears that wording, not just the next flush.
            desktopFullSyncService.startFullSync(false);
        } catch (Exception e) {
            log.debug("[DesktopConnect] could not start the post-repair full sync: {}", e.getMessage());
        }
        try {
            desktopSyncScheduler.flushNow(reason);
        } catch (Exception e) {
            log.debug("[DesktopConnect] could not flush after the online-shop repair: {}", e.getMessage());
        }
    }
}
