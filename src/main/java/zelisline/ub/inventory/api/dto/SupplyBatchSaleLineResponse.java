package zelisline.ub.inventory.api.dto;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * One completed, non-voided sale line for an inventory batch.
 */
public record SupplyBatchSaleLineResponse(
        String saleItemId,
        String saleId,
        Long receiptNo,
        Instant soldAt,
        BigDecimal quantity,
        BigDecimal unitPrice,
        BigDecimal lineTotal,
        String saleStatus
) {
}
