package zelisline.ub.transport.api.dto;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** The trips API's shapes: one departure, its crew, and the day board. */
public final class TransportTripDtos {

    private TransportTripDtos() {}

    public record CrewResponse(
            String id,
            String staffProfileId,
            String name,
            /** DRIVER, CONDUCTOR, ATTENDANT or GUIDE. */
            String role,
            Instant startedAt,
            Instant endedAt) {
    }

    public record CrewAssignment(
            @NotBlank String staffProfileId,
            @NotNull @Pattern(regexp = "DRIVER|CONDUCTOR|ATTENDANT|GUIDE") String role) {
    }

    /** One departure, as the board and the drawer show it. */
    public record TripResponse(
            String id,
            String routeId,
            String routeName,
            String vehicleId,
            /** The plate, when a vehicle is assigned. */
            String registration,
            String branchId,
            LocalDate serviceDate,
            String status,
            Instant scheduledDeparture,
            Instant scheduledArrival,
            Instant actualDeparture,
            Instant actualArrival,
            Integer odometerOpenKm,
            Integer odometerCloseKm,
            String abortReason,
            String notes,
            List<CrewResponse> crew,
            /** Send this back on the next action; a stale value is refused with 409. */
            long version,
            /** A sanity note about the odometer (implausible distance), or null. It never blocks. */
            String warning) {
    }

    public record TripRequest(
            @NotBlank String routeId,
            String vehicleId,
            @NotNull Instant scheduledDeparture,
            @NotNull Instant scheduledArrival,
            @Size(max = 64) String clientTripId,
            String branchId,
            @Size(max = 1000) String notes,
            List<CrewAssignment> crew) {
    }

    public record TripUpdateRequest(
            @NotBlank String routeId,
            String vehicleId,
            @NotNull Instant scheduledDeparture,
            @NotNull Instant scheduledArrival,
            String branchId,
            @Size(max = 1000) String notes,
            @NotNull Long version) {
    }

    public record TripAssignmentRequest(
            @NotBlank String vehicleId,
            List<CrewAssignment> crew,
            @NotNull Long version) {
    }

    /** The reading on the clock as the vehicle leaves; it may not be below the vehicle's last one. */
    public record TripDepartRequest(
            @NotNull @Min(0) Integer odometerKm,
            Instant at,
            @NotNull Long version) {
    }

    public record TripCompleteRequest(
            @NotNull @Min(0) Integer odometerKm,
            Instant at,
            @NotNull Long version) {
    }

    public record TripAbortRequest(
            @NotBlank @Size(max = 300) String reason,
            @NotNull Long version) {
    }

    public record TripCloseRequest(@NotNull Long version) {
    }

    public record BoardVehicle(
            String id,
            String registration,
            String status,
            int capacity,
            /** The last reading keyed for this vehicle, to start a departure from. */
            int odometerKm) {
    }

    public record BoardCrew(
            String staffProfileId,
            String name,
            String title) {
    }

    /**
     * The day in one round trip: the vehicles, the trips on the service date and the people who
     * could crew them. The board is derived from the operational tables, never stored.
     */
    public record TripBoard(
            LocalDate date,
            List<BoardVehicle> vehicles,
            List<TripResponse> trips,
            List<BoardCrew> crew) {
    }
}
