package zelisline.ub.transport.api;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import zelisline.ub.platform.security.CurrentTenantUser;
import zelisline.ub.platform.security.TenantPrincipal;
import zelisline.ub.tenancy.api.TenantRequestIds;
import zelisline.ub.transport.api.dto.TransportDtos.TransportSettingsRequest;
import zelisline.ub.transport.api.dto.TransportDtos.TransportSettingsResponse;
import zelisline.ub.transport.application.TransportSettingsService;

/**
 * How this transport business runs: its service day, targets, verification and dispatch rules
 * (transport scope §4). Tenant-scoped to the caller's own business, and only for a tenant whose
 * formats include transport.
 */
@Validated
@RestController
@RequestMapping("/api/v1/transport")
@RequiredArgsConstructor
public class TransportSettingsController {

    private static final String READ = "hasPermission(null, 'transport.settings.manage')"
            + " or hasPermission(null, 'transport.fleet.read')";
    private static final String MANAGE = "hasPermission(null, 'transport.settings.manage')";

    private final TransportSettingsService settingsService;

    @GetMapping("/settings")
    @PreAuthorize(READ)
    public TransportSettingsResponse transportSettings(HttpServletRequest request) {
        return settingsService.read(TenantRequestIds.resolveBusinessId(request));
    }

    /** Null leaves a field as it is; an empty category clears it. */
    @PatchMapping("/settings")
    @PreAuthorize(MANAGE)
    public TransportSettingsResponse updateTransportSettings(
            @Valid @RequestBody TransportSettingsRequest body, HttpServletRequest request) {
        TenantPrincipal caller = CurrentTenantUser.requireHuman(request);
        return settingsService.update(TenantRequestIds.resolveBusinessId(request), caller.userId(), body);
    }
}
