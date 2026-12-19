package zelisline.ub.purchasing.repository;

import java.time.Instant;
import java.util.List;
import java.util.Collection;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import zelisline.ub.purchasing.domain.GoodsReceiptLine;

public interface GoodsReceiptLineRepository extends JpaRepository<GoodsReceiptLine, String> {

    List<GoodsReceiptLine> findByGoodsReceiptIdOrderByIdAsc(String goodsReceiptId);

    /**
     * Latest actual receipt of each purchased SKU at one branch: only posted
     * goods receipts, and only the item that was on the purchase order line.
     * Row: {@code [itemId, receivedAt]}. A package variant is therefore not
     * credited with movement on its parent or sibling SKU.
     */
    @Query("""
            select pol.itemId, max(gr.receivedAt)
              from GoodsReceiptLine grl
              join GoodsReceipt gr on gr.id = grl.goodsReceiptId
              join PurchaseOrderLine pol on pol.id = grl.purchaseOrderLineId
             where gr.businessId = :businessId
               and gr.branchId = :branchId
               and gr.status = 'posted'
               and grl.qtyReceived > 0
               and pol.itemId in :itemIds
             group by pol.itemId
            """)
    List<Object[]> findLastReceivedAtByItemAtBranch(
            @Param("businessId") String businessId,
            @Param("branchId") String branchId,
            @Param("itemIds") Collection<String> itemIds
    );
}
