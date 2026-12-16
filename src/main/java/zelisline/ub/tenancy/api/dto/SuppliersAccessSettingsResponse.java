package zelisline.ub.tenancy.api.dto;

/**
 * What restricted roles may do with suppliers and products (ADR 0070).
 *
 * <p>Creating or editing a supplier stays an admin job unless a toggle is turned on.
 * Linking products to suppliers and adding new products are floor jobs, on by default
 * for cashiers, stock managers and department heads; an owner can switch each off.</p>
 */
public record SuppliersAccessSettingsResponse(
        boolean allowSupplierWriteForStockManager,
        boolean allowSupplierWriteForCashier,
        boolean allowLinkProductsForStockManager,
        boolean allowLinkProductsForCashier,
        boolean allowLinkProductsForGroceryClerk,
        boolean allowCreateProductsForStockManager,
        boolean allowCreateProductsForCashier,
        boolean allowCreateProductsForGroceryClerk,
        /** Whether cashiers may press "Generate Order" on a supplier (draft only). */
        boolean allowSupplierOrderGenerationForCashier
) {
    public static SuppliersAccessSettingsResponse defaults() {
        return new SuppliersAccessSettingsResponse(false, false, true, true, true, true, true, true, false);
    }
}
