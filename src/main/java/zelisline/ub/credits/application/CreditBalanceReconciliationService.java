package zelisline.ub.credits.application;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import lombok.RequiredArgsConstructor;
import zelisline.ub.credits.domain.CreditAccount;
import zelisline.ub.credits.repository.CreditAccountRepository;
import zelisline.ub.credits.repository.CreditTransactionRepository;
import zelisline.ub.credits.repository.LoyaltyTransactionRepository;
import zelisline.ub.credits.repository.WalletTransactionRepository;
import zelisline.ub.finance.LedgerAccountCodes;
import zelisline.ub.finance.application.LedgerBalanceQuery;

/**
 * F-06: read-only reconciliation of the cached customer totals against their movement
 * ledgers and the controlling general-ledger accounts. The scheduled path also records
 * {@code balances_reconciled_at}. It deliberately does not rewrite customer totals:
 * drift is reported for an explicit decision, never silently "repaired".
 */
@Service
@RequiredArgsConstructor
public class CreditBalanceReconciliationService {

    private static final int MONEY_SCALE = 2;

    private final CreditAccountRepository accountRepository;
    private final CreditTransactionRepository creditTransactionRepository;
    private final WalletTransactionRepository walletTransactionRepository;
    private final LoyaltyTransactionRepository loyaltyTransactionRepository;
    private final LedgerBalanceQuery ledgerBalanceQuery;

    public record AccountCheck(
            String creditAccountId,
            String customerId,
            BigDecimal storedOwed,
            BigDecimal movementOwed,
            BigDecimal walletBalance,
            BigDecimal movementWallet,
            int loyaltyPoints,
            long movementLoyaltyPoints,
            long missingDeltaRows,
            boolean movementDrift,
            Instant reconciledAt
    ) {
    }

    public record GlCheck(
            String code,
            String name,
            String controlSide,
            BigDecimal subledgerTotal,
            BigDecimal ledgerBalance,
            BigDecimal difference
    ) {
    }

    public record Report(
            String businessId,
            Instant generatedAt,
            int accountsChecked,
            int accountsWithDrift,
            int accountsWithLegacyDeltaGaps,
            long legacyDeltaGapRows,
            BigDecimal totalOwed,
            BigDecimal totalWallet,
            long totalLoyaltyPoints,
            List<AccountCheck> accounts,
            List<GlCheck> glChecks
    ) {
    }

    /** Pure report: does not write timestamps or change any balance. */
    @Transactional(readOnly = true)
    public Report report(String businessId) {
        return build(accountRepository.findByBusinessIdOrderById(businessId), businessId, false);
    }

    /** Scheduled check: same report plus last-reconciled markers on every account. */
    @Transactional
    public Report reconcileBusiness(String businessId) {
        List<CreditAccount> accounts = accountRepository.findByBusinessIdForUpdate(businessId);
        Report report = build(accounts, businessId, true);
        return report;
    }

    private Report build(List<CreditAccount> accounts, String businessId, boolean stamp) {
        Instant now = Instant.now();
        Map<String, DeltaSum> creditByAccount = sums(
                creditTransactionRepository.sumDeltaAndCountMissingForBusiness(businessId));
        Map<String, DeltaSum> walletByAccount = sums(
                walletTransactionRepository.sumDeltaAndCountMissingForBusiness(businessId));
        Map<String, DeltaSum> loyaltyByAccount = sums(
                loyaltyTransactionRepository.sumDeltaAndCountMissingForBusiness(businessId));

        List<AccountCheck> checks = new ArrayList<>(accounts.size());
        int drifted = 0;
        int incomplete = 0;
        long totalGapRows = 0;
        BigDecimal totalOwed = BigDecimal.ZERO;
        BigDecimal totalWallet = BigDecimal.ZERO;
        long totalPoints = 0;

        for (CreditAccount a : accounts) {
            DeltaSum credit = creditByAccount.getOrDefault(a.getId(), DeltaSum.NONE);
            DeltaSum wallet = walletByAccount.getOrDefault(a.getId(), DeltaSum.NONE);
            DeltaSum loyalty = loyaltyByAccount.getOrDefault(a.getId(), DeltaSum.NONE);
            long missing = credit.missing() + wallet.missing() + loyalty.missing();
            boolean hasDrift = missing == 0
                    && (money(a.getBalanceOwed()).compareTo(credit.amount()) != 0
                        || money(a.getWalletBalance()).compareTo(wallet.amount()) != 0
                        || a.getLoyaltyPoints() != loyalty.amount().longValue());
            if (hasDrift) {
                drifted++;
            }
            if (missing > 0) {
                incomplete++;
                totalGapRows += missing;
            }
            totalOwed = totalOwed.add(money(a.getBalanceOwed()));
            totalWallet = totalWallet.add(money(a.getWalletBalance()));
            totalPoints += a.getLoyaltyPoints();
            if (stamp) {
                a.setBalancesReconciledAt(now);
                accountRepository.save(a);
            }
            checks.add(new AccountCheck(
                    a.getId(),
                    a.getCustomerId(),
                    money(a.getBalanceOwed()),
                    credit.amount(),
                    money(a.getWalletBalance()),
                    wallet.amount(),
                    a.getLoyaltyPoints(),
                    loyalty.amount().longValue(),
                    missing,
                    hasDrift,
                    a.getBalancesReconciledAt()
            ));
        }

        BigDecimal glReceivable = ledgerBalanceQuery
                .creditBalance(businessId, List.of(LedgerAccountCodes.ACCOUNTS_RECEIVABLE_CUSTOMERS))
                .negate();
        BigDecimal glWallet = ledgerBalanceQuery
                .creditBalance(businessId, List.of(LedgerAccountCodes.CUSTOMER_WALLET_LIABILITY));
        BigDecimal glLoyalty = ledgerBalanceQuery
                .creditBalance(businessId, List.of(LedgerAccountCodes.LOYALTY_REDEMPTION_LIABILITY));

        List<GlCheck> glChecks = List.of(
                new GlCheck(LedgerAccountCodes.ACCOUNTS_RECEIVABLE_CUSTOMERS,
                        "Customer accounts receivable", "debit", totalOwed, glReceivable,
                        totalOwed.subtract(glReceivable)),
                new GlCheck(LedgerAccountCodes.CUSTOMER_WALLET_LIABILITY,
                        "Customer wallet liability", "credit", totalWallet, glWallet,
                        totalWallet.subtract(glWallet)),
                new GlCheck(LedgerAccountCodes.LOYALTY_REDEMPTION_LIABILITY,
                        "Loyalty redemption liability (KES; points are a different unit)", "credit",
                        null, glLoyalty, null)
        );
        return new Report(businessId, now, accounts.size(), drifted, incomplete, totalGapRows,
                totalOwed.setScale(MONEY_SCALE, RoundingMode.HALF_UP),
                totalWallet.setScale(MONEY_SCALE, RoundingMode.HALF_UP), totalPoints, checks, glChecks);
    }

    private record DeltaSum(BigDecimal amount, long missing) {
        static final DeltaSum NONE = new DeltaSum(BigDecimal.ZERO.setScale(MONEY_SCALE), 0);
    }

    private static Map<String, DeltaSum> sums(List<Object[]> rows) {
        Map<String, DeltaSum> out = new HashMap<>();
        for (Object[] row : rows) {
            out.put((String) row[0], new DeltaSum(money(row[1]), ((Number) row[2]).longValue()));
        }
        return out;
    }

    private static BigDecimal money(Object raw) {
        BigDecimal value = raw instanceof BigDecimal bd ? bd
                : raw == null ? BigDecimal.ZERO : new BigDecimal(String.valueOf(raw));
        return value.setScale(MONEY_SCALE, RoundingMode.HALF_UP);
    }
}
