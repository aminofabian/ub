package zelisline.ub.inventory.repository;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import zelisline.ub.inventory.domain.OrderPadItem;

public interface OrderPadItemRepository extends JpaRepository<OrderPadItem, String> {

    Optional<OrderPadItem> findByIdAndBusinessId(String id, String businessId);

    Optional<OrderPadItem> findByIdAndBusinessIdAndDeletedAtIsNull(String id, String businessId);

    @Query("""
            select o from OrderPadItem o
            where o.businessId = :businessId
              and o.branchId = :branchId
              and o.deletedAt is null
              and (:ordered is null or o.ordered = :ordered)
            order by o.ordered asc, o.createdAt desc
            """)
    List<OrderPadItem> findForBranch(
            @Param("businessId") String businessId,
            @Param("branchId") String branchId,
            @Param("ordered") Boolean ordered
    );

    /**
     * Cloud → till order-pad pull. Includes tombstones, so a deletion reaches
     * the other side. The {@code (updatedAt, id)} tuple keeps paging exact.
     */
    @Query("""
            select o from OrderPadItem o
            where o.businessId = :businessId
              and (o.updatedAt > :since
                   or (o.updatedAt = :since and o.id > :sinceId))
            order by o.updatedAt asc, o.id asc
            """)
    List<OrderPadItem> findForDesktopSync(
            @Param("businessId") String businessId,
            @Param("since") java.time.Instant since,
            @Param("sinceId") String sinceId,
            Pageable pageable
    );

    /** Till → cloud order-pad push: local creates, edits and tombstones not yet adopted. */
    @Query("""
            select o from OrderPadItem o
            where o.businessId = :businessId
              and o.cloudSyncedAt is null
            order by o.updatedAt asc, o.id asc
            """)
    List<OrderPadItem> findUnsyncedForDesktop(
            @Param("businessId") String businessId,
            Pageable pageable
    );

    /**
     * Unticked (not yet ordered) order-pad qty per item at a branch. Only rows with an
     * {@code item_id} count — free-text lines have no item to feed the restock engine.
     */
    interface OpenPadQtyRow {
        String getItemId();

        BigDecimal getQty();
    }

    @Query("""
            select o.itemId as itemId, coalesce(sum(o.quantity), 0) as qty
              from OrderPadItem o
             where o.businessId = :businessId
               and o.branchId = :branchId
               and o.deletedAt is null
               and o.ordered = false
               and o.itemId is not null
             group by o.itemId
            """)
    List<OpenPadQtyRow> sumOpenPadQtyByItem(
            @Param("businessId") String businessId,
            @Param("branchId") String branchId
    );
}
