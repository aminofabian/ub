package zelisline.ub.purchasing.repository;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import zelisline.ub.purchasing.domain.SupplierInvoiceLine;

public interface SupplierInvoiceLineRepository extends JpaRepository<SupplierInvoiceLine, String> {

    long countByInvoiceId(String invoiceId);

    List<SupplierInvoiceLine> findByInvoiceIdOrderBySortOrderAsc(String invoiceId);

    /** All lines for a page of invoices, in one query, ordered so the caller can group them. */
    List<SupplierInvoiceLine> findByInvoiceIdInOrderBySortOrderAscIdAsc(Collection<String> invoiceIds);

    /**
     * Posted invoice-line totals for a set of SKUs.
     * Row: {@code [qty, spend]}.
     */
    @Query("""
            select coalesce(sum(sil.qty), 0),
                   coalesce(sum(sil.lineTotal), 0)
              from SupplierInvoiceLine sil
              join SupplierInvoice inv on inv.id = sil.invoiceId
             where inv.businessId = :businessId
               and sil.itemId in :itemIds
               and lower(inv.status) = 'posted'
            """)
    List<Object[]> aggregatePostedSpend(
            @Param("businessId") String businessId,
            @Param("itemIds") Collection<String> itemIds
    );

    @Query("""
            select inv.supplierId,
                   coalesce(sum(sil.qty), 0),
                   coalesce(sum(sil.lineTotal), 0)
              from SupplierInvoiceLine sil
              join SupplierInvoice inv on inv.id = sil.invoiceId
             where inv.businessId = :businessId
               and sil.itemId in :itemIds
               and lower(inv.status) = 'posted'
             group by inv.supplierId
             order by coalesce(sum(sil.lineTotal), 0) desc
            """)
    List<Object[]> spendBySupplier(
            @Param("businessId") String businessId,
            @Param("itemIds") Collection<String> itemIds
    );

    @Query("""
            select inv.id, inv.invoiceNumber, inv.invoiceDate, inv.supplierId, sil.itemId,
                   sil.qty, sil.unitCost, sil.lineTotal, inv.status
              from SupplierInvoiceLine sil
              join SupplierInvoice inv on inv.id = sil.invoiceId
             where inv.businessId = :businessId
               and sil.itemId in :itemIds
               and lower(inv.status) = 'posted'
             order by inv.invoiceDate desc, inv.createdAt desc
            """)
    List<Object[]> recentPostedLines(
            @Param("businessId") String businessId,
            @Param("itemIds") Collection<String> itemIds,
            Pageable pageable
    );

    /** Items this supplier has actually invoiced the shop for, newest first. */
    interface SupplierInvoiceHistoryRow {
        String getItemId();

        BigDecimal getQty();

        BigDecimal getUnitCost();

        LocalDate getInvoicedOn();
    }

    @Query("""
            select sil.itemId as itemId,
                   sil.qty as qty,
                   sil.unitCost as unitCost,
                   inv.invoiceDate as invoicedOn
              from SupplierInvoiceLine sil
              join SupplierInvoice inv on inv.id = sil.invoiceId
             where inv.businessId = :businessId
               and inv.supplierId = :supplierId
               and lower(inv.status) = 'posted'
               and sil.itemId is not null
             order by inv.invoiceDate desc, inv.createdAt desc
            """)
    List<SupplierInvoiceHistoryRow> findSupplierInvoiceHistory(
            @Param("businessId") String businessId,
            @Param("supplierId") String supplierId
    );

    /**
     * Latest posted direct-purchase receipt of each SKU at one branch. The
     * purchase session is the branch-bearing record; the invoice line carries
     * the exact item bought, so sibling variants do not share credit.
     * Row: {@code [itemId, receivedAt]}.
     */
    @Query("""
            select sil.itemId, max(rps.receivedAt)
              from SupplierInvoiceLine sil
              join SupplierInvoice inv on inv.id = sil.invoiceId
              join RawPurchaseSession rps on rps.id = inv.rawPurchaseSessionId
             where inv.businessId = :businessId
               and rps.businessId = :businessId
               and rps.branchId = :branchId
               and lower(inv.status) = 'posted'
               and sil.itemId is not null
               and sil.itemId in :itemIds
             group by sil.itemId
            """)
    List<Object[]> findLastReceivedAtByItemAtBranch(
            @Param("businessId") String businessId,
            @Param("branchId") String branchId,
            @Param("itemIds") Collection<String> itemIds
    );
}
