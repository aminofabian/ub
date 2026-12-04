package zelisline.ub.sales.api.dto;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * One sale line for the till's "Recent sales" panel.
 *
 * <p>Narrower than {@link RecentSaleTapeRow}: cashiers see what was sold, by
 * whom, how it was paid and the total — never profit, customer identity,
 * SKU, unit cost or M-Pesa references.
 */
public record TillRecentSaleRow(
        String saleId,
        Instant soldAt,
        String cashierName,
        /** Primary tender: single method, or {@code split} when multiple payments. */
        String paymentMethod,
        /** Comma-separated distinct tenders, so the panel can print "Cash + M-Pesa". */
        String paymentMethods,
        String itemName,
        BigDecimal quantity,
        BigDecimal lineTotal,
        /** A refunded line subtracts from the sale total. */
        String status
) {
}
