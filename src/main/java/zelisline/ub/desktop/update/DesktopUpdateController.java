package zelisline.ub.desktop.update;

import org.springframework.context.annotation.Profile;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import zelisline.ub.platform.security.CurrentTenantUser;

/**
 * Settings → Desktop → "Updates" (scope D1, {@code docs/desktop/AUTO_UPDATE.md}).
 *
 * <p>Thin pass-through to the shell's updater: the shell checks, downloads and
 * installs; this JVM only relays the owner's clicks (the UI cannot reach the
 * shell directly). No tenant data is read or written — the till runs one
 * business and the update applies to the whole PC — so access is gated on the
 * settings permission only.
 *
 * <p>{@code GET} never fails: an unreachable shell is reported as
 * {@code state: "unavailable"} with HTTP 200 so the page can render it.
 */
@RestController
@Profile("desktop")
@RequestMapping("/api/v1/desktop/update")
@RequiredArgsConstructor
public class DesktopUpdateController {

    private final DesktopUpdateClient client;

    @GetMapping
    @PreAuthorize("hasPermission(null, 'business.manage_settings')")
    public ResponseEntity<String> status(HttpServletRequest request) {
        CurrentTenantUser.requireHuman(request);
        DesktopUpdateClient.Reply reply = client.status();
        return json(reply.status() == 502 ? 200 : reply.status(), reply.json());
    }

    @PostMapping("/check")
    @PreAuthorize("hasPermission(null, 'business.manage_settings')")
    public ResponseEntity<String> check(HttpServletRequest request) {
        CurrentTenantUser.requireHuman(request);
        return relay(client.check());
    }

    /** Starts a background download; the till keeps selling meanwhile. */
    @PostMapping("/download")
    @PreAuthorize("hasPermission(null, 'business.manage_settings')")
    public ResponseEntity<String> download(HttpServletRequest request) {
        CurrentTenantUser.requireHuman(request);
        return relay(client.download());
    }

    /**
     * Stops the till (this JVM included) and runs the installer, which reopens
     * Kiosk. Answers 202 before the shutdown starts.
     */
    @PostMapping("/install")
    @PreAuthorize("hasPermission(null, 'business.manage_settings')")
    public ResponseEntity<String> install(HttpServletRequest request) {
        CurrentTenantUser.requireHuman(request);
        return relay(client.install());
    }

    private static ResponseEntity<String> relay(DesktopUpdateClient.Reply reply) {
        return json(reply.status(), reply.json());
    }

    private static ResponseEntity<String> json(int status, String body) {
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON).body(body);
    }
}
