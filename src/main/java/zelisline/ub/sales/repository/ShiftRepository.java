package zelisline.ub.sales.repository;

import java.util.List;
import java.util.Optional;

import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import zelisline.ub.sales.domain.Shift;

public interface ShiftRepository extends JpaRepository<Shift, String> {

    /**
     * Desktop: set the upload marker without touching updated_at (a bulk
     * update skips @PreUpdate), only if the row is still the version that was
     * uploaded. 0 means it changed meanwhile and goes again next flush.
     */
    @org.springframework.data.jpa.repository.Modifying(flushAutomatically = true, clearAutomatically = false)
    @org.springframework.data.jpa.repository.Query(
        "update Shift x set x.cloudSyncedAt = :at where x.id = :id and x.version = :version")
    @org.springframework.transaction.annotation.Transactional
    int markUploaded(
            @org.springframework.data.repository.query.Param("id") String id,
            @org.springframework.data.repository.query.Param("version") long version,
            @org.springframework.data.repository.query.Param("at") java.time.Instant at);

    /**
     * Desktop, once per start: the till's own open shifts go up again, so the
     * online shop marks each as this till's (shifts.mirrored, ADR 0077 S4)
     * even when nothing has been sold on it since the online shop learned to.
     * Bulk update: updated_at and the version stay as they are. Copies of
     * online shifts are open_remote, not open, so they are left alone.
     */
    @org.springframework.data.jpa.repository.Modifying(flushAutomatically = true)
    @org.springframework.data.jpa.repository.Query(
        "update Shift x set x.cloudSyncedAt = null where x.businessId = :businessId"
            + " and x.status = :status and x.cloudSyncedAt is not null")
    @org.springframework.transaction.annotation.Transactional
    int requeueOpenShiftsForUpload(
            @org.springframework.data.repository.query.Param("businessId") String businessId,
            @org.springframework.data.repository.query.Param("status") String status);

    /** Desktop: a row copied from the online shop counts as in step as of its own last write. */
    @org.springframework.data.jpa.repository.Modifying(flushAutomatically = true)
    @org.springframework.data.jpa.repository.Query(
        "update Shift x set x.cloudSyncedAt = x.updatedAt where x.id = :id")
    int alignUploadMarker(@org.springframework.data.repository.query.Param("id") String id);

    /**
     * Desktop, once per start: rows stamped by older builds (which saved the
     * row, moving updated_at a few milliseconds past the marker) are put in
     * step, so a strict "changed since upload" check does not resend them all.
     */
    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.data.jpa.repository.Query(value = """
            update shifts set cloud_synced_at = updated_at
             where business_id = :businessId
               and cloud_synced_at is not null
               and updated_at > cloud_synced_at
               and updated_at <= cloud_synced_at + interval 5 second
            """, nativeQuery = true)
    @org.springframework.transaction.annotation.Transactional
    int tidyLegacyUploadMarkers(@org.springframework.data.repository.query.Param("businessId") String businessId);


    /** Hidden shifts opened for a shop that turned shifts off, still open (one per till). */
    List<Shift> findByBusinessIdAndStatusAndAutoManagedTrue(String businessId, String status);

    @Query("""
            select s from Shift s
             where s.businessId = :businessId
               and s.branchId = :branchId
               and s.status = :status
            """)
    Optional<Shift> findByBusinessIdAndBranchIdAndStatus(
            @Param("businessId") String businessId,
            @Param("branchId") String branchId,
            @Param("status") String status
    );

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select s from Shift s
             where s.businessId = :businessId
               and s.branchId = :branchId
               and s.status = :status
            """)
    Optional<Shift> findByBusinessIdAndBranchIdAndStatusForUpdate(
            @Param("businessId") String businessId,
            @Param("branchId") String branchId,
            @Param("status") String status
    );

    // The four open-shift lookups below skip a till's copy of its shift on the
    // cloud (mirrored, ADR 0077 S4): nothing online sells into, closes or
    // moves it, and an online shift may be open beside it.
    @Query("""
            select s from Shift s
             where s.businessId = :businessId
               and s.branchId = :branchId
               and s.tillDeviceKey = :tillDeviceKey
               and s.status = :status
               and s.mirrored = false
            """)
    Optional<Shift> findByBusinessIdAndBranchIdAndTillDeviceKeyAndStatus(
            @Param("businessId") String businessId,
            @Param("branchId") String branchId,
            @Param("tillDeviceKey") String tillDeviceKey,
            @Param("status") String status
    );

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select s from Shift s
             where s.businessId = :businessId
               and s.branchId = :branchId
               and s.tillDeviceKey = :tillDeviceKey
               and s.status = :status
               and s.mirrored = false
            """)
    Optional<Shift> findByBusinessIdAndBranchIdAndTillDeviceKeyAndStatusForUpdate(
            @Param("businessId") String businessId,
            @Param("branchId") String branchId,
            @Param("tillDeviceKey") String tillDeviceKey,
            @Param("status") String status
    );

    @Query("""
            select s from Shift s
             where s.businessId = :businessId
               and s.branchId = :branchId
               and s.tillDeviceKey is null
               and s.status = :status
               and s.mirrored = false
            """)
    Optional<Shift> findByBusinessIdAndBranchIdAndTillDeviceKeyIsNullAndStatus(
            @Param("businessId") String businessId,
            @Param("branchId") String branchId,
            @Param("status") String status
    );

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select s from Shift s
             where s.businessId = :businessId
               and s.branchId = :branchId
               and s.tillDeviceKey is null
               and s.status = :status
               and s.mirrored = false
            """)
    Optional<Shift> findByBusinessIdAndBranchIdAndTillDeviceKeyIsNullAndStatusForUpdate(
            @Param("businessId") String businessId,
            @Param("branchId") String branchId,
            @Param("status") String status
    );

    /** Recently closed shifts for a till (or shared branch when tillDeviceKey is null). */
    @Query("""
            select s from Shift s
             where s.businessId = :businessId
               and s.branchId = :branchId
               and s.status = :status
               and (
                    (:tillDeviceKey is null and s.tillDeviceKey is null)
                    or s.tillDeviceKey = :tillDeviceKey
               )
             order by s.closedAt desc nulls last, s.openedAt desc
            """)
    List<Shift> findClosedByBusinessIdAndBranchIdAndTillDeviceKey(
            @Param("businessId") String businessId,
            @Param("branchId") String branchId,
            @Param("tillDeviceKey") String tillDeviceKey,
            @Param("status") String status,
            Pageable pageable
    );

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select s from Shift s
             where s.id = :id and s.businessId = :businessId
            """)
    Optional<Shift> findByIdAndBusinessIdForUpdate(
            @Param("id") String id,
            @Param("businessId") String businessId
    );

    Optional<Shift> findByIdAndBusinessId(String id, String businessId);

    /** Cloud → till shift pull: shifts touched at/after the time, oldest change first. */
    @Query("""
            select s from Shift s
             where s.businessId = :businessId
               and s.updatedAt >= :since
             order by s.updatedAt asc
            """)
    List<Shift> findForDesktopSyncPull(
            @Param("businessId") String businessId,
            @Param("since") java.time.Instant since,
            org.springframework.data.domain.Pageable pageable);

    /**
     * Desktop: shifts that may need uploading — never uploaded, or changed
     * since (the caller applies a small grace period and skips copies of
     * online shifts).
     */
    @Query("""
            select s from Shift s
             where s.businessId = :businessId
               and (s.cloudSyncedAt is null or s.updatedAt > s.cloudSyncedAt)
             order by s.openedAt asc
            """)
    List<Shift> findDesktopUploadCandidates(@Param("businessId") String businessId);

    /** Closed shifts the desktop install has not yet uploaded to the cloud. */
    List<Shift> findByBusinessIdAndStatusAndCloudSyncedAtIsNullOrderByClosedAtAsc(
        String businessId,
        String status
    );

    /** List all shifts for a business, latest first. */
    @Query("""
            select s from Shift s
             where s.businessId = :businessId
             order by s.openedAt desc
            """)
    Page<Shift> findByBusinessIdOrderByOpenedAtDesc(
            @Param("businessId") String businessId,
            Pageable pageable
    );

    /** List shifts for a business, filtered by branch. */
    @Query("""
            select s from Shift s
             where s.businessId = :businessId
               and (:branchId is null or s.branchId = :branchId)
               and (:status is null or s.status = :status)
             order by s.openedAt desc
            """)
    Page<Shift> findByBusinessIdFiltered(
            @Param("businessId") String businessId,
            @Param("branchId") String branchId,
            @Param("status") String status,
            Pageable pageable
    );

    /** List shifts opened by a specific cashier. */
    @Query("""
            select s from Shift s
             where s.businessId = :businessId
               and s.openedBy = :openedBy
             order by s.openedAt desc
            """)
    Page<Shift> findByBusinessIdAndOpenedByOrderByOpenedAtDesc(
            @Param("businessId") String businessId,
            @Param("openedBy") String openedBy,
            Pageable pageable
    );

    /** List shifts opened by a cashier at a specific branch (branch-scoped role lists). */
    @Query("""
            select s from Shift s
             where s.businessId = :businessId
               and s.openedBy = :openedBy
               and s.branchId = :branchId
             order by s.openedAt desc
            """)
    Page<Shift> findByBusinessIdAndOpenedByAndBranchIdOrderByOpenedAtDesc(
            @Param("businessId") String businessId,
            @Param("openedBy") String openedBy,
            @Param("branchId") String branchId,
            Pageable pageable
    );

    /** Count open shifts for a specific branch. */
    long countByBusinessIdAndBranchIdAndStatus(
            String businessId, String branchId, String status);

    /** Recently closed shifts at a branch (by closedAt, then openedAt). Use page size 1 for latest. */
    @Query("""
            select s from Shift s
             where s.businessId = :businessId
               and s.branchId = :branchId
               and s.status = :status
             order by s.closedAt desc nulls last, s.openedAt desc
            """)
    List<Shift> findClosedByBusinessIdAndBranchId(
            @Param("businessId") String businessId,
            @Param("branchId") String branchId,
            @Param("status") String status,
            Pageable pageable
    );

    /** Whether a shift with the given status has ever existed for this business. */
    boolean existsByBusinessIdAndStatus(String businessId, String status);

    List<Shift> findByBusinessIdAndStatus(String businessId, String status);

    /** A cashier's open shifts at a branch, newest first (one per till they left running). */
    List<Shift> findByBusinessIdAndBranchIdAndOpenedByAndStatusOrderByOpenedAtDesc(
            String businessId, String branchId, String openedBy, String status);
}
