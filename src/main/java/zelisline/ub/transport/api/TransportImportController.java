package zelisline.ub.transport.api;

import java.io.IOException;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import zelisline.ub.platform.security.CurrentTenantUser;
import zelisline.ub.platform.security.TenantPrincipal;
import zelisline.ub.tenancy.api.TenantRequestIds;
import zelisline.ub.transport.api.dto.TransportFleetDtos.FleetImportResponse;
import zelisline.ub.transport.api.dto.TransportRouteDtos.RouteImportResponse;
import zelisline.ub.transport.application.TransportRouteService;
import zelisline.ub.transport.application.TransportVehicleImportService;

/**
 * The fleet CSV import: a dry run to see what a file would do, then the same call with
 * {@code dryRun=false} to do it. Routes and fares are not part of this file.
 */
@Validated
@RestController
@RequestMapping("/api/v1/transport")
@RequiredArgsConstructor
public class TransportImportController {

    private static final String MANAGE = "hasPermission(null, 'transport.fleet.manage')";
    private static final String ROUTES_MANAGE = "hasPermission(null, 'transport.routes.manage')";

    private final TransportVehicleImportService importService;
    private final TransportRouteService routeService;

    @PostMapping(value = "/vehicles/import", consumes = "multipart/form-data")
    @PreAuthorize(MANAGE)
    public FleetImportResponse transportImportVehicles(
            @RequestPart("file") MultipartFile file,
            @RequestParam(defaultValue = "true") boolean dryRun,
            HttpServletRequest request) throws IOException {
        TenantPrincipal caller = CurrentTenantUser.requireHuman(request);
        return importService.importCsv(
                TenantRequestIds.resolveBusinessId(request), caller.userId(), file.getBytes(), dryRun);
    }

    /**
     * Routes, stages and fares in one long-format CSV: a stage row names a stage, a fare row names
     * two stages and an amount. The same dry-run-then-import shape as the fleet file.
     */
    @PostMapping(value = "/routes/import", consumes = "multipart/form-data")
    @PreAuthorize(ROUTES_MANAGE)
    public RouteImportResponse transportImportRoutes(
            @RequestPart("file") MultipartFile file,
            @RequestParam(defaultValue = "true") boolean dryRun,
            HttpServletRequest request) throws IOException {
        TenantPrincipal caller = CurrentTenantUser.requireHuman(request);
        return routeService.importCsv(
                TenantRequestIds.resolveBusinessId(request), caller.userId(), file.getBytes(), dryRun);
    }
}
