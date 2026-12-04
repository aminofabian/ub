package zelisline.ub.credits.application;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import lombok.RequiredArgsConstructor;
import zelisline.ub.credits.MovementOrigins;
import zelisline.ub.credits.domain.CreditAccount;
import zelisline.ub.credits.domain.CreditTransaction;
import zelisline.ub.credits.domain.Customer;
import zelisline.ub.credits.domain.LoyaltyTransaction;
import zelisline.ub.credits.domain.WalletTransaction;
import zelisline.ub.credits.repository.CreditAccountRepository;
import zelisline.ub.credits.repository.CreditTransactionRepository;
import zelisline.ub.credits.repository.CustomerRepository;
import zelisline.ub.credits.repository.LoyaltyTransactionRepository;
import zelisline.ub.credits.repository.WalletTransactionRepository;
import zelisline.ub.sales.repository.SaleRepository;

/**
 * Applies one customer-money movement received from the other side (till or cloud), on either side
 * (ADR 0078 §2). The row is inserted once, under its own id, and its {@code delta} is added to the
 * stored total under the same account lock the domain services take, in one transaction. Received
 * rows post no journals, and balances are never derived from a received sale's payments.
 *
 * <p>Received rows may take a wallet or points total below zero (D2) or a tab over its limit (D6):
 * both really happened on the other side. They are allowed and flagged (logged here; listed for the
 * owner by {@code CustomerMovementCutoverService#flagged}). The domain services still refuse to spend
 * below zero locally.
 */
@Service
@RequiredArgsConstructor
public class CustomerMovementApplyService {

    private static final Logger log = LoggerFactory.getLogger(CustomerMovementApplyService.class);

    public static final String KIND_CREDIT = "credit";
    public static final String KIND_WALLET = "wallet";
    public static final String KIND_LOYALTY = "loyalty";

    private final CustomerRepository customerRepository;
    private final CreditAccountRepository creditAccountRepository;
    private final CreditTransactionRepository creditTransactionRepository;
    private final WalletTransactionRepository walletTransactionRepository;
    private final LoyaltyTransactionRepository loyaltyTransactionRepository;
    private final SaleRepository saleRepository;

    /** A movement as it travels: the customer instead of the side-specific account. */
    public record ReceivedMovement(
            String id,
            String kind,
            String customerId,
            String saleId,
            String txnType,
            BigDecimal amount,
            BigDecimal delta,
            Instant createdAt
    ) {}

    public enum Result { APPLIED, ALREADY_HAD, WAIT, REFUSED }

    public record Outcome(Result result, String detail) {
        static Outcome of(Result r) {
            return new Outcome(r, null);
        }

        static Outcome refused(String why) {
            return new Outcome(Result.REFUSED, why);
        }

        static Outcome waiting(String why) {
            return new Outcome(Result.WAIT, why);
        }
    }

    /**
     * Applies {@code m} to {@code businessId}'s books. WAIT means "not yet" (its customer or sale has not
     * arrived): nothing was written and the sender keeps it for the next run. Throws on a transient
     * failure (nothing written either).
     */
    @Transactional
    public Outcome apply(String businessId, ReceivedMovement m) {
        String invalid = validate(m);
        if (invalid != null) {
            return Outcome.refused(invalid);
        }
        Customer customer = customerRepository.findByIdAndBusinessId(m.customerId(), businessId).orElse(null);
        if (customer == null) {
            return Outcome.waiting("customer not here yet");
        }
        if (m.saleId() != null && !KIND_CREDIT.equals(m.kind())
                && saleRepository.findByIdAndBusinessId(m.saleId(), businessId).isEmpty()) {
            // Wallet and loyalty rows have a foreign key to sales: wait for the sale to sync.
            return Outcome.waiting("sale not here yet");
        }
        if (customer.getDeletedAt() != null) {
            log.warn("[customer-movements] customer {} was merged or removed here; the movement is kept on it "
                    + "and listed for the owner", customer.getId());
        }
        CreditAccount acc = lockOrCreateAccount(customer.getId(), businessId);

        // Under the account lock, so two deliveries of the same row cannot both pass. A concurrent
        // insert this transaction's snapshot cannot see still fails on the primary key and rolls back.
        String owner = existingOwner(m);
        if (owner != null) {
            return businessId.equals(owner)
                    ? Outcome.of(Result.ALREADY_HAD)
                    : Outcome.refused("a movement with this id belongs to another shop");
        }

        Instant at = m.createdAt() == null ? Instant.now() : m.createdAt();
        switch (m.kind()) {
            case KIND_CREDIT -> {
                BigDecimal d = money(m.delta());
                CreditTransaction row = new CreditTransaction();
                fill(row, m, businessId, acc, at);
                row.setAmount(amountOr(m.amount(), d));
                row.setDelta(d);
                creditTransactionRepository.save(row);
                acc.setBalanceOwed(money(acc.getBalanceOwed()).add(d));
            }
            case KIND_WALLET -> {
                BigDecimal d = money(m.delta());
                WalletTransaction row = new WalletTransaction();
                row.setId(m.id());
                row.setBusinessId(businessId);
                row.setCreditAccountId(acc.getId());
                row.setCustomerId(customer.getId());
                row.setSaleId(m.saleId());
                row.setTxnType(m.txnType());
                row.setOrigin(MovementOrigins.REMOTE);
                row.setCreatedAt(at);
                row.setAmount(amountOr(m.amount(), d));
                row.setDelta(d);
                walletTransactionRepository.save(row);
                acc.setWalletBalance(money(acc.getWalletBalance()).add(d));
            }
            default -> {
                int d = m.delta().intValueExact();
                LoyaltyTransaction row = new LoyaltyTransaction();
                row.setId(m.id());
                row.setBusinessId(businessId);
                row.setCreditAccountId(acc.getId());
                row.setCustomerId(customer.getId());
                row.setSaleId(m.saleId());
                row.setTxnType(m.txnType());
                row.setOrigin(MovementOrigins.REMOTE);
                row.setCreatedAt(at);
                row.setPoints(m.amount() == null ? d : m.amount().intValue());
                row.setDelta(d);
                loyaltyTransactionRepository.save(row);
                acc.setLoyaltyPoints(acc.getLoyaltyPoints() + d);
            }
        }
        if (acc.getLastActivityAt() == null || at.isAfter(acc.getLastActivityAt())) {
            acc.setLastActivityAt(at);
        }
        creditAccountRepository.save(acc);
        flagIfNeeded(acc);
        return Outcome.of(Result.APPLIED);
    }

    private static void fill(CreditTransaction row, ReceivedMovement m, String businessId, CreditAccount acc, Instant at) {
        row.setId(m.id());
        row.setBusinessId(businessId);
        row.setCreditAccountId(acc.getId());
        row.setCustomerId(acc.getCustomerId());
        row.setSaleId(m.saleId());
        row.setTxnType(m.txnType());
        row.setOrigin(MovementOrigins.REMOTE);
        row.setCreatedAt(at);
    }

    private String existingOwner(ReceivedMovement m) {
        return switch (m.kind()) {
            case KIND_CREDIT -> creditTransactionRepository.findById(m.id()).map(CreditTransaction::getBusinessId).orElse(null);
            case KIND_WALLET -> walletTransactionRepository.findById(m.id()).map(WalletTransaction::getBusinessId).orElse(null);
            default -> loyaltyTransactionRepository.findById(m.id()).map(LoyaltyTransaction::getBusinessId).orElse(null);
        };
    }

    private static String validate(ReceivedMovement m) {
        if (m == null || blank(m.id()) || m.id().length() > 36) {
            return "missing or invalid id";
        }
        if (!KIND_CREDIT.equals(m.kind()) && !KIND_WALLET.equals(m.kind()) && !KIND_LOYALTY.equals(m.kind())) {
            return "unknown kind";
        }
        if (blank(m.customerId()) || m.customerId().length() > 36) {
            return "missing customer";
        }
        if (blank(m.txnType()) || m.txnType().length() > (KIND_WALLET.equals(m.kind()) ? 40 : 24)) {
            return "missing or invalid type";
        }
        if (m.saleId() != null && m.saleId().length() > 36) {
            return "invalid sale id";
        }
        if (m.delta() == null) {
            return "missing delta";
        }
        if (m.delta().abs().compareTo(new BigDecimal("999999999999")) > 0) {
            return "delta out of range";
        }
        if (KIND_LOYALTY.equals(m.kind())) {
            try {
                m.delta().intValueExact();
            } catch (ArithmeticException e) {
                return "points must be whole";
            }
        } else if (m.delta().stripTrailingZeros().scale() > 2) {
            return "money has more than two decimals";
        }
        return null;
    }

    private void flagIfNeeded(CreditAccount acc) {
        boolean overLimit = acc.getCreditLimit() != null && acc.getBalanceOwed().compareTo(acc.getCreditLimit()) > 0;
        if (acc.getWalletBalance().signum() < 0 || acc.getLoyaltyPoints() < 0 || overLimit) {
            // No figures or names: the owner sees them on the cut-over screen's "needs attention" list.
            log.warn("[customer-movements] customer {} needs attention after a movement from the other side "
                    + "(negative wallet or points, or tab over its limit)", acc.getCustomerId());
        }
    }

    private CreditAccount lockOrCreateAccount(String customerId, String businessId) {
        return creditAccountRepository.findByCustomerIdAndBusinessIdForUpdate(customerId, businessId)
                .orElseGet(() -> {
                    CreditAccount row = new CreditAccount();
                    row.setBusinessId(businessId);
                    row.setCustomerId(customerId);
                    creditAccountRepository.saveAndFlush(row);
                    return creditAccountRepository
                            .findByCustomerIdAndBusinessIdForUpdate(customerId, businessId)
                            .orElse(row);
                });
    }

    private static BigDecimal amountOr(BigDecimal amount, BigDecimal delta) {
        return amount == null ? delta.abs() : money(amount);
    }

    private static BigDecimal money(BigDecimal v) {
        return (v == null ? BigDecimal.ZERO : v).setScale(2, RoundingMode.HALF_UP);
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
