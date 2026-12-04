package zelisline.ub.desktop.license.purchase;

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

/**
 * Public pay page for a desktop licence (ADR 0073). Reached only through the
 * link the till shows; the random token in it is the only key. It shows no
 * secrets: business name, plan, amount and a shortened machine id.
 */
@RestController
@RequestMapping("/api/v1/public/desktop-license")
@RequiredArgsConstructor
public class PublicDesktopLicensePayController {

    private final DesktopLicensePurchaseService purchaseService;

    public record PayRequest(@NotBlank @Size(max = 32) String phone) {}

    @GetMapping("/{token}")
    public DesktopLicensePurchaseService.PublicOrderView view(@PathVariable String token) {
        return purchaseService.publicView(token);
    }

    @PostMapping("/{token}/pay")
    public DesktopLicensePurchaseService.PayResponse pay(
            @PathVariable String token,
            @Valid @RequestBody PayRequest body) {
        return purchaseService.payByToken(token, body.phone());
    }

    @GetMapping("/{token}/status")
    public DesktopLicensePurchaseService.PublicOrderView status(@PathVariable String token) {
        return purchaseService.publicStatus(token);
    }
}
