package zelisline.ub.payments.api.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * Super-admin / ops view of one gateway STK push (all rails).
 */
public record GatewayStkPushOpsResponse(
        String id,
        String businessId,
        String businessName,
        String businessSlug,
        String gatewayType,
        String gatewayCheckoutId,
        String merchantReference,
        String contextType,
        String contextId,
        BigDecimal amount,
        String phoneNumber,
        String status,
        String gatewayTransactionId,
        String failureReason,
        Instant confirmedAt,
        Instant createdAt,
        Instant updatedAt,
        /** What the money was for: "500 SMS credits", "Receipt 1042", "palmart.co.ke". */
        String purpose,
        /** The specific subject that did not fit in {@code purpose}: the customer, the period, the theme. */
        String purposeDetail,
        /** {@code kiosk} when the tenant paid Kiosk; {@code shop} when it was collected for the shop. */
        String settlesTo,
        /** Goods or services covered, when the payment can be itemised. */
        List<String> lines
) {
}
