package zelisline.ub.storeroom.api.dto;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * One entry in the store-room activity trail.
 *
 * @param storeItemName  the register row's name at read time (may be null if deleted)
 * @param itemName       the linked catalogue product's name, when there is one
 * @param stockEffect    {@code none} | {@code decrease} | {@code increase}
 * @param status         {@code applied} | {@code pending} | {@code rejected}. Only
 *                       {@code pending} means stock has <em>not</em> moved yet.
 * @param value          estimated cost of the applied stock movement, when a cost is known
 * @param movementId     the {@code stock_movements.id} this produced, if any
 * @param movementCount  how many ledger rows were written (a wastage can split)
 * @param createdByName  who did it, resolved for display
 * @param decidedByName  who approved or rejected it, when applicable
 */
public record StoreRoomMovementResponse(
        String id,
        String storeItemId,
        String storeItemName,
        String itemId,
        String itemName,
        String direction,
        String reason,
        String stockEffect,
        String status,
        BigDecimal quantity,
        BigDecimal value,
        String note,
        String movementId,
        int movementCount,
        String branchId,
        Instant createdAt,
        String createdBy,
        String createdByName,
        Instant decidedAt,
        String decidedBy,
        String decidedByName,
        String decisionNote
) {
}
