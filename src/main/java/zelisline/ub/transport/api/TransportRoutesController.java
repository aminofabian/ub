package zelisline.ub.transport.api;

import java.time.LocalDate;
import java.util.List;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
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
import zelisline.ub.transport.api.dto.TransportRouteDtos.FareLookupResponse;
import zelisline.ub.transport.api.dto.TransportRouteDtos.FareRequest;
import zelisline.ub.transport.api.dto.TransportRouteDtos.FareUpdateRequest;
import zelisline.ub.transport.api.dto.TransportRouteDtos.RouteDetail;
import zelisline.ub.transport.api.dto.TransportRouteDtos.RouteMatrixResponse;
import zelisline.ub.transport.api.dto.TransportRouteDtos.RouteRequest;
import zelisline.ub.transport.api.dto.TransportRouteDtos.RouteSummary;
import zelisline.ub.transport.api.dto.TransportRouteDtos.StageOrderRequest;
import zelisline.ub.transport.api.dto.TransportRouteDtos.RouteStageRequest;
import zelisline.ub.transport.application.TransportRouteService;

/**
 * Routes, stages and the fare matrix (transport scope §8, milestone M3). The single-pair fare
 * lookup is what the conductor screen will call at the door: it names the stages when it cannot
 * price them, and never answers zero.
 */
@Validated
@RestController
@RequestMapping("/api/v1/transport")
@RequiredArgsConstructor
public class TransportRoutesController {

    private static final String READ = "hasPermission(null, 'transport.routes.manage')"
            + " or hasPermission(null, 'transport.fleet.read')"
            + " or hasPermission(null, 'transport.trips.dispatch')";
    private static final String MANAGE = "hasPermission(null, 'transport.routes.manage')";

    private final TransportRouteService routeService;

    @GetMapping("/routes")
    @PreAuthorize(READ)
    public List<RouteSummary> transportRoutes(@RequestParam(required = false) String branchId,
                                              HttpServletRequest request) {
        return routeService.list(TenantRequestIds.resolveBusinessId(request), branchId);
    }

    @GetMapping("/routes/{id}")
    @PreAuthorize(READ)
    public RouteDetail transportRoute(@PathVariable String id, HttpServletRequest request) {
        return routeService.get(TenantRequestIds.resolveBusinessId(request), id);
    }

    @PostMapping("/routes")
    @PreAuthorize(MANAGE)
    public RouteDetail transportCreateRoute(@Valid @RequestBody RouteRequest body, HttpServletRequest request) {
        TenantPrincipal caller = CurrentTenantUser.requireHuman(request);
        return routeService.create(TenantRequestIds.resolveBusinessId(request), caller.userId(), body);
    }

    @PutMapping("/routes/{id}")
    @PreAuthorize(MANAGE)
    public RouteDetail transportUpdateRoute(
            @PathVariable String id, @Valid @RequestBody RouteRequest body, HttpServletRequest request) {
        TenantPrincipal caller = CurrentTenantUser.requireHuman(request);
        return routeService.update(TenantRequestIds.resolveBusinessId(request), caller.userId(), id, body);
    }

    @PostMapping("/routes/{id}/deactivate")
    @PreAuthorize(MANAGE)
    public RouteDetail transportDeactivateRoute(@PathVariable String id, HttpServletRequest request) {
        TenantPrincipal caller = CurrentTenantUser.requireHuman(request);
        return routeService.deactivate(TenantRequestIds.resolveBusinessId(request), caller.userId(), id);
    }

    @PostMapping("/routes/{id}/stages")
    @PreAuthorize(MANAGE)
    public RouteDetail transportAddStage(
            @PathVariable String id, @Valid @RequestBody RouteStageRequest body, HttpServletRequest request) {
        TenantPrincipal caller = CurrentTenantUser.requireHuman(request);
        return routeService.addStage(TenantRequestIds.resolveBusinessId(request), caller.userId(), id, body);
    }

    @PutMapping("/routes/{id}/stages/{stageId}")
    @PreAuthorize(MANAGE)
    public RouteDetail transportUpdateStage(
            @PathVariable String id, @PathVariable String stageId,
            @Valid @RequestBody RouteStageRequest body, HttpServletRequest request) {
        TenantPrincipal caller = CurrentTenantUser.requireHuman(request);
        return routeService.updateStage(
                TenantRequestIds.resolveBusinessId(request), caller.userId(), id, stageId, body);
    }

    @DeleteMapping("/routes/{id}/stages/{stageId}")
    @PreAuthorize(MANAGE)
    public RouteDetail transportDeleteStage(
            @PathVariable String id, @PathVariable String stageId, HttpServletRequest request) {
        TenantPrincipal caller = CurrentTenantUser.requireHuman(request);
        return routeService.deleteStage(
                TenantRequestIds.resolveBusinessId(request), caller.userId(), id, stageId);
    }

    /** The full new order, first to last. */
    @PutMapping("/routes/{id}/stages/order")
    @PreAuthorize(MANAGE)
    public RouteDetail transportReorderStages(
            @PathVariable String id, @Valid @RequestBody StageOrderRequest body, HttpServletRequest request) {
        TenantPrincipal caller = CurrentTenantUser.requireHuman(request);
        return routeService.reorderStages(
                TenantRequestIds.resolveBusinessId(request), caller.userId(), id, body.stageIds());
    }

    @PostMapping("/routes/{id}/fares")
    @PreAuthorize(MANAGE)
    public RouteDetail transportAddFare(
            @PathVariable String id, @Valid @RequestBody FareRequest body, HttpServletRequest request) {
        TenantPrincipal caller = CurrentTenantUser.requireHuman(request);
        return routeService.addFare(TenantRequestIds.resolveBusinessId(request), caller.userId(), id, body);
    }

    @PutMapping("/routes/{id}/fares/{fareId}")
    @PreAuthorize(MANAGE)
    public RouteDetail transportUpdateFare(
            @PathVariable String id, @PathVariable String fareId,
            @Valid @RequestBody FareUpdateRequest body, HttpServletRequest request) {
        TenantPrincipal caller = CurrentTenantUser.requireHuman(request);
        return routeService.updateFare(
                TenantRequestIds.resolveBusinessId(request), caller.userId(), id, fareId, body);
    }

    @DeleteMapping("/routes/{id}/fares/{fareId}")
    @PreAuthorize(MANAGE)
    public RouteDetail transportDeleteFare(
            @PathVariable String id, @PathVariable String fareId, HttpServletRequest request) {
        TenantPrincipal caller = CurrentTenantUser.requireHuman(request);
        return routeService.deleteFare(
                TenantRequestIds.resolveBusinessId(request), caller.userId(), id, fareId);
    }

    /** Every rule in force on a date: the grid reads this rather than filtering client-side. */
    @GetMapping("/routes/{id}/matrix")
    @PreAuthorize(READ)
    public RouteMatrixResponse transportRouteMatrix(
            @PathVariable String id, @RequestParam(required = false) LocalDate on, HttpServletRequest request) {
        return routeService.matrix(TenantRequestIds.resolveBusinessId(request), id, on);
    }

    /** Stage to stage, on a date. A pair with no live rule is a 404 that names both stages. */
    @GetMapping("/routes/{id}/fare")
    @PreAuthorize(READ)
    public FareLookupResponse transportFareLookup(
            @PathVariable String id,
            @RequestParam("from") String fromStageId,
            @RequestParam("to") String toStageId,
            @RequestParam(required = false) LocalDate at,
            HttpServletRequest request) {
        return routeService.lookup(
                TenantRequestIds.resolveBusinessId(request), id, fromStageId, toStageId, at);
    }
}
