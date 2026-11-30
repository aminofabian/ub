package zelisline.ub.workrecord.repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

import zelisline.ub.workrecord.domain.StaffReference;

public interface StaffReferenceRepository extends JpaRepository<StaffReference, String> {

    Optional<StaffReference> findByIdAndBusinessId(String id, String businessId);

    List<StaffReference> findByBusinessIdAndUserIdAndStatusInOrderByRequestedAtDesc(
            String businessId, String userId, List<String> statuses);

    List<StaffReference> findByBusinessIdAndRefereeUserIdAndStatusInOrderByRequestedAtDesc(
            String businessId, String refereeUserId, List<String> statuses);

    boolean existsByBusinessIdAndUserIdAndRefereeUserIdAndStatus(
            String businessId, String userId, String refereeUserId, String status);

    boolean existsByBusinessIdAndUserIdAndRefereeUserIdAndStatusAndRespondedAtAfter(
            String businessId, String userId, String refereeUserId, String status, Instant since);
}
