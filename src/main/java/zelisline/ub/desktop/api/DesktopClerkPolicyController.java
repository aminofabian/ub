package zelisline.ub.desktop.api;

import org.springframework.context.annotation.Profile;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import zelisline.ub.desktop.api.dto.ClerkPolicyRequest;
import zelisline.ub.desktop.application.DesktopClerkPolicyService;
import zelisline.ub.platform.security.CurrentTenantUser;
import zelisline.ub.platform.security.TenantPrincipal;
import zelisline.ub.tenancy.api.TenantRequestIds;
import zelisline.ub.tenancy.api.dto.BranchResponse;
import zelisline.ub.tenancy.api.dto.PatchBranchRequest;

/**
 * Desktop clerk counter policy. The online shop owns these four switches; this
 * endpoint writes them there when the PC is linked and then mirrors them
 * locally, instead of allowing the next master sync to overwrite the local
 * value. A local-only till applies them locally.
 */
@RestController
@Profile("desktop")
@RequestMapping("/api/v1/desktop/branches")
@RequiredArgsConstructor
public class DesktopClerkPolicyController {

    private final DesktopClerkPolicyService clerkPolicyService;

    @PostMapping("/{branchId}/clerk-policy")
    @PreAuthorize("hasPermission(null, 'business.manage_settings')")
    public BranchResponse saveClerkPolicy(
            @PathVariable String branchId,
            @Valid @RequestBody ClerkPolicyRequest body,
            HttpServletRequest request
    ) {
        TenantPrincipal principal = CurrentTenantUser.requireHuman(request);
        return clerkPolicyService.save(
                TenantRequestIds.resolveBusinessId(request),
                branchId,
                body,
                principal.roleId());
    }

    /**
     * A desktop branch patch that carries receipt settings. The desktop
     * frontend routes these here instead of the ordinary branch endpoint so the
     * online shop is written first and the next master sync cannot replace
     * them. Branch-name-only edits keep the ordinary local path.
     */
    @PatchMapping("/{branchId}")
    @PreAuthorize("hasPermission(null, 'business.manage_settings')")
    public BranchResponse saveBranchPatch(
            @PathVariable String branchId,
            @Valid @RequestBody PatchBranchRequest body,
            HttpServletRequest request
    ) {
        TenantPrincipal principal = CurrentTenantUser.requireHuman(request);
        return clerkPolicyService.saveBranchPatch(
                TenantRequestIds.resolveBusinessId(request),
                branchId,
                body,
                principal.roleId());
    }
}
