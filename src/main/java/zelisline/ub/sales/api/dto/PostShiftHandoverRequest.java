package zelisline.ub.sales.api.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** The outgoing cashier names who takes the till. */
public record PostShiftHandoverRequest(@NotBlank @Size(max = 36) String toUserId) {
}
