package zelisline.ub.credits.application;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import lombok.RequiredArgsConstructor;
import zelisline.ub.credits.CreditTxnTypes;
import zelisline.ub.credits.MovementOrigins;
import zelisline.ub.credits.domain.CreditAccount;
import zelisline.ub.credits.domain.CreditTransaction;
import zelisline.ub.credits.repository.CreditAccountRepository;
import zelisline.ub.credits.repository.CreditTransactionRepository;
import zelisline.ub.credits.repository.CustomerRepository;
import zelisline.ub.sales.SalesConstants;
import zelisline.ub.sales.domain.Sale;
import zelisline.ub.sales.domain.SalePayment;

@Service
@RequiredArgsConstructor
public class CreditSaleDebtService {

    private static final int MONEY_SCALE = 2;

    private final CustomerRepository customerRepository;
    private final CreditAccountRepository creditAccountRepository;
    private final CreditTransactionRepository creditTransactionRepository;

    @Transactional
    public void applyDebtForNewSale(String businessId, String saleId, String customerId, BigDecimal creditTenderTotal) {
        if (creditTenderTotal == null || creditTenderTotal.signum() <= 0) {
            return;
        }
        CreditAccount acc = loadAccountForUpdate(customerId, businessId);
        BigDecimal scaled = creditTenderTotal.setScale(MONEY_SCALE, RoundingMode.HALF_UP);
        BigDecimal next = acc.getBalanceOwed().add(scaled).setScale(MONEY_SCALE, RoundingMode.HALF_UP);
        assertWithinLimit(acc, next);
        acc.setBalanceOwed(next);
        acc.setLastActivityAt(Instant.now());
        creditAccountRepository.save(acc);
        insertTxn(businessId, acc, saleId, CreditTxnTypes.DEBT, scaled, scaled);
    }

    @Transactional
    public void reverseDebtForVoidedSale(String businessId, Sale sale, List<SalePayment> payments) {
        BigDecimal credit = sumCustomerCredit(payments);
        if (credit.signum() <= 0) {
            return;
        }
        String customerId = sale.getCustomerId();
        if (customerId == null || customerId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Sale uses tab tender but has no customer");
        }
        CreditAccount acc = loadAccountForUpdate(customerId, businessId);
        BigDecimal next = acc.getBalanceOwed().subtract(credit).setScale(MONEY_SCALE, RoundingMode.HALF_UP);
        if (next.signum() < 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Void would make customer debt negative");
        }
        acc.setBalanceOwed(next);
        acc.setLastActivityAt(Instant.now());
        creditAccountRepository.save(acc);
        insertTxn(businessId, acc, sale.getId(), CreditTxnTypes.ADJUSTMENT, credit, credit.negate());
    }

    @Transactional
    public void reduceDebtForCreditRefund(String businessId, String saleId, String customerId, BigDecimal creditRefund) {
        if (creditRefund == null || creditRefund.signum() <= 0) {
            return;
        }
        if (customerId == null || customerId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Customer required for tab refund");
        }
        CreditAccount acc = loadAccountForUpdate(customerId, businessId);
        BigDecimal scaled = creditRefund.setScale(MONEY_SCALE, RoundingMode.HALF_UP);
        BigDecimal next = acc.getBalanceOwed().subtract(scaled).setScale(MONEY_SCALE, RoundingMode.HALF_UP);
        if (next.signum() < 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Refund would make customer debt negative");
        }
        acc.setBalanceOwed(next);
        acc.setLastActivityAt(Instant.now());
        creditAccountRepository.save(acc);
        insertTxn(businessId, acc, saleId, CreditTxnTypes.ADJUSTMENT, scaled, scaled.negate());
    }

    public void assertCustomerExists(String businessId, String customerId) {
        customerRepository.findByIdAndBusinessIdAndDeletedAtIsNull(customerId, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Customer not found"));
    }

    /** Throws when the customer cannot take {@code amount} more on their tab. */
    public void assertCanCharge(String businessId, String customerId, BigDecimal amount) {
        assertCustomerExists(businessId, customerId);
        if (amount == null || amount.signum() <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Tab charge must be positive");
        }
        CreditAccount acc = creditAccountRepository
                .findByCustomerIdAndBusinessId(customerId, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Credit account not found"));
        BigDecimal scaled = amount.setScale(MONEY_SCALE, RoundingMode.HALF_UP);
        BigDecimal next = acc.getBalanceOwed().add(scaled).setScale(MONEY_SCALE, RoundingMode.HALF_UP);
        assertWithinLimit(acc, next);
    }

    /**
     * Charge airtime to a customer's tab. {@code airtimeOrderId} is stored as the
     * credit transaction's sale id so a retry cannot double-charge.
     */
    @Transactional
    public void applyDebtForAirtime(
            String businessId, String airtimeOrderId, String customerId, BigDecimal amount) {
        if (amount == null || amount.signum() <= 0 || airtimeOrderId == null || airtimeOrderId.isBlank()) {
            return;
        }
        if (!creditTransactionRepository.findBySaleIdOrderByCreatedAtAsc(airtimeOrderId).isEmpty()) {
            return;
        }
        applyDebtForNewSale(businessId, airtimeOrderId, customerId, amount);
    }

    /** Undo {@link #applyDebtForAirtime} when the telco never delivered. */
    @Transactional
    public void reverseDebtForAirtime(String businessId, String airtimeOrderId, String customerId) {
        if (airtimeOrderId == null || airtimeOrderId.isBlank()) {
            return;
        }
        List<CreditTransaction> rows = creditTransactionRepository.findBySaleIdOrderByCreatedAtAsc(airtimeOrderId);
        BigDecimal charged = BigDecimal.ZERO;
        for (CreditTransaction t : rows) {
            if (CreditTxnTypes.DEBT.equals(t.getTxnType())) {
                charged = charged.add(t.getAmount());
            } else if (CreditTxnTypes.ADJUSTMENT.equals(t.getTxnType())) {
                charged = charged.subtract(t.getAmount());
            }
        }
        if (charged.signum() <= 0) {
            return;
        }
        reduceDebtForCreditRefund(businessId, airtimeOrderId, customerId, charged);
    }

    /** Reduces {@code balance_owed} after verified inbound tender (claims, gateways). */
    @Transactional
    public void applyInboundArPayment(String businessId, String creditAccountId, BigDecimal paymentAmount) {
        applyInboundArPayment(businessId, creditAccountId, paymentAmount, null);
    }

    @Transactional
    public void applyInboundArPayment(
            String businessId,
            String creditAccountId,
            BigDecimal paymentAmount,
            String sourceId
    ) {
        if (paymentAmount == null || paymentAmount.signum() <= 0) {
            return;
        }
        CreditAccount acc = creditAccountRepository.findByIdAndBusinessIdForUpdate(creditAccountId, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Credit account not found"));
        BigDecimal scaled = paymentAmount.setScale(MONEY_SCALE, RoundingMode.HALF_UP);
        BigDecimal next = acc.getBalanceOwed().subtract(scaled).setScale(MONEY_SCALE, RoundingMode.HALF_UP);
        if (next.signum() < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Payment exceeds open balance");
        }
        acc.setBalanceOwed(next);
        acc.setLastActivityAt(Instant.now());
        creditAccountRepository.save(acc);
        insertTxn(businessId, acc, blankToNull(sourceId), CreditTxnTypes.PAYMENT, scaled, scaled.negate());
    }

    /**
     * Restores {@code balance_owed} after a mistaken inbound payment. Does not apply the credit
     * limit — the tab is returning to a balance that already existed.
     */
    @Transactional
    public void reverseInboundArPayment(String businessId, CreditTransaction payment) {
        if (payment == null || !CreditTxnTypes.PAYMENT.equals(payment.getTxnType())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Only tab payments can be reversed");
        }
        if (!businessId.equals(payment.getBusinessId())) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Payment not found");
        }
        List<CreditTransaction> linked = creditTransactionRepository.findBySaleIdOrderByCreatedAtAsc(payment.getId());
        for (CreditTransaction t : linked) {
            if (CreditTxnTypes.PAYMENT_REVERSAL.equals(t.getTxnType())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "This payment has already been reversed");
            }
        }
        CreditAccount acc = creditAccountRepository
                .findByIdAndBusinessIdForUpdate(payment.getCreditAccountId(), businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Credit account not found"));
        BigDecimal scaled = payment.getAmount().setScale(MONEY_SCALE, RoundingMode.HALF_UP);
        BigDecimal next = acc.getBalanceOwed().add(scaled).setScale(MONEY_SCALE, RoundingMode.HALF_UP);
        acc.setBalanceOwed(next);
        acc.setLastActivityAt(Instant.now());
        creditAccountRepository.save(acc);
        insertTxn(businessId, acc, payment.getId(), CreditTxnTypes.PAYMENT_REVERSAL, scaled, scaled);
    }

    private CreditAccount loadAccountForUpdate(String customerId, String businessId) {
        return creditAccountRepository.findByCustomerIdAndBusinessIdForUpdate(customerId, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Credit account not found"));
    }

    private static void assertWithinLimit(CreditAccount acc, BigDecimal nextBalance) {
        if (acc.isCreditSuspended()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "This customer's tab is suspended");
        }
        BigDecimal limit = acc.getCreditLimit();
        if (limit != null && nextBalance.compareTo(limit.setScale(MONEY_SCALE, RoundingMode.HALF_UP)) > 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Exceeds customer credit limit");
        }
    }

    private void insertTxn(
            String businessId, CreditAccount acc, String saleId, String type, BigDecimal amount, BigDecimal delta) {
        CreditTransaction row = new CreditTransaction();
        row.setBusinessId(businessId);
        row.setCreditAccountId(acc.getId());
        row.setCustomerId(acc.getCustomerId());
        row.setOrigin(MovementOrigins.LOCAL);
        row.setDelta(delta);
        row.setSaleId(saleId);
        row.setTxnType(type);
        row.setAmount(amount);
        creditTransactionRepository.save(row);
    }

    private static String blankToNull(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return raw.trim();
    }

    private static BigDecimal sumCustomerCredit(List<SalePayment> payments) {
        BigDecimal s = BigDecimal.ZERO;
        for (SalePayment p : payments) {
            if (SalesConstants.PAYMENT_METHOD_CUSTOMER_CREDIT.equals(p.getMethod())) {
                s = s.add(p.getAmount());
            }
        }
        return s.setScale(MONEY_SCALE, RoundingMode.HALF_UP);
    }
}
