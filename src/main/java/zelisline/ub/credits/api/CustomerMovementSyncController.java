package zelisline.ub.credits.api;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import zelisline.ub.credits.api.dto.CustomerMovementSyncResponse;
import zelisline.ub.credits.application.CustomerMovementCutoverService;
import zelisline.ub.credits.domain.CreditAccount;
import zelisline.ub.credits.domain.Customer;
import zelisline.ub.credits.domain.CustomerMovementCutoverLine;
import zelisline.ub.credits.domain.CustomerMovementSync;
import zelisline.ub.credits.repository.CustomerRepository;
import zelisline.ub.identity.repository.RoleRepository;
import zelisline.ub.platform.security.CurrentTenantUser;
import zelisline.ub.platform.security.TenantPrincipal;

/**
 * Owner only, online only: compare customer tabs, wallets and points between the shop PC and the
 * online shop, settle each difference, and see customers needing attention (ADR 0078 §3, D2, D3, D6).
 */
@RestController
@RequestMapping("/api/v1/credits/movement-sync")
@RequiredArgsConstructor
public class CustomerMovementSyncController {

    private final CustomerMovementCutoverService cutoverService;
    private final CustomerRepository customerRepository;
    private final RoleRepository roleRepository;
    private final Environment environment;

    @GetMapping
    public CustomerMovementSyncResponse get(HttpServletRequest http) {
        TenantPrincipal owner = requireOwner(http);
        return view(owner.businessId());
    }

    @PostMapping("/start")
    public CustomerMovementSyncResponse start(HttpServletRequest http) {
        TenantPrincipal owner = requireOwner(http);
        cutoverService.start(owner.businessId(), owner.userId());
        return view(owner.businessId());
    }

    @PostMapping("/resolve")
    public CustomerMovementSyncResponse resolve(
            @RequestBody CustomerMovementSyncResponse.ResolveRequest request, HttpServletRequest http) {
        TenantPrincipal owner = requireOwner(http);
        List<CustomerMovementCutoverService.Choice> choices = request == null || request.choices() == null
                ? List.of()
                : request.choices().stream()
                        .map(c -> new CustomerMovementCutoverService.Choice(c.customerId(), c.side()))
                        .toList();
        if (choices.size() > 100_000) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Too many choices");
        }
        cutoverService.resolve(owner.businessId(), owner.userId(), choices);
        return view(owner.businessId());
    }

    private CustomerMovementSyncResponse view(String businessId) {
        CustomerMovementSync s = cutoverService.state(businessId).orElse(null);
        List<CustomerMovementSyncResponse.Line> lines = cutoverService.lines(businessId).stream()
                .map(CustomerMovementSyncController::toLine)
                .toList();
        List<CreditAccount> flaggedAccounts = cutoverService.flagged(businessId);
        Map<String, String> names = flaggedAccounts.isEmpty()
                ? Map.of()
                : customerRepository.findByIdInAndBusinessId(
                                flaggedAccounts.stream().map(CreditAccount::getCustomerId).toList(), businessId)
                        .stream()
                        .collect(Collectors.toMap(Customer::getId, c -> c.getName() == null ? "" : c.getName(), (a, b) -> a));
        List<CustomerMovementSyncResponse.Flagged> flagged = flaggedAccounts.stream()
                .map(a -> new CustomerMovementSyncResponse.Flagged(
                        a.getCustomerId(), names.get(a.getCustomerId()), a.getBalanceOwed(), a.getCreditLimit(),
                        a.getWalletBalance(), a.getLoyaltyPoints()))
                .toList();
        if (s == null) {
            return new CustomerMovementSyncResponse("none", null, null, null, null, lines, flagged);
        }
        return new CustomerMovementSyncResponse(
                s.getStatus(), s.getRequestedAt(), s.getComparedAt(), s.getResolvedAt(), s.getActivatedAt(),
                lines, flagged);
    }

    private static CustomerMovementSyncResponse.Line toLine(CustomerMovementCutoverLine l) {
        return new CustomerMovementSyncResponse.Line(
                l.getCustomerId(),
                l.getCustomerName(),
                new CustomerMovementSyncResponse.Totals(l.getTillOwed(), l.getTillWallet(), l.getTillPoints(), l.getTillChangedAt()),
                new CustomerMovementSyncResponse.Totals(l.getCloudOwed(), l.getCloudWallet(), l.getCloudPoints(), l.getCloudChangedAt()),
                l.getSuggestedSide(),
                l.getChosenSide());
    }

    private TenantPrincipal requireOwner(HttpServletRequest http) {
        if (environment.acceptsProfiles(Profiles.of("desktop"))) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Open this in the online shop");
        }
        TenantPrincipal p = CurrentTenantUser.requireHuman(http);
        boolean owner = p.roleId() != null && roleRepository.findById(p.roleId())
                .map(r -> "owner".equals(r.getRoleKey()))
                .orElse(false);
        if (!owner) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only the shop owner can do this");
        }
        return p;
    }
}
