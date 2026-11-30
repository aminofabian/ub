package zelisline.ub.grocery.repository;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import zelisline.ub.grocery.domain.GroceryInvoice;

public interface GroceryInvoiceRepository extends JpaRepository<GroceryInvoice, String> {

    Optional<GroceryInvoice> findByIdAndBusinessId(String id, String businessId);

    Optional<GroceryInvoice> findByBarcodeCodeAndBusinessId(String barcodeCode, String businessId);

    /**
     * Pending remote bills for Daraja C2B BillRef settle (barcode may be truncated / punctuation-stripped).
     */
    @Query("""
            select gi from GroceryInvoice gi
             where gi.status = :status
               and gi.remote = true
               and gi.createdAt >= :since
             order by gi.createdAt desc
            """)
    List<GroceryInvoice> findRecentPendingRemote(
            @Param("status") String status,
            @Param("since") Instant since,
            Pageable pageable);

    @Query("""
            select gi from GroceryInvoice gi
             where gi.businessId = :businessId
               and gi.branchId = :branchId
               and gi.status = :status
             order by gi.createdAt desc
            """)
    List<GroceryInvoice> findByBusinessIdAndBranchIdAndStatusOrderByCreatedAtDesc(
            @Param("businessId") String businessId,
            @Param("branchId") String branchId,
            @Param("status") String status
    );

    @Query("""
            select gi from GroceryInvoice gi
             where gi.businessId = :businessId
               and gi.branchId = :branchId
             order by gi.createdAt desc
            """)
    List<GroceryInvoice> findByBusinessIdAndBranchIdOrderByCreatedAtDesc(
            @Param("businessId") String businessId,
            @Param("branchId") String branchId
    );

    @Query("""
            select gi from GroceryInvoice gi
             where gi.businessId = :businessId
               and gi.branchId = :branchId
               and gi.createdBy = :createdBy
             order by gi.createdAt desc
            """)
    List<GroceryInvoice> findByBusinessIdAndBranchIdAndCreatedByOrderByCreatedAtDesc(
            @Param("businessId") String businessId,
            @Param("branchId") String branchId,
            @Param("createdBy") String createdBy
    );

    @Query("""
            select gi from GroceryInvoice gi
             where gi.businessId = :businessId
               and gi.branchId = :branchId
               and gi.status = :status
               and gi.createdBy = :createdBy
             order by gi.createdAt desc
            """)
    List<GroceryInvoice> findByBusinessIdAndBranchIdAndStatusAndCreatedByOrderByCreatedAtDesc(
            @Param("businessId") String businessId,
            @Param("branchId") String branchId,
            @Param("status") String status,
            @Param("createdBy") String createdBy
    );

    @Query("""
            select gi from GroceryInvoice gi
             where gi.status = :status
               and gi.expiresAt <= :cutoff
            """)
    List<GroceryInvoice> findByStatusAndExpiresAtBefore(
            @Param("status") String status,
            @Param("cutoff") Instant cutoff
    );

    @Query("""
            select gi from GroceryInvoice gi
             where gi.status = :status
               and gi.lockExpiresAt is not null
               and gi.lockExpiresAt <= :cutoff
            """)
    List<GroceryInvoice> findByStatusAndLockExpiresAtBefore(
            @Param("status") String status,
            @Param("cutoff") Instant cutoff
    );

    /** Open delivery bills held by one named register (a shift moving to another device takes them). */
    @Query("""
            select gi from GroceryInvoice gi
             where gi.businessId = :businessId
               and gi.branchId = :branchId
               and gi.remote = true
               and gi.status in :statuses
               and gi.tillDeviceKey = :tillKey
            """)
    List<GroceryInvoice> findOpenRemoteBillsForTill(
            @Param("businessId") String businessId,
            @Param("branchId") String branchId,
            @Param("tillKey") String tillKey,
            @Param("statuses") Collection<String> statuses);

    /**
     * Open delivery bills for one register. A null till key matches only bills that
     * were never tied to a register (legacy). A named till does not see those.
     */
    @Query("""
            select count(gi) from GroceryInvoice gi
             where gi.businessId = :businessId
               and gi.branchId = :branchId
               and gi.remote = true
               and gi.status in :statuses
               and (
                    (:tillKey is null and gi.tillDeviceKey is null)
                    or gi.tillDeviceKey = :tillKey
               )
            """)
    long countOpenRemoteBillsForTill(
            @Param("businessId") String businessId,
            @Param("branchId") String branchId,
            @Param("tillKey") String tillKey,
            @Param("statuses") Collection<String> statuses);

    /**
     * Delivery bills for one register. {@code createdBy} blank means every cashier on that till.
     */
    @Query("""
            select gi from GroceryInvoice gi
             where gi.businessId = :businessId
               and gi.branchId = :branchId
               and gi.remote = true
               and gi.tillDeviceKey = :tillKey
               and gi.status in :statuses
               and (:createdBy is null or :createdBy = '' or gi.createdBy = :createdBy)
             order by gi.createdAt desc
            """)
    List<GroceryInvoice> findRemoteBillsForTill(
            @Param("businessId") String businessId,
            @Param("branchId") String branchId,
            @Param("tillKey") String tillKey,
            @Param("statuses") Collection<String> statuses,
            @Param("createdBy") String createdBy,
            Pageable pageable);
}
