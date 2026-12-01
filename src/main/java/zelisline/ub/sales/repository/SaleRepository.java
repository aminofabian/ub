package zelisline.ub.sales.repository;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import jakarta.persistence.LockModeType;
import zelisline.ub.sales.domain.Sale;

public interface SaleRepository extends JpaRepository<Sale, String> {

    Optional<Sale> findByBusinessIdAndIdempotencyKey(String businessId, String idempotencyKey);

    Optional<Sale> findByIdAndBusinessId(String id, String businessId);

    List<Sale> findByBusinessIdAndCustomerIdOrderBySoldAtDesc(String businessId, String customerId);

    List<Sale> findByBusinessIdAndCustomerIdOrderBySoldAtDesc(
            String businessId, String customerId, org.springframework.data.domain.Pageable pageable);

    List<Sale> findByBusinessIdAndSoldByOrderBySoldAtDesc(String businessId, String soldBy);

    List<Sale> findByShiftIdAndStatus(String shiftId, String status);

    List<Sale> findByBusinessIdAndShiftId(String businessId, String shiftId);

    /** Sales the desktop till has not yet uploaded to the cloud (realtime sync). */
    List<Sale> findByBusinessIdAndCloudSyncedAtIsNullOrderBySoldAtAsc(String businessId);

    /** Unsynced sales still left in a shift (used to decide when to stamp the shift). */
    long countByShiftIdAndCloudSyncedAtIsNull(String shiftId);

    /** Desktop till: sales not yet uploaded to the online shop (sync status pill). */
    long countByBusinessIdAndCloudSyncedAtIsNull(String businessId);

    /** Cloud-side incremental pull for the desktop: sales at/after the cursor. */
    List<Sale> findByBusinessIdAndSoldAtGreaterThanEqualOrderBySoldAtAsc(
            String businessId,
            java.time.Instant soldAt,
            org.springframework.data.domain.Pageable pageable);

    /**
     * Till and cloud allocate receipt numbers independently (MAX+1), so a
     * mirrored cloud sale can collide with a local one — checked before insert
     * to avoid tripping {@code uq_sales_business_receipt_no}.
     */
    boolean existsByBusinessIdAndReceiptNo(String businessId, Long receiptNo);

    /** Unique per business ({@code uq_sales_business_receipt_no}). */
    Optional<Sale> findByBusinessIdAndReceiptNo(String businessId, Long receiptNo);

    @Query(
            value = """
                    SELECT COUNT(*),
                           COALESCE(SUM(s.grand_total), 0)
                      FROM sales s
                     WHERE s.business_id = :businessId
                       AND s.status = 'completed'
                       AND s.voided_at IS NULL
                       AND s.sold_at >= :since
                       AND s.sold_at < :until
                    """,
            nativeQuery = true
    )
    List<Object[]> aggregateSalesBetween(
            @Param("businessId") String businessId,
            @Param("since") java.time.Instant since,
            @Param("until") java.time.Instant until
    );

    @Query(
            value = """
                    SELECT COUNT(*),
                           COALESCE(SUM(s.grand_total), 0)
                      FROM sales s
                     WHERE s.business_id = :businessId
                       AND s.status = 'completed'
                       AND s.voided_at IS NULL
                    """,
            nativeQuery = true
    )
    List<Object[]> aggregateSalesAllTime(@Param("businessId") String businessId);

    @Query(
            value = """
                    SELECT COALESCE(SUM(si.quantity), 0)
                      FROM sale_items si
                      INNER JOIN sales s ON s.id = si.sale_id
                     WHERE s.business_id = :businessId
                       AND s.status = 'completed'
                       AND s.voided_at IS NULL
                       AND si.line_kind = 'ITEM'
                       AND si.item_id IS NOT NULL
                       AND s.sold_at >= :since
                       AND s.sold_at < :until
                    """,
            nativeQuery = true
    )
    java.math.BigDecimal unitsSoldBetween(
            @Param("businessId") String businessId,
            @Param("since") java.time.Instant since,
            @Param("until") java.time.Instant until
    );

    @Query(
            value = """
                    SELECT COALESCE(SUM(si.quantity), 0)
                      FROM sale_items si
                      INNER JOIN sales s ON s.id = si.sale_id
                     WHERE s.business_id = :businessId
                       AND s.status = 'completed'
                       AND s.voided_at IS NULL
                       AND si.line_kind = 'ITEM'
                       AND si.item_id IS NOT NULL
                    """,
            nativeQuery = true
    )
    java.math.BigDecimal unitsSoldAllTime(@Param("businessId") String businessId);

    @Query(
            value = """
                    SELECT MAX(s.sold_at)
                      FROM sales s
                     WHERE s.business_id = :businessId
                       AND s.status = 'completed'
                       AND s.voided_at IS NULL
                    """,
            nativeQuery = true
    )
    java.time.Instant findLastSaleAt(@Param("businessId") String businessId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from Sale s where s.id = :id and s.businessId = :businessId")
    Optional<Sale> findByIdAndBusinessIdForUpdate(@Param("id") String id, @Param("businessId") String businessId);

    /**
     * Current highest receipt number for the business (empty when none yet).
     *
     * <p>Locks the max row (and the trailing gap on the
     * {@code (business_id, receipt_no)} index) so concurrent sales for the same
     * business serialize instead of colliding; the unique index is the backstop.
     * Callers add 1 for the next number. A plain (non-aggregate) {@code FOR UPDATE}
     * select is used because MySQL/MariaDB (and H2's MySQL mode) reject
     * {@code FOR UPDATE} on grouped/aggregate queries, and Hibernate 7 forbids
     * {@code @Lock} on native queries.
     */
    @Query(
            value = "SELECT receipt_no FROM sales WHERE business_id = :businessId"
                    + " ORDER BY receipt_no DESC LIMIT 1 FOR UPDATE",
            nativeQuery = true
    )
    Optional<Long> nextReceiptNo(@Param("businessId") String businessId);

    /** Read-only latest receipt number (no row lock). Prefer {@link #nextReceiptNo} when allocating. */
    @Query(
            value = "SELECT receipt_no FROM sales WHERE business_id = :businessId"
                    + " ORDER BY receipt_no DESC LIMIT 1",
            nativeQuery = true
    )
    Optional<Long> findLatestReceiptNo(@Param("businessId") String businessId);

    @Query("""
            select coalesce(sum(s.grandTotal), 0)
              from Sale s
             where s.businessId = :businessId
               and s.status = 'completed'
               and s.voidedAt is null
               and s.soldAt >= :from
               and s.soldAt < :to
            """)
    java.math.BigDecimal sumCompletedBetween(
            @Param("businessId") String businessId,
            @Param("from") java.time.Instant from,
            @Param("to") java.time.Instant to);

    boolean existsByBusinessId(String businessId);

    boolean existsByBusinessIdAndStatusAndVoidedAtIsNull(String businessId, String status);

    @Query("""
            select s.customerId,
                   count(s),
                   coalesce(sum(s.grandTotal), 0),
                   min(s.soldAt),
                   max(s.soldAt)
              from Sale s
             where s.businessId = :businessId
               and s.customerId is not null
               and s.status = 'completed'
               and s.voidedAt is null
             group by s.customerId
            """)
    List<Object[]> aggregatePurchaseStatsByCustomer(@Param("businessId") String businessId);

    @Query("""
            select distinct s.customerId
              from Sale s
             where s.businessId = :businessId
               and s.status = 'completed'
               and s.voidedAt is null
               and s.customerId is not null
               and s.soldAt >= :from
               and s.soldAt < :to
            """)
    List<String> customerIdsWithSaleBetween(
            @Param("businessId") String businessId,
            @Param("from") java.time.Instant from,
            @Param("to") java.time.Instant to
    );

    @Query("""
            select distinct s.customerId
              from Sale s
             where s.businessId = :businessId
               and s.branchId = :branchId
               and s.status = 'completed'
               and s.voidedAt is null
               and s.customerId is not null
            """)
    List<String> customerIdsWithSaleAtBranch(
            @Param("businessId") String businessId,
            @Param("branchId") String branchId
    );

    /** What a shift's sales came to: see {@link #sumTakingsByShift}. */
    interface ShiftTakings {
        String getShiftId();

        long getSaleCount();

        java.math.BigDecimal getTakings();
    }

    /**
     * Takings per shift: the sales rung up in each shift, less what was refunded on them, tips
     * left out (they are not revenue). Voided sales do not count. A refund is counted against
     * the shift that made the sale, wherever it was given back; refunds are not tied to a shift.
     */
    @Query("""
            select s.shiftId as shiftId,
                   count(s) as saleCount,
                   coalesce(sum(s.grandTotal - s.refundedTotal), 0) as takings
              from Sale s
             where s.businessId = :businessId
               and s.shiftId in :shiftIds
               and s.status in :statuses
               and s.voidedAt is null
             group by s.shiftId
            """)
    List<ShiftTakings> sumTakingsByShift(
            @Param("businessId") String businessId,
            @Param("shiftIds") java.util.Collection<String> shiftIds,
            @Param("statuses") java.util.Collection<String> statuses
    );
}
