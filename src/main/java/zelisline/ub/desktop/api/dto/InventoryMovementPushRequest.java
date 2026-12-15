package zelisline.ub.desktop.api.dto;

import java.math.BigDecimal;
import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * Till-uploaded standalone stock actions. Each movement already exists on the
 * till under {@code id}; the cloud applies the delta to item stock and records
 * that same movement so the till can recognise it when the movement comes back
 * down. Reference types are limited to the actions owned by the till.
 */
public record InventoryMovementPushRequest(
        @NotNull @Size(max = 500) List<@Valid StockAction> movements
) {

    public record StockAction(
            @NotBlank @Size(max = 36) String id,
            @NotBlank @Size(max = 36) String itemId,
            @NotBlank @Size(max = 36) String branchId,
            @NotBlank @Size(max = 24) String movementType,
            @NotBlank @Size(max = 64) String referenceType,
            @NotBlank @Size(max = 36) String referenceId,
            @NotNull @DecimalMin(value = "-9999999999.9999") BigDecimal quantityDelta,
            BigDecimal unitCost,
            @Size(max = 255) String reason,
            @Size(max = 32) String wastageReason,
            @Size(max = 2000) String notes
    ) {}
}
