package zelisline.ub.transport.api;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import zelisline.ub.platform.security.CurrentTenantUser;
import zelisline.ub.platform.security.TenantPrincipal;
import zelisline.ub.tenancy.api.TenantRequestIds;
import zelisline.ub.transport.api.dto.TransportFleetDtos.RetireVehicleRequest;
import zelisline.ub.transport.api.dto.TransportFleetDtos.VehicleOwnerRequest;
import zelisline.ub.transport.api.dto.TransportFleetDtos.VehicleOwnerResponse;
import zelisline.ub.transport.api.dto.TransportFleetDtos.VehiclePage;
import zelisline.ub.transport.api.dto.TransportFleetDtos.VehicleRequest;
import zelisline.ub.transport.api.dto.TransportFleetDtos.VehicleResponse;
import zelisline.ub.transport.api.dto.TransportFleetDtos.VehicleStatusRequest;
import zelisline.ub.transport.api.dto.TransportFleetDtos.VehicleUpdateRequest;
import zelisline.ub.transport.application.TransportFleetService;

import java.util.List;

/**
 * The fleet: vehicles, the people who own them, and the few status changes that matter
 * (transport scope §8, milestone M2). Tenant-scoped to the caller's own business and available
 * only to a business that runs transport.
 */
@Validated
@RestController
@RequestMapping("/api/v1/transport")
@RequiredArgsConstructor
public class TransportFleetController {

    private static final String READ = "hasPermission(null, 'transport.fleet.read')"
            + " or hasPermission(null, 'transport.settings.manage')"
            + " or hasPermission(null, 'transport.trips.dispatch')";
    private static final String MANAGE = "hasPermission(null, 'transport.fleet.manage')";

    private final TransportFleetService fleetService;

    @GetMapping("/vehicles")
    @PreAuthorize(READ)
    public VehiclePage transportVehicles(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String category,
            @RequestParam(required = false, name = "q") String query,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size,
            HttpServletRequest request) {
        var found = fleetService.list(TenantRequestIds.resolveBusinessId(request), status, category, query, page, size);
        return new VehiclePage(found.getContent(), found.getNumber(), found.getSize(),
                found.getTotalElements(), found.getTotalPages());
    }

    @GetMapping("/vehicles/{id}")
    @PreAuthorize(READ)
    public VehicleResponse transportVehicle(@PathVariable String id, HttpServletRequest request) {
        return fleetService.get(TenantRequestIds.resolveBusinessId(request), id);
    }

    @PostMapping("/vehicles")
    @PreAuthorize(MANAGE)
    public VehicleResponse transportCreateVehicle(
            @Valid @RequestBody VehicleRequest body, HttpServletRequest request) {
        TenantPrincipal caller = CurrentTenantUser.requireHuman(request);
        return fleetService.create(TenantRequestIds.resolveBusinessId(request), caller.userId(), body);
    }

    @PutMapping("/vehicles/{id}")
    @PreAuthorize(MANAGE)
    public VehicleResponse transportUpdateVehicle(
            @PathVariable String id, @Valid @RequestBody VehicleUpdateRequest body, HttpServletRequest request) {
        TenantPrincipal caller = CurrentTenantUser.requireHuman(request);
        return fleetService.update(TenantRequestIds.resolveBusinessId(request), caller.userId(), id, body);
    }

    @PostMapping("/vehicles/{id}/status")
    @PreAuthorize(MANAGE)
    public VehicleResponse transportVehicleStatus(
            @PathVariable String id, @Valid @RequestBody VehicleStatusRequest body, HttpServletRequest request) {
        TenantPrincipal caller = CurrentTenantUser.requireHuman(request);
        return fleetService.changeStatus(TenantRequestIds.resolveBusinessId(request), caller.userId(), id, body);
    }

    @PostMapping("/vehicles/{id}/retire")
    @PreAuthorize(MANAGE)
    public VehicleResponse transportRetireVehicle(
            @PathVariable String id,
            @RequestBody(required = false) RetireVehicleRequest body,
            HttpServletRequest request) {
        TenantPrincipal caller = CurrentTenantUser.requireHuman(request);
        RetireVehicleRequest safeBody = body == null ? new RetireVehicleRequest(null) : body;
        return fleetService.retire(TenantRequestIds.resolveBusinessId(request), caller.userId(), id, safeBody);
    }

    @GetMapping("/owners")
    @PreAuthorize(READ)
    public List<VehicleOwnerResponse> transportOwners(HttpServletRequest request) {
        return fleetService.listOwners(TenantRequestIds.resolveBusinessId(request));
    }

    @PostMapping("/owners")
    @PreAuthorize(MANAGE)
    public VehicleOwnerResponse transportCreateOwner(
            @Valid @RequestBody VehicleOwnerRequest body, HttpServletRequest request) {
        return fleetService.createOwner(TenantRequestIds.resolveBusinessId(request), body);
    }

    @PutMapping("/owners/{id}")
    @PreAuthorize(MANAGE)
    public VehicleOwnerResponse transportUpdateOwner(
            @PathVariable String id, @Valid @RequestBody VehicleOwnerRequest body, HttpServletRequest request) {
        return fleetService.updateOwner(TenantRequestIds.resolveBusinessId(request), id, body);
    }
}
