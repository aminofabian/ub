package zelisline.ub.desktop.api;

import java.util.List;

import org.springframework.context.annotation.Profile;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import zelisline.ub.desktop.application.DesktopLicensePurchaseClient;

/**
 * The licence popup's endpoints on the till (ADR 0073). Allowed while the till
 * is read-only (an expired till must be able to buy its licence).
 */
@RestController
@Profile("desktop")
@RequestMapping("/api/v1/desktop/license-purchase")
@RequiredArgsConstructor
public class DesktopLicensePurchaseController {

    private final DesktopLicensePurchaseClient client;

    public record CreateRequest(@NotBlank @Size(max = 16) String plan) {}

    @GetMapping("/prices")
    @PreAuthorize("hasPermission(null, 'business.manage_settings')")
    public List<DesktopLicensePurchaseClient.Price> prices() {
        return client.prices();
    }

    @GetMapping("/pending")
    @PreAuthorize("hasPermission(null, 'business.manage_settings')")
    public DesktopLicensePurchaseClient.Order pending() {
        return client.pending();
    }

    @PostMapping
    @PreAuthorize("hasPermission(null, 'business.manage_settings')")
    public DesktopLicensePurchaseClient.Order create(@Valid @RequestBody CreateRequest body) {
        return client.create(body.plan());
    }

    @GetMapping("/{orderId}")
    @PreAuthorize("hasPermission(null, 'business.manage_settings')")
    public DesktopLicensePurchaseClient.OrderState check(@PathVariable String orderId) {
        return client.check(orderId);
    }

    @PostMapping("/{orderId}/open")
    @PreAuthorize("hasPermission(null, 'business.manage_settings')")
    public void open(@PathVariable String orderId) {
        client.open(orderId);
    }
}
