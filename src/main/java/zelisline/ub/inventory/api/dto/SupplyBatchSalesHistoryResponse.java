package zelisline.ub.inventory.api.dto;

import java.util.List;

/**
 * The item-level selling history for the batch detail drawer.
 */
public record SupplyBatchSalesHistoryResponse(
        String supplyBatchId,
        String batchNumber,
        List<SupplyBatchItemSalesHistory> items
) {
}
