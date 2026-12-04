package zelisline.ub.sales.api.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

public record ShiftResponse(
        String id,
        String branchId,
        String branchName,
        String status,
        BigDecimal openingCash,
        BigDecimal expectedClosingCash,
        BigDecimal countedClosingCash,
        BigDecimal closingVariance,
        String openingNotes,
        String closingNotes,
        String varianceReason,
        String openedBy,
        String openedByName,
        String closedBy,
        String closedByName,
        Instant openedAt,
        Instant closedAt,
        String closeJournalEntryId,
        String tillDeviceKey,
        String tillLabel,
        List<DenominationResponse> openingDenominations,
        List<DenominationResponse> closingDenominations,
        BigDecimal cashTakenOut,
        /**
         * True on the cloud for a shift a Kiosk Desktop till owns (ADR 0077 S4):
         * closing it, editing its float, drawouts and voiding/refunding its sales
         * are done on that till, and the API refuses them online.
         */
        boolean ownedByTill
) {
}
