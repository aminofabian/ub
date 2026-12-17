package zelisline.ub.inventory.api.dto;

import java.math.BigDecimal;

/**
 * Preview / result of syncing on-hand batch unit costs to each product's buying price.
 * The same shape is returned by the preview (no writes) and apply endpoints: in a preview
 * {@code itemsRecosted} and {@code batchesRecosted} are what would change.
 *
 * @param matchedItems      selected ids that belong to this business and are not deleted
 * @param missingItems      selected ids that were not found in this business's catalog
 * @param itemsRecosted     products with at least one on-hand batch whose cost differs from the buying price
 * @param itemsAlreadyInSync products with on-hand stock whose batch cost already equals the buying price
 * @param itemsWithoutBuyingPrice products with on-hand stock but no positive buying price (left untouched)
 * @param itemsWithoutStock products in the selection that have no active batch with quantity remaining
 * @param batchesRecosted   active on-hand batches whose unit cost differs from the buying price
 * @param valueBefore       extension value (qty remaining x unit cost) of the matched items' on-hand stock
 * @param valueAfter        extension value after the sync (equals valueBefore for skipped items)
 */
public record StockCostSyncResponse(
        int matchedItems,
        int missingItems,
        int itemsRecosted,
        int itemsAlreadyInSync,
        int itemsWithoutBuyingPrice,
        int itemsWithoutStock,
        int batchesRecosted,
        BigDecimal valueBefore,
        BigDecimal valueAfter
) {
}
