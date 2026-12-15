package zelisline.ub.desktop.application;

import java.util.List;

import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Profile;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Desktop-only sync catch-up.
 *
 * <ul>
 *   <li>On boot: refresh the stored online-shop session, then kick a full
 *       catalog/staff sync in the background (same work as Settings → Sync now).</li>
 *   <li>Every couple of minutes: push/pull sales, supplies, web orders, and
 *       Talk to Us messages.</li>
 *   <li>Every half hour: another quiet full sync so product/price/staff changes
 *       land without the merchant pressing Sync.</li>
 * </ul>
 *
 * <p>All runs are no-ops when the till is not connected, cheap when there is
 * nothing pending, and never raise — an unreachable online shop leaves work
 * for the next run.
 */
@Component
@Profile("desktop")
@RequiredArgsConstructor
public class DesktopSyncScheduler {

    private static final Logger log = LoggerFactory.getLogger(DesktopSyncScheduler.class);

    private final CloudSyncSession cloudSyncSession;
    private final DesktopFullSyncService fullSyncService;
    private final DesktopSyncPushService syncPushService;
    private final DesktopSyncPullService syncPullService;
    private final DesktopStockPushService stockPushService;
    private final DesktopOrderPadSyncService orderPadSyncService;
    private final DesktopGroceryInvoiceSyncService groceryInvoiceSyncService;
    private final DesktopTradeActionPushService tradeActionPushService;
    private final DesktopMessagePushService messagePushService;
    private final DesktopMessagePullService messagePullService;
    private final DesktopAuditPushService auditPushService;
    private final org.springframework.context.ApplicationEventPublisher eventPublisher;
    private final DesktopLicensePurchaseClient licensePurchaseClient;
    private final DesktopCustomerMovementSyncService customerMovementSyncService;

    @org.springframework.beans.factory.annotation.Value("${app.desktop.business-id:}")
    private String desktopBusinessId;

    @EventListener(ApplicationReadyEvent.class)
    public void flushOnStartup() {
        if (cloudSyncSession.load().isEmpty()) {
            log.debug("[DesktopSync] startup: not connected to an online shop yet");
            return;
        }
        try {
            syncPushService.tidyLegacyUploadMarkers();
        } catch (Exception e) {
            log.warn("[DesktopSync] could not tidy upload markers: {}", e.getMessage());
        }
        try {
            syncPushService.requeueOpenShifts();
        } catch (Exception e) {
            log.warn("[DesktopSync] could not re-send open shifts: {}", e.getMessage());
        }
        fullSyncService.refreshSessionQuietly();
        boolean started = fullSyncService.startFullSync(false);
        if (started) {
            log.info("[DesktopSync] startup: full sync started in the background");
        }
        // Incremental flush still runs so sales land even if full sync is busy.
        flush("startup");
    }

    @Scheduled(
            fixedDelayString = "${app.desktop.sync.retry-interval-ms:120000}",
            initialDelayString = "${app.desktop.sync.retry-initial-delay-ms:15000}")
    public void scheduledFlush() {
        // Keep the access JWT fresh proactively. Without this the first 401s
        // after it expires arrive on several streams at once; the single-flight
        // refresh makes that safe, but avoiding the storm is better.
        fullSyncService.ensureFreshSessionQuietly();
        flush("scheduled");
    }

    /**
     * Quick poll for sales made online, so they reach this till's dashboard
     * within seconds instead of waiting for the 2-minute flush. A cheap call
     * when there is nothing new (one small GET). Skips while the startup
     * repair has not run yet, and whenever another sales pull is running.
     */
    @Scheduled(
            fixedDelayString = "${app.desktop.sync.sales-poll-ms:20000}",
            initialDelayString = "${app.desktop.sync.sales-poll-initial-delay-ms:30000}")
    public void pollCloudSales() {
        if (salesRepairPending || cloudSyncSession.load().isEmpty()) {
            return;
        }
        try {
            announce(syncPullService.pullCloudSales(), "sale");
        } catch (Exception e) {
            // Offline or refused: the regular flush reports it on the sync pill.
            log.debug("[DesktopSync] quick sales poll failed: {}", e.getMessage());
            return;
        }
        try {
            // Web-created forwarded invoices reach the desktop cashier within
            // seconds, after the sales pull above made a paid bill's sale local.
            groceryInvoiceSyncService.pullCloud();
        } catch (Exception e) {
            log.debug("[DesktopSync] quick forwarded-invoice poll failed: {}", e.getMessage());
        }
    }

    /** Tell open dashboards that synced rows landed (screen refresh only; no SMS/push). */
    private void announce(int count, String kind) {
        String id = desktopBusinessId == null ? "" : desktopBusinessId.trim();
        if (count <= 0 || id.isEmpty()) {
            return;
        }
        eventPublisher.publishEvent(
            new zelisline.ub.platform.realtime.RealtimeBridge.SyncedActivityEvent(id, kind));
    }

    /**
     * Periodic master-data refresh. Default every 30 minutes so cloud catalog
     * and staff password/PIN changes reach the till without a manual Sync.
     */
    @Scheduled(
            fixedDelayString = "${app.desktop.sync.full-interval-ms:1800000}",
            initialDelayString = "${app.desktop.sync.full-initial-delay-ms:300000}")
    public void scheduledFullSync() {
        if (cloudSyncSession.load().isEmpty()) {
            return;
        }
        fullSyncService.refreshSessionQuietly();
        if (fullSyncService.startFullSync(false)) {
            log.info("[DesktopSync] scheduled full sync started");
        }
    }

    /**
     * Incremental flush on demand — the till just regained internet, or the
     * operator pressed Sync. Same work as the scheduled cycle, so pending sales
     * leave within seconds of coming back online instead of waiting for the
     * next 2-minute tick. Returns false when no online shop is connected.
     */
    public boolean flushNow(String reason) {
        if (cloudSyncSession.load().isEmpty()) {
            return false;
        }
        fullSyncService.ensureFreshSessionQuietly();
        flush(reason);
        return true;
    }

    /** Outcome of the most recent flush, for the cashier's sync pill. In-memory; resets on restart. */
    public record SyncHealth(
        boolean connected,
        long lastFlushAt,
        long lastOkAt,
        boolean sessionExpired,
        String lastError,
        /** Cashier-facing wording when the online shop refused records; null when none. */
        String problem
    ) {}

    private volatile boolean salesRepairPending = true;
    private volatile boolean suppliesRepairPending = true;
    private volatile long lastFlushAt;
    private volatile long lastOkAt;
    private volatile boolean sessionExpired;
    private volatile String lastError;

    public SyncHealth health() {
        return new SyncHealth(
            cloudSyncSession.load().isPresent(), lastFlushAt, lastOkAt, sessionExpired, lastError,
            problem());
    }

    private void recordHealth(int failures, int streams, String firstError) {
        long now = System.currentTimeMillis();
        lastFlushAt = now;
        if (failures == 0) {
            lastOkAt = now;
            sessionExpired = false;
            lastError = null;
            return;
        }
        String msg = firstError == null ? "" : firstError;
        String lower = msg.toLowerCase(java.util.Locale.ROOT);
        boolean expired = lower.contains("session has expired")
            || lower.contains("401")
            || lower.contains("unauthorized");
        // A cashier-connected till is refused the audit stream only; that is not an expired session.
        sessionExpired = expired && failures > 1;
        // Every stream failing without an auth error is simply "offline" — not worth showing.
        lastError = failures == streams && !expired ? null : msg;
        if (failures < streams && !sessionExpired) {
            lastOkAt = now;
        }
    }

    /**
     * Rows the online shop refused are held back so the rest keep flowing,
     * but they must not vanish silently: the cashier's pill shows this until
     * they go through. Fixed wording only — the shop's reply (which can quote
     * customer data) stays in the log.
     */
    private String problem() {
        List<DesktopSyncPushService.HeldBack> held = syncPushService.heldBack();
        if (held.isEmpty()) {
            return null;
        }
        long sales = held.stream().filter(h -> "sale".equals(h.kind())).count();
        String what = sales == held.size()
            ? (sales == 1 ? "1 sale" : sales + " sales")
            : held.size() + " record(s)";
        return "The online shop would not accept " + what + " from this till. "
            + "Other sales keep uploading. Ask your Kiosk contact to check the till's sync log.";
    }

    private void flush(String reason) {
        if (cloudSyncSession.load().isEmpty()) {
            return;
        }

        // Each stream is isolated: one failure is logged and the rest still
        // run, so a wedged sales ingest can no longer block supplies, web-order
        // confirmations or message replies on every cycle (WP-6).
        final int streams = 19;
        int failures = 0;
        String firstError = null;

        int pulled = 0;
        int suppliesPulled = 0;
        int ordersPulled = 0;
        int movementsApplied = 0;
        int stockActionsPushed = 0;
        int orderPadChanges = 0;
        int groceryInvoiceChanges = 0;
        int customersPulled = 0;
        int auditsPushed = 0;
        DesktopMessagePullService.MessagePullResult messages =
            new DesktopMessagePullService.MessagePullResult(0, 0);
        DesktopSyncPushService.SyncPushResult push =
            new DesktopSyncPushService.SyncPushResult(0, 0, 0, 0, false);
        DesktopMessagePushService.MessagePushResult replies =
            new DesktopMessagePushService.MessagePushResult(0, false);

        try {
            if (salesRepairPending) {
                // Once per app start: re-pull recent days to fill lines older
                // pulls dropped and pick up late-uploaded cloud sales.
                pulled = syncPullService.repairRecentCloudSales();
                salesRepairPending = false;
            } else {
                pulled = syncPullService.pullCloudSales();
            }
        } catch (Exception e) {
            failures++;
            firstError = firstError == null ? "cloud sales: " + e.getMessage() : firstError;
        }
        try {
            if (suppliesRepairPending) {
                // Once per app start: fix bills older builds mirrored without
                // their real date or later status changes.
                suppliesPulled = syncPullService.repairRecentSupplies();
                suppliesRepairPending = false;
            } else {
                suppliesPulled = syncPullService.pullSupplies();
            }
        } catch (Exception e) {
            failures++;
            firstError = firstError == null ? "supplies: " + e.getMessage() : firstError;
        }
        int changedSales = 0;
        try {
            // Online payment corrections, voids and refunds on sales already here.
            changedSales = syncPullService.pullChangedCloudSales();
        } catch (Exception e) {
            failures++;
            firstError = firstError == null ? "changed sales: " + e.getMessage() : firstError;
        }
        int shiftsPulled = 0;
        try {
            // Shifts run online, with real figures and drawouts (ADR 0072).
            shiftsPulled = syncPullService.pullCloudShifts();
        } catch (Exception e) {
            failures++;
            firstError = firstError == null ? "shifts: " + e.getMessage() : firstError;
        }
        try {
            // Paid totals of supplier bills, which are paid in the online shop (ADR 0071).
            if (syncPullService.pullSupplierPayments() > 0) {
                suppliesPulled = Math.max(suppliesPulled, 1);
            }
        } catch (Exception e) {
            failures++;
            firstError = firstError == null ? "supplier payments: " + e.getMessage() : firstError;
        }
        try {
            ordersPulled = syncPullService.pullWebOrders();
        } catch (Exception e) {
            failures++;
            firstError = firstError == null ? "web orders: " + e.getMessage() : firstError;
        }
        try {
            // Supplier trade: push what the supplier did, then mirror the authoritative orders.
            tradeActionPushService.pushTradeActions();
        } catch (Exception e) {
            failures++;
            firstError = firstError == null ? "trade actions: " + e.getMessage() : firstError;
        }
        try {
            // Supplier trade orders (no-op unless desktop.trade_sync is on for this shop).
            syncPullService.pullTradeOrders();
        } catch (Exception e) {
            failures++;
            firstError = firstError == null ? "trade orders: " + e.getMessage() : firstError;
        }
        try {
            syncPullService.pullTradeAccounts();
            syncPullService.pullTradeInvoices();
        } catch (Exception e) {
            failures++;
            firstError = firstError == null ? "trade money: " + e.getMessage() : firstError;
        }
        try {
            movementsApplied = syncPullService.pullInventoryMovements();
        } catch (Exception e) {
            failures++;
            firstError = firstError == null ? "stock movements: " + e.getMessage() : firstError;
        }
        try {
            customersPulled = syncPullService.pullCustomers();
        } catch (Exception e) {
            failures++;
            firstError = firstError == null ? "customers: " + e.getMessage() : firstError;
        }
        try {
            auditsPushed = auditPushService.pushPendingAudits();
        } catch (Exception e) {
            failures++;
            firstError = firstError == null ? "audit events: " + e.getMessage() : firstError;
        }
        try {
            messages = messagePullService.pullMessages();
        } catch (Exception e) {
            failures++;
            firstError = firstError == null ? "messages: " + e.getMessage() : firstError;
        }
        try {
            push = syncPushService.pushPending();
        } catch (Exception e) {
            failures++;
            firstError = firstError == null ? "push: " + e.getMessage() : firstError;
        }
        try {
            // Standalone till stock actions (edits, counts, spoilage) after the
            // one-time reconcile baseline. Sales and supplies already went up above.
            stockActionsPushed = stockPushService.pushPending();
        } catch (Exception e) {
            failures++;
            firstError = firstError == null ? "stock actions: " + e.getMessage() : firstError;
        }
        try {
            // Shared order pad: pull web changes/tombstones, then push local ones.
            DesktopOrderPadSyncService.Result orderPad = orderPadSyncService.sync();
            orderPadChanges = orderPad.pulled() + orderPad.pushed();
        } catch (Exception e) {
            failures++;
            firstError = firstError == null ? "order pad: " + e.getMessage() : firstError;
        }
        try {
            // Forwarded invoices travel in both directions. Sales went up above, so a
            // paid local invoice's sale exists before its invoice is pushed.
            DesktopGroceryInvoiceSyncService.Result invoices = groceryInvoiceSyncService.sync();
            groceryInvoiceChanges = invoices.pulled() + invoices.pushed();
        } catch (Exception e) {
            failures++;
            firstError = firstError == null ? "forwarded invoices: " + e.getMessage() : firstError;
        }
        DesktopCustomerMovementSyncService.Result customerMoney = new DesktopCustomerMovementSyncService.Result(0, 0);
        try {
            // Tabs, wallets and points as movements (ADR 0078), after this till's sales and customers
            // went up and the online ones came down, so a row's sale and customer are there first.
            customerMoney = customerMovementSyncService.sync();
        } catch (Exception e) {
            failures++;
            firstError = firstError == null ? "customer balances: " + e.getMessage() : firstError;
        }
        try {
            replies = messagePushService.pushPendingReplies();
        } catch (Exception e) {
            failures++;
            firstError = firstError == null ? "message replies: " + e.getMessage() : firstError;
        }

        recordHealth(failures, streams, firstError);
        // A licence paid for while the popup was closed installs here (ADR 0073).
        licensePurchaseClient.completePendingQuietly();
        // Only sales new to this till sound the sale chime. Shift updates and
        // corrections to sales already here refresh open screens silently: the
        // changed-sales query re-reads its newest row every pass, so counting
        // these as sales made the till chime with no sale.
        announce(pulled, "sale");
        announce(shiftsPulled + changedSales, "refresh");
        announce(suppliesPulled, "supply");

        boolean anyWork = pulled > 0 || suppliesPulled > 0 || ordersPulled > 0 || movementsApplied > 0
            || stockActionsPushed > 0 || orderPadChanges > 0 || groceryInvoiceChanges > 0
            || customersPulled > 0 || auditsPushed > 0
            || customerMoney.pushed() > 0 || customerMoney.applied() > 0
            || messages.messages() > 0 || messages.replies() > 0
            || push.shiftsPushed() > 0 || push.salesPushed() > 0 || push.suppliesPushed() > 0
            || push.orderConfirmationsPushed() > 0 || replies.repliesPushed() > 0;

        if (failures == 0) {
            if (anyWork) {
                log.info(
                    "[DesktopSync] {} flush: pulled {} cloud sale(s), {} supply session(s), "
                        + "{} web order(s), {} stock movement(s), {} customer(s), {} message(s) + {} reply(ies); "
                        + "pushed {} sale(s) in {} shift(s), {} supply session(s), "
                        + "{} order confirmation(s), {} stock action(s), {} order-pad change(s), "
                        + "{} forwarded invoice(s), relayed {} message reply(ies), "
                        + "forwarded {} audit event(s)",
                    reason, pulled, suppliesPulled, ordersPulled, movementsApplied, customersPulled,
                    messages.messages(), messages.replies(),
                    push.salesPushed(), push.shiftsPushed(), push.suppliesPushed(),
                    push.orderConfirmationsPushed(), stockActionsPushed, orderPadChanges,
                    groceryInvoiceChanges, replies.repliesPushed(), auditsPushed);
            } else if (push.configured()) {
                log.debug("[DesktopSync] {} flush: nothing pending", reason);
            }
        } else if (failures == streams) {
            // Everything failed — almost always no internet. Stay quiet.
            log.debug("[DesktopSync] {} flush: online shop unreachable (offline?): {}",
                reason, firstError);
        } else {
            log.warn(
                "[DesktopSync] {} flush: {}/{} stream(s) failed — sync is behind. First: {}",
                reason, failures, streams, firstError);
        }
    }
}
