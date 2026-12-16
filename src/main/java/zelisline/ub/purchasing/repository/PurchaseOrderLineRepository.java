package zelisline.ub.purchasing.repository;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import zelisline.ub.purchasing.domain.PurchaseOrderLine;

public interface PurchaseOrderLineRepository extends JpaRepository<PurchaseOrderLine, String> {

    List<PurchaseOrderLine> findByPurchaseOrderIdOrderBySortOrderAscIdAsc(String purchaseOrderId);

    List<PurchaseOrderLine> findByPurchaseOrderIdIn(java.util.Collection<String> purchaseOrderIds);

    @Query("select coalesce(max(l.sortOrder), -1) from PurchaseOrderLine l where l.purchaseOrderId = :poId")
    int maxSortOrder(@Param("poId") String purchaseOrderId);

    /**
     * Open (draft/sent) Path A inbound qty per item at a branch — {@code qty_ordered − qty_received}
     * summed across open POs. Used by the nightly restock engine's {@code inbound} input.
     */
    interface OpenInboundRow {
        String getItemId();

        BigDecimal getQty();
    }

    @Query("""
            SELECT l.itemId AS itemId, COALESCE(SUM(l.qtyOrdered - l.qtyReceived), 0) AS qty
              FROM PurchaseOrderLine l
              JOIN PurchaseOrder po ON po.id = l.purchaseOrderId
             WHERE po.businessId = :businessId
               AND po.branchId = :branchId
               AND po.status IN ('draft', 'sent')
             GROUP BY l.itemId
            """)
    List<OpenInboundRow> sumOpenInboundByItem(
            @Param("businessId") String businessId,
            @Param("branchId") String branchId
    );

    /**
     * The lines this supplier has actually been ordered before (draft and cancelled
     * orders excluded — a draft is not a purchase yet), newest first — the
     * "usual purchase" input for replenishment.
     */
    interface SupplierPurchaseHistoryRow {
        String getItemId();

        BigDecimal getQty();

        BigDecimal getUnitCost();

        Instant getOrderedAt();
    }

    @Query("""
            SELECT l.itemId AS itemId,
                   l.qtyOrdered AS qty,
                   l.unitEstimatedCost AS unitCost,
                   po.createdAt AS orderedAt
              FROM PurchaseOrderLine l
              JOIN PurchaseOrder po ON po.id = l.purchaseOrderId
             WHERE po.businessId = :businessId
               AND po.supplierId = :supplierId
               AND po.status <> 'cancelled'
               AND po.status <> 'draft'
             ORDER BY po.createdAt DESC, l.sortOrder ASC
            """)
    List<SupplierPurchaseHistoryRow> findSupplierPurchaseHistory(
            @Param("businessId") String businessId,
            @Param("supplierId") String supplierId
    );
}
