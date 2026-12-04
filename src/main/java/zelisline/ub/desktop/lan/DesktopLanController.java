package zelisline.ub.desktop.lan;

import org.springframework.context.annotation.Profile;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import lombok.RequiredArgsConstructor;

/**
 * LAN sharing endpoints for the desktop SKU
 * (see {@code DESKTOP_INSTALLATION.md} §11).
 *
 * <p>These require authentication. {@code /status} is safe to call from any
 * authenticated page; changing anything needs {@code business.manage_settings},
 * since any signed-in device on the shop network can reach these endpoints.
 */
@RestController
@Profile("desktop")
@RequestMapping("/api/v1/desktop/lan")
@RequiredArgsConstructor
public class DesktopLanController {

    private final DesktopLanService lanService;

    /** Current LAN status — connection URL, detected IPs, enabled state. */
    @GetMapping("/status")
    public LanStatus status() {
        return lanService.getStatus();
    }

    /**
     * Toggle LAN sharing on/off. Returns the new state with
     * {@code restartRequired = true} because the server must restart for the
     * bind address change to take effect.
     */
    @PostMapping("/toggle")
    @PreAuthorize("hasPermission(null, 'business.manage_settings')")
    public LanStatus toggle() {
        return lanService.toggle();
    }

    /**
     * The user has re-pointed the tablets at the current LAN address: stop
     * reporting {@link LanStatus#previousLanUrl()}.
     */
    @PostMapping("/acknowledge-address")
    @PreAuthorize("hasPermission(null, 'business.manage_settings')")
    public LanStatus acknowledgeAddress() {
        return lanService.acknowledgeAddress();
    }
}
