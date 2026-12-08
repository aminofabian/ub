package zelisline.ub.tenancy.application;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import lombok.RequiredArgsConstructor;
import zelisline.ub.tenancy.api.dto.BranchReceiptSettingsResponse;
import zelisline.ub.tenancy.domain.Branch;
import zelisline.ub.tenancy.repository.BranchRepository;

/**
 * How the clerk counter finishes a sale. An owner or admin saves it on the
 * branch. Every account at that branch follows it.
 */
@Service
@RequiredArgsConstructor
public class ClerkCounterPolicyService {

    private final BranchRepository branchRepository;
    private final BranchReceiptSettingsService receiptSettings;

    public BranchReceiptSettingsResponse read(String businessId, String branchId) {
        if (branchId == null || branchId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose a branch");
        }
        Branch branch = branchRepository
                .findByIdAndBusinessIdAndDeletedAtIsNull(branchId, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Branch not found"));
        return receiptSettings.read(branch.getReceiptSettings());
    }

    /**
     * A grocery clerk may pay at the counter only while selling is allowed.
     * Cashiers still pay a forwarded bill. Other roles are not blocked here.
     */
    public void assertGroceryClerkMaySell(String businessId, String branchId, boolean groceryClerk) {
        if (!groceryClerk) {
            return;
        }
        if (!read(businessId, branchId).clerkSellEnabled()) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "Selling at this counter is off. Ask an owner or an admin to allow it.");
        }
    }

    /**
     * The till an invoice slip must print on. The caller's own choice is ignored
     * so every account prints on the till the owner picked.
     */
    public List<String> invoiceTill(String businessId, String branchId) {
        BranchReceiptSettingsResponse settings = read(businessId, branchId);
        String till = settings.clerkPrintUserId();
        if (!settings.clerkPrintReceipt() || till == null || till.isBlank()) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Printing this receipt at the cashier is off.");
        }
        return List.of(till);
    }
}
