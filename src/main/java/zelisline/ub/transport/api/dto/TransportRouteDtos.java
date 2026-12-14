package zelisline.ub.transport.api.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** The routes API's shapes: a route, its stages, and the fares between them. */
public final class TransportRouteDtos {

    private TransportRouteDtos() {}

    public record RouteStageResponse(
            String id,
            /** 1-based position along the route. */
            int sequence,
            String name,
            boolean terminal) {
    }

    public record FareResponse(
            String id,
            String fromStageId,
            String toStageId,
            /** Whole shillings. */
            BigDecimal amount,
            /** An optional fare class (school, night); null is the ordinary fare. */
            String category,
            LocalDate validFrom,
            /** Null means open-ended. */
            LocalDate validTo) {
    }

    /** A route in the list: enough to choose one, ordered by name. */
    public record RouteSummary(
            String id,
            String name,
            String code,
            String direction,
            String branchId,
            boolean active,
            int stageCount,
            int fareCount,
            Instant createdAt) {
    }

    /** One route with its stages in order and every fare on it (the whole matrix, not only today's). */
    public record RouteDetail(
            String id,
            String name,
            String code,
            String direction,
            String branchId,
            String notes,
            boolean active,
            List<RouteStageResponse> stages,
            List<FareResponse> fares) {
    }

    public record RouteRequest(
            @NotBlank @Size(max = 120) String name,
            @Size(max = 32) String code,
            @Pattern(regexp = "|OUTBOUND|INBOUND|CIRCULAR") String direction,
            String branchId,
            @Size(max = 1000) String notes) {
    }

    public record RouteStageRequest(
            @NotBlank @Size(max = 120) String name,
            Boolean terminal) {
    }

    /** The full new order: stage ids from first to last. Every stage of the route must appear once. */
    public record StageOrderRequest(@NotNull List<String> stageIds) {
    }

    public record FareRequest(
            @NotBlank String fromStageId,
            @NotBlank String toStageId,
            @NotNull @DecimalMin("0") BigDecimal amount,
            String category,
            @NotNull LocalDate validFrom,
            LocalDate validTo,
            /** Write the mirror rule (to → from) with the same amount and window, in this transaction. */
            Boolean bothWays) {
    }

    /** An edit to an amount or a window; a null leaves that field as it is. */
    public record FareUpdateRequest(
            @DecimalMin("0") BigDecimal amount,
            LocalDate validFrom,
            LocalDate validTo,
            String category) {
    }

    /** The matrix for one date: only the rules in force that day. */
    public record RouteMatrixResponse(
            String routeId,
            /** The date the matrix was resolved for, Nairobi. */
            LocalDate on,
            List<RouteStageResponse> stages,
            List<FareResponse> fares) {
    }

    /** One answer to "what does stage 3 → stage 5 cost on this date?" */
    public record FareLookupResponse(
            String routeId,
            String fromStageId,
            String fromStage,
            String toStageId,
            String toStage,
            BigDecimal amount,
            String category,
            LocalDate validFrom,
            LocalDate validTo) {
    }

    /** What a routes CSV import did, or would do. */
    public record RouteImportResponse(
            boolean dryRun,
            int total,
            int routesCreated,
            int stagesCreated,
            int faresCreated,
            int skipped,
            List<TransportFleetDtos.ImportRowError> errors,
            List<String> warnings) {
    }
}
