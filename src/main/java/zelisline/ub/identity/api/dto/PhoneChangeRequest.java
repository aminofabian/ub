package zelisline.ub.identity.api.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record PhoneChangeRequest(@NotBlank @Size(max = 50) String phone) {
}
