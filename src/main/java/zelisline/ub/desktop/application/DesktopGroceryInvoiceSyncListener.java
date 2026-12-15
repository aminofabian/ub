package zelisline.ub.desktop.application;

import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import zelisline.ub.platform.realtime.RealtimeBridge;

/**
 * Desktop-only hook that pushes a local forwarded invoice (or its payment,
 * lock, cancel or expiry) to the online shop right after the till transaction
 * commits. The cloud ingest then announces it to the web cashier. A failure
 * leaves the row unsynced for the periodic flush.
 *
 * <p>Events produced by the cloud-pull apply step also reach this listener, but
 * those rows are stamped {@code cloudSyncedAt} before the event is published,
 * so there is nothing to push.
 */
@Component
@Profile("desktop")
@RequiredArgsConstructor
public class DesktopGroceryInvoiceSyncListener {

    private static final Logger log = LoggerFactory.getLogger(DesktopGroceryInvoiceSyncListener.class);

    private final DesktopGroceryInvoiceSyncService invoiceSyncService;
    private final DesktopSyncPushService syncPushService;

    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onCreated(RealtimeBridge.GroceryInvoiceCreatedEvent event) {
        push(false, event.invoiceId());
    }

    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onLocked(RealtimeBridge.GroceryInvoiceLockedEvent event) {
        push(false, event.invoiceId());
    }

    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onUnlocked(RealtimeBridge.GroceryInvoiceUnlockedEvent event) {
        push(false, event.invoiceId());
    }

    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onCancelled(RealtimeBridge.GroceryInvoiceCancelledEvent event) {
        push(false, event.invoiceId());
    }

    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onExpired(RealtimeBridge.GroceryInvoiceExpiredEvent event) {
        push(false, event.invoiceId());
    }

    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onPaid(RealtimeBridge.GroceryInvoicePaidEvent event) {
        push(true, event.invoiceId());
    }

    private void push(boolean saleFirst, String invoiceId) {
        try {
            if (saleFirst) {
                // The paid invoice's sale must exist in the cloud before the
                // invoice row can reference it.
                syncPushService.pushPending();
            }
            int pushed = invoiceSyncService.pushLocal();
            if (pushed > 0) {
                log.info("[DesktopGroceryInvoice] realtime push sent {} invoice(s) after {}",
                    pushed, invoiceId);
            }
        } catch (Exception e) {
            log.debug(
                "[DesktopGroceryInvoice] realtime push failed for {} (stays queued; retried by the next flush): {}",
                invoiceId, e.getMessage()
            );
        }
    }
}
