package zelisline.ub.transport.api.dto;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** The fleet API's shapes: vehicles, their owners, their papers, and the import result. */
public final class TransportFleetDtos {

    private TransportFleetDtos() {}

    /** One page of the fleet, in the shape the list screen reads. */
    public record VehiclePage(
            List<VehicleResponse> items,
            int page,
            int size,
            long total,
            int totalPages) {
    }

    /** A vehicle as a list or a drawer shows it. */
    public record VehicleResponse(
            String id,
            /** The plate as a person writes it: "KDA 123A". */
            String registration,
            String category,
            int approvedCapacity,
            String make,
            String model,
            Integer modelYear,
            String chassisNo,
            String engineNo,
            String fuelType,
            String ownership,
            String ownerId,
            String ownerName,
            String ownerPhone,
            String revenueModel,
            String status,
            int odometerKm,
            boolean active,
            /** Send this back on an update; a stale value is refused with 409. */
            long version,
            Instant createdAt) {
    }

    public record VehicleRequest(
            @NotBlank @Size(max = 32) String registration,
            @Pattern(regexp = "MATATU|TUK_TUK|COACH|SCHOOL|TOUR|TAXI") String category,
            @NotNull @Min(1) @Max(100) Integer approvedCapacity,
            @Size(max = 80) String make,
            @Size(max = 80) String model,
            @Min(1950) @Max(2100) Integer modelYear,
            @Size(max = 64) String chassisNo,
            @Size(max = 64) String engineNo,
            @Pattern(regexp = "|PETROL|DIESEL|ELECTRIC|HYBRID") String fuelType,
            @Pattern(regexp = "OWNED|LEASED|THIRD_PARTY") String ownership,
            String ownerId,
            @Pattern(regexp = "OWNER_OPERATOR") String revenueModel,
            @Min(0) Integer odometerKm) {
    }

    /** Everything from the create request plus the version the editor was looking at. */
    public record VehicleUpdateRequest(
            @NotBlank @Size(max = 32) String registration,
            @Pattern(regexp = "MATATU|TUK_TUK|COACH|SCHOOL|TOUR|TAXI") String category,
            @NotNull @Min(1) @Max(100) Integer approvedCapacity,
            @Size(max = 80) String make,
            @Size(max = 80) String model,
            @Min(1950) @Max(2100) Integer modelYear,
            @Size(max = 64) String chassisNo,
            @Size(max = 64) String engineNo,
            @Pattern(regexp = "|PETROL|DIESEL|ELECTRIC|HYBRID") String fuelType,
            @Pattern(regexp = "OWNED|LEASED|THIRD_PARTY") String ownership,
            String ownerId,
            @Min(0) Integer odometerKm,
            @NotNull Long version) {
    }

    /** IN_USE is {@code ON_TRIP}: a dispatcher sets it, a person does not. */
    public record VehicleStatusRequest(
            @NotNull @Pattern(regexp = "AVAILABLE|MAINTENANCE|GROUNDED") String status,
            @Size(max = 300) String reason) {
    }

    public record RetireVehicleRequest(@Size(max = 300) String reason) {
    }

    public record VehicleOwnerRequest(
            @NotBlank @Size(max = 160) String name,
            @Size(max = 32) String phone,
            String customerId,
            @Size(max = 500) String payoutNotes,
            @Size(max = 1000) String notes) {
    }

    public record VehicleOwnerResponse(
            String id,
            String name,
            String phone,
            String customerId,
            String payoutNotes,
            String notes,
            boolean active,
            long vehicleCount) {
    }

    public record VehicleDocumentRequest(
            @NotNull @Pattern(regexp = "INSURANCE|PSV|INSPECTION|PERMIT|OTHER") String docType,
            @Size(max = 64) String number,
            @Size(max = 120) String issuer,
            LocalDate issuedOn,
            LocalDate expiresOn,
            @Size(max = 1000) String notes) {
    }

    public record VehicleDocumentResponse(
            String id,
            String vehicleId,
            String docType,
            String number,
            String issuer,
            LocalDate issuedOn,
            LocalDate expiresOn,
            String fileUrl,
            boolean active,
            /** EXPIRED, EXPIRING or VALID as of today in Nairobi; null when the paper has no expiry. */
            String state) {
    }

    /** One paper that has a problem, and what the problem is. */
    public record VehicleDocumentIssue(
            String docType,
            String number,
            LocalDate expiresOn,
            String state) {
    }

    /**
     * Whether a vehicle may legally carry passengers today, derived from its current papers.
     * {@code blocking} says whether this tenant's settings turn that into a refused dispatch —
     * the refusal itself lands with trips (M4).
     */
    public record VehicleRoadWorthiness(
            String vehicleId,
            String registration,
            /** True when a gating paper is current and none has lapsed. */
            boolean roadLegal,
            /** How many gating papers are on file — 0 means nothing has been recorded yet. */
            int documentsOnFile,
            /** Whether this tenant's settings turn a lapsed paper into a refused dispatch (from M4). */
            boolean blocking,
            List<VehicleDocumentIssue> issues) {
    }

    /** One row the import could not take, and why. */
    public record ImportRowError(int row, String message) {
    }

    /**
     * The result of a fleet CSV import. A dry run reads and validates without writing, so the
     * preview and the real run report the same numbers. Re-running a file is safe: a registration
     * that already exists is updated, not duplicated.
     */
    public record FleetImportResponse(
            boolean dryRun,
            int total,
            int created,
            int updated,
            int skipped,
            List<ImportRowError> errors,
            List<String> warnings) {
    }
}
