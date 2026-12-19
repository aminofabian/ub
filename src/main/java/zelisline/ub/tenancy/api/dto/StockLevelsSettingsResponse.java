package zelisline.ub.tenancy.api.dto;

public record StockLevelsSettingsResponse(
        /**
         * Stock managers may set on-hand on the Stock levels page. Default on —
         * admin can turn off in business settings.
         */
        boolean allowStockEditForStockManager,
        /**
         * Grocery counter Edit stock mode for {@code grocery_clerk}. Default on —
         * admin can turn off in business settings.
         */
        boolean allowStockEditForGroceryClerk,
        /**
         * Cashiers may complete sales when on-hand is zero (stock goes negative).
         * Default on — admin can turn off in business settings.
         */
        boolean allowNegativeStock,
        /** Activity page (`/analytics/activity`) for stock managers. Default on. */
        boolean allowActivityForStockManager,
        /** Stock / restock / missing-barcode pages for stock managers. Default on. */
        boolean allowStockPageForStockManager,
        /**
         * Grocery counter Spoils mode for {@code grocery_clerk}. Default on —
         * admin can turn off in business settings.
         */
        boolean allowSpoilsForGroceryClerk,
        /**
         * Cashier till Spoils slip for {@code cashier} and {@code butcher_cashier}.
         * Default on — admin can turn off in business settings.
         */
        boolean allowSpoilsForCashier,
        /**
         * Grocery counter: set minimum / reorder level in Edit stock. Default on.
         */
        boolean allowMinStockForGroceryClerk,
        /**
         * Grocery counter: set order-up-to (par) level in Edit stock. Default on.
         */
        boolean allowParLevelForGroceryClerk,
        /**
         * Grocery counter supplier Order drawer (Path A place + WhatsApp). Default on.
         */
        boolean allowOrderPadForGroceryClerk,
        /**
         * Grocery counter Confirm (Path A receive) drawer. Default on.
         */
        boolean allowOrderConfirmForGroceryClerk
) {
    public static StockLevelsSettingsResponse defaults() {
        return new StockLevelsSettingsResponse(
                true, true, true, true, true, true, true, true, true, true, true);
    }
}
