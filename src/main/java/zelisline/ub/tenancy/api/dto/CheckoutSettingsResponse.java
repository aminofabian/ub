package zelisline.ub.tenancy.api.dto;

public record CheckoutSettingsResponse(
        boolean captureCustomerForCashAndMpesa,
        /** Cashiers may see the branch's latest sales from the till. */
        boolean allowCashierRecentSales
) {
    /**
     * Defaults: customer capture on cash/M-Pesa checkout off
     * (admin must opt in); cashier recent-sales panel on (admin may opt out).
     */
    public static CheckoutSettingsResponse defaults() {
        return new CheckoutSettingsResponse(false, true);
    }
}
