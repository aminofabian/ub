package zelisline.ub.desktop.device;

import org.springframework.context.annotation.Profile;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import zelisline.ub.platform.security.CurrentTenantUser;

/**
 * Settings → Desktop → "Printing from websites" (ADR 0075). Lists the sites
 * allowed to use this PC's print bridge and the ones waiting, and relays the
 * owner's allow / remove / don't-allow clicks to the shell.
 *
 * <p>The list belongs to the PC (the bridge serves every browser on it), not to
 * tenant data, so access is gated on the settings permission, like Updates.
 * Which sites can be allowed at all (https only, not kiosk.ke or loopback) is
 * decided by the shell; a refusal comes back as 400 with {@code rejected}.
 *
 * <p>{@code GET} never fails: an unreachable shell is HTTP 200 with
 * {@code unavailable: true} so the page can say so.
 */
@RestController
@Profile("desktop")
@RequestMapping("/api/v1/desktop/devices/print-bridge-sites")
@RequiredArgsConstructor
@Validated
public class PrintBridgeSitesController {

    private final PrintBridgeSitesClient client;

    /** One site, as the browser shows it: {@code https://shop.example.co.ke}. */
    public record SiteRequest(@NotBlank @Size(max = 300) String origin) {
    }

    @GetMapping
    @PreAuthorize("hasPermission(null, 'business.manage_settings')")
    public ResponseEntity<String> list(HttpServletRequest request) {
        CurrentTenantUser.requireHuman(request);
        PrintBridgeSitesClient.Reply reply = client.list();
        return json(reply.status() == 502 ? 200 : reply.status(), reply.json());
    }

    @PostMapping("/approve")
    @PreAuthorize("hasPermission(null, 'business.manage_settings')")
    public ResponseEntity<String> approve(HttpServletRequest request, @Valid @RequestBody SiteRequest body) {
        CurrentTenantUser.requireHuman(request);
        return relay(client.approve(body.origin()));
    }

    @PostMapping("/remove")
    @PreAuthorize("hasPermission(null, 'business.manage_settings')")
    public ResponseEntity<String> remove(HttpServletRequest request, @Valid @RequestBody SiteRequest body) {
        CurrentTenantUser.requireHuman(request);
        return relay(client.remove(body.origin()));
    }

    @PostMapping("/dismiss")
    @PreAuthorize("hasPermission(null, 'business.manage_settings')")
    public ResponseEntity<String> dismiss(HttpServletRequest request, @Valid @RequestBody SiteRequest body) {
        CurrentTenantUser.requireHuman(request);
        return relay(client.dismiss(body.origin()));
    }

    static ResponseEntity<String> relay(PrintBridgeSitesClient.Reply reply) {
        return json(reply.status(), reply.json());
    }

    private static ResponseEntity<String> json(int status, String body) {
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON).body(body);
    }
}
