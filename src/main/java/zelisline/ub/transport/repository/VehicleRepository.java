package zelisline.ub.transport.repository;

import java.util.List;
import java.util.Optional;

import jakarta.persistence.LockModeType;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import zelisline.ub.transport.domain.Vehicle;

public interface VehicleRepository extends JpaRepository<Vehicle, String> {

    Optional<Vehicle> findByIdAndBusinessId(String id, String businessId);

    /**
     * The vehicle row held for the rest of the transaction. Dispatch takes this lock before it
     * checks overlap, so two dispatchers assigning the same vehicle cannot both pass the check.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select v from Vehicle v where v.id = :id and v.businessId = :businessId")
    Optional<Vehicle> lockByIdAndBusinessId(@Param("id") String id, @Param("businessId") String businessId);

    Optional<Vehicle> findByBusinessIdAndRegistrationKey(String businessId, String registrationKey);

    List<Vehicle> findByBusinessIdOrderByRegistrationAsc(String businessId);

    List<Vehicle> findByBusinessIdAndStatusOrderByRegistrationAsc(String businessId, String status);

    long countByBusinessId(String businessId);

    long countByBusinessIdAndStatus(String businessId, String status);

    /**
     * The fleet list. Retired vehicles are left out unless the caller asks for them by name — a
     * retired plate is history, not fleet. {@code q} matches the plate, make, model or owner name.
     */
    @Query("""
            select v from Vehicle v
            where v.businessId = :businessId
              and (:status is null or v.status = :status)
              and (:category is null or v.category = :category)
              and (v.status <> 'RETIRED' or v.status = :status)
              and (:q is null
                   or lower(v.registration) like :q
                   or lower(v.make) like :q
                   or lower(v.model) like :q
                   or exists (select 1 from VehicleOwner o
                              where o.id = v.ownerId and lower(o.name) like :q))
            order by v.registration asc
            """)
    Page<Vehicle> search(
            @Param("businessId") String businessId,
            @Param("status") String status,
            @Param("category") String category,
            @Param("q") String q,
            Pageable pageable);
}
