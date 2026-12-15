package zelisline.ub.desktop.api.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * Order-pad lines exchanged between the till and the online shop. Used both
 * ways: the cloud serves rows changed since a cursor (including tombstones),
 * and the till posts its local creates, edits and tombstones.
 */
public record OrderPadSyncSnapshot(
        @Size(max = 500) @Valid List<OrderPadData> items
) {

    public record OrderPadData(
            @NotBlank @Size(max = 36) String id,
            @NotBlank @Size(max = 36) String branchId,
            @Size(max = 36) String itemId,
            @NotBlank @Size(max = 500) String itemName,
            BigDecimal quantity,
            @Size(max = 2000) String note,
            boolean ordered,
            @Size(max = 36) String orderedBy,
            Instant orderedAt,
            @NotBlank @Size(max = 36) String createdBy,
            Instant createdAt,
            @NotNull Instant updatedAt,
            Instant deletedAt
    ) {}
}
