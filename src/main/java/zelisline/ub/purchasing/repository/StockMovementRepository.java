package zelisline.ub.purchasing.repository;

import java.time.Instant;
import java.util.Collection;
import java.util.List;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import zelisline.ub.purchasing.domain.StockMovement;

public interface StockMovementRepository extends JpaRepository<StockMovement, String> {

    List<StockMovement> findByBusinessIdAndReferenceTypeAndReferenceId(
            String businessId,
            String referenceType,
            String referenceId
    );

    /**
     * Movements created after the till's cursor, in a stable
     * {@code (createdAt, id)} order, for the desktop stock-movement replay.
     * The {@code (createdAt, id)} tuple keeps paging exact when many movements
     * share a timestamp.
     */
    @Query("""
            SELECT m FROM StockMovement m
             WHERE m.businessId = :businessId
               AND (m.createdAt > :since
                    OR (m.createdAt = :since AND m.id > :sinceId))
             ORDER BY m.createdAt ASC, m.id ASC
            """)
    List<StockMovement> findForDesktopSync(
            @Param("businessId") String businessId,
            @Param("since") Instant since,
            @Param("sinceId") String sinceId,
            Pageable pageable
    );

    /**
     * Standalone local stock actions (adjustments, stock-takes, wastage) that
     * happened after the last one-time stock reconcile and have not been sent
     * to the online shop. Movements covered by the sales, supplies or transfer
     * streams are excluded by reference type so the cloud never counts twice.
     */
    @Query("""
            SELECT m FROM StockMovement m
             WHERE m.businessId = :businessId
               AND m.cloudSyncedAt IS NULL
               AND m.createdAt > :after
               AND m.referenceType IN :referenceTypes
               AND (m.notes IS NULL OR m.notes <> 'From cloud (desktop sync)')
             ORDER BY m.createdAt ASC, m.id ASC
            """)
    List<StockMovement> findDesktopStockPushCandidates(
            @Param("businessId") String businessId,
            @Param("after") Instant after,
            @Param("referenceTypes") Collection<String> referenceTypes,
            Pageable pageable
    );

    List<StockMovement> findByBatchIdAndMovementType(String batchId, String movementType);

    /**
     * Batch-less outflows ({@code batch_id IS NULL}) grouped by item/branch — stock that left
     * without ever reducing a batch. Used by the oversell-deficit backfill to rebuild the on-hand
     * those movements failed to decrement. Desktop till-sync sales are excluded: their batches live
     * only on the till, so the cloud ledger never held them. Pass {@code businessId = null} for all.
     */
    @Query("""
            SELECT m.businessId, m.branchId, m.itemId,
                   COALESCE(SUM(m.quantityDelta), 0),
                   COALESCE(MAX(m.unitCost), 0)
              FROM StockMovement m
             WHERE (:businessId IS NULL OR m.businessId = :businessId)
               AND m.batchId IS NULL
               AND m.movementType = :movementType
               AND m.quantityDelta < 0
               AND (m.notes IS NULL OR m.notes NOT LIKE 'Till sale (desktop sync)%')
             GROUP BY m.businessId, m.branchId, m.itemId
            HAVING COALESCE(SUM(m.quantityDelta), 0) < 0
            """)
    List<Object[]> findBatchlessOutflowsByItemBranch(
            @Param("businessId") String businessId,
            @Param("movementType") String movementType
    );

    /**
     * How much stock left (or came back) per item over a window at one branch, grouped by
     * {@code (itemId, movementType, referenceType)} — the raw material of the bar usage report
     * (ADR 0024). {@code quantityDelta} is signed: a pour or sale is negative, a void or refund
     * positive. The caller classifies the buckets: pours are {@code referenceType} {@code sale_recipe}
     * / {@code sale_recipe_void}; direct sales are {@code sale} / {@code sale_void} / {@code sale_refund};
     * waste is {@code movementType = 'wastage'} (both cooked-line and standalone, which do not share a
     * reference type). Scoped by {@code businessId}; {@code [from, to)} is half-open.
     */
    @Query("""
            SELECT m.itemId, m.movementType, m.referenceType, COALESCE(SUM(m.quantityDelta), 0)
              FROM StockMovement m
             WHERE m.businessId = :businessId
               AND m.branchId = :branchId
               AND m.createdAt >= :from
               AND m.createdAt < :to
               AND m.itemId IN :itemIds
             GROUP BY m.itemId, m.movementType, m.referenceType
            """)
    List<Object[]> sumDeltaByItemMovementAndReference(
            @Param("businessId") String businessId,
            @Param("branchId") String branchId,
            @Param("from") Instant from,
            @Param("to") Instant to,
            @Param("itemIds") Collection<String> itemIds
    );

    /**
     * What was written off as waste at a branch over a window, per item and reason: the quantity
     * (negative) and its cost (negative). For the pantry's losses (ADR 0026). {@code [from, to)}.
     */
    @Query("""
            SELECT m.itemId, m.wastageReason, COALESCE(SUM(m.quantityDelta), 0),
                   COALESCE(SUM(m.quantityDelta * COALESCE(m.unitCost, 0)), 0)
              FROM StockMovement m
             WHERE m.businessId = :businessId
               AND m.branchId = :branchId
               AND m.movementType = 'wastage'
               AND m.createdAt >= :from
               AND m.createdAt < :to
             GROUP BY m.itemId, m.wastageReason
            """)
    List<Object[]> sumWastageByItemAndReason(
            @Param("businessId") String businessId,
            @Param("branchId") String branchId,
            @Param("from") Instant from,
            @Param("to") Instant to
    );

    List<StockMovement> findByBatchId(String batchId);

    List<StockMovement> findByBusinessIdAndItemIdOrderByCreatedAtDesc(
            String businessId,
            String itemId,
            Pageable pageable
    );

    @Query("""
            SELECT m FROM StockMovement m
             WHERE m.businessId = :businessId
               AND m.itemId = :itemId
               AND m.movementType IN :types
               AND (:branchId IS NULL OR m.branchId = :branchId)
             ORDER BY m.createdAt DESC
            """)
    List<StockMovement> findInboundForItem(
            @Param("businessId") String businessId,
            @Param("itemId") String itemId,
            @Param("branchId") String branchId,
            @Param("types") Collection<String> types,
            Pageable pageable
    );
}
