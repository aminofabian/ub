package zelisline.ub.payments.api.dto;

import java.math.BigDecimal;
import java.util.List;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

/**
 * @param slot optional id of the cart tab this await belongs to. With it, the till keeps one
 *             open await per tab; without it, one per till (see ADR 0059).
 * @param liveSlots optional ids of the tabs still open on this till; this till's awaits for
 *                  any other tab are closed.
 */
public record PosTillAwaitRequest(
        @NotNull @Positive BigDecimal amount,
        String phoneNumber,
        @Size(max = 64) String slot,
        @Size(max = 32) List<@Size(max = 64) String> liveSlots
) {
}
