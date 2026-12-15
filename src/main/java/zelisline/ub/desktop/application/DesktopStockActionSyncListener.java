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
 * Desktop-only hook that sends a standalone stock action — a stock-level edit,
 * wastage or stock-take result — to the online shop after its transaction
 * commits. Failures leave the movement unstamped for the periodic flush.
 */
@Component
@Profile("desktop")
@RequiredArgsConstructor
public class DesktopStockActionSyncListener {

    private static final Logger log = LoggerFactory.getLogger(DesktopStockActionSyncListener.class);

    private final DesktopStockPushService stockPushService;

    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onStockAdjusted(RealtimeBridge.StockAdjustedEvent event) {
        push(event.itemId());
    }

    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onApprovalResolved(RealtimeBridge.ApprovalResolvedEvent event) {
        // Stock-take decrements resolve through the approval, which does not
        // publish a StockAdjustedEvent of its own.
        push(null);
    }

    private void push(String itemId) {
        try {
            int pushed = stockPushService.pushPending();
            if (pushed > 0) {
                log.info(
                    "[DesktopStock] realtime push sent {} stock action(s){}",
                    pushed,
                    itemId == null ? "" : " after item " + itemId
                );
            }
        } catch (Exception e) {
            log.debug(
                "[DesktopStock] realtime push failed (movements stay queued; retried by the next flush): {}",
                e.getMessage()
            );
        }
    }
}
