package zelisline.ub.inventory.application;

import org.springframework.stereotype.Service;

import lombok.RequiredArgsConstructor;
import zelisline.ub.identity.domain.Role;
import zelisline.ub.identity.repository.RoleRepository;
import zelisline.ub.tenancy.api.dto.ReceiveStockSettingsResponse;
import zelisline.ub.tenancy.api.dto.StockLevelsSettingsResponse;
import zelisline.ub.tenancy.api.dto.StocktakeSettingsResponse;
import zelisline.ub.tenancy.api.dto.SuppliersAccessSettingsResponse;
import zelisline.ub.tenancy.application.BusinessInventorySettingsService;
import zelisline.ub.tenancy.domain.Business;
import zelisline.ub.tenancy.repository.BusinessRepository;

/**
 * Delegates inventory / supplier permissions to restricted roles when an admin
 * has enabled it in business inventory settings.
 */
@Service
@RequiredArgsConstructor
public class InventoryRoleAccessService {

    private static final String STOCK_MANAGER = "stock_manager";
    private static final String GROCERY_CLERK = "grocery_clerk";
    private static final String GROCERY_MANAGER = "grocery_manager";
    private static final String CASHIER = "cashier";
    private static final String BUTCHER_CASHIER = "butcher_cashier";

    private final BusinessRepository businessRepository;
    private final RoleRepository roleRepository;
    private final BusinessInventorySettingsService businessInventorySettingsService;

    private static boolean isGroceryCounterRole(String roleKey) {
        return GROCERY_CLERK.equals(roleKey) || GROCERY_MANAGER.equals(roleKey);
    }

    public boolean grantsDelegatedInventoryWrite(String businessId, String roleId) {
        StockLevelsSettingsResponse settings = readStockLevels(businessId);
        return switch (resolveRoleKey(roleId)) {
            case STOCK_MANAGER -> settings.allowStockEditForStockManager();
            case GROCERY_CLERK, GROCERY_MANAGER ->
                    settings.allowStockEditForGroceryClerk()
                            || settings.allowSpoilsForGroceryClerk();
            default -> false;
        };
    }

    /**
     * The cashier spoils slip writes only the standalone wastage endpoint.
     * Deliberately narrower than {@link #grantsDelegatedInventoryWrite}: turning
     * spoils on must not hand the till the rest of the stock-write surface.
     */
    public boolean grantsDelegatedWastageWrite(String businessId, String roleId) {
        String key = resolveRoleKey(roleId);
        if (!CASHIER.equals(key) && !BUTCHER_CASHIER.equals(key)) {
            return false;
        }
        return readStockLevels(businessId).allowSpoilsForCashier();
    }

    /** Delegates {@code suppliers.write} (create/edit suppliers). */
    public boolean grantsDelegatedSupplierWrite(String businessId, String roleId) {
        SuppliersAccessSettingsResponse settings = readSuppliers(businessId);
        return switch (resolveRoleKey(roleId)) {
            case STOCK_MANAGER -> settings.allowSupplierWriteForStockManager();
            case CASHIER, BUTCHER_CASHIER -> settings.allowSupplierWriteForCashier();
            default -> false;
        };
    }

    /** Delegates {@code catalog.items.link_suppliers}. On by default for floor roles (ADR 0070). */
    public boolean grantsDelegatedLinkSuppliers(String businessId, String roleId) {
        SuppliersAccessSettingsResponse settings = readSuppliers(businessId);
        return switch (resolveRoleKey(roleId)) {
            case STOCK_MANAGER -> settings.allowLinkProductsForStockManager();
            case CASHIER, BUTCHER_CASHIER -> settings.allowLinkProductsForCashier();
            case GROCERY_CLERK, GROCERY_MANAGER -> settings.allowLinkProductsForGroceryClerk();
            default -> false;
        };
    }

    /**
     * Delegates {@code catalog.items.create}: adding a new product, not editing, repricing
     * or deleting one (those stay on {@code catalog.items.write}). On by default (ADR 0070).
     */
    public boolean grantsDelegatedProductCreate(String businessId, String roleId) {
        SuppliersAccessSettingsResponse settings = readSuppliers(businessId);
        return switch (resolveRoleKey(roleId)) {
            case STOCK_MANAGER -> settings.allowCreateProductsForStockManager();
            case CASHIER, BUTCHER_CASHIER -> settings.allowCreateProductsForCashier();
            case GROCERY_CLERK, GROCERY_MANAGER -> settings.allowCreateProductsForGroceryClerk();
            default -> false;
        };
    }

    /**
     * Delegates {@code purchasing.path_b.write} (receive supplies / receive stock)
     * for cashier and stock manager roles when enabled in business settings.
     */
    public boolean grantsDelegatedPathBWrite(String businessId, String roleId) {
        ReceiveStockSettingsResponse settings = readReceiveStock(businessId);
        return switch (resolveRoleKey(roleId)) {
            case STOCK_MANAGER -> settings.allowReceiveForStockManager();
            case CASHIER, BUTCHER_CASHIER -> settings.allowReceiveForCashier();
            case GROCERY_CLERK, GROCERY_MANAGER -> settings.allowReceiveForGroceryClerk();
            default -> false;
        };
    }

    /**
     * Delegates {@code suppliers.order.generate}: cashiers may generate a draft
     * supplier order from history + stock when the owner turns the toggle on.
     * The feature's own permission falls back to {@code purchasing.path_a.write},
     * so owner / admin / manager / stock manager keep it either way.
     */
    public boolean grantsDelegatedSupplierOrderGeneration(String businessId, String roleId) {
        String key = resolveRoleKey(roleId);
        if (!CASHIER.equals(key) && !BUTCHER_CASHIER.equals(key)) {
            return false;
        }
        return readSuppliers(businessId).allowSupplierOrderGenerationForCashier();
    }

    /**
     * Grocery clerks may set min / reorder levels when the admin toggle is on
     * — used only by the stock-thresholds endpoint (not full catalog write).
     * Also grants the endpoint when only the par (order-up-to) toggle is on, so
     * {@code reorderQty} writes are reachable; the field itself is then gated by
     * {@link #grantsDelegatedParLevelWrite}.
     */
    public boolean grantsDelegatedStockThresholdsWrite(String businessId, String roleId) {
        if (!isGroceryCounterRole(resolveRoleKey(roleId))) {
            return false;
        }
        StockLevelsSettingsResponse settings = readStockLevels(businessId);
        return settings.allowMinStockForGroceryClerk()
                || settings.allowParLevelForGroceryClerk();
    }

    /**
     * Grocery clerks may set the order-up-to (par) level when the admin toggle is on.
     */
    public boolean grantsDelegatedParLevelWrite(String businessId, String roleId) {
        if (!isGroceryCounterRole(resolveRoleKey(roleId))) {
            return false;
        }
        return readStockLevels(businessId).allowParLevelForGroceryClerk();
    }

    /**
     * Path A order / confirm / receive. Stock managers always get this (buying
     * floor role); grocery counter when order-pad / confirm toggles are on.
     * Walk-in Path B stays gated by {@link #grantsDelegatedPathBWrite}.
     */
    public boolean grantsDelegatedPathAAccess(String businessId, String roleId) {
        String key = resolveRoleKey(roleId);
        if (STOCK_MANAGER.equals(key)) {
            return true;
        }
        if (!isGroceryCounterRole(key)) {
            return false;
        }
        StockLevelsSettingsResponse settings = readStockLevels(businessId);
        return settings.allowOrderPadForGroceryClerk()
                || settings.allowOrderConfirmForGroceryClerk();
    }

    /**
     * Grocery clerks normally have no inventory access; when stock editing or
     * counter spoils is enabled they also need read access (cost / on-hand).
     */
    public boolean grantsDelegatedInventoryRead(String businessId, String roleId) {
        if (!isGroceryCounterRole(resolveRoleKey(roleId))) {
            return false;
        }
        StockLevelsSettingsResponse settings = readStockLevels(businessId);
        return settings.allowStockEditForGroceryClerk()
                || settings.allowSpoilsForGroceryClerk()
                || settings.allowMinStockForGroceryClerk();
    }

    /**
     * Stock managers may open Activity (sold-by-period / item story) when the
     * admin toggle is on — grants {@code sales.intelligence.read} for those APIs.
     */
    public boolean grantsDelegatedSalesIntelligenceRead(String businessId, String roleId) {
        if (!STOCK_MANAGER.equals(resolveRoleKey(roleId))) {
            return false;
        }
        return readStockLevels(businessId).allowActivityForStockManager();
    }

    /**
     * Whether counters may see on-hand system quantity during stock take / daily audit.
     * Owners and admins always see it. Stock managers follow
     * {@code showSystemStockToStockManager} even when they also have
     * {@code stocktake.approve}. Other roles with approve see it.
     */
    public boolean canSeeSystemStockDuringCount(
            String businessId,
            String roleId,
            boolean hasStocktakeApprove
    ) {
        String roleKey = resolveRoleKey(roleId);
        if ("owner".equals(roleKey) || "admin".equals(roleKey)) {
            return true;
        }
        // Stock managers ship with stocktake.approve; that must not bypass the toggle.
        if (STOCK_MANAGER.equals(roleKey)) {
            return readStocktake(businessId).showSystemStockToStockManager();
        }
        return hasStocktakeApprove;
    }

    private StocktakeSettingsResponse readStocktake(String businessId) {
        if (businessId == null || businessId.isBlank()) {
            return StocktakeSettingsResponse.defaults();
        }
        return businessRepository.findById(businessId.trim())
                .map(Business::getSettings)
                .map(businessInventorySettingsService::readFromSettingsJson)
                .map(inventory -> inventory.stocktake())
                .orElse(StocktakeSettingsResponse.defaults());
    }

    private StockLevelsSettingsResponse readStockLevels(String businessId) {
        if (businessId == null || businessId.isBlank()) {
            return StockLevelsSettingsResponse.defaults();
        }
        return businessRepository.findById(businessId.trim())
                .map(Business::getSettings)
                .map(businessInventorySettingsService::readFromSettingsJson)
                .map(inventory -> inventory.stockLevels())
                .orElse(StockLevelsSettingsResponse.defaults());
    }

    private SuppliersAccessSettingsResponse readSuppliers(String businessId) {
        if (businessId == null || businessId.isBlank()) {
            return SuppliersAccessSettingsResponse.defaults();
        }
        return businessRepository.findById(businessId.trim())
                .map(Business::getSettings)
                .map(businessInventorySettingsService::readFromSettingsJson)
                .map(inventory -> inventory.suppliers())
                .orElse(SuppliersAccessSettingsResponse.defaults());
    }

    private ReceiveStockSettingsResponse readReceiveStock(String businessId) {
        if (businessId == null || businessId.isBlank()) {
            return ReceiveStockSettingsResponse.defaults();
        }
        return businessRepository.findById(businessId.trim())
                .map(Business::getSettings)
                .map(businessInventorySettingsService::readFromSettingsJson)
                .map(inventory -> inventory.receiveStock())
                .orElse(ReceiveStockSettingsResponse.defaults());
    }

    private String resolveRoleKey(String roleId) {
        if (roleId == null || roleId.isBlank()) {
            return "";
        }
        return roleRepository.findById(roleId.trim())
                .map(Role::getRoleKey)
                .map(key -> key == null ? "" : key.trim().toLowerCase())
                .orElse("");
    }
}
