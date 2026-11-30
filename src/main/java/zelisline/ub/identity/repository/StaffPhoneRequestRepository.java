package zelisline.ub.identity.repository;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

import zelisline.ub.identity.domain.StaffPhoneRequest;

public interface StaffPhoneRequestRepository extends JpaRepository<StaffPhoneRequest, String> {

    Optional<StaffPhoneRequest> findByIdAndBusinessId(String id, String businessId);

    List<StaffPhoneRequest> findByBusinessIdAndUserIdAndStatus(String businessId, String userId, String status);

    Optional<StaffPhoneRequest> findFirstByBusinessIdAndUserIdAndStatusOrderByRequestedAtDesc(
            String businessId, String userId, String status);

    List<StaffPhoneRequest> findTop200ByBusinessIdAndStatusOrderByRequestedAtAsc(String businessId, String status);
}
