package zelisline.ub.sales.api.dto;

import java.math.BigDecimal;
import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * The incoming cashier's count of the drawer and their PIN. When denominations are sent their
 * total is the count; {@code countedCash} is then ignored.
 */
public record PostAcceptHandoverRequest(
        @NotNull @DecimalMin(value = "0", inclusive = true) BigDecimal countedCash,
        @Valid List<DenominationEntry> denominations,
        @NotBlank @Size(max = 32) String pin,
        @Size(max = 2000) String notes
) {
}
