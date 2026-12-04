package zelisline.ub.catalog.application;

import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import lombok.RequiredArgsConstructor;
import zelisline.ub.catalog.domain.Item;
import zelisline.ub.catalog.repository.ItemRepository;
import zelisline.ub.identity.domain.Role;
import zelisline.ub.identity.repository.RoleRepository;
import zelisline.ub.identity.repository.UserItemTypeRepository;
import zelisline.ub.platform.security.TenantPrincipal;

/**
 * Which departments (item types) the signed-in person may work in, and the check that keeps them there (ADR 0070).
 *
 * <ul>
 *   <li>Department heads ({@code grocery_clerk}, {@code grocery_manager}) work only in their assigned departments;
 *       with none assigned they work in none.</li>
 *   <li>Stock managers work in their assigned departments when they have any, and across the shop when they have
 *       none, so a shop that never assigns departments keeps working as before.</li>
 *   <li>Everyone else is not limited.</li>
 * </ul>
 *
 * <p>{@link #currentScope()} is empty for "not limited". Callers use it to narrow lists, and
 * {@link #assertItemsInScope} to refuse writes that touch a product from another department.</p>
 */
@Service
@RequiredArgsConstructor
public class DepartmentScopeService {

    private static final Set<String> ALWAYS_SCOPED = Set.of("grocery_clerk", "grocery_manager");
    private static final String STOCK_MANAGER = "stock_manager";

    private final RoleRepository roleRepository;
    private final UserItemTypeRepository userItemTypeRepository;
    private final ItemRepository itemRepository;

    /** The departments the current caller is limited to; empty when not limited. */
    @Transactional(readOnly = true)
    public Optional<Set<String>> currentScope() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        Object principal = auth == null ? null : auth.getPrincipal();
        if (!(principal instanceof TenantPrincipal tenant)) {
            return Optional.empty();
        }
        return scopeFor(tenant.userId(), tenant.roleId());
    }

    @Transactional(readOnly = true)
    public Optional<Set<String>> scopeFor(String userId, String roleId) {
        String key = roleKey(roleId);
        boolean always = ALWAYS_SCOPED.contains(key);
        if (!always && !STOCK_MANAGER.equals(key)) {
            return Optional.empty();
        }
        List<String> assigned = userId == null ? List.of() : userItemTypeRepository.findItemTypeIdsByUserId(userId);
        Set<String> departments = new HashSet<>();
        for (String id : assigned) {
            if (id != null && !id.isBlank()) {
                departments.add(id.trim());
            }
        }
        if (departments.isEmpty() && !always) {
            return Optional.empty();
        }
        return Optional.of(Set.copyOf(departments));
    }

    /**
     * Refuses with 403 when any of the products belongs to a department outside the caller's. Unknown ids are left to
     * the service that uses them (it answers 404 in its own words). Not limited callers pass straight through.
     */
    @Transactional(readOnly = true)
    public void assertItemsInScope(String businessId, Collection<String> itemIds) {
        Optional<Set<String>> scope = currentScope();
        if (scope.isEmpty() || itemIds == null || itemIds.isEmpty()) {
            return;
        }
        Set<String> wanted = new HashSet<>();
        for (String id : itemIds) {
            if (id != null && !id.isBlank()) {
                wanted.add(id.trim());
            }
        }
        if (wanted.isEmpty()) {
            return;
        }
        for (Item item : itemRepository.findAllById(wanted)) {
            if (!Objects.equals(item.getBusinessId(), businessId)) {
                continue;
            }
            if (!inScope(scope.get(), item.getItemTypeId())) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "That product is outside your departments.");
            }
        }
    }

    /**
     * Of these products, the ones the caller may work with. Not limited callers get them all back. A product of another
     * business is never returned.
     */
    @Transactional(readOnly = true)
    public Set<String> itemsInScope(String businessId, Set<String> scope, Collection<String> itemIds) {
        Set<String> out = new HashSet<>();
        if (itemIds == null || itemIds.isEmpty()) {
            return out;
        }
        for (Item item : itemRepository.findAllById(new HashSet<>(itemIds))) {
            if (Objects.equals(item.getBusinessId(), businessId) && inScope(scope, item.getItemTypeId())) {
                out.add(item.getId());
            }
        }
        return out;
    }

    /** Refuses with 403 when a new product would be filed in a department outside the caller's. */
    public void assertDepartmentInScope(String itemTypeId) {
        Optional<Set<String>> scope = currentScope();
        if (scope.isPresent() && !inScope(scope.get(), itemTypeId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "That department is not one of yours.");
        }
    }

    public static boolean inScope(Set<String> scope, String itemTypeId) {
        return itemTypeId != null && scope.contains(itemTypeId.trim());
    }

    private String roleKey(String roleId) {
        if (roleId == null || roleId.isBlank()) {
            return "";
        }
        return roleRepository.findById(roleId.trim())
                .map(Role::getRoleKey)
                .map(k -> k == null ? "" : k.trim().toLowerCase())
                .orElse("");
    }
}
