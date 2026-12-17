package zelisline.ub.inventory.api.dto;

import java.util.List;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;

/**
 * Recost the active on-hand batches of the selected products to their current buying price.
 * {@code branchId} is optional; null means every branch.
 */
public record StockCostSyncRequest(
        @NotEmpty(message = "Select at least one item.")
        @Size(max = 500, message = "Select at most 500 items at a time.")
        List<String> itemIds,
        String branchId
) {
}
