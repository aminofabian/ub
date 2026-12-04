package zelisline.ub.credits.application;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import lombok.RequiredArgsConstructor;
import zelisline.ub.credits.CreditTxnTypes;
import zelisline.ub.credits.LoyaltyTxnTypes;
import zelisline.ub.credits.MovementOrigins;
import zelisline.ub.credits.WalletTxnTypes;
import zelisline.ub.credits.domain.CreditAccount;
import zelisline.ub.credits.domain.Customer;
import zelisline.ub.credits.domain.CustomerMovementCutoverLine;
import zelisline.ub.credits.domain.CustomerMovementSync;
import zelisline.ub.credits.repository.CreditAccountRepository;
import zelisline.ub.credits.repository.CustomerMovementCutoverLineRepository;
import zelisline.ub.credits.repository.CustomerMovementSyncRepository;
import zelisline.ub.credits.repository.CustomerRepository;

/**
 * Cloud side of the movement-sync cut-over (ADR 0078 §3, D3). Before movements travel, each
 * customer's totals on the till and in the cloud are compared at a clean cut (every account locked on
 * each side); the owner picks a side for each difference (suggested: the side changed most recently);
 * the chosen figure is written as one {@code cutover} adjustment on the side that changes; then
 * movement sync starts. Movements created on a side at or after its cut ("floor") travel, earlier
 * ones are in the compared totals.
 */
@Service
@RequiredArgsConstructor
public class CustomerMovementCutoverService {

    private static final int MONEY_SCALE = 2;
    private static final int MAX_FLAGGED = 200;

    private final CustomerMovementSyncRepository syncRepository;
    private final CustomerMovementCutoverLineRepository lineRepository;
    private final CreditAccountRepository creditAccountRepository;
    private final CustomerRepository customerRepository;
    private final CustomerMovementWriter movementWriter;

    /** One customer's totals on the till at its cut. */
    public record TillTotals(
            String customerId, BigDecimal owed, BigDecimal wallet, int points, Instant changedAt) {}

    /** What the till must add to one customer's totals once the owner has chosen the cloud's figures. */
    public record TillAdjustment(
            String lineId,
            String customerId,
            BigDecimal owedDelta,
            BigDecimal walletDelta,
            int pointsDelta,
            String creditRowId,
            String walletRowId,
            String loyaltyRowId) {}

    public record Choice(String customerId, String side) {}

    @Transactional(readOnly = true)
    public Optional<CustomerMovementSync> state(String businessId) {
        return syncRepository.findById(businessId);
    }

    @Transactional(readOnly = true)
    public List<CustomerMovementCutoverLine> lines(String businessId) {
        return lineRepository.findByBusinessIdOrderByCustomerNameAsc(businessId);
    }

    /** Customers whose received movements took a wallet or points negative, or a tab over its limit (D2, D6). */
    @Transactional(readOnly = true)
    public List<CreditAccount> flagged(String businessId) {
        return creditAccountRepository.findFlaggedForMovementSync(businessId, PageRequest.of(0, MAX_FLAGGED));
    }

    /**
     * Owner: compare (again). The till takes its snapshot on its next sync. Allowed at any state: a new
     * comparison sets new cuts on both sides, and everything before them is in the compared totals.
     */
    @Transactional
    public CustomerMovementSync start(String businessId, String userId) {
        CustomerMovementSync s = syncRepository.findForUpdate(businessId).orElseGet(() -> {
            CustomerMovementSync created = new CustomerMovementSync();
            created.setBusinessId(businessId);
            return created;
        });
        lineRepository.deleteByBusinessId(businessId);
        boolean wasActive = CustomerMovementSync.ACTIVE.equals(s.getStatus());
        s.setStatus(CustomerMovementSync.REQUESTED);
        s.setRequestedAt(Instant.now());
        s.setRequestedBy(userId);
        s.setComparedAt(null);
        s.setResolvedAt(null);
        s.setResolvedBy(null);
        if (!wasActive) {
            s.setTillId(null);
            s.setTillFloorAt(null);
            s.setCloudFloorAt(null);
            s.setActivatedAt(null);
        }
        // When movements were on, the PC and both cuts are kept until its new snapshot arrives, so it
        // can send and fetch what is in flight first (requireActive still lets it).
        return syncRepository.save(s);
    }

    /** Till: its totals at its cut. Records the cloud's own cut and every difference. */
    @Transactional
    public CustomerMovementSync receiveSnapshot(
            String businessId, String tillId, Instant tillFloorAt, List<TillTotals> tillTotals) {
        if (blank(tillId) || tillFloorAt == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "tillId and takenAt are required");
        }
        CustomerMovementSync s = syncRepository.findForUpdate(businessId)
                .filter(x -> CustomerMovementSync.REQUESTED.equals(x.getStatus()))
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.CONFLICT, "No comparison of customer balances was asked for"));
        // Every account locked: nothing changes a cloud total while the cut is taken, and a writer that
        // was mid-sale has committed (its movement is then before the cut and in the total).
        List<CreditAccount> accounts = creditAccountRepository.findByBusinessIdForUpdate(businessId);
        Instant cloudFloor = waitForCut();
        Map<String, CreditAccount> cloud = accounts.stream()
                .collect(Collectors.toMap(CreditAccount::getCustomerId, Function.identity(), (a, b) -> a));
        Map<String, TillTotals> till = new HashMap<>();
        for (TillTotals t : tillTotals == null ? List.<TillTotals>of() : tillTotals) {
            if (t != null && !blank(t.customerId())) {
                till.put(t.customerId(), t);
            }
        }
        Set<String> ids = new LinkedHashSet<>(cloud.keySet());
        ids.addAll(till.keySet());
        Map<String, String> names = customerRepository.findByIdInAndBusinessId(ids, businessId).stream()
                .collect(Collectors.toMap(Customer::getId, c -> c.getName() == null ? "" : c.getName(), (a, b) -> a));

        lineRepository.deleteByBusinessId(businessId);
        List<CustomerMovementCutoverLine> lines = new ArrayList<>();
        for (String customerId : ids) {
            CreditAccount c = cloud.get(customerId);
            TillTotals t = till.get(customerId);
            BigDecimal cOwed = c == null ? zero() : money(c.getBalanceOwed());
            BigDecimal cWallet = c == null ? zero() : money(c.getWalletBalance());
            int cPoints = c == null ? 0 : c.getLoyaltyPoints();
            BigDecimal tOwed = t == null ? zero() : money(t.owed());
            BigDecimal tWallet = t == null ? zero() : money(t.wallet());
            int tPoints = t == null ? 0 : t.points();
            if (cOwed.compareTo(tOwed) == 0 && cWallet.compareTo(tWallet) == 0 && cPoints == tPoints) {
                continue;
            }
            CustomerMovementCutoverLine line = new CustomerMovementCutoverLine();
            line.setBusinessId(businessId);
            line.setCustomerId(customerId);
            line.setCustomerName(truncate(names.get(customerId), 255));
            line.setTillOwed(tOwed);
            line.setTillWallet(tWallet);
            line.setTillPoints(tPoints);
            line.setTillChangedAt(t == null ? null : t.changedAt());
            line.setCloudOwed(cOwed);
            line.setCloudWallet(cWallet);
            line.setCloudPoints(cPoints);
            line.setCloudChangedAt(c == null ? null : changedAt(c));
            line.setSuggestedSide(suggest(line.getTillChangedAt(), line.getCloudChangedAt()));
            lines.add(line);
        }
        lineRepository.saveAll(lines);

        s.setTillId(tillId);
        s.setTillFloorAt(tillFloorAt);
        s.setCloudFloorAt(cloudFloor);
        s.setComparedAt(cloudFloor);
        s.setActivatedAt(null);
        if (lines.isEmpty()) {
            s.setStatus(CustomerMovementSync.RESOLVED);
            s.setResolvedAt(cloudFloor);
        } else {
            s.setStatus(CustomerMovementSync.COMPARED);
        }
        return syncRepository.save(s);
    }

    /**
     * Owner: one side per differing customer. Where the till's figure is chosen, the cloud's adjustment
     * is written now; where the cloud's is chosen, the till writes its own on its next sync.
     */
    @Transactional
    public CustomerMovementSync resolve(String businessId, String userId, List<Choice> choices) {
        CustomerMovementSync s = syncRepository.findForUpdate(businessId)
                .filter(x -> CustomerMovementSync.COMPARED.equals(x.getStatus()))
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.CONFLICT, "There is no comparison waiting for your choice"));
        Map<String, String> chosen = new HashMap<>();
        for (Choice c : choices == null ? List.<Choice>of() : choices) {
            if (c == null || blank(c.customerId())) {
                continue;
            }
            if (!CustomerMovementCutoverLine.SIDE_TILL.equals(c.side())
                    && !CustomerMovementCutoverLine.SIDE_CLOUD.equals(c.side())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose the till or online for each customer");
            }
            chosen.put(c.customerId(), c.side());
        }
        List<CustomerMovementCutoverLine> lines = lineRepository.findByBusinessIdOrderByCustomerNameAsc(businessId);
        for (CustomerMovementCutoverLine line : lines) {
            if (!chosen.containsKey(line.getCustomerId())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose a figure for every customer listed");
            }
        }
        for (CustomerMovementCutoverLine line : lines) {
            String side = chosen.get(line.getCustomerId());
            line.setChosenSide(side);
            if (CustomerMovementCutoverLine.SIDE_TILL.equals(side)) {
                adjustCloudToTill(businessId, line);
            }
        }
        lineRepository.saveAll(lines);
        s.setStatus(CustomerMovementSync.RESOLVED);
        s.setResolvedAt(Instant.now());
        s.setResolvedBy(userId);
        return syncRepository.save(s);
    }

    private void adjustCloudToTill(String businessId, CustomerMovementCutoverLine line) {
        if (customerRepository.findByIdAndBusinessId(line.getCustomerId(), businessId).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "A customer from the till has not reached the online shop yet. "
                            + "Let the till sync, then compare again.");
        }
        CreditAccount acc = creditAccountRepository
                .findByCustomerIdAndBusinessIdForUpdate(line.getCustomerId(), businessId)
                .orElseGet(() -> {
                    CreditAccount row = new CreditAccount();
                    row.setBusinessId(businessId);
                    row.setCustomerId(line.getCustomerId());
                    return creditAccountRepository.saveAndFlush(row);
                });
        // The difference at the cut, added to today's total: cloud movements since the cut stand.
        BigDecimal owed = money(line.getTillOwed()).subtract(money(line.getCloudOwed()));
        BigDecimal wallet = money(line.getTillWallet()).subtract(money(line.getCloudWallet()));
        int points = nz(line.getTillPoints()) - nz(line.getCloudPoints());
        movementWriter.credit(acc, acc.getCustomerId(), CreditTxnTypes.CUTOVER, owed, MovementOrigins.CUTOVER, null);
        movementWriter.wallet(acc, acc.getCustomerId(), WalletTxnTypes.CUTOVER, wallet, MovementOrigins.CUTOVER, null);
        movementWriter.loyalty(acc, acc.getCustomerId(), LoyaltyTxnTypes.CUTOVER, points, MovementOrigins.CUTOVER, null);
        acc.setBalanceOwed(money(acc.getBalanceOwed()).add(owed));
        acc.setWalletBalance(money(acc.getWalletBalance()).add(wallet));
        acc.setLoyaltyPoints(acc.getLoyaltyPoints() + points);
        creditAccountRepository.save(acc);
    }

    /** Till: what it must add, once resolved, for the customers where the cloud's figures were chosen. */
    @Transactional(readOnly = true)
    public List<TillAdjustment> tillAdjustments(String businessId) {
        List<TillAdjustment> out = new ArrayList<>();
        for (CustomerMovementCutoverLine line : lineRepository.findByBusinessIdOrderByCustomerNameAsc(businessId)) {
            if (!CustomerMovementCutoverLine.SIDE_CLOUD.equals(line.getChosenSide())) {
                continue;
            }
            out.add(new TillAdjustment(
                    line.getId(),
                    line.getCustomerId(),
                    money(line.getCloudOwed()).subtract(money(line.getTillOwed())),
                    money(line.getCloudWallet()).subtract(money(line.getTillWallet())),
                    nz(line.getCloudPoints()) - nz(line.getTillPoints()),
                    rowId(line, "credit"),
                    rowId(line, "wallet"),
                    rowId(line, "loyalty")));
        }
        return out;
    }

    /** Till: it has written its adjustments. Movement sync starts. */
    @Transactional
    public CustomerMovementSync tillApplied(String businessId, String tillId) {
        CustomerMovementSync s = syncRepository.findForUpdate(businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "No cut-over for this shop"));
        if (CustomerMovementSync.ACTIVE.equals(s.getStatus()) && tillId.equals(s.getTillId())) {
            return s; // a repeated confirmation
        }
        if (!CustomerMovementSync.RESOLVED.equals(s.getStatus()) || !tillId.equals(s.getTillId())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "The comparison is not settled for this PC");
        }
        Instant now = Instant.now();
        List<CustomerMovementCutoverLine> lines = lineRepository.findByBusinessIdOrderByCustomerNameAsc(businessId);
        for (CustomerMovementCutoverLine line : lines) {
            if (CustomerMovementCutoverLine.SIDE_CLOUD.equals(line.getChosenSide()) && line.getTillAppliedAt() == null) {
                line.setTillAppliedAt(now);
            }
        }
        lineRepository.saveAll(lines);
        s.setStatus(CustomerMovementSync.ACTIVE);
        s.setActivatedAt(now);
        return syncRepository.save(s);
    }

    /** Movement endpoints: only the PC the cut-over was done with, and only once it is active. */
    @Transactional(readOnly = true)
    public CustomerMovementSync requireActive(String businessId, String tillId) {
        CustomerMovementSync s = syncRepository.findById(businessId).orElse(null);
        boolean draining = s != null && CustomerMovementSync.REQUESTED.equals(s.getStatus())
                && s.getActivatedAt() != null && s.getCloudFloorAt() != null && s.getTillFloorAt() != null;
        if (s == null || !(CustomerMovementSync.ACTIVE.equals(s.getStatus()) || draining)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Movement sync is not on for this shop yet");
        }
        if (blank(tillId) || !tillId.equals(s.getTillId())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Movement sync for this shop was set up with another PC");
        }
        return s;
    }

    /** True when a cut-over has begun: absolute totals from a till no longer overwrite the cloud's. */
    @Transactional(readOnly = true)
    public boolean movementMode(String businessId) {
        return syncRepository.findById(businessId).map(CustomerMovementSync::movementMode).orElse(false);
    }

    /**
     * The cut, taken while every account is locked. Movement times are stored to the whole second
     * (MariaDB truncates, MySQL rounds), so the cut is a whole second at least one second after now and
     * this waits for it: every row written before the lock was taken is stored before the cut, every
     * row written after the lock is released is stored at or after it. Writers lock the account before
     * writing a movement, and a new account for the business waits on the range lock.
     */
    public static Instant waitForCut() {
        Instant now = Instant.now();
        Instant cut = now.truncatedTo(java.time.temporal.ChronoUnit.SECONDS).plusSeconds(2);
        long ms = java.time.Duration.between(Instant.now(), cut).toMillis();
        while (ms > 0) {
            try {
                Thread.sleep(ms);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted while taking the cut-over", e);
            }
            ms = java.time.Duration.between(Instant.now(), cut).toMillis();
        }
        return cut;
    }

    static String suggest(Instant tillChangedAt, Instant cloudChangedAt) {
        if (tillChangedAt != null && (cloudChangedAt == null || tillChangedAt.isAfter(cloudChangedAt))) {
            return CustomerMovementCutoverLine.SIDE_TILL;
        }
        return CustomerMovementCutoverLine.SIDE_CLOUD;
    }

    /** The till writes its adjustment rows under these ids, so a repeated apply writes nothing twice. */
    static String rowId(CustomerMovementCutoverLine line, String kind) {
        return UUID.nameUUIDFromBytes(("cutover:" + line.getId() + ":" + kind).getBytes(StandardCharsets.UTF_8))
                .toString();
    }

    public static Instant changedAt(CreditAccount a) {
        return a.getLastActivityAt() != null ? a.getLastActivityAt() : a.getUpdatedAt();
    }

    private static BigDecimal money(BigDecimal v) {
        return (v == null ? BigDecimal.ZERO : v).setScale(MONEY_SCALE, RoundingMode.HALF_UP);
    }

    private static BigDecimal zero() {
        return BigDecimal.ZERO.setScale(MONEY_SCALE, RoundingMode.HALF_UP);
    }

    private static int nz(Integer v) {
        return v == null ? 0 : v;
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private static String truncate(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max);
    }
}
