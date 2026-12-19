package zelisline.ub.purchasing.repository;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import jakarta.persistence.LockModeType;
import zelisline.ub.purchasing.domain.InventoryBatch;

public interface InventoryBatchRepository extends JpaRepository<InventoryBatch, String> {

    Optional<InventoryBatch> findByIdAndBusinessId(String id, String businessId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select b from InventoryBatch b
             where b.id = :id and b.businessId = :businessId
            """)
    Optional<InventoryBatch> findByIdAndBusinessIdForUpdate(
            @Param("id") String id,
            @Param("businessId") String businessId
    );

    @Query("""
            select b from InventoryBatch b
             where b.businessId = :businessId
               and b.itemId = :itemId
               and b.branchId = :branchId
               and b.status = :status
               and b.quantityRemaining > :minRemaining
               and (b.supplyBatchId is null or b.supplyBatchId not in (
                   select sb.id from zelisline.ub.inventory.domain.SupplyBatch sb where sb.status = 'closed'
               ))
             order by b.id asc
            """)
    List<InventoryBatch> findActiveBatchesForPreview(
            @Param("businessId") String businessId,
            @Param("itemId") String itemId,
            @Param("branchId") String branchId,
            @Param("status") String status,
            @Param("minRemaining") BigDecimal minRemaining
    );

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select b from InventoryBatch b
             where b.businessId = :businessId
               and b.itemId = :itemId
               and b.branchId = :branchId
               and b.status = :status
               and b.quantityRemaining > :minRemaining
               and (b.supplyBatchId is null or b.supplyBatchId not in (
                   select sb.id from zelisline.ub.inventory.domain.SupplyBatch sb where sb.status = 'closed'
               ))
             order by b.id asc
            """)
    List<InventoryBatch> lockActiveBatchesForPick(
            @Param("businessId") String businessId,
            @Param("itemId") String itemId,
            @Param("branchId") String branchId,
            @Param("status") String status,
            @Param("minRemaining") BigDecimal minRemaining
    );

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select b from InventoryBatch b
             where b.businessId = :businessId
               and b.branchId = :branchId
               and b.status = :status
               and b.itemId in :itemIds
               and b.quantityRemaining > :minRemaining
               and (b.supplyBatchId is null or b.supplyBatchId not in (
                   select sb.id from zelisline.ub.inventory.domain.SupplyBatch sb where sb.status = 'closed'
               ))
             order by b.itemId asc, b.id asc
            """)
    List<InventoryBatch> lockActiveBatchesForPickForItems(
            @Param("businessId") String businessId,
            @Param("branchId") String branchId,
            @Param("status") String status,
            @Param("itemIds") Collection<String> itemIds,
            @Param("minRemaining") BigDecimal minRemaining
    );

    /**
     * Locks all on-hand active batches for physical stock-take write-downs.
     * Unlike sale picks, closed supply batches and expired lots are included —
     * the count reflects what is physically present, not what is sellable.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select b from InventoryBatch b
             where b.businessId = :businessId
               and b.itemId = :itemId
               and b.branchId = :branchId
               and b.status = :status
               and b.quantityRemaining > :minRemaining
             order by b.id asc
            """)
    List<InventoryBatch> lockActiveBatchesForPhysicalAdjustment(
            @Param("businessId") String businessId,
            @Param("itemId") String itemId,
            @Param("branchId") String branchId,
            @Param("status") String status,
            @Param("minRemaining") BigDecimal minRemaining
    );

    /** Every active batch an item holds across all branches — stranded-stock fold repair. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select b from InventoryBatch b
             where b.businessId = :businessId
               and b.itemId = :itemId
               and b.status = :status
               and b.quantityRemaining > :minRemaining
             order by b.branchId asc, b.id asc
            """)
    List<InventoryBatch> lockActiveBatchesForItemAllBranches(
            @Param("businessId") String businessId,
            @Param("itemId") String itemId,
            @Param("status") String status,
            @Param("minRemaining") BigDecimal minRemaining
    );

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select b from InventoryBatch b
             where b.businessId = :businessId
               and b.branchId = :branchId
               and b.status = :status
               and b.itemId in :itemIds
               and b.quantityRemaining > :minRemaining
             order by b.itemId asc, b.id asc
            """)
    List<InventoryBatch> lockActiveBatchesForPhysicalAdjustmentForItems(
            @Param("businessId") String businessId,
            @Param("branchId") String branchId,
            @Param("status") String status,
            @Param("itemIds") Collection<String> itemIds,
            @Param("minRemaining") BigDecimal minRemaining
    );

    @Query("""
            select b from InventoryBatch b
             where b.businessId = :businessId
               and b.branchId = :branchId
               and b.status = :status
               and b.itemId in :itemIds
               and b.quantityRemaining > :minRemaining
               and (b.expiryDate is null or b.expiryDate >= current_date)
             order by b.itemId asc, b.id asc
            """)
    List<InventoryBatch> findActiveBatchesForItems(
            @Param("businessId") String businessId,
            @Param("branchId") String branchId,
            @Param("status") String status,
            @Param("itemIds") List<String> itemIds,
            @Param("minRemaining") BigDecimal minRemaining
    );

    @Query("""
            select b.itemId, coalesce(sum(b.quantityRemaining), 0)
             from InventoryBatch b
             where b.businessId = :businessId
               and b.branchId = :branchId
               and b.status = :status
               and (b.expiryDate is null or b.expiryDate >= current_date)
             group by b.itemId
            """)
    List<Object[]> sumQuantityRemainingByItemAtBranch(
            @Param("businessId") String businessId,
            @Param("branchId") String branchId,
            @Param("status") String status
    );

    /**
     * Physical on-hand by item (includes expired lots). Used for stock-take snapshots
     * and approve-time reconcile so counts match what write-downs can actually move.
     */
    @Query("""
            select b.itemId, coalesce(sum(b.quantityRemaining), 0)
             from InventoryBatch b
             where b.businessId = :businessId
               and b.branchId = :branchId
               and b.status = :status
               and b.quantityRemaining > 0
             group by b.itemId
            """)
    List<Object[]> sumQuantityRemainingPhysicalByItemAtBranch(
            @Param("businessId") String businessId,
            @Param("branchId") String branchId,
            @Param("status") String status
    );

    /**
     * Physical on-hand qty and extension value (qty × unit cost) per item at a branch.
     * Used for CSV opening-stock export (weighted-average unit cost = value / qty).
     */
    @Query("""
            select b.itemId,
                   coalesce(sum(b.quantityRemaining), 0),
                   coalesce(sum(b.quantityRemaining * b.unitCost), 0)
             from InventoryBatch b
             where b.businessId = :businessId
               and b.branchId = :branchId
               and b.status = :status
               and b.quantityRemaining > 0
             group by b.itemId
            """)
    List<Object[]> sumQtyAndExtensionByItemAtBranch(
            @Param("businessId") String businessId,
            @Param("branchId") String branchId,
            @Param("status") String status
    );

    @Query("""
            select b.itemId, coalesce(sum(b.quantityRemaining), 0)
             from InventoryBatch b
             where b.businessId = :businessId
               and b.branchId = :branchId
               and b.status = :status
               and b.itemId in :itemIds
               and (b.supplyBatchId is null or b.supplyBatchId not in (
                   select sb.id from zelisline.ub.inventory.domain.SupplyBatch sb where sb.status = 'closed'
               ))
             group by b.itemId
            """)
    List<Object[]> sumQuantityRemainingForItemsAtBranch(
            @Param("businessId") String businessId,
            @Param("branchId") String branchId,
            @Param("status") String status,
            @Param("itemIds") Collection<String> itemIds
    );

    /**
     * Business-wide active-batch quantity per item. This is the canonical sum behind
     * {@code items.current_stock}; it intentionally spans all branches.
     */
    @Query("""
            select b.itemId, coalesce(sum(b.quantityRemaining), 0)
             from InventoryBatch b
             where b.businessId = :businessId
               and b.status = :status
               and (b.supplyBatchId is null or b.supplyBatchId not in (
                   select sb.id from zelisline.ub.inventory.domain.SupplyBatch sb where sb.status = 'closed'
               ))
             group by b.itemId
            """)
    List<Object[]> sumQuantityRemainingByItemForBusiness(
            @Param("businessId") String businessId,
            @Param("status") String status
    );

    @Query("""
            select coalesce(sum(b.quantityRemaining), 0)
             from InventoryBatch b
             where b.businessId = :businessId
               and b.status = :status
               and b.itemId = :itemId
               and (b.supplyBatchId is null or b.supplyBatchId not in (
                   select sb.id from zelisline.ub.inventory.domain.SupplyBatch sb where sb.status = 'closed'
               ))
            """)
    BigDecimal sumQuantityRemainingForItemForBusiness(
            @Param("businessId") String businessId,
            @Param("status") String status,
            @Param("itemId") String itemId
    );

    /** Earliest active batch expiry per item at a branch — the store room's use-first hint. */
    @Query("""
            select b.itemId, min(b.expiryDate)
             from InventoryBatch b
             where b.businessId = :businessId
               and b.branchId = :branchId
               and b.status = :status
               and b.quantityRemaining > 0
               and b.itemId in :itemIds
               and b.expiryDate is not null
             group by b.itemId
            """)
    List<Object[]> earliestExpiryForItemsAtBranch(
            @Param("businessId") String businessId,
            @Param("branchId") String branchId,
            @Param("status") String status,
            @Param("itemIds") Collection<String> itemIds
    );

    /**
     * Usable on-hand for the restock engine: batches expiring before {@code usableFrom}
     * (run date + cover window) don't count — stock that will spoil before it sells is
     * not usable for the reorder decision. Batches with no expiry always count.
     */
    @Query("""
            select b.itemId, coalesce(sum(b.quantityRemaining), 0)
             from InventoryBatch b
             where b.businessId = :businessId
               and b.branchId = :branchId
               and b.status = :status
               and b.itemId in :itemIds
               and (b.expiryDate is null or b.expiryDate >= :usableFrom)
             group by b.itemId
            """)
    List<Object[]> sumUsableQuantityRemainingForItemsAtBranch(
            @Param("businessId") String businessId,
            @Param("branchId") String branchId,
            @Param("status") String status,
            @Param("itemIds") Collection<String> itemIds,
            @Param("usableFrom") LocalDate usableFrom
    );

    @Query("""
            select b.branchId, sum(b.quantityRemaining * b.unitCost)
             from InventoryBatch b, Item i
             where b.businessId = :businessId
               and i.id = b.itemId
               and i.businessId = :businessId
               and i.deletedAt is null
               and b.status = :status
               and b.quantityRemaining > 0
               and (:branchId is null or b.branchId = :branchId)
               and (:itemTypeId is null or i.itemTypeId = :itemTypeId)
             group by b.branchId
             order by b.branchId asc
            """)
    List<Object[]> sumExtensionValueByBranch(
            @Param("businessId") String businessId,
            @Param("status") String status,
            @Param("branchId") String branchId,
            @Param("itemTypeId") String itemTypeId
    );

    @Query("""
            select coalesce(sum(b.quantityRemaining * b.unitCost), 0)
             from InventoryBatch b, Item i
             where b.businessId = :businessId
               and i.id = b.itemId
               and i.businessId = :businessId
               and i.deletedAt is null
               and b.status = :status
               and b.quantityRemaining > 0
               and (:branchId is null or b.branchId = :branchId)
               and (:itemTypeId is null or i.itemTypeId = :itemTypeId)
            """)
    BigDecimal sumTotalExtensionValue(
            @Param("businessId") String businessId,
            @Param("status") String status,
            @Param("branchId") String branchId,
            @Param("itemTypeId") String itemTypeId
    );

    @Query("""
            select b from InventoryBatch b, Item i
             where b.businessId = :businessId
               and i.id = b.itemId
               and i.businessId = :businessId
               and i.deletedAt is null
               and b.status = 'active'
               and b.quantityRemaining > 0
               and b.expiryDate is not null
               and b.expiryDate <= :until
               and (:branchId is null or b.branchId = :branchId)
               and (:itemTypeId is null or i.itemTypeId = :itemTypeId)
             order by b.expiryDate asc, b.id asc
            """)
    List<InventoryBatch> findExpiringOnOrBefore(
            @Param("businessId") String businessId,
            @Param("branchId") String branchId,
            @Param("itemTypeId") String itemTypeId,
            @Param("until") LocalDate until
    );

    /**
     * Stock at a branch whose batch expires within a window, per item: how much, and the first date.
     * For the pantry's use-first list (ADR 0026). Scoped by business and branch.
     */
    @Query("""
            select b.itemId, coalesce(sum(b.quantityRemaining), 0), min(b.expiryDate)
              from InventoryBatch b
             where b.businessId = :businessId
               and b.branchId = :branchId
               and b.status = 'active'
               and b.quantityRemaining > 0
               and b.itemId in :itemIds
               and b.expiryDate is not null
               and b.expiryDate >= :fromDay
               and b.expiryDate <= :untilDay
             group by b.itemId
            """)
    List<Object[]> sumExpiringForItemsAtBranch(
            @Param("businessId") String businessId,
            @Param("branchId") String branchId,
            @Param("itemIds") Collection<String> itemIds,
            @Param("fromDay") LocalDate fromDay,
            @Param("untilDay") LocalDate untilDay
    );

    /**
     * For each of these items, the newest batch bought from a supplier at a branch since a time:
     * one row an item (more only when two deliveries share the same instant).
     */
    @Query("""
            select b from InventoryBatch b
             where b.businessId = :businessId
               and b.branchId = :branchId
               and b.itemId in :itemIds
               and b.supplierId is not null
               and b.receivedAt = (
                    select max(n.receivedAt) from InventoryBatch n
                     where n.businessId = :businessId
                       and n.branchId = :branchId
                       and n.itemId = b.itemId
                       and n.supplierId is not null
                       and n.receivedAt >= :since)
            """)
    List<InventoryBatch> findNewestPurchaseForItemsAtBranchSince(
            @Param("businessId") String businessId,
            @Param("branchId") String branchId,
            @Param("itemIds") Collection<String> itemIds,
            @Param("since") java.time.Instant since
    );

    /**
     * The latest purchase receipt of each item at one branch, looking only at
     * the stock batch sources created by buying stock (not opening balances,
     * transfers, refunds or stock-count gains). Row: {@code [itemId, receivedAt]}.
     */
    @Query("""
            select b.itemId, max(b.receivedAt)
              from InventoryBatch b
             where b.businessId = :businessId
               and b.branchId = :branchId
               and b.itemId in :itemIds
               and b.sourceType in :purchaseSources
             group by b.itemId
            """)
    List<Object[]> findLastPurchaseAtByItemAtBranch(
            @Param("businessId") String businessId,
            @Param("branchId") String branchId,
            @Param("itemIds") Collection<String> itemIds,
            @Param("purchaseSources") Collection<String> purchaseSources
    );

    List<InventoryBatch> findBySupplyBatchId(String supplyBatchId);

    List<InventoryBatch> findBySupplyBatchIdIn(Collection<String> supplyBatchIds);

    List<InventoryBatch> findBySupplyBatchIdAndStatus(String supplyBatchId, String status);

    List<InventoryBatch> findBySupplyBatchIdAndStatusAndQuantityRemainingGreaterThan(
            String supplyBatchId, String status, BigDecimal minRemaining);

    /** Phase 9: find batches created by a transfer line, filtered by status (e.g. in_transit). */
    List<InventoryBatch> findBySourceTypeAndSourceIdAndStatus(
            String sourceType, String sourceId, String status);

    List<InventoryBatch> findBySourceTypeAndSourceId(String sourceType, String sourceId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select b from InventoryBatch b
             where b.businessId = :businessId
               and b.itemId = :itemId
               and b.branchId = :branchId
               and b.status = :status
               and b.quantityRemaining > :minRemaining
               and (b.expiryDate is null or b.expiryDate >= :today)
               and (b.supplyBatchId is null or b.supplyBatchId not in (
                   select sb.id from zelisline.ub.inventory.domain.SupplyBatch sb where sb.status = 'closed'
               ))
             order by b.id asc
            """)
    List<InventoryBatch> lockActiveNonExpiredBatchesForPick(
            @Param("businessId") String businessId,
            @Param("itemId") String itemId,
            @Param("branchId") String branchId,
            @Param("status") String status,
            @Param("minRemaining") BigDecimal minRemaining,
            @Param("today") LocalDate today
    );

    /**
     * Active, on-hand batches for an item (optionally scoped to one branch) — used by the
     * cost-audit tool to rewrite a corrected unit cost across current stock layers.
     */
    @Query("""
            select b from InventoryBatch b
             where b.businessId = :businessId
               and b.itemId = :itemId
               and b.status = 'active'
               and b.quantityRemaining > 0
               and (:branchId is null or b.branchId = :branchId)
             order by b.branchId asc, b.id asc
            """)
    List<InventoryBatch> findActiveBatchesForCostRewrite(
            @Param("businessId") String businessId,
            @Param("itemId") String itemId,
            @Param("branchId") String branchId
    );

    /**
     * Active, on-hand batches for a batch of items (optionally scoped to one branch) — used by
     * the bulk "sync stock cost to buying price" action. Same membership as the valuation query
     * so the preview's valueBefore/valueAfter line up with the Stock value tile.
     */
    @Query("""
            select b from InventoryBatch b
             where b.businessId = :businessId
               and b.itemId in :itemIds
               and b.status = 'active'
               and b.quantityRemaining > 0
               and (:branchId is null or b.branchId = :branchId)
             order by b.itemId asc, b.id asc
            """)
    List<InventoryBatch> findActiveOnHandBatchesForCostSync(
            @Param("businessId") String businessId,
            @Param("itemIds") Collection<String> itemIds,
            @Param("branchId") String branchId
    );

    Optional<InventoryBatch> findFirstByBusinessIdAndItemIdAndBranchIdAndStatusOrderByReceivedAtDescIdDesc(
            String businessId,
            String itemId,
            String branchId,
            String status
    );

    /** Most recent batch for COGS reference when overselling (includes fully depleted lines). */
    Optional<InventoryBatch> findFirstByBusinessIdAndItemIdAndBranchIdAndStatusInOrderByReceivedAtDescIdDesc(
            String businessId,
            String itemId,
            String branchId,
            List<String> statuses
    );

    /**
     * The single synthetic batch that carries an item/branch's oversold (negative) on-hand.
     * Reused across oversells so one deficit per item/branch accumulates and later receipts net it.
     */
    Optional<InventoryBatch> findFirstByBusinessIdAndItemIdAndBranchIdAndSourceType(
            String businessId,
            String itemId,
            String branchId,
            String sourceType
    );

    boolean existsByBusinessIdAndItemIdAndBranchId(String businessId, String itemId, String branchId);

    boolean existsByBusinessIdAndItemIdAndBranchIdAndSourceTypeAndSourceId(
            String businessId,
            String itemId,
            String branchId,
            String sourceType,
            String sourceId
    );

    boolean existsByBusinessIdAndQuantityRemainingGreaterThan(String businessId, BigDecimal quantityRemaining);
}
