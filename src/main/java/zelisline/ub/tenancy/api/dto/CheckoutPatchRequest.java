package zelisline.ub.tenancy.api.dto;

public record CheckoutPatchRequest(
        Boolean captureCustomerForCashAndMpesa,
        /** Lets cashiers open the till's "Recent sales" panel. */
        Boolean allowCashierRecentSales
) {
}
