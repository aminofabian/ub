package zelisline.ub.desktop.license.purchase;

import java.util.List;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import zelisline.ub.platform.security.CurrentTenantUser;
import zelisline.ub.tenancy.api.TenantRequestIds;

/**
 * Online shop side of the self-serve desktop licence (ADR 0073), called by a
 * connected till with its owner sign-in. The business is the caller's; the
 * body only names the machine and the plan.
 */
@RestController
@RequestMapping("/api/v1/desktop-license")
@RequiredArgsConstructor
public class DesktopLicenseOrderController {

    private final DesktopLicensePurchaseService purchaseService;

    public record CreateOrderRequest(
            @NotBlank @Size(max = 128) String machineId,
            @NotBlank @Size(max = 16) String plan) {}

    @GetMapping("/prices")
    public List<DesktopLicensePurchaseService.PriceView> prices(HttpServletRequest request) {
        CurrentTenantUser.require(request);
        return purchaseService.prices();
    }

    @PostMapping("/orders")
    @PreAuthorize("hasPermission(null, 'business.manage_subscription')")
    public DesktopLicensePurchaseService.CreatedOrder create(
            HttpServletRequest request,
            @Valid @RequestBody CreateOrderRequest body) {
        CurrentTenantUser.require(request);
        return purchaseService.createOrder(
            TenantRequestIds.resolveBusinessId(request), body.machineId(), body.plan());
    }

    /** The licence already issued to this shop for {@code machineId}; empty when there is none. */
    @GetMapping("/current")
    @PreAuthorize("hasPermission(null, 'business.manage_subscription')")
    public DesktopLicensePurchaseService.CurrentLicenceView current(
            HttpServletRequest request,
            @RequestParam("machineId") String machineId) {
        CurrentTenantUser.require(request);
        return purchaseService.currentForMachine(TenantRequestIds.resolveBusinessId(request), machineId);
    }

    @GetMapping("/orders/{orderId}")
    @PreAuthorize("hasPermission(null, 'business.manage_subscription')")
    public DesktopLicensePurchaseService.TillOrderView order(
            HttpServletRequest request,
            @PathVariable String orderId) {
        CurrentTenantUser.require(request);
        return purchaseService.tillOrder(TenantRequestIds.resolveBusinessId(request), orderId);
    }
}
