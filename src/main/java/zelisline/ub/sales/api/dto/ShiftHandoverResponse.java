package zelisline.ub.sales.api.dto;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * A till handover. Expected cash is deliberately absent: the incoming cashier counts blind, and
 * the difference shows on the outgoing shift's close.
 */
public record ShiftHandoverResponse(
        String id,
        String shiftId,
        String branchId,
        String tillLabel,
        String fromUserId,
        String fromUserName,
        String toUserId,
        String toUserName,
        String status,
        Instant requestedAt,
        Instant expiresAt,
        BigDecimal countedCash,
        String newShiftId
) {
}
