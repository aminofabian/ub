package zelisline.ub.desktop.api.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * Batch of till shifts (with their sales) uploaded by a desktop install to the
 * cloud (DESKTOP_INSTALLATION.md §9c — the "up" direction of store-and-forward
 * sync).
 *
 * <p>The desktop pushes sales as they happen (realtime) and again at shift
 * close; the cloud ingests idempotently — a sale whose {@code idempotencyKey}
 * (or id) already exists is skipped, so a retried push after a partial failure
 * never double-counts.
 *
 * <p>Deliberately excludes cloud-owned fields: receipt numbers (unique per
 * business on the cloud), ledger journal references, and customer ids (customers
 * are not synced in v1 — the till keeps its own local references).
 */
public record ShiftSyncRequest(
        @Valid List<ShiftData> shifts,
        /** Customers created/edited on the till since the last upload. */
        @Valid List<CustomerData> customers,
        /** Suppliers created/edited on the till since the last upload. */
        @Valid List<SupplierData> suppliers,
        /**
         * What this till can do. {@code customer-movements}: its tabs, wallets and points travel as
         * movements, so the cloud must not take absolute totals from it (ADR 0078 §2).
         */
        List<String> capabilities
) {

    public static final String CAPABILITY_CUSTOMER_MOVEMENTS = "customer-movements";

    public ShiftSyncRequest(List<ShiftData> shifts, List<CustomerData> customers, List<SupplierData> suppliers) {
        this(shifts, customers, suppliers, null);
    }

    public boolean has(String capability) {
        return capabilities != null && capabilities.contains(capability);
    }

    public record ShiftData(
        @NotBlank String id,
        @NotBlank String branchId,
        /**
         * Till device key ({@code X-Till-Device-Id}). Nullable: legacy shifts
         * opened before till-device tracking use the shared branch drawer
         * ({@code till_device_key IS NULL}) — same semantics as the schema and
         * {@code OpenShiftResolver}.
         */
        @Size(max = 64) String tillDeviceKey,
        @NotBlank String status,
        /** Cloud user id (the desktop remaps local cashier ids to the owner). */
        @NotBlank String openedBy,
        @NotNull BigDecimal openingCash,
        @NotNull BigDecimal expectedClosingCash,
        BigDecimal countedClosingCash,
        BigDecimal closingVariance,
        String openingNotes,
        String closingNotes,
        String varianceReason,
        boolean blindClosing,
        /**
         * Hidden shift the system opened because this shop turned shifts off. Absent
         * from older till builds, which bind to {@code false}.
         */
        boolean autoManaged,
        @NotNull Instant openedAt,
        Instant closedAt,
        BigDecimal cashTakenOut,
        @Valid List<SaleData> sales,
        /** The shift's cash drawouts (display copies on the receiving side; ADR 0072). Null from older builds. */
        @Valid List<DrawoutSyncData> drawouts,
        /** When the shift last changed (cloud → till paging); null from tills. */
        Instant updatedAt
    ) {}

    public record SaleData(
        @NotBlank String id,
        @NotBlank String branchId,
        @NotBlank String status,
        @NotBlank String idempotencyKey,
        @NotNull BigDecimal grandTotal,
        BigDecimal cashReceived,
        /** Cloud user id (the desktop remaps local cashier ids to the owner). */
        @NotBlank String soldBy,
        String customerId,
        Instant soldAt,
        Instant voidedAt,
        String voidNotes,
        BigDecimal refundedTotal,
        @Valid List<SaleItemData> items,
        @Valid List<SalePaymentData> payments
    ) {}

    /**
     * Customer (with phones + credit account) created or edited on the till —
     * upserted by the cloud before the sales that reference it, so the
     * {@code sales.customer_id} FK always resolves.
     */
    public record CustomerData(
        @NotBlank String id,
        @NotBlank String name,
        String email,
        String notes,
        @Valid List<CustomerPhoneData> phones,
        CreditAccountData creditAccount
    ) {}

    public record CustomerPhoneData(
        @NotBlank String id,
        @NotBlank String phone,
        boolean primary
    ) {}

    /**
     * Supplier (with contacts) created or edited on the till — upserted by the
     * cloud id-preservingly so both sides reference the same directory
     * (scopes/DESKTOP_SUPPLIERS_SYNC_SCOPE.md §4).
     */
    public record SupplierData(
        @NotBlank String id,
        @NotBlank String name,
        String code,
        String supplierType,
        String vatPin,
        boolean taxExempt,
        Integer creditTermsDays,
        BigDecimal creditLimit,
        String status,
        String notes,
        String paymentMethodPreferred,
        String paymentDetails,
        String payoutType,
        String payoutPhone,
        String payoutTillNumber,
        String payoutPaybillNumber,
        String payoutPaybillAccount,
        BigDecimal defaultMarkupPct,
        @Valid List<SupplierContactData> contacts
    ) {}

    public record SupplierContactData(
        @NotBlank String id,
        String name,
        String roleLabel,
        String phone,
        String email,
        boolean primary
    ) {}

    /**
     * Live credit-account state; the till's balance is authoritative for its own edits. A till with
     * movement sync sends no totals (null) — only the limit and suspension, with when they changed
     * (last writer wins, ADR 0078 D4).
     */
    public record CreditAccountData(
        BigDecimal balanceOwed,
        BigDecimal walletBalance,
        Integer loyaltyPoints,
        BigDecimal creditLimit,
        Boolean creditSuspended,
        java.time.Instant creditSettingsChangedAt
    ) {
        public CreditAccountData(
                BigDecimal balanceOwed, BigDecimal walletBalance, int loyaltyPoints,
                BigDecimal creditLimit, Boolean creditSuspended) {
            this(balanceOwed, walletBalance, Integer.valueOf(loyaltyPoints), creditLimit, creditSuspended, null);
        }
    }

    public record SaleItemData(
        @NotBlank String id,
        int lineIndex,
        String lineKind,
        String lineLabel,
        /** Canonical title printed on the till receipt; null on older till builds. */
        String displayName,
        String itemId,
        String batchId,
        @NotNull BigDecimal quantity,
        @NotNull BigDecimal unitPrice,
        @NotNull BigDecimal lineTotal,
        BigDecimal unitCost,
        BigDecimal costTotal,
        BigDecimal profit,
        BigDecimal regularUnitPrice,
        BigDecimal discountAmount,
        String discountId,
        String discountName
    ) {}

    public record SalePaymentData(
        @NotBlank String id,
        @NotBlank String method,
        @NotNull BigDecimal amount,
        String reference,
        int sortOrder
    ) {}
}
