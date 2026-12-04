package zelisline.ub.credits.application;

import java.math.BigDecimal;
import java.math.RoundingMode;

import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;
import zelisline.ub.credits.domain.CreditAccount;
import zelisline.ub.credits.domain.CreditTransaction;
import zelisline.ub.credits.domain.LoyaltyTransaction;
import zelisline.ub.credits.domain.WalletTransaction;
import zelisline.ub.credits.repository.CreditTransactionRepository;
import zelisline.ub.credits.repository.LoyaltyTransactionRepository;
import zelisline.ub.credits.repository.WalletTransactionRepository;

/**
 * Writes the movement rows for changes that are not a sale or payment: a customer merge and the
 * movement-sync cut-over (ADR 0078). The caller has already changed the account's totals under its
 * lock; these rows record that change, signed by {@code delta}, with {@code amount} its size.
 */
@Component
@RequiredArgsConstructor
public class CustomerMovementWriter {

    private final CreditTransactionRepository creditTransactionRepository;
    private final WalletTransactionRepository walletTransactionRepository;
    private final LoyaltyTransactionRepository loyaltyTransactionRepository;

    /**
     * @param customerId the customer the change belongs to; for a merge's outgoing row this is the
     *                   absorbed customer even though the row sits on the kept account afterwards
     * @param id         the row's id, or null for a new random one
     */
    public void credit(CreditAccount acc, String customerId, String type, BigDecimal delta, String origin, String id) {
        BigDecimal d = money(delta);
        if (d.signum() == 0) {
            return;
        }
        CreditTransaction row = new CreditTransaction();
        row.setId(id);
        row.setBusinessId(acc.getBusinessId());
        row.setCreditAccountId(acc.getId());
        row.setCustomerId(customerId);
        row.setTxnType(type);
        row.setAmount(d.abs());
        row.setDelta(d);
        row.setOrigin(origin);
        creditTransactionRepository.save(row);
    }

    public void wallet(CreditAccount acc, String customerId, String type, BigDecimal delta, String origin, String id) {
        BigDecimal d = money(delta);
        if (d.signum() == 0) {
            return;
        }
        WalletTransaction row = new WalletTransaction();
        row.setId(id);
        row.setBusinessId(acc.getBusinessId());
        row.setCreditAccountId(acc.getId());
        row.setCustomerId(customerId);
        row.setTxnType(type);
        row.setAmount(d.abs());
        row.setDelta(d);
        row.setOrigin(origin);
        walletTransactionRepository.save(row);
    }

    public void loyalty(CreditAccount acc, String customerId, String type, int delta, String origin, String id) {
        if (delta == 0) {
            return;
        }
        LoyaltyTransaction row = new LoyaltyTransaction();
        row.setId(id);
        row.setBusinessId(acc.getBusinessId());
        row.setCreditAccountId(acc.getId());
        row.setCustomerId(customerId);
        row.setTxnType(type);
        row.setPoints(delta);
        row.setDelta(delta);
        row.setOrigin(origin);
        loyaltyTransactionRepository.save(row);
    }

    private static BigDecimal money(BigDecimal v) {
        return (v == null ? BigDecimal.ZERO : v).setScale(2, RoundingMode.HALF_UP);
    }
}
