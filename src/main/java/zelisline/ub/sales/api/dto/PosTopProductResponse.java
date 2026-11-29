package zelisline.ub.sales.api.dto;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * One row in the POS "Top sellers" panel. Aggregated server-side from
 * completed, non-voided sales at the branch, ranked by units sold.
 */
public record PosTopProductResponse(
        String id,
        String name,
        String sku,
        String thumbnailUrl,
        /** Distinct completed sale count this item appears on. */
        long saleCount,
        /** Sum of quantities sold across considered sales. */
        BigDecimal totalQuantity,
        /** {@code sold_at} of the most recent sale this item appears on. */
        Instant lastSoldAt,
        /** Variant option label (Tray, 400g, …) when this SKU is a child of a parent item. */
        String variantName,
        String brand,
        String size,
        String variantOfItemId,
        Boolean packageVariant,
        BigDecimal packageUnitsPerSale,
        /** True when the item is sold by weight; the cart takes fractional quantities. */
        Boolean weighed,
        /** Unit of measure: each, kg, g, lb, etc. */
        String unitType,
        /** Live parent name when this SKU is a variant child. */
        String parentName
) {
}
