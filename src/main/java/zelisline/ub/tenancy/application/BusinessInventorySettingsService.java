package zelisline.ub.tenancy.application;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import lombok.RequiredArgsConstructor;
import zelisline.ub.tenancy.api.dto.CatalogPatchRequest;
import zelisline.ub.tenancy.api.dto.CatalogSettingsResponse;
import zelisline.ub.tenancy.api.dto.CheckoutPatchRequest;
import zelisline.ub.tenancy.api.dto.CheckoutSettingsResponse;
import zelisline.ub.tenancy.api.dto.CreditTabsPatchRequest;
import zelisline.ub.tenancy.api.dto.CreditTabsSettingsResponse;
import zelisline.ub.tenancy.api.dto.InventoryPatchRequest;
import zelisline.ub.tenancy.api.dto.InventorySettingsResponse;
import zelisline.ub.tenancy.api.dto.ReceiveStockPatchRequest;
import zelisline.ub.tenancy.api.dto.ReceiveStockSettingsResponse;
import zelisline.ub.tenancy.api.dto.StockLevelsPatchRequest;
import zelisline.ub.tenancy.api.dto.StockLevelsSettingsResponse;
import zelisline.ub.tenancy.api.dto.StocktakePatchRequest;
import zelisline.ub.tenancy.api.dto.StocktakeSettingsResponse;
import zelisline.ub.tenancy.api.dto.SuppliersAccessPatchRequest;
import zelisline.ub.tenancy.api.dto.SuppliersAccessSettingsResponse;

@Service
@RequiredArgsConstructor
public class BusinessInventorySettingsService {

    private static final String KEY_INVENTORY = "inventory";
    private static final String KEY_STOCKTAKE = "stocktake";
    private static final String KEY_STOCK_LEVELS = "stockLevels";
    private static final String KEY_SUPPLIERS = "suppliers";
    private static final String KEY_RECEIVE_STOCK = "receiveStock";
    private static final String KEY_CATALOG = "catalog";
    private static final String KEY_PRESERVE_PRODUCT_NAME_CASING =
            "preserveProductNameCasing";
    private static final String KEY_CREDIT_TABS = "creditTabs";
    private static final String KEY_CHECKOUT = "checkout";
    private static final String KEY_CAPTURE_CUSTOMER_FOR_CASH_AND_MPESA =
            "captureCustomerForCashAndMpesa";
    private static final String KEY_ALLOW_CASHIER_RECENT_SALES =
            "allowCashierRecentSales";
    private static final String KEY_SHOW_SYSTEM_STOCK =
            "showSystemStockToStockManager";
    private static final String KEY_DAILY_AUDIT_SAMPLE_SIZE = "dailyAuditSampleSize";
    private static final String KEY_MORNING_STARTS_AT = "morningStartsAt";
    private static final String KEY_MORNING_ENDS_AT = "morningEndsAt";
    private static final String KEY_EVENING_STARTS_AT = "eveningStartsAt";
    private static final String KEY_EVENING_ENDS_AT = "eveningEndsAt";
    /** Legacy 3-time model key — mapped into morningEndsAt / eveningEndsAt when reading. */
    private static final String KEY_COUNTING_ENDS_AT = "countingEndsAt";
    private static final String KEY_ALLOW_CASHIER_TAB_CLEARANCE =
            "allowCashierTabClearance";
    private static final String KEY_REQUIRE_PHONE_VERIFICATION_FOR_NEW_TAB_CUSTOMERS =
            "requirePhoneVerificationForNewTabCustomers";
    private static final String KEY_ALLOW_CASHIER_SEARCH_CUSTOMERS_BY_NAME =
            "allowCashierSearchCustomersByName";
    private static final String KEY_ALLOW_EDIT_STOCK_MANAGER =
            "allowStockEditForStockManager";
    private static final String KEY_ALLOW_EDIT_GROCERY_CLERK =
            "allowStockEditForGroceryClerk";
    private static final String KEY_ALLOW_NEGATIVE_STOCK = "allowNegativeStock";
    private static final String KEY_ALLOW_ACTIVITY_STOCK_MANAGER =
            "allowActivityForStockManager";
    private static final String KEY_ALLOW_STOCK_PAGE_STOCK_MANAGER =
            "allowStockPageForStockManager";
    private static final String KEY_ALLOW_SUPPLIER_WRITE_STOCK_MANAGER =
            "allowSupplierWriteForStockManager";
    private static final String KEY_ALLOW_SUPPLIER_WRITE_CASHIER =
            "allowSupplierWriteForCashier";
    private static final String KEY_ALLOW_LINK_PRODUCTS_STOCK_MANAGER =
            "allowLinkProductsForStockManager";
    private static final String KEY_ALLOW_LINK_PRODUCTS_CASHIER =
            "allowLinkProductsForCashier";
    private static final String KEY_ALLOW_LINK_PRODUCTS_GROCERY_CLERK =
            "allowLinkProductsForGroceryClerk";
    private static final String KEY_ALLOW_CREATE_PRODUCTS_STOCK_MANAGER =
            "allowCreateProductsForStockManager";
    private static final String KEY_ALLOW_CREATE_PRODUCTS_CASHIER =
            "allowCreateProductsForCashier";
    private static final String KEY_ALLOW_CREATE_PRODUCTS_GROCERY_CLERK =
            "allowCreateProductsForGroceryClerk";
    private static final String KEY_ALLOW_SUPPLIER_ORDER_GENERATION_CASHIER =
            "allowSupplierOrderGenerationForCashier";
    private static final String KEY_ALLOW_RECEIVE_CASHIER = "allowReceiveForCashier";
    private static final String KEY_ALLOW_RECEIVE_STOCK_MANAGER =
            "allowReceiveForStockManager";
    private static final String KEY_ALLOW_RECEIVE_GROCERY_CLERK =
            "allowReceiveForGroceryClerk";
    private static final String KEY_TWO_STEP_DELIVERY = "twoStepDelivery";
    private static final String KEY_ALLOW_SPOILS_GROCERY_CLERK =
            "allowSpoilsForGroceryClerk";
    private static final String KEY_ALLOW_SPOILS_CASHIER = "allowSpoilsForCashier";
    private static final String KEY_ALLOW_MIN_STOCK_GROCERY_CLERK =
            "allowMinStockForGroceryClerk";
    private static final String KEY_ALLOW_PAR_LEVEL_GROCERY_CLERK =
            "allowParLevelForGroceryClerk";
    private static final String KEY_ALLOW_ORDER_PAD_GROCERY_CLERK =
            "allowOrderPadForGroceryClerk";
    private static final String KEY_ALLOW_ORDER_CONFIRM_GROCERY_CLERK =
            "allowOrderConfirmForGroceryClerk";

    private final ObjectMapper objectMapper;

    public InventorySettingsResponse readFromSettingsJson(String settingsJson) {
        if (settingsJson == null || settingsJson.isBlank()) {
            return InventorySettingsResponse.defaults();
        }
        try {
            JsonNode root = parseSettingsDocument(settingsJson);
            if (!root.isObject()) {
                return InventorySettingsResponse.defaults();
            }
            JsonNode inventory = root.path(KEY_INVENTORY);
            return new InventorySettingsResponse(
                    readStocktake(inventory),
                    readStockLevels(inventory),
                    readSuppliers(inventory),
                    readReceiveStock(inventory),
                    readCreditTabs(inventory),
                    readCheckout(inventory),
                    readCatalog(inventory)
            );
        } catch (Exception e) {
            return InventorySettingsResponse.defaults();
        }
    }

    public String merge(String currentSettings, InventoryPatchRequest patch) {
        if (patch == null) {
            return currentSettings;
        }
        if (
            patch.stocktake() == null
                    && patch.stockLevels() == null
                    && patch.suppliers() == null
                    && patch.receiveStock() == null
                    && patch.creditTabs() == null
                    && patch.checkout() == null
                    && patch.catalog() == null
        ) {
            return currentSettings;
        }
        ObjectNode root = parseRoot(currentSettings);
        ObjectNode inventory = copyNamespace(root, KEY_INVENTORY);
        if (patch.stocktake() != null) {
            ObjectNode stocktake = copyNamespace(inventory, KEY_STOCKTAKE);
            applyStocktakePatch(stocktake, patch.stocktake());
            inventory.set(KEY_STOCKTAKE, stocktake);
        }
        if (patch.stockLevels() != null) {
            ObjectNode stockLevels = copyNamespace(inventory, KEY_STOCK_LEVELS);
            applyStockLevelsPatch(stockLevels, patch.stockLevels());
            inventory.set(KEY_STOCK_LEVELS, stockLevels);
        }
        if (patch.suppliers() != null) {
            ObjectNode suppliers = copyNamespace(inventory, KEY_SUPPLIERS);
            applySuppliersPatch(suppliers, patch.suppliers());
            inventory.set(KEY_SUPPLIERS, suppliers);
        }
        if (patch.receiveStock() != null) {
            ObjectNode receiveStock = copyNamespace(inventory, KEY_RECEIVE_STOCK);
            applyReceiveStockPatch(receiveStock, patch.receiveStock());
            inventory.set(KEY_RECEIVE_STOCK, receiveStock);
        }
        if (patch.creditTabs() != null) {
            ObjectNode creditTabs = copyNamespace(inventory, KEY_CREDIT_TABS);
            applyCreditTabsPatch(creditTabs, patch.creditTabs());
            inventory.set(KEY_CREDIT_TABS, creditTabs);
        }
        if (patch.checkout() != null) {
            ObjectNode checkout = copyNamespace(inventory, KEY_CHECKOUT);
            applyCheckoutPatch(checkout, patch.checkout());
            inventory.set(KEY_CHECKOUT, checkout);
        }
        if (patch.catalog() != null) {
            ObjectNode catalog = copyNamespace(inventory, KEY_CATALOG);
            applyCatalogPatch(catalog, patch.catalog());
            inventory.set(KEY_CATALOG, catalog);
        }
        root.set(KEY_INVENTORY, inventory);
        return writeRoot(root);
    }

    private static StocktakeSettingsResponse readStocktake(JsonNode inventoryNode) {
        if (inventoryNode.isMissingNode() || !inventoryNode.isObject()) {
            return StocktakeSettingsResponse.defaults();
        }
        JsonNode stocktake = inventoryNode.path(KEY_STOCKTAKE);
        if (stocktake.isMissingNode() || !stocktake.isObject()) {
            return StocktakeSettingsResponse.defaults();
        }
        String morningStart = readTimeOrDefault(
                stocktake,
                KEY_MORNING_STARTS_AT,
                StocktakeSettingsResponse.DEFAULT_MORNING_STARTS_AT
        );
        String eveningStart = readTimeOrDefault(
                stocktake,
                KEY_EVENING_STARTS_AT,
                StocktakeSettingsResponse.DEFAULT_EVENING_STARTS_AT
        );
        // Prefer explicit ends; fall back to legacy 3-time model (evening start = morning end).
        String morningEnd = hasTextual(stocktake, KEY_MORNING_ENDS_AT)
                ? readTimeOrDefault(
                        stocktake,
                        KEY_MORNING_ENDS_AT,
                        StocktakeSettingsResponse.DEFAULT_MORNING_ENDS_AT
                )
                : eveningStart;
        String eveningEnd = hasTextual(stocktake, KEY_EVENING_ENDS_AT)
                ? readTimeOrDefault(
                        stocktake,
                        KEY_EVENING_ENDS_AT,
                        StocktakeSettingsResponse.DEFAULT_EVENING_ENDS_AT
                )
                : readTimeOrDefault(
                        stocktake,
                        KEY_COUNTING_ENDS_AT,
                        StocktakeSettingsResponse.DEFAULT_EVENING_ENDS_AT
                );
        try {
            StocktakeSettingsResponse.requireOrderedSchedule(
                    morningStart,
                    morningEnd,
                    eveningStart,
                    eveningEnd
            );
        } catch (IllegalArgumentException ex) {
            morningStart = StocktakeSettingsResponse.DEFAULT_MORNING_STARTS_AT;
            morningEnd = StocktakeSettingsResponse.DEFAULT_MORNING_ENDS_AT;
            eveningStart = StocktakeSettingsResponse.DEFAULT_EVENING_STARTS_AT;
            eveningEnd = StocktakeSettingsResponse.DEFAULT_EVENING_ENDS_AT;
        }
        return new StocktakeSettingsResponse(
                stocktake.path(KEY_SHOW_SYSTEM_STOCK).asBoolean(false),
                StocktakeSettingsResponse.clampSampleSize(
                        stocktake.path(KEY_DAILY_AUDIT_SAMPLE_SIZE)
                                .asInt(StocktakeSettingsResponse.DEFAULT_DAILY_AUDIT_SAMPLE_SIZE)
                ),
                morningStart,
                morningEnd,
                eveningStart,
                eveningEnd
        );
    }

    private static boolean hasTextual(JsonNode stocktake, String key) {
        JsonNode node = stocktake.path(key);
        return !node.isMissingNode() && node.isTextual() && !node.asText().isBlank();
    }

    private static String readTimeOrDefault(JsonNode stocktake, String key, String fallback) {
        JsonNode node = stocktake.path(key);
        if (node.isMissingNode() || node.isNull() || !node.isTextual()) {
            return StocktakeSettingsResponse.normalizeTime(fallback);
        }
        try {
            return StocktakeSettingsResponse.normalizeTime(node.asText());
        } catch (IllegalArgumentException ex) {
            return StocktakeSettingsResponse.normalizeTime(fallback);
        }
    }

    private static StockLevelsSettingsResponse readStockLevels(JsonNode inventoryNode) {
        if (inventoryNode.isMissingNode() || !inventoryNode.isObject()) {
            return StockLevelsSettingsResponse.defaults();
        }
        JsonNode stockLevels = inventoryNode.path(KEY_STOCK_LEVELS);
        if (stockLevels.isMissingNode() || !stockLevels.isObject()) {
            return StockLevelsSettingsResponse.defaults();
        }
        return new StockLevelsSettingsResponse(
                // Stock levels page for stock managers — default on until admin turns off.
                stockLevels.path(KEY_ALLOW_EDIT_STOCK_MANAGER).asBoolean(true),
                // Edit stock on grocery counter — default on until admin turns off.
                stockLevels.path(KEY_ALLOW_EDIT_GROCERY_CLERK).asBoolean(true),
                // Sell when out of stock — default on until admin turns off.
                stockLevels.path(KEY_ALLOW_NEGATIVE_STOCK).asBoolean(true),
                // Absent keys default on — stock managers historically saw these pages.
                stockLevels.path(KEY_ALLOW_ACTIVITY_STOCK_MANAGER).asBoolean(true),
                stockLevels.path(KEY_ALLOW_STOCK_PAGE_STOCK_MANAGER).asBoolean(true),
                // Spoils on grocery counter — default on until admin turns off.
                stockLevels.path(KEY_ALLOW_SPOILS_GROCERY_CLERK).asBoolean(true),
                // Spoils on the cashier till — default on until admin turns off.
                stockLevels.path(KEY_ALLOW_SPOILS_CASHIER).asBoolean(true),
                stockLevels.path(KEY_ALLOW_MIN_STOCK_GROCERY_CLERK).asBoolean(true),
                stockLevels.path(KEY_ALLOW_PAR_LEVEL_GROCERY_CLERK).asBoolean(true),
                stockLevels.path(KEY_ALLOW_ORDER_PAD_GROCERY_CLERK).asBoolean(true),
                stockLevels.path(KEY_ALLOW_ORDER_CONFIRM_GROCERY_CLERK).asBoolean(true)
        );
    }

    private static SuppliersAccessSettingsResponse readSuppliers(JsonNode inventoryNode) {
        if (inventoryNode.isMissingNode() || !inventoryNode.isObject()) {
            return SuppliersAccessSettingsResponse.defaults();
        }
        JsonNode suppliers = inventoryNode.path(KEY_SUPPLIERS);
        if (suppliers.isMissingNode() || !suppliers.isObject()) {
            return SuppliersAccessSettingsResponse.defaults();
        }
        return new SuppliersAccessSettingsResponse(
                suppliers.path(KEY_ALLOW_SUPPLIER_WRITE_STOCK_MANAGER).asBoolean(false),
                suppliers.path(KEY_ALLOW_SUPPLIER_WRITE_CASHIER).asBoolean(false),
                // Linking and adding products are floor jobs: on unless the owner switched them off (ADR 0070).
                suppliers.path(KEY_ALLOW_LINK_PRODUCTS_STOCK_MANAGER).asBoolean(true),
                suppliers.path(KEY_ALLOW_LINK_PRODUCTS_CASHIER).asBoolean(true),
                suppliers.path(KEY_ALLOW_LINK_PRODUCTS_GROCERY_CLERK).asBoolean(true),
                suppliers.path(KEY_ALLOW_CREATE_PRODUCTS_STOCK_MANAGER).asBoolean(true),
                suppliers.path(KEY_ALLOW_CREATE_PRODUCTS_CASHIER).asBoolean(true),
                suppliers.path(KEY_ALLOW_CREATE_PRODUCTS_GROCERY_CLERK).asBoolean(true),
                suppliers.path(KEY_ALLOW_SUPPLIER_ORDER_GENERATION_CASHIER).asBoolean(false)
        );
    }

    private static ReceiveStockSettingsResponse readReceiveStock(JsonNode inventoryNode) {
        if (inventoryNode.isMissingNode() || !inventoryNode.isObject()) {
            return ReceiveStockSettingsResponse.defaults();
        }
        JsonNode receiveStock = inventoryNode.path(KEY_RECEIVE_STOCK);
        if (receiveStock.isMissingNode() || !receiveStock.isObject()) {
            return ReceiveStockSettingsResponse.defaults();
        }
        // Absent keys default to true (preserve prior always-on receive behaviour).
        return new ReceiveStockSettingsResponse(
                receiveStock.path(KEY_ALLOW_RECEIVE_CASHIER).asBoolean(true),
                receiveStock.path(KEY_ALLOW_RECEIVE_STOCK_MANAGER).asBoolean(true),
                receiveStock.path(KEY_ALLOW_RECEIVE_GROCERY_CLERK).asBoolean(true),
                receiveStock.path(KEY_TWO_STEP_DELIVERY).asBoolean(false)
        );
    }

    private static CreditTabsSettingsResponse readCreditTabs(JsonNode inventoryNode) {
        if (inventoryNode.isMissingNode() || !inventoryNode.isObject()) {
            return CreditTabsSettingsResponse.defaults();
        }
        JsonNode creditTabs = inventoryNode.path(KEY_CREDIT_TABS);
        if (creditTabs.isMissingNode() || !creditTabs.isObject()) {
            return CreditTabsSettingsResponse.defaults();
        }
        return new CreditTabsSettingsResponse(
                creditTabs.path(KEY_ALLOW_CASHIER_TAB_CLEARANCE).asBoolean(false),
                creditTabs.path(KEY_REQUIRE_PHONE_VERIFICATION_FOR_NEW_TAB_CUSTOMERS)
                        .asBoolean(true),
                creditTabs.path(KEY_ALLOW_CASHIER_SEARCH_CUSTOMERS_BY_NAME).asBoolean(false)
        );
    }

    private static CheckoutSettingsResponse readCheckout(JsonNode inventoryNode) {
        if (inventoryNode.isMissingNode() || !inventoryNode.isObject()) {
            return CheckoutSettingsResponse.defaults();
        }
        JsonNode checkout = inventoryNode.path(KEY_CHECKOUT);
        if (checkout.isMissingNode() || !checkout.isObject()) {
            return CheckoutSettingsResponse.defaults();
        }
        return new CheckoutSettingsResponse(
                checkout.path(KEY_CAPTURE_CUSTOMER_FOR_CASH_AND_MPESA).asBoolean(false),
                checkout.path(KEY_ALLOW_CASHIER_RECENT_SALES).asBoolean(true)
        );
    }

    private static CatalogSettingsResponse readCatalog(JsonNode inventoryNode) {
        if (inventoryNode.isMissingNode() || !inventoryNode.isObject()) {
            return CatalogSettingsResponse.defaults();
        }
        JsonNode catalog = inventoryNode.path(KEY_CATALOG);
        if (catalog.isMissingNode() || !catalog.isObject()) {
            return CatalogSettingsResponse.defaults();
        }
        return new CatalogSettingsResponse(
                catalog.path(KEY_PRESERVE_PRODUCT_NAME_CASING).asBoolean(true)
        );
    }

    private static void applyStockLevelsPatch(
            ObjectNode stockLevels,
            StockLevelsPatchRequest patch
    ) {
        if (patch.allowStockEditForStockManager() != null) {
            stockLevels.put(
                    KEY_ALLOW_EDIT_STOCK_MANAGER,
                    patch.allowStockEditForStockManager()
            );
        }
        if (patch.allowStockEditForGroceryClerk() != null) {
            stockLevels.put(
                    KEY_ALLOW_EDIT_GROCERY_CLERK,
                    patch.allowStockEditForGroceryClerk()
            );
        }
        if (patch.allowNegativeStock() != null) {
            stockLevels.put(KEY_ALLOW_NEGATIVE_STOCK, patch.allowNegativeStock());
        }
        if (patch.allowActivityForStockManager() != null) {
            stockLevels.put(
                    KEY_ALLOW_ACTIVITY_STOCK_MANAGER,
                    patch.allowActivityForStockManager()
            );
        }
        if (patch.allowStockPageForStockManager() != null) {
            stockLevels.put(
                    KEY_ALLOW_STOCK_PAGE_STOCK_MANAGER,
                    patch.allowStockPageForStockManager()
            );
        }
        if (patch.allowSpoilsForGroceryClerk() != null) {
            stockLevels.put(
                    KEY_ALLOW_SPOILS_GROCERY_CLERK,
                    patch.allowSpoilsForGroceryClerk()
            );
        }
        if (patch.allowSpoilsForCashier() != null) {
            stockLevels.put(
                    KEY_ALLOW_SPOILS_CASHIER,
                    patch.allowSpoilsForCashier()
            );
        }
        if (patch.allowMinStockForGroceryClerk() != null) {
            stockLevels.put(
                    KEY_ALLOW_MIN_STOCK_GROCERY_CLERK,
                    patch.allowMinStockForGroceryClerk()
            );
        }
        if (patch.allowParLevelForGroceryClerk() != null) {
            stockLevels.put(
                    KEY_ALLOW_PAR_LEVEL_GROCERY_CLERK,
                    patch.allowParLevelForGroceryClerk()
            );
        }
        if (patch.allowOrderPadForGroceryClerk() != null) {
            stockLevels.put(
                    KEY_ALLOW_ORDER_PAD_GROCERY_CLERK,
                    patch.allowOrderPadForGroceryClerk()
            );
        }
        if (patch.allowOrderConfirmForGroceryClerk() != null) {
            stockLevels.put(
                    KEY_ALLOW_ORDER_CONFIRM_GROCERY_CLERK,
                    patch.allowOrderConfirmForGroceryClerk()
            );
        }
    }

    private static void applySuppliersPatch(
            ObjectNode suppliers,
            SuppliersAccessPatchRequest patch
    ) {
        if (patch.allowSupplierWriteForStockManager() != null) {
            suppliers.put(
                    KEY_ALLOW_SUPPLIER_WRITE_STOCK_MANAGER,
                    patch.allowSupplierWriteForStockManager()
            );
        }
        if (patch.allowSupplierWriteForCashier() != null) {
            suppliers.put(
                    KEY_ALLOW_SUPPLIER_WRITE_CASHIER,
                    patch.allowSupplierWriteForCashier()
            );
        }
        if (patch.allowLinkProductsForStockManager() != null) {
            suppliers.put(
                    KEY_ALLOW_LINK_PRODUCTS_STOCK_MANAGER,
                    patch.allowLinkProductsForStockManager()
            );
        }
        if (patch.allowLinkProductsForCashier() != null) {
            suppliers.put(
                    KEY_ALLOW_LINK_PRODUCTS_CASHIER,
                    patch.allowLinkProductsForCashier()
            );
        }
        if (patch.allowLinkProductsForGroceryClerk() != null) {
            suppliers.put(KEY_ALLOW_LINK_PRODUCTS_GROCERY_CLERK, patch.allowLinkProductsForGroceryClerk());
        }
        if (patch.allowCreateProductsForStockManager() != null) {
            suppliers.put(KEY_ALLOW_CREATE_PRODUCTS_STOCK_MANAGER, patch.allowCreateProductsForStockManager());
        }
        if (patch.allowCreateProductsForCashier() != null) {
            suppliers.put(KEY_ALLOW_CREATE_PRODUCTS_CASHIER, patch.allowCreateProductsForCashier());
        }
        if (patch.allowCreateProductsForGroceryClerk() != null) {
            suppliers.put(KEY_ALLOW_CREATE_PRODUCTS_GROCERY_CLERK, patch.allowCreateProductsForGroceryClerk());
        }
        if (patch.allowSupplierOrderGenerationForCashier() != null) {
            suppliers.put(
                    KEY_ALLOW_SUPPLIER_ORDER_GENERATION_CASHIER,
                    patch.allowSupplierOrderGenerationForCashier()
            );
        }
    }

    private static void applyReceiveStockPatch(
            ObjectNode receiveStock,
            ReceiveStockPatchRequest patch
    ) {
        if (patch.allowReceiveForCashier() != null) {
            receiveStock.put(KEY_ALLOW_RECEIVE_CASHIER, patch.allowReceiveForCashier());
        }
        if (patch.allowReceiveForStockManager() != null) {
            receiveStock.put(
                    KEY_ALLOW_RECEIVE_STOCK_MANAGER,
                    patch.allowReceiveForStockManager()
            );
        }
        if (patch.allowReceiveForGroceryClerk() != null) {
            receiveStock.put(
                    KEY_ALLOW_RECEIVE_GROCERY_CLERK,
                    patch.allowReceiveForGroceryClerk()
            );
        }
        if (patch.twoStepDelivery() != null) {
            receiveStock.put(KEY_TWO_STEP_DELIVERY, patch.twoStepDelivery());
        }
    }

    private static void applyCreditTabsPatch(
            ObjectNode creditTabs,
            CreditTabsPatchRequest patch
    ) {
        if (patch.allowCashierTabClearance() != null) {
            creditTabs.put(KEY_ALLOW_CASHIER_TAB_CLEARANCE, patch.allowCashierTabClearance());
        }
        if (patch.requirePhoneVerificationForNewTabCustomers() != null) {
            creditTabs.put(
                    KEY_REQUIRE_PHONE_VERIFICATION_FOR_NEW_TAB_CUSTOMERS,
                    patch.requirePhoneVerificationForNewTabCustomers()
            );
        }
        if (patch.allowCashierSearchCustomersByName() != null) {
            creditTabs.put(
                    KEY_ALLOW_CASHIER_SEARCH_CUSTOMERS_BY_NAME,
                    patch.allowCashierSearchCustomersByName()
            );
        }
    }

    private static void applyCheckoutPatch(
            ObjectNode checkout,
            CheckoutPatchRequest patch
    ) {
        if (patch.captureCustomerForCashAndMpesa() != null) {
            checkout.put(
                    KEY_CAPTURE_CUSTOMER_FOR_CASH_AND_MPESA,
                    patch.captureCustomerForCashAndMpesa()
            );
        }
        if (patch.allowCashierRecentSales() != null) {
            checkout.put(
                    KEY_ALLOW_CASHIER_RECENT_SALES,
                    patch.allowCashierRecentSales()
            );
        }
    }

    private static void applyCatalogPatch(
            ObjectNode catalog,
            CatalogPatchRequest patch
    ) {
        if (patch.preserveProductNameCasing() != null) {
            catalog.put(
                    KEY_PRESERVE_PRODUCT_NAME_CASING,
                    patch.preserveProductNameCasing()
            );
        }
    }

    private static void applyStocktakePatch(
            ObjectNode stocktake,
            StocktakePatchRequest patch
    ) {
        if (patch.showSystemStockToStockManager() != null) {
            stocktake.put(
                    KEY_SHOW_SYSTEM_STOCK,
                    patch.showSystemStockToStockManager()
            );
        }
        if (patch.dailyAuditSampleSize() != null) {
            stocktake.put(
                    KEY_DAILY_AUDIT_SAMPLE_SIZE,
                    StocktakeSettingsResponse.clampSampleSize(patch.dailyAuditSampleSize())
            );
        }

        boolean patchingSchedule =
                patch.morningStartsAt() != null
                        || patch.morningEndsAt() != null
                        || patch.eveningStartsAt() != null
                        || patch.eveningEndsAt() != null;
        if (patchingSchedule) {
            String morningStart = resolvePatchedTime(
                    stocktake,
                    KEY_MORNING_STARTS_AT,
                    patch.morningStartsAt(),
                    StocktakeSettingsResponse.DEFAULT_MORNING_STARTS_AT
            );
            String eveningStart = resolvePatchedTime(
                    stocktake,
                    KEY_EVENING_STARTS_AT,
                    patch.eveningStartsAt(),
                    StocktakeSettingsResponse.DEFAULT_EVENING_STARTS_AT
            );
            String morningEndDefault = hasTextual(stocktake, KEY_MORNING_ENDS_AT)
                    ? StocktakeSettingsResponse.DEFAULT_MORNING_ENDS_AT
                    : eveningStart;
            String eveningEndDefault = hasTextual(stocktake, KEY_EVENING_ENDS_AT)
                    ? StocktakeSettingsResponse.DEFAULT_EVENING_ENDS_AT
                    : (hasTextual(stocktake, KEY_COUNTING_ENDS_AT)
                            ? readTimeOrDefault(
                                    stocktake,
                                    KEY_COUNTING_ENDS_AT,
                                    StocktakeSettingsResponse.DEFAULT_EVENING_ENDS_AT
                            )
                            : StocktakeSettingsResponse.DEFAULT_EVENING_ENDS_AT);
            String morningEnd = resolvePatchedTime(
                    stocktake,
                    KEY_MORNING_ENDS_AT,
                    patch.morningEndsAt(),
                    morningEndDefault
            );
            String eveningEnd = resolvePatchedTime(
                    stocktake,
                    KEY_EVENING_ENDS_AT,
                    patch.eveningEndsAt(),
                    eveningEndDefault
            );
            try {
                StocktakeSettingsResponse.requireOrderedSchedule(
                        morningStart,
                        morningEnd,
                        eveningStart,
                        eveningEnd
                );
            } catch (IllegalArgumentException ex) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ex.getMessage());
            }
            stocktake.put(KEY_MORNING_STARTS_AT, morningStart);
            stocktake.put(KEY_MORNING_ENDS_AT, morningEnd);
            stocktake.put(KEY_EVENING_STARTS_AT, eveningStart);
            stocktake.put(KEY_EVENING_ENDS_AT, eveningEnd);
            stocktake.remove(KEY_COUNTING_ENDS_AT);
        }
    }

    private static String resolvePatchedTime(
            ObjectNode stocktake,
            String key,
            String patchValue,
            String fallback
    ) {
        if (patchValue != null) {
            try {
                return StocktakeSettingsResponse.normalizeTime(patchValue);
            } catch (IllegalArgumentException ex) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ex.getMessage());
            }
        }
        JsonNode existing = stocktake.path(key);
        if (!existing.isMissingNode() && existing.isTextual()) {
            try {
                return StocktakeSettingsResponse.normalizeTime(existing.asText());
            } catch (IllegalArgumentException ignored) {
                // fall through to default
            }
        }
        return StocktakeSettingsResponse.normalizeTime(fallback);
    }

    private ObjectNode parseRoot(String currentSettings) {
        if (currentSettings == null || currentSettings.isBlank()) {
            return objectMapper.createObjectNode();
        }
        try {
            JsonNode root = parseSettingsDocument(currentSettings);
            return root.isObject() ? (ObjectNode) root : objectMapper.createObjectNode();
        } catch (Exception e) {
            return objectMapper.createObjectNode();
        }
    }

    private JsonNode parseSettingsDocument(String raw) throws JsonProcessingException {
        JsonNode n = objectMapper.readTree(raw);
        if (n.isTextual()) {
            return objectMapper.readTree(n.asText());
        }
        return n;
    }

    private ObjectNode copyNamespace(ObjectNode root, String key) {
        if (root.has(key) && root.get(key).isObject()) {
            return (ObjectNode) root.get(key).deepCopy();
        }
        return objectMapper.createObjectNode();
    }

    private String writeRoot(ObjectNode root) {
        try {
            return objectMapper.writeValueAsString(root);
        } catch (Exception e) {
            throw new ResponseStatusException(
                    HttpStatus.INTERNAL_SERVER_ERROR,
                    "Could not save inventory settings"
            );
        }
    }
}
