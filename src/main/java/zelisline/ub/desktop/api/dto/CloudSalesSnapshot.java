package zelisline.ub.desktop.api.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * Cloud → till sales pull ("down" direction of desktop sync).
 *
 * <p>The till polls this periodically and upserts sales made in the web
 * portal / other tills into its local database, so the shop owner sees every
 * sale at the till (and in local reports) regardless of where it was made.
 * Idempotent by sale id — the till skips sales it already has (including the
 * ones it uploaded itself).
 */
public record CloudSalesSnapshot(
        List<CloudSaleData> sales,
        /** Live customer directory (phones + credit accounts) so the till stays current. */
        List<CloudCustomerData> customers
) {

    public record CloudSaleData(
            String id,
            String branchId,
            String shiftId,
            Instant shiftOpenedAt,
            String status,
            String idempotencyKey,
            BigDecimal grandTotal,
            /** Tax contained in {@link #grandTotal} (prices are tax-inclusive). */
            BigDecimal taxTotal,
            BigDecimal cashReceived,
            String soldBy,
            String customerId,
            Instant soldAt,
            Instant voidedAt,
            String voidNotes,
            BigDecimal refundedTotal,
            Long receiptNo,
            List<CloudSaleItemData> items,
            List<CloudSalePaymentData> payments,
            /** When the sale last changed online (changed-sales paging); null from older builds. */
            java.time.Instant updatedAt
    ) {}

    public record CloudSaleItemData(
            String id,
            int lineIndex,
            String lineKind,
            String lineLabel,
            /** Canonical title printed on the receipt; null on pre-snapshot sales. */
            String displayName,
            String itemId,
            BigDecimal quantity,
            BigDecimal unitPrice,
            BigDecimal lineTotal,
            BigDecimal unitCost,
            BigDecimal costTotal,
            BigDecimal profit,
            BigDecimal regularUnitPrice,
            BigDecimal discountAmount,
            String discountId,
            String discountName,
            /** KRA eTIMS tax code (A/B/C/D/E) captured at sale time; null when untaxed. */
            String taxCode,
            BigDecimal taxRatePercent,
            /** Tax contained in {@link #lineTotal} (prices are tax-inclusive). */
            BigDecimal taxAmount
    ) {}

    public record CloudSalePaymentData(
            String id,
            String method,
            BigDecimal amount,
            String reference,
            int sortOrder
    ) {}

    public record CloudCustomerData(
            String id,
            String name,
            String email,
            String notes,
            List<CloudCustomerPhoneData> phones,
            CloudCreditAccountData creditAccount
    ) {}

    public record CloudCustomerPhoneData(
            String id,
            String phone,
            boolean primary
    ) {}

    /** Live credit-account state; the cloud's balance is authoritative for its own edits. */
    public record CloudCreditAccountData(
            BigDecimal balanceOwed,
            BigDecimal walletBalance,
            int loyaltyPoints,
            BigDecimal creditLimit,
            Boolean creditSuspended,
            /** When the limit or suspension last changed online; last writer wins (ADR 0078 D4). */
            java.time.Instant creditSettingsChangedAt
    ) {
        public CloudCreditAccountData(
                BigDecimal balanceOwed, BigDecimal walletBalance, int loyaltyPoints,
                BigDecimal creditLimit, Boolean creditSuspended) {
            this(balanceOwed, walletBalance, loyaltyPoints, creditLimit, creditSuspended, null);
        }
    }
}
