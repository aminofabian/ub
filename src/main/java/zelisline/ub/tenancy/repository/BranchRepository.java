package zelisline.ub.tenancy.repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import zelisline.ub.tenancy.domain.Branch;

public interface BranchRepository extends JpaRepository<Branch, String> {

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
        update Branch b
           set b.deletedAt = :ts,
               b.updatedAt = :ts
         where b.businessId = :businessId
           and b.deletedAt is null
        """)
    int softDeleteAllByBusinessId(@Param("businessId") String businessId, @Param("ts") Instant ts);

    Page<Branch> findByBusinessIdAndDeletedAtIsNull(String businessId, Pageable pageable);

    Optional<Branch> findByIdAndBusinessIdAndDeletedAtIsNull(String id, String businessId);

    /**
     * Same lookup, holding a row lock until the transaction ends. Used to serialise the
     * "open the hidden shift on first sale" step so two sales arriving together cannot each
     * open one.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
        select b from Branch b
         where b.id = :id
           and b.businessId = :businessId
           and b.deletedAt is null
        """)
    Optional<Branch> findByIdAndBusinessIdForUpdate(
            @Param("id") String id,
            @Param("businessId") String businessId);

    List<Branch> findByBusinessIdAndDeletedAtIsNullOrderByNameAsc(String businessId);

    long countByBusinessIdAndDeletedAtIsNull(String businessId);

    boolean existsByBusinessIdAndNameAndDeletedAtIsNull(String businessId, String name);
}
