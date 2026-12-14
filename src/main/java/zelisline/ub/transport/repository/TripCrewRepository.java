package zelisline.ub.transport.repository;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

import zelisline.ub.transport.domain.TripCrew;

public interface TripCrewRepository extends JpaRepository<TripCrew, String> {

    List<TripCrew> findByBusinessIdAndTripIdOrderByStartedAtAsc(String businessId, String tripId);

    List<TripCrew> findByBusinessIdAndTripIdAndEndedAtIsNull(String businessId, String tripId);

    Optional<TripCrew> findByIdAndBusinessId(String id, String businessId);

    /** Names for a page of trips, without a query per trip. */
    List<TripCrew> findByBusinessIdAndTripIdIn(String businessId, List<String> tripIds);

    long countByBusinessId(String businessId);
}
