package zelisline.ub.purchasing.repository;

import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import zelisline.ub.purchasing.domain.SupplierInvoice;

public interface SupplierInvoiceRepository extends JpaRepository<SupplierInvoice, String> {

    /** Desktop: newest bills first, for the supplier-payments sync. */
    @Query("""
            select i.id from SupplierInvoice i
             where i.businessId = :businessId
               and i.invoiceDate >= :since
             order by i.invoiceDate desc, i.id desc
            """)
    List<String> findRecentIdsForDesktopPaymentSync(
            @Param("businessId") String businessId,
            @Param("since") java.time.LocalDate since,
            org.springframework.data.domain.Pageable pageable);

    /** Desktop: adopt the online shop's paid total for a bill. */
    @org.springframework.data.jpa.repository.Modifying
    @Query("update SupplierInvoice i set i.cloudAmountPaid = :paid where i.id = :id and i.businessId = :businessId")
    int updateCloudAmountPaid(
            @Param("businessId") String businessId,
            @Param("id") String id,
            @Param("paid") java.math.BigDecimal paid);

    /** Desktop: correct the creation time of a bill mirrored from the online shop (column is not updatable via the entity). */
    @org.springframework.data.jpa.repository.Modifying
    @Query("update SupplierInvoice i set i.createdAt = :createdAt where i.id = :id and i.businessId = :businessId")
    int updateCreatedAt(
            @Param("businessId") String businessId,
            @Param("id") String id,
            @Param("createdAt") java.time.Instant createdAt);

    /** Read-only supplier portal view: invoices for local suppliers linked to this marketplace supplier. */
    @Query("""
            SELECT si FROM SupplierInvoice si
            JOIN Supplier s ON s.id = si.supplierId
            WHERE s.deletedAt IS NULL
              AND EXISTS (
                SELECT 1 FROM BusinessSupplierConnection c
                WHERE c.businessId = s.businessId
                  AND c.marketplaceSupplierId = :marketplaceSupplierId
                  AND c.status = 'active'
                  AND (c.localSupplierId = s.id OR s.marketplaceSupplierId = :marketplaceSupplierId)
              )
            ORDER BY si.invoiceDate DESC, si.createdAt DESC
            """)
    List<SupplierInvoice> findForSupplierPortal(@Param("marketplaceSupplierId") String marketplaceSupplierId);

    boolean existsByGoodsReceiptId(String goodsReceiptId);

    boolean existsByBusinessIdAndInvoiceNumber(String businessId, String invoiceNumber);

    boolean existsByBusinessIdAndInvoiceNumberAndIdNot(String businessId, String invoiceNumber, String id);

    /** Invoice numbers for a shop that start with {@code PB-} (used to allocate the next sequential Path B code). */
    @Query("""
            SELECT si.invoiceNumber FROM SupplierInvoice si
            WHERE si.businessId = :businessId
              AND si.invoiceNumber LIKE 'PB-%'
            """)
    List<String> findPbPrefixedInvoiceNumbers(@Param("businessId") String businessId);

    int countByRawPurchaseSessionId(String rawPurchaseSessionId);

    /** Supply-document export: invoices produced by a Path B session (newest first). */
    List<SupplierInvoice> findByRawPurchaseSessionIdOrderByCreatedAtDesc(String rawPurchaseSessionId);

    Optional<SupplierInvoice> findByIdAndBusinessId(String id, String businessId);

    List<SupplierInvoice> findByBusinessIdAndStatus(String businessId, String status);

    boolean existsByBusinessIdAndStatus(String businessId, String status);

    /**
     * Posted supplier invoices for the supplies board (Path B direct receive and Path A GRN bills).
     */
    List<SupplierInvoice> findByBusinessIdAndStatusOrderByCreatedAtDescIdDesc(
            String businessId,
            String status
    );

    /**
     * Path B (direct) receipts that produced supplier invoices — supplies listing.
     */
    List<SupplierInvoice> findByBusinessIdAndStatusAndRawPurchaseSessionIdIsNotNullOrderByCreatedAtDescIdDesc(
            String businessId,
            String status
    );

    List<SupplierInvoice> findByBusinessIdAndSupplierIdAndStatusOrderByInvoiceDateDescCreatedAtDescIdDesc(
            String businessId,
            String supplierId,
            String status,
            Pageable pageable
    );

    int countByBusinessIdAndSupplierIdAndStatus(String businessId, String supplierId, String status);

    List<SupplierInvoice> findByBusinessIdAndSupplierIdAndStatus(
            String businessId,
            String supplierId,
            String status
    );
}
