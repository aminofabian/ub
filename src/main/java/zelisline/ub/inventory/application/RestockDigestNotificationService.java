package zelisline.ub.inventory.application;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.NumberFormat;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import lombok.RequiredArgsConstructor;
import zelisline.ub.inventory.InventoryConstants;
import zelisline.ub.inventory.domain.RestockRun;
import zelisline.ub.inventory.domain.RestockSuggestion;
import zelisline.ub.inventory.repository.RestockRunRepository;
import zelisline.ub.inventory.repository.RestockSuggestionRepository;
import zelisline.ub.notifications.application.NotificationOutboxService;
import zelisline.ub.opsalerts.application.TenantOpsAlertDispatcher;
import zelisline.ub.opsalerts.domain.OpsAlertType;
import zelisline.ub.tenancy.domain.Branch;
import zelisline.ub.tenancy.repository.BranchRepository;

/**
 * Phase-2 notify: turns a freshly generated {@link RestockRun} into an in-app digest
 * (outbox → orchestrator → notification bell) and a short owner WhatsApp/SMS
 * message carrying one link to the supplier-organised PDF.
 */
@Service
@RequiredArgsConstructor
public class RestockDigestNotificationService {

    private static final DateTimeFormatter MESSAGE_DATE =
            DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH);

    private final RestockRunRepository restockRunRepository;
    private final RestockSuggestionRepository restockSuggestionRepository;
    private final NotificationOutboxService notificationOutboxService;
    private final TenantOpsAlertDispatcher tenantOpsAlertDispatcher;
    private final BranchRepository branchRepository;
    private final RestockShareLinkService restockShareLinkService;

    /**
     * Enqueue the in-app digest + dispatch the owner ops alert for a run. Idempotent:
     * only fires while the run is still {@code generated}; afterwards it's a no-op.
     */
    @Transactional
    public void notifyRun(String businessId, String runId) {
        RestockRun run = restockRunRepository.findByIdAndBusinessId(runId, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Run not found"));
        if (!InventoryConstants.DIGEST_RUN_GENERATED.equals(run.getStatus())) {
            return; // already notified / accepted / expired
        }

        List<RestockSuggestion> suggestions =
                restockSuggestionRepository.findByRunIdOrderBySuggestedQtyDescIdAsc(runId);
        if (suggestions.isEmpty()) {
            // Nothing to restock is good news, not a notification. Mark it delivered so
            // the scheduler's catch-up pass doesn't keep retrying an empty night.
            run.setStatus(InventoryConstants.DIGEST_RUN_NOTIFIED);
            restockRunRepository.save(run);
            return;
        }

        String branchName = branchRepository.findByIdAndBusinessIdAndDeletedAtIsNull(run.getBranchId(), businessId)
                .map(Branch::getName)
                .filter(n -> n != null && !n.isBlank())
                .orElse("branch");
        String currency = run.getCurrency() != null ? run.getCurrency().trim() : "KES";
        long supplierCount = suggestions.stream()
                .map(RestockSuggestion::getSupplierId)
                .filter(id -> id != null && !id.isBlank())
                .distinct()
                .count();

        notificationOutboxService.enqueueRestockDigest(
                businessId,
                run.getBranchId(),
                run.getId(),
                branchName,
                String.valueOf(run.getLineCount()),
                money(run.getEstTotal()),
                currency,
                String.valueOf(supplierCount));

        dispatchOpsAlert(businessId, run, branchName);

        run.setStatus(InventoryConstants.DIGEST_RUN_NOTIFIED);
        restockRunRepository.save(run);
    }

    private void dispatchOpsAlert(
            String businessId,
            RestockRun run,
            String branchName
    ) {
        String url = restockShareLinkService.linkForRun(businessId, run.getId()).url();
        tenantOpsAlertDispatcher.dispatch(
                businessId,
                OpsAlertType.RESTOCK_DIGEST,
                shareMessage(branchName, run.getRunDate(), url));
    }

    /**
     * Deliberately short: the PDF is the list, the message is only a door to it.
     * Keeping the wording to one line also leaves the URL untouched by link
     * preview crumpling and makes the SMS fallback cheap.
     */
    static String shareMessage(String branchName, LocalDate runDate, String url) {
        StringBuilder message = new StringBuilder("Restock PDF");
        if (branchName != null && !branchName.isBlank()) {
            message.append(" · ").append(branchName.trim());
        }
        if (runDate != null) {
            message.append(" · ").append(runDate.format(MESSAGE_DATE));
        }
        return message.append("\n").append(url).toString();
    }

    private static String money(BigDecimal amount) {
        BigDecimal value = amount == null ? BigDecimal.ZERO : amount;
        NumberFormat nf = NumberFormat.getNumberInstance(Locale.UK);
        nf.setMaximumFractionDigits(0);
        return nf.format(value.setScale(0, RoundingMode.HALF_UP));
    }
}
