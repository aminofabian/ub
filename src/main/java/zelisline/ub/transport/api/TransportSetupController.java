package zelisline.ub.transport.api;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import zelisline.ub.tenancy.api.TenantRequestIds;
import zelisline.ub.transport.api.dto.TransportDtos.TransportSetupStatusResponse;
import zelisline.ub.transport.application.TransportSetupService;

/**
 * What this transport tenant still has to set up before its first trip. Read-only and derived, so
 * the screen can always say honestly what is missing (transport scope §4, milestone M1).
 */
@Validated
@RestController
@RequestMapping("/api/v1/transport")
@RequiredArgsConstructor
public class TransportSetupController {

    private static final String READ = "hasPermission(null, 'transport.settings.manage')"
            + " or hasPermission(null, 'transport.fleet.read')";

    private final TransportSetupService setupService;

    @GetMapping("/setup-status")
    @PreAuthorize(READ)
    public TransportSetupStatusResponse transportSetupStatus(HttpServletRequest request) {
        return setupService.status(TenantRequestIds.resolveBusinessId(request));
    }
}
