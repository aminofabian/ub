package zelisline.ub.sales.api.dto;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * Compact shift record for the list view (Column 1).
 */
public record ShiftListItemResponse(
        String id,
        String branchId,
        String branchName,
        String status,
        String cashierName,
        String cashierId,
        Instant openedAt,
        Instant closedAt,
        BigDecimal openingFloat,
        BigDecimal actualCountedCash,
        BigDecimal expectedCash,
        BigDecimal variance,
        /** Sales rung up in this shift that were not voided, fully refunded ones included. */
        int transactionCount,
        /** What those sales came to, less refunds on them, tips left out. */
        BigDecimal totalSales,
        String registerName,
        String shiftNumber,
        BigDecimal cashTakenOut,
        /** True for the hidden shift the system keeps for a till while the shop has shifts switched off. */
        boolean autoManaged,
        /**
         * True on the cloud for a shift a Kiosk Desktop till owns (ADR 0077 S4):
         * closing it, editing its float, drawouts and voiding/refunding its sales
         * are done on that till, and the API refuses them online.
         */
        boolean ownedByTill
) {

    /**
     * Nested record for per-shift sales breakdown.
     */
    public record SalesSummary(
            String paymentMethod,
            BigDecimal grossSales,
            BigDecimal discounts,
            BigDecimal refunds,
            BigDecimal netSales,
            int transactionCount
    ) {
    }
}
