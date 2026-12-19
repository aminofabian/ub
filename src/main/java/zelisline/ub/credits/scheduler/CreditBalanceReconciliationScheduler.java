package zelisline.ub.credits.scheduler;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import zelisline.ub.credits.application.CreditBalanceReconciliationService;
import zelisline.ub.tenancy.domain.Business;
import zelisline.ub.tenancy.repository.BusinessRepository;

/** Daily F-06 check: records last-reconciled time and logs any movement/GL drift. */
@Component
@RequiredArgsConstructor
@Slf4j
@ConditionalOnProperty(
        name = "app.credits.balance-reconciliation.enabled",
        havingValue = "true",
        matchIfMissing = true
)
public class CreditBalanceReconciliationScheduler {

    private final CreditBalanceReconciliationService reconciliationService;
    private final BusinessRepository businessRepository;

    @Scheduled(
            cron = "${app.credits.balance-reconciliation.cron:0 30 3 * * *}",
            zone = "${app.credits.balance-reconciliation.zone:UTC}"
    )
    public void reconcileAllBusinesses() {
        for (Business business : businessRepository.findByDeletedAtIsNull()) {
            try {
                CreditBalanceReconciliationService.Report report =
                        reconciliationService.reconcileBusiness(business.getId());
                if (report.accountsWithDrift() > 0 || report.accountsWithLegacyDeltaGaps() > 0) {
                    log.warn("Credit balance reconciliation business={} checked={} drifted={} legacyGapAccounts={} "
                                    + "legacyGapRows={}",
                            business.getId(), report.accountsChecked(), report.accountsWithDrift(),
                            report.accountsWithLegacyDeltaGaps(), report.legacyDeltaGapRows());
                }
            } catch (RuntimeException ex) {
                log.warn("Credit balance reconciliation failed for business={}", business.getId(), ex);
            }
        }
    }
}
