package zelisline.ub.credits.application;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import lombok.RequiredArgsConstructor;
import zelisline.ub.credits.CreditTxnTypes;
import zelisline.ub.credits.LoyaltyTxnTypes;
import zelisline.ub.credits.MovementOrigins;
import zelisline.ub.credits.WalletTxnTypes;
import zelisline.ub.credits.application.CustomerMovementApplyService.ReceivedMovement;
import zelisline.ub.credits.application.CustomerMovementCutoverService.TillAdjustment;
import zelisline.ub.credits.application.CustomerMovementCutoverService.TillTotals;
import zelisline.ub.credits.domain.CreditAccount;
import zelisline.ub.credits.domain.CreditTransaction;
import zelisline.ub.credits.domain.CustomerMovementSync;
import zelisline.ub.credits.domain.LoyaltyTransaction;
import zelisline.ub.credits.domain.WalletTransaction;
import zelisline.ub.credits.repository.CreditAccountRepository;
import zelisline.ub.credits.repository.CreditTransactionRepository;
import zelisline.ub.credits.repository.CustomerMovementSyncRepository;
import zelisline.ub.credits.repository.CustomerRepository;
import zelisline.ub.credits.repository.LoyaltyTransactionRepository;
import zelisline.ub.credits.repository.WalletTransactionRepository;

/**
 * Reads and bookkeeping for the movement sync (ADR 0078): which local rows travel, and the till's own
 * side of the cut-over. Writing received rows is {@link CustomerMovementApplyService}.
 */
@Service
@RequiredArgsConstructor
public class CustomerMovementExchangeService {

    private final CreditTransactionRepository creditTransactionRepository;
    private final WalletTransactionRepository walletTransactionRepository;
    private final LoyaltyTransactionRepository loyaltyTransactionRepository;
    private final CreditAccountRepository creditAccountRepository;
    private final CustomerRepository customerRepository;
    private final CustomerMovementSyncRepository syncRepository;
    private final CustomerMovementWriter movementWriter;

    private static final Comparator<ReceivedMovement> ORDER =
            Comparator.comparing(ReceivedMovement::createdAt).thenComparing(ReceivedMovement::id);

    /** This side's own rows after a (created_at, id) cursor, at or after {@code floor}, oldest first. */
    @Transactional(readOnly = true)
    public List<ReceivedMovement> localAfter(
            String businessId, Instant floor, Instant afterAt, String afterId, int limit) {
        Instant at = afterAt == null || afterAt.isBefore(floor) ? floor.minusMillis(1) : afterAt;
        String id = afterId == null ? "" : afterId;
        PageRequest page = PageRequest.of(0, limit);
        List<ReceivedMovement> all = new ArrayList<>();
        creditTransactionRepository.findMovementsAfter(businessId, MovementOrigins.LOCAL, floor, at, id, page)
                .forEach(t -> all.add(of(t)));
        walletTransactionRepository.findMovementsAfter(businessId, MovementOrigins.LOCAL, floor, at, id, page)
                .forEach(t -> all.add(of(t)));
        loyaltyTransactionRepository.findMovementsAfter(businessId, MovementOrigins.LOCAL, floor, at, id, page)
                .forEach(t -> all.add(of(t)));
        all.sort(ORDER);
        return all.size() > limit ? new ArrayList<>(all.subList(0, limit)) : all;
    }

    /** Till: local rows since its cut the cloud has not confirmed, oldest first. */
    @Transactional(readOnly = true)
    public List<ReceivedMovement> unsyncedLocal(String businessId, Instant floor, int limit) {
        PageRequest page = PageRequest.of(0, limit);
        List<ReceivedMovement> all = new ArrayList<>();
        creditTransactionRepository.findUnsyncedLocal(businessId, floor, page).forEach(t -> all.add(of(t)));
        walletTransactionRepository.findUnsyncedLocal(businessId, floor, page).forEach(t -> all.add(of(t)));
        loyaltyTransactionRepository.findUnsyncedLocal(businessId, floor, page).forEach(t -> all.add(of(t)));
        all.sort(ORDER);
        return all.size() > limit ? new ArrayList<>(all.subList(0, limit)) : all;
    }

    /** Till: the cloud has the row (applied or already had), or refused it for good. */
    @Transactional
    public void markSynced(String businessId, String kind, String id, Instant at) {
        switch (kind) {
            case CustomerMovementApplyService.KIND_CREDIT -> creditTransactionRepository.findById(id)
                    .filter(t -> businessId.equals(t.getBusinessId()))
                    .ifPresent(t -> { t.setSyncedAt(at); creditTransactionRepository.save(t); });
            case CustomerMovementApplyService.KIND_WALLET -> walletTransactionRepository.findById(id)
                    .filter(t -> businessId.equals(t.getBusinessId()))
                    .ifPresent(t -> { t.setSyncedAt(at); walletTransactionRepository.save(t); });
            default -> loyaltyTransactionRepository.findById(id)
                    .filter(t -> businessId.equals(t.getBusinessId()))
                    .ifPresent(t -> { t.setSyncedAt(at); loyaltyTransactionRepository.save(t); });
        }
    }

    @Transactional(readOnly = true)
    public Optional<CustomerMovementSync> state(String businessId) {
        return syncRepository.findById(businessId);
    }

    /** Till: absolute totals no longer travel either way once its snapshot is taken. */
    @Transactional(readOnly = true)
    public boolean movementMode(String businessId) {
        return syncRepository.findById(businessId).map(CustomerMovementSync::movementMode).orElse(false);
    }

    public record TillSnapshot(Instant takenAt, List<TillTotals> customers) {}

    /**
     * Till: its cut. Every account is locked, so a sale mid-way commits first (its movement is then
     * before the cut and in the total) and later ones wait (their movements are after it and travel).
     * From now on absolute totals stop travelling. A repeated snapshot simply moves the cut.
     */
    @Transactional
    public TillSnapshot takeTillSnapshot(String businessId) {
        CustomerMovementSync s = syncRepository.findForUpdate(businessId).orElseGet(() -> {
            CustomerMovementSync created = new CustomerMovementSync();
            created.setBusinessId(businessId);
            return created;
        });
        List<CreditAccount> accounts = creditAccountRepository.findByBusinessIdForUpdate(businessId);
        Instant cut = CustomerMovementCutoverService.waitForCut();
        List<TillTotals> totals = accounts.stream()
                .map(a -> new TillTotals(
                        a.getCustomerId(),
                        money(a.getBalanceOwed()),
                        money(a.getWalletBalance()),
                        a.getLoyaltyPoints(),
                        CustomerMovementCutoverService.changedAt(a)))
                .toList();
        s.setStatus(CustomerMovementSync.COMPARED);
        s.setTillFloorAt(cut);
        s.setComparedAt(cut);
        s.setCloudFloorAt(null);
        s.setActivatedAt(null);
        s.setPullCursorAt(null);
        s.setPullCursorId(null);
        syncRepository.save(s);
        return new TillSnapshot(cut, totals);
    }

    /**
     * Till: writes the adjustments for customers where the owner chose the cloud's figures, each under
     * the id the cloud gave it (so a repeat writes nothing twice), then starts movement sync from the
     * cloud's cut. Returns false, writing nothing, when a customer has not reached this till yet.
     */
    @Transactional
    public boolean applyTillCutover(
            String businessId, Instant comparedTillFloorAt, Instant cloudFloorAt, List<TillAdjustment> adjustments) {
        CustomerMovementSync s = syncRepository.findForUpdate(businessId).orElse(null);
        if (s == null || !CustomerMovementSync.COMPARED.equals(s.getStatus()) || cloudFloorAt == null) {
            return false;
        }
        if (comparedTillFloorAt != null && !comparedTillFloorAt.equals(s.getTillFloorAt())) {
            // The comparison online used a different snapshot from this till: rows between the two
            // would be in neither the compared totals nor the movements. The owner must compare again.
            org.slf4j.LoggerFactory.getLogger(CustomerMovementExchangeService.class).error(
                    "[customer-movements] the online comparison used another snapshot of this till ({} vs {}); "
                            + "ask the owner to compare again", comparedTillFloorAt, s.getTillFloorAt());
            return false;
        }
        for (TillAdjustment a : adjustments) {
            if (customerRepository.findByIdAndBusinessId(a.customerId(), businessId).isEmpty()) {
                return false;
            }
        }
        for (TillAdjustment a : adjustments) {
            CreditAccount acc = creditAccountRepository
                    .findByCustomerIdAndBusinessIdForUpdate(a.customerId(), businessId)
                    .orElseGet(() -> {
                        CreditAccount row = new CreditAccount();
                        row.setBusinessId(businessId);
                        row.setCustomerId(a.customerId());
                        return creditAccountRepository.saveAndFlush(row);
                    });
            BigDecimal owed = money(a.owedDelta());
            if (owed.signum() != 0 && creditTransactionRepository.findById(a.creditRowId()).isEmpty()) {
                movementWriter.credit(acc, a.customerId(), CreditTxnTypes.CUTOVER, owed, MovementOrigins.CUTOVER, a.creditRowId());
                acc.setBalanceOwed(money(acc.getBalanceOwed()).add(owed));
            }
            BigDecimal wallet = money(a.walletDelta());
            if (wallet.signum() != 0 && walletTransactionRepository.findById(a.walletRowId()).isEmpty()) {
                movementWriter.wallet(acc, a.customerId(), WalletTxnTypes.CUTOVER, wallet, MovementOrigins.CUTOVER, a.walletRowId());
                acc.setWalletBalance(money(acc.getWalletBalance()).add(wallet));
            }
            if (a.pointsDelta() != 0 && loyaltyTransactionRepository.findById(a.loyaltyRowId()).isEmpty()) {
                movementWriter.loyalty(acc, a.customerId(), LoyaltyTxnTypes.CUTOVER, a.pointsDelta(), MovementOrigins.CUTOVER, a.loyaltyRowId());
                acc.setLoyaltyPoints(acc.getLoyaltyPoints() + a.pointsDelta());
            }
            creditAccountRepository.save(acc);
        }
        Instant now = Instant.now();
        s.setStatus(CustomerMovementSync.ACTIVE);
        s.setCloudFloorAt(cloudFloorAt);
        s.setActivatedAt(now);
        s.setPullCursorAt(null);
        s.setPullCursorId(null);
        syncRepository.save(s);
        return true;
    }

    /** Till: the cloud -> till cursor. Never moves backwards. */
    @Transactional
    public void saveTillCursor(String businessId, Instant at, String id) {
        syncRepository.findForUpdate(businessId).ifPresent(s -> {
            if (at == null) {
                return;
            }
            boolean forward = s.getPullCursorAt() == null
                    || at.isAfter(s.getPullCursorAt())
                    || (at.equals(s.getPullCursorAt()) && id.compareTo(nz(s.getPullCursorId())) > 0);
            if (forward) {
                s.setPullCursorAt(at);
                s.setPullCursorId(id);
                syncRepository.save(s);
            }
        });
    }

    static ReceivedMovement of(CreditTransaction t) {
        return new ReceivedMovement(t.getId(), CustomerMovementApplyService.KIND_CREDIT, t.getCustomerId(),
                t.getSaleId(), t.getTxnType(), t.getAmount(), t.getDelta(), t.getCreatedAt());
    }

    static ReceivedMovement of(WalletTransaction t) {
        return new ReceivedMovement(t.getId(), CustomerMovementApplyService.KIND_WALLET, t.getCustomerId(),
                t.getSaleId(), t.getTxnType(), t.getAmount(), t.getDelta(), t.getCreatedAt());
    }

    static ReceivedMovement of(LoyaltyTransaction t) {
        return new ReceivedMovement(t.getId(), CustomerMovementApplyService.KIND_LOYALTY, t.getCustomerId(),
                t.getSaleId(), t.getTxnType(), BigDecimal.valueOf(t.getPoints()),
                t.getDelta() == null ? null : BigDecimal.valueOf(t.getDelta()), t.getCreatedAt());
    }

    private static BigDecimal money(BigDecimal v) {
        return (v == null ? BigDecimal.ZERO : v).setScale(2, RoundingMode.HALF_UP);
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }
}
