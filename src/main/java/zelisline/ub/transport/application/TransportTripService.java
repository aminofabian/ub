package zelisline.ub.transport.application;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import lombok.RequiredArgsConstructor;
import zelisline.ub.audit.AuditEventTypes;
import zelisline.ub.audit.application.AuditEventBuilder;
import zelisline.ub.audit.application.AuditEventPublisher;
import zelisline.ub.audit.domain.AuditEventActorType;
import zelisline.ub.audit.domain.AuditEventCategory;
import zelisline.ub.audit.domain.AuditEventSeverity;
import zelisline.ub.payroll.application.StaffProfileService;
import zelisline.ub.payroll.domain.StaffProfile;
import zelisline.ub.transport.api.dto.TransportTripDtos.BoardCrew;
import zelisline.ub.transport.api.dto.TransportTripDtos.BoardVehicle;
import zelisline.ub.transport.api.dto.TransportTripDtos.CrewAssignment;
import zelisline.ub.transport.api.dto.TransportTripDtos.CrewResponse;
import zelisline.ub.transport.api.dto.TransportTripDtos.TripAbortRequest;
import zelisline.ub.transport.api.dto.TransportTripDtos.TripAssignmentRequest;
import zelisline.ub.transport.api.dto.TransportTripDtos.TripBoard;
import zelisline.ub.transport.api.dto.TransportTripDtos.TripCompleteRequest;
import zelisline.ub.transport.api.dto.TransportTripDtos.TripDepartRequest;
import zelisline.ub.transport.api.dto.TransportTripDtos.TripRequest;
import zelisline.ub.transport.api.dto.TransportTripDtos.TripResponse;
import zelisline.ub.transport.api.dto.TransportTripDtos.TripUpdateRequest;
import zelisline.ub.transport.domain.Route;
import zelisline.ub.transport.domain.Trip;
import zelisline.ub.transport.domain.TripCrew;
import zelisline.ub.transport.domain.Vehicle;
import zelisline.ub.transport.repository.RouteRepository;
import zelisline.ub.transport.repository.TripCrewRepository;
import zelisline.ub.transport.repository.TripRepository;
import zelisline.ub.transport.repository.VehicleRepository;

/**
 * Trips and dispatch (transport scope §4, milestone M4).
 *
 * <p>Three things decide whether this is safe to run a real fleet on:
 * <ul>
 *   <li><b>A trip is a window on a vehicle and a crew.</b> Overlap is checked on instants after the
 *       vehicle row is locked, so two dispatchers cannot both put the same bus on the 08:00. A trip
 *       that crosses midnight overlaps whatever shares its instants, because nothing here compares
 *       dates.</li>
 *   <li><b>The odometer only moves forward.</b> Departing below the vehicle's last reading is
 *       refused; completing below the opening reading is refused. An implausible distance (zero, or
 *       more than {@value #IMPLAUSIBLE_KM} km) is a warning on the response, never a refusal —
 *       a matatu can genuinely do 400 km in a day.</li>
 *   <li><b>Money is not here yet.</b> Reconciling needs a verified collection (M5) and closing needs
 *       reconciliation, so both are refused until collections exist. A status that cannot be wrong
 *       beats one that can.</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
public class TransportTripService {

    private static final Logger log = LoggerFactory.getLogger(TransportTripService.class);

    private static final ZoneId NAIROBI = ZoneId.of("Africa/Nairobi");
    private static final int MAX_TRIP_HOURS = 48;
    private static final int IMPLAUSIBLE_KM = 1000;

    private final TripRepository trips;
    private final TripCrewRepository crew;
    private final VehicleRepository vehicles;
    private final RouteRepository routes;
    private final TransportGate gate;
    private final TransportSettingsService settingsService;
    private final StaffProfileService staffProfiles;
    private final AuditEventPublisher auditEventPublisher;
    private final AuditEventBuilder auditEventBuilder;

    // ------------------------------------------------------------------ reads

    /** The board: the day's trips, every live vehicle, and the people who could crew them. */
    @Transactional(readOnly = true)
    public TripBoard board(String businessId, LocalDate day) {
        gate.requireEnabled(businessId);
        LocalDate date = day == null ? LocalDate.now(NAIROBI) : day;
        List<Trip> dayTrips = trips.findByBusinessIdAndServiceDateOrderByScheduledDepartureAsc(businessId, date);
        Map<String, String> names = staffNames(businessId);
        Map<String, Route> routeById = routesById(dayTrips);
        Map<String, Vehicle> vehicleById = vehiclesById(dayTrips);

        List<BoardVehicle> boardVehicles = new ArrayList<>();
        for (Vehicle vehicle : vehicles.findByBusinessIdOrderByRegistrationAsc(businessId)) {
            if (vehicle.isRetired()) {
                continue;
            }
            boardVehicles.add(new BoardVehicle(vehicle.getId(), vehicle.getRegistration(), vehicle.getStatus(),
                    vehicle.getApprovedCapacity(), vehicle.getOdometerKm()));
        }
        List<BoardCrew> boardCrew = new ArrayList<>();
        for (StaffProfile profile : staffProfiles.findProfilesByBusiness(businessId)) {
            if (!"ACTIVE".equalsIgnoreCase(profile.getEmploymentStatus() == null ? "ACTIVE" : profile.getEmploymentStatus())) {
                continue;
            }
            boardCrew.add(new BoardCrew(profile.getId(), profile.getDisplayName(), profile.getTitle()));
        }
        return new TripBoard(date, boardVehicles, toResponses(businessId, dayTrips, routeById, vehicleById, names), boardCrew);
    }

    @Transactional(readOnly = true)
    public List<TripResponse> list(String businessId, LocalDate day, String status, String vehicleId) {
        gate.requireEnabled(businessId);
        LocalDate date = day == null ? LocalDate.now(NAIROBI) : day;
        List<Trip> found = trips.findByBusinessIdAndServiceDateOrderByScheduledDepartureAsc(businessId, date);
        if (status != null && !status.isBlank()) {
            String wanted = status.trim().toUpperCase(java.util.Locale.ROOT);
            if (!Trip.STATUSES.contains(wanted)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown trip status: " + status);
            }
            found = found.stream().filter(trip -> wanted.equals(trip.getStatus())).toList();
        }
        if (vehicleId != null && !vehicleId.isBlank()) {
            found = found.stream().filter(trip -> vehicleId.equals(trip.getVehicleId())).toList();
        }
        return toResponses(businessId, found, routesById(found), vehiclesById(found), staffNames(businessId));
    }

    @Transactional(readOnly = true)
    public TripResponse get(String businessId, String tripId) {
        Trip trip = requireTrip(businessId, tripId);
        return toResponse(businessId, trip, staffNames(businessId));
    }

    // ------------------------------------------------------------------ create and edit

    /**
     * Creates a trip. A replayed create (the same {@code clientTripId}) returns the trip that already
     * exists rather than making a second one, so the outbox can retry.
     */
    @Transactional
    public TripResponse create(String businessId, String userId, TripRequest request) {
        gate.requireEnabled(businessId);
        String clientTripId = blank(request.clientTripId());
        if (clientTripId != null) {
            Optional<Trip> already = trips.findByBusinessIdAndClientTripId(businessId, clientTripId);
            if (already.isPresent()) {
                return toResponse(businessId, already.get(), staffNames(businessId));
            }
        }
        Route route = requireActiveRoute(businessId, request.routeId());
        requireWindow(request.scheduledDeparture(), request.scheduledArrival());

        Trip trip = new Trip();
        trip.setBusinessId(businessId);
        trip.setRouteId(route.getId());
        trip.setBranchId(blank(request.branchId()));
        trip.setScheduledDeparture(request.scheduledDeparture());
        trip.setScheduledArrival(request.scheduledArrival());
        trip.setServiceDate(serviceDateOf(businessId, request.scheduledDeparture()));
        trip.setClientTripId(clientTripId);
        trip.setNotes(blank(request.notes()));
        trip.setStatus(Trip.PLANNED);
        Trip saved = trips.save(trip);

        String vehicleId = blank(request.vehicleId());
        if (vehicleId != null) {
            assignInternal(businessId, saved, vehicleId, request.crew(), userId);
        } else if (request.crew() != null && !request.crew().isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Choose a vehicle before naming the crew: a crew works a vehicle's trip.");
        }
        TripResponse response = toResponse(businessId, saved, staffNames(businessId));
        audit(businessId, userId, AuditEventTypes.TRANSPORT_TRIP_CREATED, saved.getId(),
                route.getName() + " " + saved.getServiceDate(), null, response);
        return response;
    }

    /** Changes the route, the window, the notes or the vehicle while the trip is still open. */
    @Transactional
    public TripResponse update(String businessId, String userId, String tripId, TripUpdateRequest request) {
        gate.requireEnabled(businessId);
        Trip trip = requireTrip(businessId, tripId);
        requireOpen(trip);
        requireVersion(trip, request.version());
        Route route = requireActiveRoute(businessId, request.routeId());
        requireWindow(request.scheduledDeparture(), request.scheduledArrival());
        if (Trip.DEPARTED.equals(trip.getStatus())
                && (!route.getId().equals(trip.getRouteId())
                    || !request.scheduledDeparture().equals(trip.getScheduledDeparture())
                    || !request.scheduledArrival().equals(trip.getScheduledArrival()))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "This trip has left. Only its notes can change now.");
        }

        TripResponse before = toResponse(businessId, trip, staffNames(businessId));
        String vehicleId = blank(request.vehicleId());
        if (vehicleId != null && !vehicleId.equals(trip.getVehicleId())) {
            lockAndCheckVehicle(businessId, vehicleId, request.scheduledDeparture(), request.scheduledArrival(), trip.getId());
            if (trip.isOpen() && Trip.DEPARTED.equals(trip.getStatus())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "This trip has left. Its vehicle cannot change now.");
            }
            trip.setVehicleId(vehicleId);
            if (Trip.PLANNED.equals(trip.getStatus())) {
                trip.setStatus(Trip.ASSIGNED);
            }
        } else if (vehicleId == null && trip.getVehicleId() != null) {
            // Unassigning is only allowed before the trip leaves.
            if (!Trip.PLANNED.equals(trip.getStatus()) && !Trip.ASSIGNED.equals(trip.getStatus())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "This trip has already been dispatched.");
            }
            endCrew(businessId, trip.getId());
            trip.setVehicleId(null);
            trip.setStatus(Trip.PLANNED);
        }
        trip.setRouteId(route.getId());
        trip.setBranchId(blank(request.branchId()) == null ? trip.getBranchId() : blank(request.branchId()));
        trip.setScheduledDeparture(request.scheduledDeparture());
        trip.setScheduledArrival(request.scheduledArrival());
        trip.setServiceDate(serviceDateOf(businessId, request.scheduledDeparture()));
        trip.setNotes(blank(request.notes()));
        // A moved window can put the crew on top of another trip, so the crew is re-checked too.
        requireCrewStillFree(businessId, trip);

        Trip saved = trips.save(trip);
        TripResponse after = toResponse(businessId, saved, staffNames(businessId));
        audit(businessId, userId, AuditEventTypes.TRANSPORT_TRIP_UPDATED, saved.getId(),
                route.getName() + " " + saved.getServiceDate(), before, after);
        return after;
    }

    /** Gives the trip a vehicle and a crew. Re-assignment ends the old crew rows and starts new ones. */
    @Transactional
    public TripResponse assign(String businessId, String userId, String tripId, TripAssignmentRequest request) {
        gate.requireEnabled(businessId);
        Trip trip = requireTrip(businessId, tripId);
        requireOpen(trip);
        requireVersion(trip, request.version());
        if (Trip.DEPARTED.equals(trip.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "This trip has left. End it before changing its crew.");
        }
        TripResponse before = toResponse(businessId, trip, staffNames(businessId));
        assignInternal(businessId, trip, request.vehicleId(), request.crew(), userId);
        Trip saved = trips.save(trip);
        TripResponse after = toResponse(businessId, saved, staffNames(businessId));
        audit(businessId, userId, AuditEventTypes.TRANSPORT_TRIP_ASSIGNED, saved.getId(),
                (saved.getVehicleId() == null ? "" : saved.getVehicleId()) + " " + saved.getServiceDate(),
                before, after);
        return after;
    }

    // ------------------------------------------------------------------ lifecycle

    @Transactional
    public TripResponse depart(String businessId, String userId, String tripId, TripDepartRequest request) {
        gate.requireEnabled(businessId);
        Trip trip = requireTrip(businessId, tripId);
        requireVersion(trip, request.version());
        if (!Trip.ASSIGNED.equals(trip.getStatus()) && !Trip.INSPECTED.equals(trip.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    Trip.PLANNED.equals(trip.getStatus())
                            ? "Give this trip a vehicle and a crew before it leaves."
                            : "This trip cannot leave from " + trip.getStatus().toLowerCase() + ".");
        }
        if (trip.getVehicleId() == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This trip has no vehicle.");
        }
        Vehicle vehicle = vehicles.findByIdAndBusinessId(trip.getVehicleId(), businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "No such vehicle."));
        if (request.odometerKm() < vehicle.getOdometerKm()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "The odometer cannot be below this vehicle's last reading (" + vehicle.getOdometerKm() + " km).");
        }
        Instant at = request.at() == null ? Instant.now() : request.at();
        if (at.isBefore(trip.getScheduledDeparture().minus(Duration.ofHours(MAX_TRIP_HOURS)))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "That departure time is nowhere near the scheduled window.");
        }

        trip.setStatus(Trip.DEPARTED);
        trip.setActualDeparture(at);
        trip.setOdometerOpenKm(request.odometerKm());
        vehicle.setStatus(Vehicle.STATUS_ON_TRIP);
        vehicle.setOdometerKm(request.odometerKm());
        vehicles.save(vehicle);

        Trip saved = trips.save(trip);
        TripResponse response = toResponse(businessId, saved, staffNames(businessId));
        audit(businessId, userId, AuditEventTypes.TRANSPORT_TRIP_DEPARTED, saved.getId(),
                vehicle.getRegistration() + " " + saved.getServiceDate(), null, response);
        return response;
    }

    @Transactional
    public TripResponse complete(String businessId, String userId, String tripId, TripCompleteRequest request) {
        gate.requireEnabled(businessId);
        Trip trip = requireTrip(businessId, tripId);
        requireVersion(trip, request.version());
        if (!Trip.DEPARTED.equals(trip.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Only a trip that has left can be completed.");
        }
        int open = trip.getOdometerOpenKm() == null ? 0 : trip.getOdometerOpenKm();
        if (request.odometerKm() < open) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "The closing odometer cannot be below the opening one (" + open + " km).");
        }
        Instant at = request.at() == null ? Instant.now() : request.at();
        if (trip.getActualDeparture() != null && at.isBefore(trip.getActualDeparture())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "A trip cannot arrive before it left.");
        }

        trip.setStatus(Trip.COMPLETED);
        trip.setActualArrival(at);
        trip.setOdometerCloseKm(request.odometerKm());
        if (trip.getVehicleId() != null) {
            vehicles.findByIdAndBusinessId(trip.getVehicleId(), businessId).ifPresent(vehicle -> {
                vehicle.setStatus(Vehicle.STATUS_AVAILABLE);
                vehicle.setOdometerKm(Math.max(vehicle.getOdometerKm(), request.odometerKm()));
                vehicles.save(vehicle);
            });
        }
        endCrew(businessId, trip.getId());

        Trip saved = trips.save(trip);
        TripResponse response = withWarning(
                toResponse(businessId, saved, staffNames(businessId)),
                odometerWarning(open, saved.getOdometerCloseKm()));
        audit(businessId, userId, AuditEventTypes.TRANSPORT_TRIP_COMPLETED, saved.getId(),
                saved.getServiceDate().toString(), null, response);
        return response;
    }

    /** Ends a trip early. The vehicle goes back into service and the reason is kept. */
    @Transactional
    public TripResponse abort(String businessId, String userId, String tripId, TripAbortRequest request) {
        gate.requireEnabled(businessId);
        Trip trip = requireTrip(businessId, tripId);
        requireVersion(trip, request.version());
        if (trip.isTerminal()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This trip is already finished.");
        }
        TripResponse before = toResponse(businessId, trip, staffNames(businessId));
        if (trip.getVehicleId() != null) {
            vehicles.findByIdAndBusinessId(trip.getVehicleId(), businessId).ifPresent(vehicle -> {
                if (Vehicle.STATUS_ON_TRIP.equals(vehicle.getStatus())) {
                    vehicle.setStatus(Vehicle.STATUS_AVAILABLE);
                    vehicles.save(vehicle);
                }
            });
        }
        endCrew(businessId, trip.getId());
        trip.setStatus(Trip.ABORTED);
        trip.setAbortReason(request.reason().trim());
        Trip saved = trips.save(trip);
        TripResponse after = toResponse(businessId, saved, staffNames(businessId));
        audit(businessId, userId, AuditEventTypes.TRANSPORT_TRIP_ABORTED, saved.getId(),
                request.reason().trim(), before, after);
        return after;
    }

    /**
     * Closes a trip. It needs reconciliation first, and reconciliation needs a verified collection
     * (M5), so today this always says what is missing rather than closing a trip whose cash nobody
     * has counted.
     */
    @Transactional
    public TripResponse close(String businessId, String userId, String tripId, long version) {
        gate.requireEnabled(businessId);
        Trip trip = requireTrip(businessId, tripId);
        requireVersion(trip, version);
        if (Trip.COMPLETED.equals(trip.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Reconcile this trip's collections before closing it. Collections arrive with the money milestone.");
        }
        if (!Trip.RECONCILED.equals(trip.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Only a reconciled trip can be closed.");
        }
        Trip saved = trips.save(trip);
        return toResponse(businessId, saved, staffNames(businessId));
    }

    // ------------------------------------------------------------------ helpers

    /**
     * The vehicle and crew assignment, shared by create and assign. Locks the vehicle row first, then
     * checks every overlap, so the check and the write cannot be split by another dispatcher.
     */
    private void assignInternal(String businessId, Trip trip, String vehicleId, List<CrewAssignment> crewAssignments,
                                String userId) {
        Vehicle vehicle = lockAndCheckVehicle(businessId, vehicleId, trip.getScheduledDeparture(),
                trip.getScheduledArrival(), trip.getId());
        if (!Vehicle.STATUS_AVAILABLE.equals(vehicle.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    vehicle.getRegistration() + " is " + vehicle.getStatus().toLowerCase().replace('_', ' ')
                            + ", not available.");
        }
        trip.setVehicleId(vehicle.getId());
        trip.setStatus(Trip.ASSIGNED);
        trips.save(trip);
        applyCrew(businessId, trip, crewAssignments);
    }

    private Vehicle lockAndCheckVehicle(String businessId, String vehicleId, Instant start, Instant end, String excludeTripId) {
        Vehicle vehicle = vehicles.lockByIdAndBusinessId(vehicleId, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "That vehicle is not one of this business's."));
        if (vehicle.isRetired()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, vehicle.getRegistration() + " is retired.");
        }
        List<Trip> clashes = trips.findVehicleOverlaps(businessId, vehicleId, start, end, excludeTripId);
        if (!clashes.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    vehicle.getRegistration() + " is already on a trip in that window ("
                            + clashes.getFirst().getServiceDate() + " " + clashes.getFirst().getStatus().toLowerCase()
                            + "). Move that trip, or choose another vehicle.");
        }
        return vehicle;
    }

    /**
     * Sets the active crew. One driver and one conductor; a person cannot hold two roles on the same
     * trip; nobody can be on two trips that overlap. Handing a role over ends the old row and writes
     * a new one, so the history keeps who drove when.
     */
    private void applyCrew(String businessId, Trip trip, List<CrewAssignment> assignments) {
        if (assignments != null) {
            Map<String, StaffProfile> staff = staffById(businessId);
            Map<String, Integer> roleCount = new HashMap<>();
            Set<String> people = new HashSet<>();
            for (CrewAssignment assignment : assignments) {
                String role = assignment.role();
                if (!Trip.CREW_ROLES.contains(role)) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown crew role: " + role);
                }
                StaffProfile profile = staff.get(assignment.staffProfileId());
                if (profile == null) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                            "That person is not on this business's staff.");
                }
                if (profile.getEmploymentStatus() != null
                        && !"ACTIVE".equalsIgnoreCase(profile.getEmploymentStatus())) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                            profile.getDisplayName() + " is not an active member of staff.");
                }
                if (!people.add(profile.getId())) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                            profile.getDisplayName() + " cannot hold two roles on one trip.");
                }
                int count = roleCount.merge(role, 1, Integer::sum);
                if (Trip.SINGLE_ROLES.contains(role) && count > 1) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                            "A trip has one " + role.toLowerCase() + ". Assign one person to that role.");
                }
                List<Trip> clashes = trips.findCrewOverlaps(businessId, profile.getId(),
                        trip.getScheduledDeparture(), trip.getScheduledArrival(), trip.getId());
                if (!clashes.isEmpty()) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT,
                            profile.getDisplayName() + " is already on another trip in that window.");
                }
            }
            endCrew(businessId, trip.getId());
            Instant now = Instant.now();
            for (CrewAssignment assignment : assignments) {
                TripCrew row = new TripCrew();
                row.setBusinessId(businessId);
                row.setTripId(trip.getId());
                row.setStaffProfileId(assignment.staffProfileId());
                row.setRole(assignment.role());
                row.setStartedAt(now);
                crew.save(row);
            }
        }
    }

    /** After a window or vehicle change, nobody already on this trip may now clash with another one. */
    private void requireCrewStillFree(String businessId, Trip trip) {
        List<TripCrew> active = crew.findByBusinessIdAndTripIdAndEndedAtIsNull(businessId, trip.getId());
        if (active.isEmpty()) {
            return;
        }
        Map<String, StaffProfile> staff = staffById(businessId);
        for (TripCrew row : active) {
            List<Trip> clashes = trips.findCrewOverlaps(businessId, row.getStaffProfileId(),
                    trip.getScheduledDeparture(), trip.getScheduledArrival(), trip.getId());
            if (!clashes.isEmpty()) {
                String name = staff.containsKey(row.getStaffProfileId())
                        ? staff.get(row.getStaffProfileId()).getDisplayName()
                        : "A crew member";
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        name + " is already on another trip in the new window.");
            }
        }
    }

    private void endCrew(String businessId, String tripId) {
        Instant now = Instant.now();
        for (TripCrew row : crew.findByBusinessIdAndTripIdAndEndedAtIsNull(businessId, tripId)) {
            row.setEndedAt(now);
            crew.save(row);
        }
    }

    /** The service day a departure belongs to: its Nairobi date, measured from the business's day start. */
    LocalDate serviceDateOf(String businessId, Instant departure) {
        int dayStartMinute = settingsService.get(businessId).getDayStartsAtMinute();
        ZonedDateTime local = departure.atZone(NAIROBI);
        return local.minusMinutes(dayStartMinute).toLocalDate();
    }

    private static String odometerWarning(int open, Integer close) {
        if (close == null) {
            return null;
        }
        int delta = close - open;
        if (delta == 0) {
            return "Opening and closing odometer readings are the same. Check the clock was read.";
        }
        if (delta > IMPLAUSIBLE_KM) {
            return "That is " + delta + " km in one trip. Check the odometer readings.";
        }
        return null;
    }

    private static TripResponse withWarning(TripResponse response, String warning) {
        if (warning == null) {
            return response;
        }
        return new TripResponse(response.id(), response.routeId(), response.routeName(), response.vehicleId(),
                response.registration(), response.branchId(), response.serviceDate(), response.status(),
                response.scheduledDeparture(), response.scheduledArrival(), response.actualDeparture(),
                response.actualArrival(), response.odometerOpenKm(), response.odometerCloseKm(),
                response.abortReason(), response.notes(), response.crew(), response.version(), warning);
    }

    private Trip requireTrip(String businessId, String tripId) {
        return trips.findByIdAndBusinessId(tripId, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "No such trip."));
    }

    private Route requireActiveRoute(String businessId, String routeId) {
        Route route = routes.findByIdAndBusinessId(routeId, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "That route is not one of this business's."));
        if (!route.isActive()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "That route is deactivated.");
        }
        return route;
    }

    private static void requireOpen(Trip trip) {
        if (trip.isTerminal()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This trip is already finished.");
        }
        if (Trip.COMPLETED.equals(trip.getStatus()) || Trip.RECONCILED.equals(trip.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This trip has already run.");
        }
    }

    private static void requireVersion(Trip trip, Long version) {
        if (version == null || version != trip.getVersion()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "This trip was changed elsewhere. Reload it and try again.");
        }
    }

    private static void requireWindow(Instant departure, Instant arrival) {
        if (departure == null || arrival == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "A trip needs a scheduled departure and arrival.");
        }
        if (!arrival.isAfter(departure)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "The arrival must be after the departure.");
        }
        if (Duration.between(departure, arrival).toHours() > MAX_TRIP_HOURS) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "That window is longer than " + MAX_TRIP_HOURS + " hours. Split the trip.");
        }
    }

    // ------------------------------------------------------------------ mapping

    private List<TripResponse> toResponses(String businessId, List<Trip> list,
                                           Map<String, Route> routeById, Map<String, Vehicle> vehicleById,
                                           Map<String, String> staffNames) {
        if (list.isEmpty()) {
            return List.of();
        }
        Map<String, List<TripCrew>> crewByTrip = new HashMap<>();
        List<String> ids = list.stream().map(Trip::getId).toList();
        for (TripCrew row : crew.findByBusinessIdAndTripIdIn(businessId, ids)) {
            crewByTrip.computeIfAbsent(row.getTripId(), key -> new ArrayList<>()).add(row);
        }
        List<TripResponse> out = new ArrayList<>(list.size());
        for (Trip trip : list) {
            out.add(toResponse(trip, routeById.get(trip.getRouteId()), vehicleById.get(trip.getVehicleId()),
                    crewByTrip.getOrDefault(trip.getId(), List.of()), staffNames, null));
        }
        return out;
    }

    private TripResponse toResponse(String businessId, Trip trip, Map<String, String> staffNames) {
        Route route = routes.findById(trip.getRouteId()).orElse(null);
        Vehicle vehicle = trip.getVehicleId() == null ? null
                : vehicles.findByIdAndBusinessId(trip.getVehicleId(), businessId).orElse(null);
        List<TripCrew> rows = crew.findByBusinessIdAndTripIdOrderByStartedAtAsc(businessId, trip.getId());
        return toResponse(trip, route, vehicle, rows, staffNames, null);
    }

    private static TripResponse toResponse(Trip trip, Route route, Vehicle vehicle, List<TripCrew> crewRows,
                                           Map<String, String> staffNames, String warning) {
        List<CrewResponse> crewResponses = crewRows.stream()
                .map(row -> new CrewResponse(
                        row.getId(),
                        row.getStaffProfileId(),
                        staffNames.getOrDefault(row.getStaffProfileId(), "Crew member"),
                        row.getRole(),
                        row.getStartedAt(),
                        row.getEndedAt()))
                .toList();
        return new TripResponse(
                trip.getId(),
                trip.getRouteId(),
                route == null ? null : route.getName(),
                trip.getVehicleId(),
                vehicle == null ? null : vehicle.getRegistration(),
                trip.getBranchId(),
                trip.getServiceDate(),
                trip.getStatus(),
                trip.getScheduledDeparture(),
                trip.getScheduledArrival(),
                trip.getActualDeparture(),
                trip.getActualArrival(),
                trip.getOdometerOpenKm(),
                trip.getOdometerCloseKm(),
                trip.getAbortReason(),
                trip.getNotes(),
                crewResponses,
                trip.getVersion(),
                warning);
    }

    private Map<String, Route> routesById(List<Trip> list) {
        Map<String, Route> map = new LinkedHashMap<>();
        for (Route route : routes.findAllById(list.stream().map(Trip::getRouteId).distinct().toList())) {
            map.put(route.getId(), route);
        }
        return map;
    }

    private Map<String, Vehicle> vehiclesById(List<Trip> list) {
        Map<String, Vehicle> map = new LinkedHashMap<>();
        List<String> ids = list.stream().map(Trip::getVehicleId).filter(id -> id != null).distinct().toList();
        if (ids.isEmpty()) {
            return map;
        }
        for (Vehicle vehicle : vehicles.findAllById(ids)) {
            map.put(vehicle.getId(), vehicle);
        }
        return map;
    }

    private Map<String, String> staffNames(String businessId) {
        Map<String, String> names = new HashMap<>();
        for (StaffProfile profile : staffProfiles.findProfilesByBusiness(businessId)) {
            names.put(profile.getId(), profile.getDisplayName());
        }
        return names;
    }

    private Map<String, StaffProfile> staffById(String businessId) {
        Map<String, StaffProfile> map = new HashMap<>();
        for (StaffProfile profile : staffProfiles.findProfilesByBusiness(businessId)) {
            map.put(profile.getId(), profile);
        }
        return map;
    }

    private void audit(String businessId, String userId, String eventType, String tripId,
                       String label, Object before, Object after) {
        try {
            auditEventPublisher.publish(auditEventBuilder
                    .builder(AuditEventCategory.SYSTEM, eventType, AuditEventSeverity.INFO)
                    .businessId(businessId)
                    .actor(userId, AuditEventActorType.USER)
                    .target("trip", tripId)
                    .targetLabel(label)
                    .source("transport")
                    .oldState(before)
                    .newState(after)
                    .build());
        } catch (Exception ex) {
            log.warn("Failed to audit {} business={} trip={}: {}", eventType, businessId, tripId, ex.toString());
        }
    }

    private static String blank(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
