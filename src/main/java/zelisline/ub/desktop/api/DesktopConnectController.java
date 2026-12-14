package zelisline.ub.desktop.api;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import zelisline.ub.desktop.api.dto.DesktopConnectRequest;
import zelisline.ub.desktop.api.dto.DesktopConnectResponse;
import zelisline.ub.desktop.application.DesktopCloudSessionRepairService;
import zelisline.ub.desktop.application.DesktopConnectService;
import zelisline.ub.platform.security.CurrentTenantUser;

/**
 * "Sign in with my online shop" — first-run alternative to the create-shop
 * wizard (see {@code DesktopConnectService}). Like the setup endpoint it is
 * unauthenticated (no local users exist yet) and idempotent on the service
 * side (409 once the install is initialized).
 */
@RestController
@Profile("desktop")
@RequestMapping("/api/v1/desktop")
@RequiredArgsConstructor
public class DesktopConnectController {

    private final DesktopConnectService desktopConnectService;
    private final DesktopCloudSessionRepairService desktopCloudSessionRepairService;

    @PostMapping("/connect")
    public DesktopConnectResponse connect(
            @Valid @RequestBody DesktopConnectRequest request) {
        return desktopConnectService.connect(request);
    }

    /** Re-authenticate an existing install when the cloud session expires. */
    @PostMapping("/reconnect")
    public DesktopConnectResponse reconnect(
            @Valid @RequestBody DesktopConnectRequest request) {
        return desktopConnectService.reconnect(request);
    }

    /**
     * Refresh tokens from {@code cloud-sync.json} without a password. Returns
     * 409 when refresh is impossible — UI then falls back to password reconnect.
     */
    @PostMapping("/reconnect/refresh")
    public DesktopConnectResponse refreshStoredSession() {
        return desktopConnectService
            .refreshStoredSession()
            .orElseThrow(() -> new org.springframework.web.server.ResponseStatusException(
                org.springframework.http.HttpStatus.CONFLICT,
                "Online session could not be refreshed — sign in again"
            ));
    }

    /**
     * Dashboard auto-repair. Local-staff authenticated: uses the remembered
     * owner/admin sign-in for the current local user (never sent back, never
     * logged) to refresh or re-link the online-shop session. Also answers
     * whether the UI should open the shop sign-in dialog.
     */
    @PreAuthorize("isAuthenticated()")
    @PostMapping("/reconnect/auto")
    public SessionRepairResponse repairStoredSession(HttpServletRequest http) {
        var user = CurrentTenantUser.requireHuman(http);
        DesktopCloudSessionRepairService.RepairResult result =
            desktopCloudSessionRepairService.repairNow(user.userId());
        return new SessionRepairResponse(result.status().name(), result.message());
    }

    public record SessionRepairResponse(String status, String message) {
    }
}
