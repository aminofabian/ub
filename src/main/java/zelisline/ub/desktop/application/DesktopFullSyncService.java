package zelisline.ub.desktop.application;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;

import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;

/**
 * Background full sync (master catalog + incremental sales/messages + push).
 *
 * <p>Used by Settings → Sync now and by {@link DesktopSyncScheduler} so the
 * till refreshes products/staff without the merchant pressing Sync every time.
 */
@Service
@Profile("desktop")
@RequiredArgsConstructor
public class DesktopFullSyncService {

    private static final Logger log = LoggerFactory.getLogger(DesktopFullSyncService.class);

    private final CloudSyncSession cloudSyncSession;
    private final DesktopSyncPushService syncPushService;
    private final DesktopSyncPullService syncPullService;
    private final DesktopStockPushService stockPushService;
    private final DesktopOrderPadSyncService orderPadSyncService;
    private final DesktopGroceryInvoiceSyncService groceryInvoiceSyncService;
    private final DesktopTradeActionPushService tradeActionPushService;
    private final DesktopMessagePushService messagePushService;
    private final DesktopMessagePullService messagePullService;
    private final DesktopAuditPushService auditPushService;
    private final DesktopSyncProgressService syncProgress;
    private final RestClient.Builder restClientBuilder;

    /** Guards against overlapping start races before the progress phase flips. */
    private final AtomicBoolean startGate = new AtomicBoolean(false);

    /**
     * @return {@code true} when a new worker was started
     * @throws ResponseStatusException {@code 409} when a sync is already running
     *         and {@code failIfBusy} is true
     */
    public boolean startFullSync(boolean failIfBusy) {
        if (syncProgress.isRunning() || !startGate.compareAndSet(false, true)) {
            if (failIfBusy) {
                throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "A sync is already in progress"
                );
            }
            return false;
        }
        if (cloudSyncSession.load().isEmpty()) {
            startGate.set(false);
            if (failIfBusy) {
                throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "This till is not connected to an online shop yet"
                );
            }
            return false;
        }
        Thread worker = new Thread(
            () -> {
                try {
                    runFullSync();
                } finally {
                    startGate.set(false);
                }
            },
            "desktop-sync-full"
        );
        worker.setDaemon(true);
        worker.start();
        return true;
    }

    /** Best-effort token refresh so the first pull does not burn a 401. */
    public void refreshSessionQuietly() {
        cloudSyncSession.load().ifPresent(session -> {
            if (session.origin() == null || session.origin().isBlank()) {
                return;
            }
            if (session.refreshToken() == null || session.refreshToken().isBlank()) {
                log.debug("[DesktopSync] no refresh token stored — reconnect still needed");
                return;
            }
            try {
                RestClient client = restClientBuilder.baseUrl(session.origin().trim()).build();
                cloudSyncSession.refresh(client, session).ifPresentOrElse(
                    refreshed -> log.info("[DesktopSync] refreshed online-shop session"),
                    () -> log.warn(
                        "[DesktopSync] could not refresh online-shop session — "
                            + "open Settings → Desktop → Reconnect if Sync keeps failing"
                    )
                );
            } catch (Exception e) {
                log.debug("[DesktopSync] session refresh skipped: {}", e.getMessage());
            }
        });
    }

    /**
     * Refresh only when the access JWT is close to expiring, so the frequent
     * 2-minute flush does not exchange the refresh token on every tick.
     */
    public void ensureFreshSessionQuietly() {
        cloudSyncSession.load().ifPresent(session -> {
            if (session.origin() == null || session.origin().isBlank()) {
                return;
            }
            if (cloudSyncSession.isAccessTokenUsable(session, Duration.ofMinutes(10))) {
                return;
            }
            refreshSessionQuietly();
        });
    }

    private void runFullSync() {
        try {
            // One-time: adopt the till's authoritative stock on the cloud before
            // replaying movements, so a mirror that drifted pre-fix is corrected
            // and the delta isn't mistaken for a cloud-origin change.
            if (!syncPullService.isStockReconciled()) {
                try {
                    int reconciled = syncPullService.reconcileStockToCloud();
                    syncPullService.markStockReconciled();
                    log.info(
                        "[DesktopSync] one-time stock reconcile: {} item(s) adopted by the cloud",
                        reconciled);
                } catch (Exception e) {
                    log.warn("[DesktopSync] stock reconcile deferred: {}", e.getMessage());
                }
            }
            // Each stream is isolated so one failure doesn't skip the rest
            // (WP-6): a wedged sales ingest no longer blocks supplies,
            // confirmations or messages.
            DesktopSyncPullService.PullResult pull = null;
            String masterDataError = null;
            try {
                pull = syncPullService.pullMasterData();
            } catch (Exception e) {
                masterDataError = e.getMessage();
                log.warn("[DesktopSync] full sync: master-data failed: {}", masterDataError);
            }
            int pulled = streamCount("cloud sales", syncPullService::pullCloudSales);
            int suppliesPulled = streamCount("supplies", syncPullService::pullSupplies);
            int ordersPulled = streamCount("web orders", syncPullService::pullWebOrders);
            // Supplier trade: push what the supplier did, then mirror the authoritative orders.
            streamCount("trade actions", tradeActionPushService::pushTradeActions);
            streamCount("trade orders", syncPullService::pullTradeOrders);
            streamCount("trade accounts", syncPullService::pullTradeAccounts);
            streamCount("trade invoices", syncPullService::pullTradeInvoices);
            int movementsApplied = streamCount("stock movements", syncPullService::pullInventoryMovements);
            int customersPulled = streamCount("customers", syncPullService::pullCustomers);
            DesktopMessagePullService.MessagePullResult messagePull = stream(
                "messages", messagePullService::pullMessages,
                new DesktopMessagePullService.MessagePullResult(0, 0));

            if (pull == null) {
                syncProgress.failed(masterDataFailureMessage(masterDataError));
                return;
            }

            syncProgress.uploadStarted();
            DesktopSyncPushService.SyncPushResult push = stream(
                "push", syncPushService::pushPending,
                new DesktopSyncPushService.SyncPushResult(0, 0, 0, 0, false));
            int stockActionsPushed = streamCount("stock actions", stockPushService::pushPending);
            DesktopOrderPadSyncService.Result orderPad = stream(
                "order pad", orderPadSyncService::sync, new DesktopOrderPadSyncService.Result(0, 0));
            int orderPadChanges = orderPad.pulled() + orderPad.pushed();
            DesktopGroceryInvoiceSyncService.Result invoices = stream(
                "forwarded invoices", groceryInvoiceSyncService::sync,
                new DesktopGroceryInvoiceSyncService.Result(0, 0));
            int groceryInvoiceChanges = invoices.pulled() + invoices.pushed();
            DesktopMessagePushService.MessagePushResult messagePush = stream(
                "message replies", messagePushService::pushPendingReplies,
                new DesktopMessagePushService.MessagePushResult(0, false));
            int auditsPushed = streamCount("audit events", auditPushService::pushPendingAudits);

            syncProgress.done(pull, push, messagePull, messagePush, suppliesPulled, ordersPulled);
            log.info(
                "[DesktopSync] full sync finished: {} item(s) refreshed, {} cloud sale(s) pulled, "
                    + "{} supply session(s) pulled, {} web order(s) pulled, {} stock movement(s) applied, "
                    + "{} customer(s) refreshed, {} sale(s) pushed, "
                    + "{} supply session(s) pushed, {} order confirmation(s) pushed, "
                    + "{} stock action(s) pushed, {} order-pad change(s) synced, "
                    + "{} forwarded invoice(s) synced, "
                    + "{} message(s) + {} reply(ies) pulled, {} reply(ies) relayed, {} audit event(s) forwarded",
                pull.items(), pulled, suppliesPulled, ordersPulled, movementsApplied, customersPulled,
                push.salesPushed(),
                push.suppliesPushed(), push.orderConfirmationsPushed(), stockActionsPushed,
                orderPadChanges, groceryInvoiceChanges,
                messagePull.messages(), messagePull.replies(), messagePush.repliesPushed(),
                auditsPushed);
        } catch (Exception e) {
            log.warn("[DesktopSync] full sync failed: {}", e.getMessage());
            syncProgress.failed(e.getMessage());
        }
    }

    /** Run one pull stream, logging and swallowing its failure so the rest run. */
    private int streamCount(String label, java.util.function.IntSupplier call) {
        try {
            return call.getAsInt();
        } catch (Exception e) {
            log.warn("[DesktopSync] full sync: {} failed: {}", label, e.getMessage());
            return 0;
        }
    }

    /** Run one stream, logging and swallowing its failure so the rest run. */
    private <T> T stream(String label, java.util.function.Supplier<T> call, T fallback) {
        try {
            return call.get();
        } catch (Exception e) {
            log.warn("[DesktopSync] full sync: {} failed: {}", label, e.getMessage());
            return fallback;
        }
    }

    /** Safe, actionable wording for the master-data failure shown in Settings. */
    private static String masterDataFailureMessage(String detail) {
        String generic = "Master data could not be refreshed — check the online-shop connection.";
        if (detail == null || detail.isBlank()) {
            return generic;
        }
        if (zelisline.ub.pharmacy.application.DesktopTillPolicy.REFUSAL_MESSAGE.equals(detail)) {
            return detail;
        }
        String lower = detail.toLowerCase(java.util.Locale.ROOT);
        if (lower.contains("session has expired")
                || lower.contains("401")
                || lower.contains("unauthorized")) {
            return "The online-shop sign-in has expired — open Settings → Desktop → Reconnect.";
        }
        if (lower.contains("could not download shop data")) {
            return "Could not download the shop data from the online shop — check the internet connection and try Sync now.";
        }
        return generic;
    }
}
