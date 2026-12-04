package zelisline.ub.credits.api.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/** Owner's view of the till/cloud customer-balance cut-over and movement sync (ADR 0078 §3). */
public record CustomerMovementSyncResponse(
        /** none | requested | compared | resolved | active */
        String status,
        Instant requestedAt,
        Instant comparedAt,
        Instant resolvedAt,
        Instant activatedAt,
        List<Line> lines,
        List<Flagged> flagged
) {

    public record Totals(BigDecimal owed, BigDecimal wallet, Integer points, Instant changedAt) {}

    public record Line(
            String customerId,
            String customerName,
            Totals till,
            Totals online,
            /** till | cloud: the side changed most recently */
            String suggestedSide,
            String chosenSide
    ) {}

    /** Received movements took a wallet or points below zero, or a tab over its limit (D2, D6). */
    public record Flagged(
            String customerId,
            String customerName,
            BigDecimal owed,
            BigDecimal creditLimit,
            BigDecimal wallet,
            int points
    ) {}

    public record ResolveRequest(List<Choice> choices) {}

    public record Choice(String customerId, String side) {}
}
