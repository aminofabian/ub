package zelisline.ub.inventory.application;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import lombok.RequiredArgsConstructor;
import zelisline.ub.catalog.domain.Item;
import zelisline.ub.catalog.repository.ItemRepository;
import zelisline.ub.inventory.InventoryConstants;
import zelisline.ub.purchasing.repository.InventoryBatchRepository;

/**
 * Rebuilds the disposable {@code items.current_stock} read projection from the
 * authoritative active inventory batches. The projection is business-wide: it is
 * the sum of {@code inventory_batches.quantity_remaining} for the active batches
 * of all branches in the business, using the same active/closed-supply predicate
 * as the batch picker. Branch on-hand is always read from batches directly.
 */
@Service
@RequiredArgsConstructor
public class StockProjectionService {

    private static final int QTY_SCALE = 4;

    private final InventoryBatchRepository inventoryBatchRepository;
    private final ItemRepository itemRepository;

    public record Result(int itemsChecked, int itemsDrifted, BigDecimal absoluteDrift) {
    }

    /** Rebuild one item and return its authoritative business-wide batch quantity. */
    @Transactional
    public BigDecimal reconcileItem(Item item, String businessId) {
        BigDecimal expected = nz(inventoryBatchRepository
                .sumQuantityRemainingForItemForBusiness(
                        businessId, InventoryConstants.BATCH_STATUS_ACTIVE, item.getId()));
        reconcile(item, businessId, expected);
        return expected.setScale(QTY_SCALE, RoundingMode.HALF_UP);
    }

    /** Rebuild every non-deleted item of one business. Returns the measured drift. */
    @Transactional
    public Result reconcileBusiness(String businessId) {
        List<Item> items = itemRepository.findByBusinessIdAndDeletedAtIsNull(businessId);
        Map<String, BigDecimal> sums = new HashMap<>();
        for (Object[] row : inventoryBatchRepository.sumQuantityRemainingByItemForBusiness(
                businessId, InventoryConstants.BATCH_STATUS_ACTIVE)) {
            sums.put((String) row[0], decimal(row[1]));
        }

        int drifted = 0;
        BigDecimal absoluteDrift = BigDecimal.ZERO;
        for (Item item : items) {
            BigDecimal expected = sums.getOrDefault(item.getId(), BigDecimal.ZERO);
            BigDecimal before = nz(item.getCurrentStock());
            if (reconcile(item, businessId, expected)) {
                drifted++;
                absoluteDrift = absoluteDrift.add(before.subtract(expected).abs());
            }
        }
        return new Result(items.size(), drifted, absoluteDrift.setScale(QTY_SCALE, RoundingMode.HALF_UP));
    }

    private boolean reconcile(Item item, String businessId, BigDecimal expected) {
        BigDecimal before = nz(item.getCurrentStock());
        BigDecimal target = expected.setScale(QTY_SCALE, RoundingMode.HALF_UP);
        boolean drift = before.setScale(QTY_SCALE, RoundingMode.HALF_UP).compareTo(target) != 0;
        if (!businessId.equals(item.getBusinessId())) {
            throw new IllegalArgumentException("Item does not belong to the projection business");
        }
        item.setCurrentStock(target);
        item.setStockReconciledAt(Instant.now());
        itemRepository.save(item);
        return drift;
    }

    private static BigDecimal nz(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }

    private static BigDecimal decimal(Object value) {
        return value instanceof BigDecimal bd ? bd : new BigDecimal(String.valueOf(value));
    }
}
