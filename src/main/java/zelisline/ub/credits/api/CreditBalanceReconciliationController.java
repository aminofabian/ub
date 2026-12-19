package zelisline.ub.credits.api;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import zelisline.ub.credits.application.CreditBalanceReconciliationService;
import zelisline.ub.platform.security.CurrentTenantUser;
import zelisline.ub.tenancy.api.TenantRequestIds;

@RestController
@RequestMapping("/api/v1/credits")
@RequiredArgsConstructor
public class CreditBalanceReconciliationController {

    private final CreditBalanceReconciliationService reconciliationService;

    @GetMapping("/reconciliation")
    @PreAuthorize(
            "hasPermission(null, 'sales.intelligence.read') or hasPermission(null, 'credits.customers.read')")
    public CreditBalanceReconciliationService.Report reconciliation(HttpServletRequest request) {
        CurrentTenantUser.require(request);
        return reconciliationService.report(TenantRequestIds.resolveBusinessId(request));
    }
}
