package zelisline.ub.transport.repository;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import zelisline.ub.transport.domain.Trip;

public interface TripRepository extends JpaRepository<Trip, String> {

    Optional<Trip> findByIdAndBusinessId(String id, String businessId);

    Optional<Trip> findByBusinessIdAndClientTripId(String businessId, String clientTripId);

    List<Trip> findByBusinessIdAndServiceDateOrderByScheduledDepartureAsc(String businessId, LocalDate serviceDate);

    /**
     * Trips still holding a vehicle whose scheduled window shares an instant with this one.
     * Instants, not dates: a 23:30–01:00 trip overlaps a 00:15 departure on the next calendar day.
     */
    @Query("""
            select t from Trip t
            where t.businessId = :businessId
              and t.vehicleId = :vehicleId
              and t.status in ('PLANNED', 'ASSIGNED', 'INSPECTED', 'DEPARTED')
              and t.scheduledDeparture < :end
              and t.scheduledArrival > :start
              and (:excludeId is null or t.id <> :excludeId)
            order by t.scheduledDeparture asc
            """)
    List<Trip> findVehicleOverlaps(
            @Param("businessId") String businessId,
            @Param("vehicleId") String vehicleId,
            @Param("start") Instant start,
            @Param("end") Instant end,
            @Param("excludeId") String excludeId);

    /**
     * Trips still holding a crew member, in any role, whose scheduled window shares an instant with
     * this one. The crew row must be the active one (no ended_at).
     */
    @Query("""
            select t from Trip t
            where t.businessId = :businessId
              and t.status in ('PLANNED', 'ASSIGNED', 'INSPECTED', 'DEPARTED')
              and t.scheduledDeparture < :end
              and t.scheduledArrival > :start
              and (:excludeId is null or t.id <> :excludeId)
              and exists (select 1 from TripCrew c
                          where c.tripId = t.id
                            and c.staffProfileId = :staffProfileId
                            and c.endedAt is null)
            order by t.scheduledDeparture asc
            """)
    List<Trip> findCrewOverlaps(
            @Param("businessId") String businessId,
            @Param("staffProfileId") String staffProfileId,
            @Param("start") Instant start,
            @Param("end") Instant end,
            @Param("excludeId") String excludeId);

    /** A vehicle with any trip that has not closed: retiring it must wait. */
    @Query("""
            select count(t) from Trip t
            where t.businessId = :businessId
              and t.vehicleId = :vehicleId
              and t.status in ('PLANNED', 'ASSIGNED', 'INSPECTED', 'DEPARTED')
            """)
    long countOpenForVehicle(@Param("businessId") String businessId, @Param("vehicleId") String vehicleId);

    /** A route with any trip that has not closed: deactivating it must wait. */
    @Query("""
            select count(t) from Trip t
            where t.businessId = :businessId
              and t.routeId = :routeId
              and t.status in ('PLANNED', 'ASSIGNED', 'INSPECTED', 'DEPARTED')
            """)
    long countOpenForRoute(@Param("businessId") String businessId, @Param("routeId") String routeId);
}
