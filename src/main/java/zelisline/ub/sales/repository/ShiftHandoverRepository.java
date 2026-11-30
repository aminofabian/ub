package zelisline.ub.sales.repository;

import java.util.List;
import java.util.Optional;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import zelisline.ub.sales.domain.ShiftHandover;

public interface ShiftHandoverRepository extends JpaRepository<ShiftHandover, String> {

    Optional<ShiftHandover> findByIdAndBusinessId(String id, String businessId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select h from ShiftHandover h where h.id = :id and h.businessId = :businessId")
    Optional<ShiftHandover> findByIdAndBusinessIdForUpdate(
            @Param("id") String id, @Param("businessId") String businessId);

    /** Handovers waiting on one cashier at a branch, newest first. */
    List<ShiftHandover> findByBusinessIdAndBranchIdAndToUserIdAndStatusOrderByRequestedAtDesc(
            String businessId, String branchId, String toUserId, String status);

    List<ShiftHandover> findByBusinessIdAndShiftIdAndStatus(String businessId, String shiftId, String status);
}
