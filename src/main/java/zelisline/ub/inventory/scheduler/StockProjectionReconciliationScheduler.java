package zelisline.ub.inventory.scheduler;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import zelisline.ub.inventory.application.StockProjectionService;
import zelisline.ub.tenancy.domain.Business;
import zelisline.ub.tenancy.repository.BusinessRepository;

/** Rebuilds the business-wide items.current_stock read projection from active batches. */
@Component
@RequiredArgsConstructor
@Slf4j
@ConditionalOnProperty(
        name = "app.inventory.stock-projection.reconcile.enabled",
        havingValue = "true",
        matchIfMissing = true
)
public class StockProjectionReconciliationScheduler {

    private final StockProjectionService stockProjectionService;
    private final BusinessRepository businessRepository;

    @Scheduled(
            cron = "${app.inventory.stock-projection.reconcile.cron:0 40 2 * * *}",
            zone = "${app.inventory.stock-projection.reconcile.zone:UTC}"
    )
    public void reconcileAllBusinesses() {
        for (Business business : businessRepository.findByDeletedAtIsNull()) {
            try {
                StockProjectionService.Result result =
                        stockProjectionService.reconcileBusiness(business.getId());
                if (result.itemsDrifted() > 0) {
                    log.warn("Stock projection drift repaired for business={} checked={} drifted={} absoluteDrift={}",
                            business.getId(), result.itemsChecked(), result.itemsDrifted(), result.absoluteDrift());
                }
            } catch (RuntimeException ex) {
                log.warn("Stock projection reconciliation failed for business={}", business.getId(), ex);
            }
        }
    }
}
