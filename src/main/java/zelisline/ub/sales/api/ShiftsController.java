package zelisline.ub.sales.api;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import lombok.RequiredArgsConstructor;
import zelisline.ub.platform.security.CurrentTenantUser;
import zelisline.ub.platform.security.TenantPrincipal;
import zelisline.ub.sales.api.dto.DrawerBalanceResponse;
import zelisline.ub.sales.api.dto.LastClosedShiftFloatResponse;
import zelisline.ub.sales.api.dto.PatchUpdateShiftOpeningRequest;
import zelisline.ub.sales.api.dto.PostCloseShiftRequest;
import zelisline.ub.sales.api.dto.PostOpenShiftRequest;
import zelisline.ub.sales.api.dto.ShiftDetailResponse;
import zelisline.ub.sales.api.dto.ShiftListResponse;
import zelisline.ub.sales.api.dto.ShiftResponse;
import zelisline.ub.sales.application.ShiftService;
import zelisline.ub.tenancy.api.TenantRequestIds;
import zelisline.ub.tenancy.application.BranchResolutionService;
import zelisline.ub.till.application.TillDeviceService;

@Validated
@RestController
@RequestMapping("/api/v1/shifts")
@RequiredArgsConstructor
public class ShiftsController {

    private final ShiftService shiftService;
    private final BranchResolutionService branchResolutionService;

    @PostMapping("/open")
    @PreAuthorize("hasPermission(null, 'shifts.open')")
    @ResponseStatus(HttpStatus.CREATED)
    public ShiftResponse openShift(@Valid @RequestBody PostOpenShiftRequest body, HttpServletRequest request) {
        TenantPrincipal principal = CurrentTenantUser.requireHuman(request);
        String validatedBranch = branchResolutionService.requireBranchForLockedRole(
                principal.roleId(), principal.branchId(), body.branchId());
        // Replace the request branch with the validated one, using a wrapper
        PostOpenShiftRequest safe = new PostOpenShiftRequest(
                validatedBranch, body.openingCash(), body.notes(), body.denominations());
        return shiftService.openShift(
                TenantRequestIds.resolveBusinessId(request),
                safe,
                principal.userId(),
                request.getHeader(TillDeviceService.TILL_DEVICE_HEADER)
        );
    }

    @GetMapping("/current")
    @PreAuthorize("hasPermission(null, 'shifts.read')")
    public ShiftResponse currentShift(@RequestParam @NotBlank String branchId, HttpServletRequest request) {
        TenantPrincipal principal = CurrentTenantUser.requireHuman(request);
        String validatedBranch = branchResolutionService.requireBranchForLockedRole(
                principal.roleId(), principal.branchId(), branchId);
        return shiftService.getCurrentOpenShift(
                TenantRequestIds.resolveBusinessId(request),
                validatedBranch,
                request.getHeader(TillDeviceService.TILL_DEVICE_HEADER)
        );
    }

    /**
     * The caller's own open shifts at this branch bound to a different till than this device.
     * Used when a cashier signs in on another device (power cut, broken till).
     */
    @GetMapping("/transferable")
    @PreAuthorize("hasPermission(null, 'shifts.open')")
    public List<ShiftResponse> transferableShifts(
            @RequestParam @NotBlank String branchId,
            HttpServletRequest request
    ) {
        TenantPrincipal principal = CurrentTenantUser.requireHuman(request);
        String validatedBranch = branchResolutionService.requireBranchForLockedRole(
                principal.roleId(), principal.branchId(), branchId);
        return shiftService.listTransferableShifts(
                TenantRequestIds.resolveBusinessId(request),
                validatedBranch,
                principal.userId(),
                request.getHeader(TillDeviceService.TILL_DEVICE_HEADER)
        );
    }

    /** Moves the caller's own open shift onto the till named by {@code X-Till-Device-Id}. */
    @PostMapping("/{shiftId}/transfer")
    @PreAuthorize("hasPermission(null, 'shifts.open')")
    public ShiftResponse transferShift(@PathVariable String shiftId, HttpServletRequest request) {
        TenantPrincipal principal = CurrentTenantUser.requireHuman(request);
        return shiftService.transferShiftToThisTill(
                TenantRequestIds.resolveBusinessId(request),
                shiftId,
                principal.userId(),
                principal.roleId(),
                principal.branchId(),
                request.getHeader(TillDeviceService.TILL_DEVICE_HEADER)
        );
    }

    @GetMapping("/last-closed")
    @PreAuthorize("hasPermission(null, 'shifts.open') or hasPermission(null, 'shifts.read')")
    public LastClosedShiftFloatResponse lastClosedShiftFloat(
            @RequestParam @NotBlank String branchId,
            HttpServletRequest request
    ) {
        TenantPrincipal principal = CurrentTenantUser.requireHuman(request);
        String validatedBranch = branchResolutionService.requireBranchForLockedRole(
                principal.roleId(), principal.branchId(), branchId);
        return shiftService.getLastClosedShiftFloat(
                TenantRequestIds.resolveBusinessId(request),
                validatedBranch,
                request.getHeader(TillDeviceService.TILL_DEVICE_HEADER)
        );
    }

    @PostMapping("/{shiftId}/close")
    @PreAuthorize("hasPermission(null, 'shifts.close')")
    public ShiftResponse closeShift(
            @PathVariable String shiftId,
            @Valid @RequestBody PostCloseShiftRequest body,
            HttpServletRequest request
    ) {
        var user = CurrentTenantUser.requireHuman(request);
        return shiftService.closeShift(
                TenantRequestIds.resolveBusinessId(request),
                shiftId,
                body,
                user.userId(),
                user.roleId(),
                request.getHeader(TillDeviceService.TILL_DEVICE_HEADER)
        );
    }

    @PatchMapping("/{shiftId}/opening")
    @PreAuthorize("hasPermission(null, 'shifts.update')")
    public ShiftResponse updateOpening(
            @PathVariable String shiftId,
            @Valid @RequestBody PatchUpdateShiftOpeningRequest body,
            HttpServletRequest request
    ) {
        var user = CurrentTenantUser.requireHuman(request);
        return shiftService.updateOpening(
                TenantRequestIds.resolveBusinessId(request),
                shiftId,
                body,
                user.userId()
        );
    }

    @GetMapping
    @PreAuthorize("hasPermission(null, 'shifts.read')")
    public ShiftListResponse listShifts(
            @RequestParam(required = false) String branchId,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String openedBy,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size,
            HttpServletRequest request
    ) {
        TenantPrincipal principal = CurrentTenantUser.requireHuman(request);
        String effectiveOpenedBy = openedBy;

        // Stock managers and cashiers: optional branch param defaults to assigned branch.
        String effectiveBranch = coerceOptionalBranchFilterForShiftsList(principal, branchId);

        // Cashiers / stock managers with shift read can only see their own shifts.
        if (branchResolutionService.isBranchLockedRole(principal.roleId())) {
            effectiveOpenedBy = principal.userId();
        }

        return shiftService.listShifts(
                TenantRequestIds.resolveBusinessId(request),
                effectiveBranch,
                status,
                effectiveOpenedBy,
                page,
                size
        );
    }

    @GetMapping("/{shiftId}")
    @PreAuthorize("hasPermission(null, 'shifts.read')")
    public ShiftDetailResponse getShiftDetail(
            @PathVariable String shiftId,
            HttpServletRequest request
    ) {
        TenantPrincipal principal = CurrentTenantUser.requireHuman(request);
        String businessId = TenantRequestIds.resolveBusinessId(request);

        ShiftDetailResponse detail = shiftService.getShiftDetail(businessId, shiftId);

        // Cashiers / stock managers: own shifts only, and only on their assigned branch when set.
        if (branchResolutionService.isBranchLockedRole(principal.roleId())) {
            if (!principal.userId().equals(detail.openedBy())) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                        "You can only view your own shifts.");
            }
            String assigned = principal.branchId() != null ? principal.branchId().trim() : "";
            if (!assigned.isEmpty() && !assigned.equals(detail.branchId())) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                        "You can only view shifts for your assigned branch.");
            }
        }

        return detail;
    }

    @GetMapping("/{shiftId}/drawer-balances")
    @PreAuthorize("hasPermission(null, 'shifts.read')")
    public DrawerBalanceResponse drawerBalances(
            @PathVariable String shiftId,
            HttpServletRequest request
    ) {
        TenantPrincipal principal = CurrentTenantUser.requireHuman(request);
        String businessId = TenantRequestIds.resolveBusinessId(request);

        DrawerBalanceResponse balances = shiftService.getDrawerBalances(businessId, shiftId);

        // Cashiers / stock managers: own shifts only, and only on their assigned branch when set.
        if (branchResolutionService.isBranchLockedRole(principal.roleId())) {
            if (!principal.userId().equals(balances.openedBy())) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                        "You can only view your own shifts.");
            }
            String assigned = principal.branchId() != null ? principal.branchId().trim() : "";
            if (!assigned.isEmpty() && !assigned.equals(balances.branchId())) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                        "You can only view shifts for your assigned branch.");
            }
        }

        return balances;
    }

    /**
     * Optional branch filter for shift lists. Branch-locked roles default to their assigned branch
     * when the query omits {@code branchId}.
     */
    private String coerceOptionalBranchFilterForShiftsList(TenantPrincipal principal, String branchId) {
        if (!branchResolutionService.isBranchLockedRole(principal.roleId())) {
            return branchId == null || branchId.isBlank() ? null : branchId.trim();
        }
        String assigned = principal.branchId() != null ? principal.branchId().trim() : "";
        if (assigned.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "Your account is not assigned to a branch. Contact your administrator.");
        }
        if (branchId == null || branchId.isBlank()) {
            return assigned;
        }
        return branchResolutionService.requireBranchForLockedRole(
                principal.roleId(), principal.branchId(), branchId);
    }
}
