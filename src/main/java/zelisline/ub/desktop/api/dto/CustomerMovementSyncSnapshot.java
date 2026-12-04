package zelisline.ub.desktop.api.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * Customer tab, wallet and loyalty movements travelling between a Kiosk Desktop till and the cloud
 * (ADR 0078 §2). Each row keeps its own id; the customer replaces the side-specific account id;
 * {@code delta} is the signed change it made to its total. Same shape both ways.
 */
public record CustomerMovementSyncSnapshot(
        /** The PC (its local business id) the batch is from or for. */
        @NotBlank @Size(max = 64) String tillId,
        @Valid @Size(max = 500) List<Movement> movements,
        /** Cloud -> till: the cursor after the last row, and whether more rows follow. */
        Instant nextAt,
        String nextId,
        Boolean more
) {

    public record Movement(
            @NotBlank @Size(max = 36) String id,
            /** credit | wallet | loyalty */
            @NotBlank String kind,
            @NotBlank @Size(max = 36) String customerId,
            @Size(max = 36) String saleId,
            @NotBlank @Size(max = 40) String txnType,
            /** Money for credit and wallet; points for loyalty. */
            BigDecimal amount,
            @NotNull BigDecimal delta,
            Instant createdAt
    ) {}

    public record Ack(List<Outcome> outcomes) {}

    public record Outcome(
            String id,
            /** applied | already_had | refused. A row left out is not settled yet: send it again. */
            String outcome,
            String detail
    ) {}

    /** Till -> cloud at cut-over: the till's totals at its cut. */
    public record CutoverSnapshot(
            @NotBlank @Size(max = 64) String tillId,
            @NotNull Instant takenAt,
            @Valid @Size(max = 100000) List<CustomerTotals> customers
    ) {}

    public record CustomerTotals(
            @NotBlank @Size(max = 36) String customerId,
            BigDecimal owed,
            BigDecimal wallet,
            Integer points,
            Instant changedAt
    ) {}

    /** Cloud -> till: where the cut-over stands, and the till's adjustments once the owner has chosen. */
    public record CutoverStatus(
            /** none | requested | compared | resolved | active */
            String status,
            /** The PC the cut-over was done with (null until the till's snapshot arrives). */
            String tillId,
            /** The till's cut the comparison used; the till refuses to finish against any other. */
            Instant tillFloorAt,
            Instant cloudFloorAt,
            List<TillAdjustment> adjustments
    ) {}

    public record TillAdjustment(
            String lineId,
            String customerId,
            BigDecimal owedDelta,
            BigDecimal walletDelta,
            int pointsDelta,
            String creditRowId,
            String walletRowId,
            String loyaltyRowId
    ) {}

    public record TillRef(@NotBlank @Size(max = 64) String tillId) {}
}
