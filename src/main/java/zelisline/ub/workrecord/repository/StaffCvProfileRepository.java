package zelisline.ub.workrecord.repository;

import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import zelisline.ub.workrecord.domain.StaffCvProfile;

public interface StaffCvProfileRepository extends JpaRepository<StaffCvProfile, String> {

    Optional<StaffCvProfile> findByBusinessIdAndUserId(String businessId, String userId);

    /** Shifts this person opened at this business — a fact for the work record. */
    @Query("select count(s) from Shift s where s.businessId = :businessId and s.openedBy = :userId")
    long countShiftsOpenedBy(@Param("businessId") String businessId, @Param("userId") String userId);
}
