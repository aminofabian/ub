package zelisline.ub.sales.application;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import lombok.RequiredArgsConstructor;
import zelisline.ub.tenancy.application.BusinessInventorySettingsService;
import zelisline.ub.tenancy.repository.BusinessRepository;

/**
 * Business toggle {@code inventory.checkout.allowCashierRecentSales}: whether
 * till users without {@code sales.intelligence.read} may open the till's
 * "Recent sales" panel. On by default.
 */
@Service
@RequiredArgsConstructor
public class CashierRecentSalesAccess {

    private final BusinessRepository businessRepository;
    private final BusinessInventorySettingsService businessInventorySettingsService;

    public boolean isEnabled(String businessId) {
        if (businessId == null || businessId.isBlank()) {
            return false;
        }
        return businessRepository.findById(businessId.trim())
                // A business with no settings yet gets the default (on), so read
                // even a null document rather than mapping it away.
                .map(b -> businessInventorySettingsService.readFromSettingsJson(b.getSettings()))
                .map(inv -> inv.checkout().allowCashierRecentSales())
                .orElse(false);
    }

    public void requireEnabled(String businessId) {
        if (!isEnabled(businessId)) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "Recent sales on the till is turned off. Ask an admin to enable it in Business settings."
            );
        }
    }
}
