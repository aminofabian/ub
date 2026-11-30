package zelisline.ub.identity.api.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record ProfileUnlockRequest(@NotBlank @Size(max = 12) String code) {
}
