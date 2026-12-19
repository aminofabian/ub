package zelisline.ub.storefront.api;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import zelisline.ub.catalog.api.dto.CreateItemRequest;
import zelisline.ub.catalog.api.dto.CreateVariantRequest;
import zelisline.ub.catalog.application.CatalogBootstrapService;
import zelisline.ub.catalog.application.ItemCatalogService;
import zelisline.ub.catalog.domain.Category;
import zelisline.ub.catalog.domain.Item;
import zelisline.ub.catalog.domain.ItemImage;
import zelisline.ub.catalog.repository.CategoryRepository;
import zelisline.ub.catalog.repository.ItemImageRepository;
import zelisline.ub.catalog.repository.ItemRepository;
import zelisline.ub.catalog.repository.ItemTypeRepository;
import zelisline.ub.pricing.domain.SellingPrice;
import zelisline.ub.pricing.repository.SellingPriceRepository;
import zelisline.ub.purchasing.domain.InventoryBatch;
import zelisline.ub.purchasing.repository.InventoryBatchRepository;
import zelisline.ub.storefront.WebOrderCodes;
import zelisline.ub.storefront.WebOrderStatuses;
import zelisline.ub.storefront.domain.WebOrder;
import zelisline.ub.storefront.repository.WebOrderRepository;
import zelisline.ub.tenancy.domain.Branch;
import zelisline.ub.tenancy.domain.Business;
import zelisline.ub.tenancy.repository.BranchRepository;
import zelisline.ub.tenancy.repository.BusinessRepository;
import zelisline.ub.tenancy.repository.DomainMappingRepository;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@TestPropertySource(properties = "spring.jpa.hibernate.ddl-auto=create-drop")
class PublicStorefrontCatalogIT {

    private static final String TENANT = "cccccccc-cccc-cccc-cccc-cccccccccccc";
    private static final String SLUG = "public-shop-it";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private BusinessRepository businessRepository;

    @Autowired
    private BranchRepository branchRepository;

    @Autowired
    private ItemTypeRepository itemTypeRepository;

    @Autowired
    private ItemRepository itemRepository;

    @Autowired
    private ItemImageRepository itemImageRepository;

    @Autowired
    private CategoryRepository categoryRepository;

    @Autowired
    private SellingPriceRepository sellingPriceRepository;

    @Autowired
    private InventoryBatchRepository inventoryBatchRepository;

    @Autowired
    private WebOrderRepository webOrderRepository;

    @Autowired
    private CatalogBootstrapService catalogBootstrapService;

    @Autowired
    private ItemCatalogService itemCatalogService;

    @MockitoBean
    @SuppressWarnings("unused")
    private DomainMappingRepository domainMappingRepository;

    private String branchId;
    private String publishedItemId;
    private String hiddenItemId;

    @BeforeEach
    void seed() {
        sellingPriceRepository.deleteAll();
        inventoryBatchRepository.deleteAll();
        itemRepository.deleteAll();
        categoryRepository.deleteAll();
        itemTypeRepository.deleteAll();
        branchRepository.deleteAll();
        businessRepository.deleteAll();

        Business b = new Business();
        b.setId(TENANT);
        b.setName("Public Shop");
        b.setSlug(SLUG);
        b.setSettings("{}");
        businessRepository.save(b);

        Branch br = new Branch();
        br.setBusinessId(TENANT);
        br.setName("Catalog Branch");
        br.setActive(true);
        branchId = branchRepository.save(br).getId();

        b.setSettings(
                "{\"storefront\":{\"enabled\":true,\"catalogBranchId\":\"%s\",\"label\":\"Hi\",\"announcement\":\"Sale\"}}"
                        .formatted(branchId));
        businessRepository.save(b);

        catalogBootstrapService.seedDefaultItemTypesIfMissing(TENANT);
        String goodsTypeId = itemTypeRepository.findByBusinessIdOrderBySortOrderAsc(TENANT).getFirst().getId();

        Category category = new Category();
        category.setBusinessId(TENANT);
        category.setName("Beverages");
        category.setSlug("beverages");
        category.setPosition(0);
        String categoryId = categoryRepository.save(category).getId();

        publishedItemId = itemCatalogService.createItem(
                TENANT,
                new CreateItemRequest(
                        "SKU-PUB", null, "Published Item", null, goodsTypeId, categoryId, null, null,
                        false, true, true,
                        null, null, null, null, null, null, null, null, null, null, false, null, null, null, null),
                null
        ).body().id();

        patchWebPublished(publishedItemId, true);

        hiddenItemId = itemCatalogService.createItem(
                TENANT,
                new CreateItemRequest(
                        "SKU-HID", null, "Hidden Item", null, goodsTypeId, null, null, null,
                        false, true, true,
                        null, null, null, null, null, null, null, null, null, null, false, null, null, null, null),
                null
        ).body().id();

        patchWebPublished(hiddenItemId, false);

        SellingPrice sp = new SellingPrice();
        sp.setBusinessId(TENANT);
        sp.setItemId(publishedItemId);
        sp.setBranchId(branchId);
        sp.setPrice(new BigDecimal("99.50"));
        sp.setEffectiveFrom(LocalDate.of(2026, 1, 1));
        sellingPriceRepository.save(sp);

        InventoryBatch batch = new InventoryBatch();
        batch.setBusinessId(TENANT);
        batch.setBranchId(branchId);
        batch.setItemId(publishedItemId);
        batch.setBatchNumber("IT-SEED-1");
        batch.setSourceType("test");
        batch.setSourceId(UUID.randomUUID().toString());
        BigDecimal stockQty = new BigDecimal("10");
        batch.setInitialQuantity(stockQty);
        batch.setQuantityRemaining(stockQty);
        batch.setUnitCost(new BigDecimal("1.0000"));
        batch.setReceivedAt(Instant.parse("2026-01-01T12:00:00Z"));
        batch.setStatus("active");
        inventoryBatchRepository.save(batch);
    }

    private void patchWebPublished(String itemId, boolean on) {
        Item row = itemRepository.findById(itemId).orElseThrow();
        row.setWebPublished(on);
        itemRepository.save(row);
    }

    @Test
    void catalog_categories_includesPublishedStockedCategories() throws Exception {
        mockMvc.perform(get("/api/v1/public/businesses/" + SLUG + "/catalog/categories"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.categories.length()").value(1))
                .andExpect(jsonPath("$.categories[0].name").value("Beverages"))
                .andExpect(jsonPath("$.categories[0].slug").value("beverages"));
    }

    @Test
    void storefront_returnsBranchSummaryWithoutAuth() throws Exception {
        mockMvc.perform(get("/api/v1/public/businesses/" + SLUG + "/storefront"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.slug").value(SLUG))
                .andExpect(jsonPath("$.catalogBranchId").value(branchId))
                .andExpect(jsonPath("$.catalogBranchName").value("Catalog Branch"))
                .andExpect(jsonPath("$.currency").value("KES"))
                .andExpect(jsonPath("$.label").value("Hi"));
    }

    @Test
    void catalog_types_listsPublishedStockedTypes() throws Exception {
        mockMvc.perform(get("/api/v1/public/businesses/" + SLUG + "/catalog/types"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.types.length()").value(1))
                .andExpect(jsonPath("$.types[0].itemCount").value(1));
    }

    @Test
    void storefront_includesPublishedTypes() throws Exception {
        mockMvc.perform(get("/api/v1/public/businesses/" + SLUG + "/storefront"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.types.length()").value(1))
                .andExpect(jsonPath("$.types[0].itemCount").value(1));
    }

    @Test
    void paymentDisplayInstructions_returnsOkWithoutAuth() throws Exception {
        mockMvc.perform(get("/api/v1/public/businesses/" + SLUG + "/payments/display-instructions"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").isArray());
    }

    @Test
    void checkoutPaymentOptions_returnsManualAndOnlineArrays() throws Exception {
        mockMvc.perform(get("/api/v1/public/businesses/" + SLUG + "/payments/checkout-options"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.manual").isArray())
                .andExpect(jsonPath("$.online").isArray());
    }

    @Test
    void checkoutOptions_whatsappOfferedWhenNumberAndModeSet() throws Exception {
        Business b = businessRepository.findById(TENANT).orElseThrow();
        b.setSettings(
                "{\"storefront\":{\"enabled\":true,\"catalogBranchId\":\"%s\",\"whatsappCheckout\":"
                        + "{\"number\":\"0712 345 678\",\"mode\":\"fallback\",\"greeting\":\"Karibu!\"}}}"
                        .formatted(branchId));
        businessRepository.save(b);

        mockMvc.perform(get("/api/v1/public/businesses/" + SLUG + "/payments/checkout-options"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.whatsappCheckout.enabled").value(true))
                .andExpect(jsonPath("$.whatsappCheckout.digits").value("254712345678"))
                .andExpect(jsonPath("$.whatsappCheckout.mode").value("fallback"))
                .andExpect(jsonPath("$.whatsappCheckout.greeting").value("Karibu!"))
                .andExpect(jsonPath("$.whatsappCheckout.expiryMins").value(180));
    }

    @Test
    void checkoutOptions_whatsappHiddenWhenModeOffOrNumberMissing() throws Exception {
        Business b = businessRepository.findById(TENANT).orElseThrow();
        b.setSettings(
                "{\"storefront\":{\"enabled\":true,\"catalogBranchId\":\"%s\",\"whatsappCheckout\":"
                        + "{\"number\":\"254712345678\",\"mode\":\"off\"}}}"
                        .formatted(branchId));
        businessRepository.save(b);

        mockMvc.perform(get("/api/v1/public/businesses/" + SLUG + "/payments/checkout-options"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.whatsappCheckout").doesNotExist());

        // Malformed number is a hard gate — feature silently disabled.
        b.setSettings(
                "{\"storefront\":{\"enabled\":true,\"catalogBranchId\":\"%s\",\"whatsappCheckout\":"
                        + "{\"number\":\"123\",\"mode\":\"always\"}}}"
                        .formatted(branchId));
        businessRepository.save(b);
        mockMvc.perform(get("/api/v1/public/businesses/" + SLUG + "/payments/checkout-options"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.whatsappCheckout").doesNotExist());
    }

    @Test
    void tracking_byCode_returnsOrderWhenPhoneLast4Matches() throws Exception {
        WebOrder order = new WebOrder();
        order.setBusinessId(TENANT);
        order.setCartId(UUID.randomUUID().toString());
        order.setCatalogBranchId(branchId);
        order.setStatus(WebOrderStatuses.PENDING_PAYMENT);
        order.setCurrency("KES");
        order.setGrandTotal(new BigDecimal("3300.00"));
        order.setCustomerName("Wanjiku");
        order.setCustomerPhone("0714 282 874");
        order.setNotes("Channel: WhatsApp | Payment: Arrange on WhatsApp");
        webOrderRepository.save(order);

        mockMvc.perform(get("/api/v1/public/businesses/" + SLUG + "/orders/by-code/"
                        + WebOrderCodes.code(order.getId()))
                        .param("phoneLast4", "2874"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.orderCode").value(WebOrderCodes.code(order.getId())))
                .andExpect(jsonPath("$.grandTotal").value(3300.00))
                .andExpect(jsonPath("$.customerName").doesNotExist());
    }

    @Test
    void tracking_byCode_rejectsWrongPhoneLast4() throws Exception {
        WebOrder order = new WebOrder();
        order.setBusinessId(TENANT);
        order.setCartId(UUID.randomUUID().toString());
        order.setCatalogBranchId(branchId);
        order.setStatus(WebOrderStatuses.PENDING_PAYMENT);
        order.setCurrency("KES");
        order.setGrandTotal(new BigDecimal("100.00"));
        order.setCustomerName("Achieng");
        order.setCustomerPhone("0722000011");
        webOrderRepository.save(order);

        mockMvc.perform(get("/api/v1/public/businesses/" + SLUG + "/orders/by-code/"
                        + WebOrderCodes.code(order.getId()))
                        .param("phoneLast4", "9999"))
                .andExpect(status().isNotFound());
    }

    @Test
    void handoff_recordsOpenedForWhatsAppOrder() throws Exception {
        WebOrder order = new WebOrder();
        order.setBusinessId(TENANT);
        order.setCartId(UUID.randomUUID().toString());
        order.setCatalogBranchId(branchId);
        order.setStatus(WebOrderStatuses.PENDING_PAYMENT);
        order.setChannel("WHATSAPP");
        order.setCurrency("KES");
        order.setGrandTotal(new BigDecimal("500.00"));
        order.setCustomerName("Njeri");
        order.setCustomerPhone("0711222333");
        webOrderRepository.save(order);

        mockMvc.perform(post("/api/v1/public/businesses/" + SLUG + "/orders/"
                        + order.getId() + "/whatsapp-handoff"))
                .andExpect(status().isNoContent());

        WebOrder reloaded = webOrderRepository.findById(order.getId()).orElseThrow();
        assertTrue(reloaded.getHandoffOpenedAt() != null);
        assertEquals("opened", reloaded.getHandoffState());

        // Second open → reopened.
        mockMvc.perform(post("/api/v1/public/businesses/" + SLUG + "/orders/"
                        + order.getId() + "/whatsapp-handoff"))
                .andExpect(status().isNoContent());
        WebOrder again = webOrderRepository.findById(order.getId()).orElseThrow();
        assertEquals("reopened", again.getHandoffState());
    }

    @Test
    void catalog_listsOnlyPublishedItemsWithPrice() throws Exception {
        mockMvc.perform(get("/api/v1/public/businesses/" + SLUG + "/catalog/items"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].id").value(publishedItemId))
                .andExpect(jsonPath("$.items[0].price").value(99.5))
                .andExpect(jsonPath("$.items[0].qtyOnHand").value(10));
    }

    @Test
    void itemDetail_returnsPublishedItem() throws Exception {
        mockMvc.perform(get("/api/v1/public/businesses/" + SLUG + "/catalog/items/" + publishedItemId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Published Item"))
                .andExpect(jsonPath("$.price").value(99.5))
                .andExpect(jsonPath("$.qtyOnHand").value(10));
    }

    @Test
    void itemDetail_returns404ForUnpublished() throws Exception {
        mockMvc.perform(get("/api/v1/public/businesses/" + SLUG + "/catalog/items/" + hiddenItemId))
                .andExpect(status().isNotFound());
    }

    @Test
    void unknownSlug_returns404() throws Exception {
        mockMvc.perform(get("/api/v1/public/businesses/no-such-shop/catalog/items"))
                .andExpect(status().isNotFound());
    }

    @Test
    void disabledStorefront_catalogTeaserStillListsItems() throws Exception {
        Business b = businessRepository.findById(TENANT).orElseThrow();
        b.setSettings(
                "{\"storefront\":{\"enabled\":false,\"catalogBranchId\":\"%s\"}}".formatted(branchId));
        businessRepository.save(b);

        mockMvc.perform(get("/api/v1/public/businesses/" + SLUG + "/catalog/items"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].id").value(publishedItemId));
        mockMvc.perform(get("/api/v1/public/businesses/" + SLUG + "/catalog/categories"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.categories[0].name").value("Beverages"));
        mockMvc.perform(get("/api/v1/public/businesses/" + SLUG + "/storefront"))
                .andExpect(status().isNotFound());
    }

    @Test
    void disabledStorefrontWithoutCatalogBranch_returns404() throws Exception {
        Business b = businessRepository.findById(TENANT).orElseThrow();
        b.setSettings("{\"storefront\":{\"enabled\":false}}");
        businessRepository.save(b);

        mockMvc.perform(get("/api/v1/public/businesses/" + SLUG + "/catalog/items"))
                .andExpect(status().isNotFound());
    }

    @Test
    void itemDetail_resolvesBusinessWideSellingPriceWhenBranchPriceMissing() throws Exception {
        String goodsTypeId = itemTypeRepository.findByBusinessIdOrderBySortOrderAsc(TENANT).getFirst().getId();
        String categoryId =
                categoryRepository.findByBusinessIdOrderByPositionAsc(TENANT).getFirst().getId();

        String wideOnlyId = itemCatalogService
                .createItem(
                        TENANT,
                        new CreateItemRequest(
                                "SKU-WIDE",
                                null,
                                "Wide Price Item",
                                null,
                                goodsTypeId,
                                categoryId,
                                null,
                                null,
                                false,
                                true,
                                true,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                false,
                                null, null, null, null),
                        null)
                .body()
                .id();

        patchWebPublished(wideOnlyId, true);

        SellingPrice wide = new SellingPrice();
        wide.setBusinessId(TENANT);
        wide.setItemId(wideOnlyId);
        wide.setBranchId(null);
        wide.setPrice(new BigDecimal("42.00"));
        wide.setEffectiveFrom(LocalDate.of(2026, 1, 1));
        sellingPriceRepository.save(wide);

        InventoryBatch wideBatch = new InventoryBatch();
        wideBatch.setBusinessId(TENANT);
        wideBatch.setBranchId(branchId);
        wideBatch.setItemId(wideOnlyId);
        wideBatch.setBatchNumber("IT-WIDE-1");
        wideBatch.setSourceType("test");
        wideBatch.setSourceId(UUID.randomUUID().toString());
        BigDecimal wideQty = new BigDecimal("3");
        wideBatch.setInitialQuantity(wideQty);
        wideBatch.setQuantityRemaining(wideQty);
        wideBatch.setUnitCost(new BigDecimal("1.0000"));
        wideBatch.setReceivedAt(Instant.parse("2026-01-02T12:00:00Z"));
        wideBatch.setStatus("active");
        inventoryBatchRepository.save(wideBatch);

        mockMvc.perform(get("/api/v1/public/businesses/" + SLUG + "/catalog/items/" + wideOnlyId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.price").value(42.0))
                .andExpect(jsonPath("$.qtyOnHand").value(3));
    }

    @Test
    void catalog_listsPackageVariantUsingParentStock() throws Exception {
        String goodsTypeId = itemTypeRepository.findByBusinessIdOrderBySortOrderAsc(TENANT).getFirst().getId();
        String categoryId =
                categoryRepository.findByBusinessIdOrderByPositionAsc(TENANT).getFirst().getId();

        String parentId = itemCatalogService
                .createItem(
                        TENANT,
                        new CreateItemRequest(
                                "SKU-PKG-PARENT",
                                null,
                                "Tray Parent",
                                null,
                                goodsTypeId,
                                categoryId,
                                null,
                                null,
                                false,
                                true,
                                true,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                false,
                                null,
                                null,
                                null,
                                null),
                        null)
                .body()
                .id();

        patchWebPublished(parentId, true);

        String packageId = itemCatalogService
                .createVariant(
                        TENANT,
                        parentId,
                        new CreateVariantRequest(
                                "SKU-PKG-TRAY",
                                "30-pack tray",
                                null,
                                null,
                                null,
                                categoryId,
                                null,
                                null,
                                null,
                                true,
                                null,
                                true,
                                "tray",
                                new BigDecimal("30"),
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null))
                .id();

        patchWebPublished(packageId, true);

        SellingPrice parentPrice = new SellingPrice();
        parentPrice.setBusinessId(TENANT);
        parentPrice.setItemId(parentId);
        parentPrice.setBranchId(branchId);
        parentPrice.setPrice(new BigDecimal("10.00"));
        parentPrice.setEffectiveFrom(LocalDate.of(2026, 1, 1));
        sellingPriceRepository.save(parentPrice);

        SellingPrice packagePrice = new SellingPrice();
        packagePrice.setBusinessId(TENANT);
        packagePrice.setItemId(packageId);
        packagePrice.setBranchId(branchId);
        packagePrice.setPrice(new BigDecimal("250.00"));
        packagePrice.setEffectiveFrom(LocalDate.of(2026, 1, 1));
        sellingPriceRepository.save(packagePrice);

        InventoryBatch parentBatch = new InventoryBatch();
        parentBatch.setBusinessId(TENANT);
        parentBatch.setBranchId(branchId);
        parentBatch.setItemId(parentId);
        parentBatch.setBatchNumber("IT-PKG-PARENT");
        parentBatch.setSourceType("test");
        parentBatch.setSourceId(UUID.randomUUID().toString());
        BigDecimal baseQty = new BigDecimal("90");
        parentBatch.setInitialQuantity(baseQty);
        parentBatch.setQuantityRemaining(baseQty);
        parentBatch.setUnitCost(new BigDecimal("1.0000"));
        parentBatch.setReceivedAt(Instant.parse("2026-01-02T12:00:00Z"));
        parentBatch.setStatus("active");
        inventoryBatchRepository.save(parentBatch);

        mockMvc.perform(get("/api/v1/public/businesses/" + SLUG + "/catalog/items"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[?(@.id=='" + packageId + "')].qtyOnHand").value(3.0))
                .andExpect(jsonPath("$.items[?(@.id=='" + packageId + "')].price").value(250.0))
                // The variant's card names its parent; the parent's card carries the variant for an inline picker.
                .andExpect(jsonPath("$.items[?(@.id=='" + packageId + "')].variantOfItemId").value(parentId))
                .andExpect(jsonPath("$.items[?(@.id=='" + parentId + "')].variants[0].id").value(packageId))
                .andExpect(jsonPath("$.items[?(@.id=='" + parentId + "')].variants[0].variantName")
                        .value("30-pack tray"))
                .andExpect(jsonPath("$.items[?(@.id=='" + parentId + "')].variants[0].price").value(250.0))
                .andExpect(jsonPath("$.items[?(@.id=='" + parentId + "')].variants[0].qtyOnHand").value(3.0));

        mockMvc.perform(get("/api/v1/public/businesses/" + SLUG + "/catalog/items/" + packageId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.qtyOnHand").value(3.0))
                .andExpect(jsonPath("$.variantName").value("30-pack tray"));

        // An unpublished variant is not offered on its parent's card.
        patchWebPublished(packageId, false);
        mockMvc.perform(get("/api/v1/public/businesses/" + SLUG + "/catalog/items"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[?(@.id=='" + parentId + "')]").isNotEmpty())
                .andExpect(jsonPath("$.items[?(@.id=='" + parentId + "')].variants").isEmpty());
    }

    @Test
    void variantDetail_inheritsParentGalleryImage() throws Exception {
        String goodsTypeId = itemTypeRepository.findByBusinessIdOrderBySortOrderAsc(TENANT).getFirst().getId();
        String categoryId =
                categoryRepository.findByBusinessIdOrderByPositionAsc(TENANT).getFirst().getId();

        String parentId = itemCatalogService
                .createItem(
                        TENANT,
                        new CreateItemRequest(
                                "SKU-EGG-PARENT",
                                null,
                                "Eggs",
                                null,
                                goodsTypeId,
                                categoryId,
                                null,
                                null,
                                false,
                                true,
                                true,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                false,
                                null,
                                null,
                                null,
                                null),
                        null)
                .body()
                .id();

        patchWebPublished(parentId, true);

        String variantId = itemCatalogService
                .createVariant(
                        TENANT,
                        parentId,
                        new CreateVariantRequest(
                                "SKU-EGG-SINGLE",
                                "Egg (Single)",
                                null,
                                null,
                                null,
                                categoryId,
                                null,
                                null,
                                null,
                                true,
                                null,
                                true,
                                "single",
                                BigDecimal.ONE,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null))
                .id();

        patchWebPublished(variantId, true);

        ItemImage parentImage = new ItemImage();
        parentImage.setBusinessId(TENANT);
        parentImage.setItemId(parentId);
        parentImage.setSecureUrl("https://cdn.example.com/eggs.jpg");
        parentImage.setProvider("cloudinary");
        parentImage.setSortOrder(0);
        itemImageRepository.save(parentImage);

        SellingPrice variantPrice = new SellingPrice();
        variantPrice.setBusinessId(TENANT);
        variantPrice.setItemId(variantId);
        variantPrice.setBranchId(branchId);
        variantPrice.setPrice(new BigDecimal("15.00"));
        variantPrice.setEffectiveFrom(LocalDate.of(2026, 1, 1));
        sellingPriceRepository.save(variantPrice);

        InventoryBatch variantBatch = new InventoryBatch();
        variantBatch.setBusinessId(TENANT);
        variantBatch.setBranchId(branchId);
        variantBatch.setItemId(variantId);
        variantBatch.setBatchNumber("IT-EGG-SINGLE");
        variantBatch.setSourceType("test");
        variantBatch.setSourceId(UUID.randomUUID().toString());
        BigDecimal qty = new BigDecimal("5");
        variantBatch.setInitialQuantity(qty);
        variantBatch.setQuantityRemaining(qty);
        variantBatch.setUnitCost(new BigDecimal("1.0000"));
        variantBatch.setReceivedAt(Instant.parse("2026-01-02T12:00:00Z"));
        variantBatch.setStatus("active");
        inventoryBatchRepository.save(variantBatch);

        mockMvc.perform(get("/api/v1/public/businesses/" + SLUG + "/catalog/items/SKU-EGG-SINGLE"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.images.length()").value(1))
                .andExpect(jsonPath("$.images[0].url").value("https://cdn.example.com/eggs.jpg"));

        mockMvc.perform(get("/api/v1/public/businesses/" + SLUG + "/catalog/items"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[?(@.id=='" + variantId + "')].imageUrl")
                        .value("https://cdn.example.com/eggs.jpg"));
    }
}
