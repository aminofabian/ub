package zelisline.ub.suppliers.api.dto;

import java.math.BigDecimal;
import java.time.Instant;

public record SupplierResponse(
        String id,
        String name,
        String code,
        String supplierType,
        String vatPin,
        boolean taxExempt,
        Integer creditTermsDays,
        BigDecimal creditLimit,
        BigDecimal prepaymentBalance,
        BigDecimal rating,
        String status,
        String notes,
        String paymentMethodPreferred,
        String paymentDetails,
        String payoutType,
        String payoutPhone,
        String payoutTillNumber,
        String payoutPaybillNumber,
        String payoutPaybillAccount,
        /** Non-null when the M-Pesa payout phone was OTP-verified (optional). */
        Instant payoutPhoneVerifiedAt,
        String kopokopoExternalRecipientUrl,
        String marketplaceSupplierId,
        String supplierNumber,
        long version,
        Instant createdAt,
        Instant updatedAt,
        Instant deletedAt,
        BigDecimal defaultMarkupPct,
        /** Shop department (item type). Null means every department. */
        String itemTypeId
) {
}
