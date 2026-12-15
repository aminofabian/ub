package zelisline.ub.desktop.api.dto;

import java.math.BigDecimal;
import java.util.List;

/**
 * Compact master-data snapshot the desktop connect flow pulls from the cloud
 * (DESKTOP_INSTALLATION.md §9b). One consistent pull instead of many paginated
 * list endpoints, so a till can seed its local MariaDB from a single call.
 *
 * <p>Only the fields a till needs to sell are included: catalog, prices, stock
 * levels, tax rates, branches, business settings, staff (for sale attribution)
 * and image metadata (the till re-hosts the files locally so products stay
 * visible offline). Sales history and customers are deliberately out of scope
 * for v1 sync.
 */
public record MasterDataSnapshot(
        BusinessData business,
        List<BranchData> branches,
        List<CategoryData> categories,
        List<ItemData> items,
        List<TaxRateData> taxRates,
        List<ItemTypeData> itemTypes,
        List<StaffData> staff,
        List<ImageData> images,
        /** Supplier directory mirror (live rows) — null-tolerant for older clouds. */
        List<SupplierData> suppliers,
        /** Suppliers soft-deleted on the cloud recently — the till hides these. */
        List<String> deletedSupplierIds
) {

    public record BusinessData(
            String id,
            String name,
            String slug,
            String currency,
            String countryCode,
            String timezone,
            String settings,
            /** The shop's cloud subscription tier (e.g. {@code growth}) — for the till's Sync view. */
            String subscriptionTier,
            /** The shop's cloud billing status ({@code ACTIVE}/{@code GRACE}/{@code SUSPENDED}). */
            String subscriptionStatus,
            /**
             * Cloud billing period end ({@code businesses.current_period_end}).
             * Null-tolerant for older clouds / free plans without a period.
             */
            java.time.Instant currentPeriodEnd,
            /**
             * The shop's active primary storefront host on the cloud (a custom
             * domain such as {@code mamashop.co.ke}, or {@code <slug>.kiosk.ke}).
             * Null when it has none, or from older clouds.
             */
            String primaryDomain
    ) {}

    public record BranchData(
            String id,
            String name,
            String address,
            String receiptSettings,
            boolean active
    ) {}

    public record CategoryData(
            String id,
            String name,
            String slug,
            String description,
            String parentId,
            int position,
            String defaultTaxRateId,
            BigDecimal defaultMarkupPct,
            boolean active
    ) {}

    public record ItemData(
            String id,
            String sku,
            String barcode,
            String pluCode,
            String name,
            String description,
            String categoryId,
            String unitType,
            boolean stocked,
            BigDecimal currentStock,
            String packagingUnitName,
            BigDecimal packagingUnitQty,
            BigDecimal bundlePrice,
            BigDecimal buyingPrice,
            BigDecimal minStockLevel,
            String variantOfItemId,
            String variantName,
            boolean active,
            String itemTypeId
    ) {}

    public record TaxRateData(
            String id,
            String name,
            BigDecimal ratePercent,
            boolean inclusive,
            boolean active,
            /** KRA eTIMS tax code (A/B/C/D/E); null when the shop has not set one. */
            String etimsTaxCode
    ) {}

    /**
     * Catalog item types — the till mirrors them with the same ids because
     * {@code items.item_type_id} is NOT NULL and FK-bound on the local schema.
     */
    public record ItemTypeData(
            String id,
            String typeKey,
            String label,
            String icon,
            String color,
            int sortOrder,
            boolean active,
            boolean isDefault,
            BigDecimal defaultMarkupPct
    ) {}

    /**
     * A cloud user (staff member) the till mirrors so pushed sales can be
     * attributed to the real cashier instead of the shop owner.
     *
     * <p>{@code passwordHash} / {@code pinHash} are the cloud bcrypt hashes
     * (never plaintext). Copying them lets the same email + password/PIN unlock
     * the desktop till. {@code pinEnc} is <em>not</em> synced — it is keyed to
     * the cloud's encryption secret and would be unreadable locally.
     */
    public record StaffData(
            String id,
            String branchId,
            String name,
            String email,
            String phone,
            String status,
            String roleKey,
            String passwordHash,
            String pinHash,
            List<String> itemTypeIds
    ) {}

    /**
     * Image metadata for an item. The desktop downloads the file from
     * {@code secureUrl} once and re-hosts it in the local media store so the
     * till renders product photos without the network; {@code secureUrl}
     * remains the offline fallback until the local copy exists.
     */
    public record ImageData(
            String id,
            String itemId,
            String contentType,
            int sortOrder,
            String format,
            String secureUrl,
            String altText,
            Integer width,
            Integer height,
            Long bytes
    ) {}

    /**
     * Supplier directory row (scopes/DESKTOP_SUPPLIERS_SYNC_SCOPE.md §4).
     * Finance-owned state (prepayment balance) is pulled read-only; payments
     * themselves stay cloud-side in V1.
     */
    public record SupplierData(
            String id,
            String name,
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
            BigDecimal prepaymentBalance,
            boolean active,
            BigDecimal defaultMarkupPct,
            List<SupplierContactData> contacts
    ) {}

    public record SupplierContactData(
            String id,
            String name,
            String roleLabel,
            String phone,
            String email,
            boolean primary
    ) {}
}
