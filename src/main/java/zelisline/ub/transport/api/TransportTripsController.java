package zelisline.ub.transport.api;

import java.time.LocalDate;
import java.util.List;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import zelisline.ub.platform.security.CurrentTenantUser;
import zelisline.ub.platform.security.TenantPrincipal;
import zelisline.ub.tenancy.api.TenantRequestIds;
import zelisline.ub.transport.api.dto.TransportTripDtos.TripAbortRequest;
import zelisline.ub.transport.api.dto.TransportTripDtos.TripAssignmentRequest;
import zelisline.ub.transport.api.dto.TransportTripDtos.TripBoard;
import zelisline.ub.transport.api.dto.TransportTripDtos.TripCloseRequest;
import zelisline.ub.transport.api.dto.TransportTripDtos.TripCompleteRequest;
import zelisline.ub.transport.api.dto.TransportTripDtos.TripDepartRequest;
import zelisline.ub.transport.api.dto.TransportTripDtos.TripRequest;
import zelisline.ub.transport.api.dto.TransportTripDtos.TripResponse;
import zelisline.ub.transport.api.dto.TransportTripDtos.TripUpdateRequest;
import zelisline.ub.transport.application.TransportTripService;

/**
 * The day's trips and the dispatch board (transport scope §8, milestone M4). Every action is its own
 * verb rather than a status field, so the state machine is enforced in one place and a stale client
 * gets a 409 instead of rewriting history.
 */
@Validated
@RestController
@RequestMapping("/api/v1/transport")
@RequiredArgsConstructor
public class TransportTripsController {

    private static final String READ = "hasPermission(null, 'transport.trips.dispatch')"
            + " or hasPermission(null, 'transport.fleet.read')"
            + " or hasPermission(null, 'transport.collections.declare')";
    private static final String MANAGE = "hasPermission(null, 'transport.trips.dispatch')";

    private final TransportTripService tripService;

    /** The board in one round trip: the day's trips, the live vehicles and the people who can crew. */
    @GetMapping("/trips/board")
    @PreAuthorize(READ)
    public TripBoard transportTripBoard(
            @RequestParam(required = false) LocalDate date, HttpServletRequest request) {
        return tripService.board(TenantRequestIds.resolveBusinessId(request), date);
    }

    @GetMapping("/trips")
    @PreAuthorize(READ)
    public List<TripResponse> transportTrips(
            @RequestParam(required = false) LocalDate date,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String vehicleId,
            HttpServletRequest request) {
        return tripService.list(TenantRequestIds.resolveBusinessId(request), date, status, vehicleId);
    }

    @GetMapping("/trips/{id}")
    @PreAuthorize(READ)
    public TripResponse transportTrip(@PathVariable String id, HttpServletRequest request) {
        return tripService.get(TenantRequestIds.resolveBusinessId(request), id);
    }

    @PostMapping("/trips")
    @PreAuthorize(MANAGE)
    public TripResponse transportCreateTrip(@Valid @RequestBody TripRequest body, HttpServletRequest request) {
        TenantPrincipal caller = CurrentTenantUser.requireHuman(request);
        return tripService.create(TenantRequestIds.resolveBusinessId(request), caller.userId(), body);
    }

    @PutMapping("/trips/{id}")
    @PreAuthorize(MANAGE)
    public TripResponse transportUpdateTrip(
            @PathVariable String id, @Valid @RequestBody TripUpdateRequest body, HttpServletRequest request) {
        TenantPrincipal caller = CurrentTenantUser.requireHuman(request);
        return tripService.update(TenantRequestIds.resolveBusinessId(request), caller.userId(), id, body);
    }

    @PostMapping("/trips/{id}/assign")
    @PreAuthorize(MANAGE)
    public TripResponse transportAssignTrip(
            @PathVariable String id, @Valid @RequestBody TripAssignmentRequest body, HttpServletRequest request) {
        TenantPrincipal caller = CurrentTenantUser.requireHuman(request);
        return tripService.assign(TenantRequestIds.resolveBusinessId(request), caller.userId(), id, body);
    }

    @PostMapping("/trips/{id}/depart")
    @PreAuthorize(MANAGE)
    public TripResponse transportDepartTrip(
            @PathVariable String id, @Valid @RequestBody TripDepartRequest body, HttpServletRequest request) {
        TenantPrincipal caller = CurrentTenantUser.requireHuman(request);
        return tripService.depart(TenantRequestIds.resolveBusinessId(request), caller.userId(), id, body);
    }

    @PostMapping("/trips/{id}/complete")
    @PreAuthorize(MANAGE)
    public TripResponse transportCompleteTrip(
            @PathVariable String id, @Valid @RequestBody TripCompleteRequest body, HttpServletRequest request) {
        TenantPrincipal caller = CurrentTenantUser.requireHuman(request);
        return tripService.complete(TenantRequestIds.resolveBusinessId(request), caller.userId(), id, body);
    }

    @PostMapping("/trips/{id}/abort")
    @PreAuthorize(MANAGE)
    public TripResponse transportAbortTrip(
            @PathVariable String id, @Valid @RequestBody TripAbortRequest body, HttpServletRequest request) {
        TenantPrincipal caller = CurrentTenantUser.requireHuman(request);
        return tripService.abort(TenantRequestIds.resolveBusinessId(request), caller.userId(), id, body);
    }

    /** Closes a reconciled trip. Refused until collections exist, with the reason named. */
    @PostMapping("/trips/{id}/close")
    @PreAuthorize(MANAGE)
    public TripResponse transportCloseTrip(
            @PathVariable String id, @Valid @RequestBody TripCloseRequest body, HttpServletRequest request) {
        TenantPrincipal caller = CurrentTenantUser.requireHuman(request);
        return tripService.close(TenantRequestIds.resolveBusinessId(request), caller.userId(), id, body.version());
    }
}
