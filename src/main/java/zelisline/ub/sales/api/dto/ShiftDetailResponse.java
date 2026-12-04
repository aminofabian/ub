package zelisline.ub.sales.api.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * Full shift detail including denomination breakdowns.
 */
public record ShiftDetailResponse(
        String id,
        String branchId,
        String branchName,
        String status,
        BigDecimal openingFloat,
        BigDecimal expectedCash,
        BigDecimal actualCountedCash,
        BigDecimal variance,
        String openingNotes,
        String closingNotes,
        String varianceReason,
        String openedBy,
        String openedByName,
        String closedBy,
        String closedByName,
        String reconciledBy,
        Instant openedAt,
        Instant closedAt,
        Instant reconciledAt,
        boolean blindClosing,
        List<DenominationResponse> openingDenominations,
        List<DenominationResponse> closingDenominations,
        List<ShiftListItemResponse.SalesSummary> salesSummary,
        List<ShiftExpenseResponse> expenses,
        List<ShiftAuditEntryResponse> auditLog,
        BigDecimal cashTakenOut,
        /** Sales rung up in this shift that were not voided, fully refunded ones included. */
        int transactionCount,
        /** What those sales came to, less refunds on them, tips left out. */
        BigDecimal totalSales,
        /**
         * True on the cloud for a shift a Kiosk Desktop till owns (ADR 0077 S4):
         * closing it, editing its float, drawouts and voiding/refunding its sales
         * are done on that till, and the API refuses them online.
         */
        boolean ownedByTill
) {

    /**
     * Simplified summary for the list view in column 1.
     */
    public ShiftListItemResponse toListItem() {
        return new ShiftListItemResponse(
                id, branchId, branchName, status,
                openedByName, openedBy,
                openedAt, closedAt,
                openingFloat, actualCountedCash, expectedCash, variance,
                transactionCount,
                totalSales,
                null, null,
                cashTakenOut,
                false,
                ownedByTill
        );
    }
}
