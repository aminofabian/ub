package zelisline.ub.credits.repository;

import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import jakarta.persistence.LockModeType;
import zelisline.ub.credits.domain.CustomerMovementSync;

public interface CustomerMovementSyncRepository extends JpaRepository<CustomerMovementSync, String> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from CustomerMovementSync s where s.businessId = :businessId")
    Optional<CustomerMovementSync> findForUpdate(@Param("businessId") String businessId);
}
