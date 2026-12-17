package zelisline.ub.inventory.api.dto;

import java.math.BigDecimal;
import java.util.List;

/**
 * One delivered item line in a supply batch, with the receipts that sold it.
 */
public record SupplyBatchItemSalesHistory(
        String inventoryBatchId,
        String itemId,
        String itemName,
        String itemSku,
        String parentName,
        String variantName,
        String batchNumber,
        BigDecimal initialQuantity,
        BigDecimal quantitySold,
        BigDecimal quantityRemaining,
        BigDecimal quantityWasted,
        BigDecimal unitCost,
        String expiryDate,
        String status,
        BigDecimal currentSellingPrice,
        BigDecimal revenue,
        BigDecimal costOfGoods,
        BigDecimal grossProfit,
        List<SupplyBatchSaleLineResponse> sales
) {
}
