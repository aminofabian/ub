package zelisline.ub.desktop.api.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Owner credentials required to reset this PC ("Set up this till again").
 * Reset drops the local database, so it must not be one click from the
 * login screen for whoever is standing at the till.
 */
public record DesktopResetRequest(
        @NotBlank @Size(max = 191) String email,
        @NotBlank @Size(max = 2048) String password
) {
}
