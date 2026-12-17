package zelisline.ub.integrations.csvimport.application;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import lombok.RequiredArgsConstructor;
import zelisline.ub.catalog.api.dto.AttachVariantLineRequest;
import zelisline.ub.catalog.api.dto.CreateCategoryRequest;
import zelisline.ub.catalog.api.dto.CreateGroupFromItemsRequest;
import zelisline.ub.catalog.api.dto.CreateItemRequest;
import zelisline.ub.catalog.api.dto.PatchItemRequest;
import zelisline.ub.catalog.application.CatalogBootstrapService;
import zelisline.ub.catalog.application.CatalogTaxonomyService;
import zelisline.ub.catalog.application.ItemCatalogService;
import zelisline.ub.catalog.application.ItemCreateResult;
import zelisline.ub.catalog.domain.Aisle;
import zelisline.ub.catalog.domain.Category;
import zelisline.ub.catalog.domain.Item;
import zelisline.ub.catalog.repository.AisleRepository;
import zelisline.ub.catalog.repository.CategoryRepository;
import zelisline.ub.catalog.repository.ItemRepository;
import zelisline.ub.catalog.repository.ItemTypeRepository;
import zelisline.ub.integrations.csvimport.api.dto.CsvImportLineError;
import zelisline.ub.integrations.csvimport.api.dto.CsvImportResponse;
import zelisline.ub.integrations.csvimport.domain.ExistingItemAction;
import zelisline.ub.integrations.csvimport.support.CsvImportProgressSink;
import zelisline.ub.integrations.csvimport.support.CsvImportReader;
import zelisline.ub.integrations.csvimport.support.CsvImportReader.SourceRow;
import zelisline.ub.inventory.api.dto.PostOpeningBalanceRequest;
import zelisline.ub.inventory.application.InventoryLedgerService;
import zelisline.ub.pricing.api.dto.PostSellingPriceRequest;
import zelisline.ub.pricing.application.PricingService;
import zelisline.ub.suppliers.api.dto.AddItemSupplierLinkRequest;
import zelisline.ub.suppliers.api.dto.CreateSupplierRequest;
import zelisline.ub.suppliers.application.ItemSupplierLinkService;
import zelisline.ub.suppliers.application.SupplierService;
import zelisline.ub.suppliers.domain.Supplier;
import zelisline.ub.suppliers.repository.SupplierRepository;
import zelisline.ub.tenancy.domain.Branch;
import zelisline.ub.tenancy.repository.BranchRepository;

/**
 * Phase 8 Slice 3 — CSV import with dry-run validation and whole-file transactional commits (ADR).
 */
@Service
@RequiredArgsConstructor
public class CsvImportApplicationService {

    /** Matches {@code items.variant_name} VARCHAR(255) and the attach-layer @Size(max=255). */
    private static final int MAX_VARIANT_NAME_CHARS = 255;
    /** Matches {@code CreateItemRequest.sku} / {@code items.sku} VARCHAR(191). */
    private static final int MAX_SKU_LENGTH = 191;
    private static final int MAX_BARCODE_LENGTH = 191;
    private static final int MAX_ITEM_NAME_CHARS = 500;
    private static final int MAX_CATEGORY_NAME_CHARS = 500;
    private static final int MAX_BRAND_CHARS = 255;
    private static final int MAX_SIZE_CHARS = 50;
    private static final int MAX_UNIT_TYPE_CHARS = 16;
    private static final int MAX_IMAGE_URL_CHARS = 2048;
    private static final BigDecimal QTY_EPS = new BigDecimal("0.00005");
    private static final BigDecimal MIN_UNIT_COST = new BigDecimal("0.0001");
    /** Matches {@code items.buying_price} / common money columns {@code DECIMAL(14,2)}. */
    private static final BigDecimal MAX_MONEY_14_2 = new BigDecimal("999999999999.99");
    /** Matches {@code inventory_batches.unit_cost} {@code DECIMAL(14,4)}. */
    private static final BigDecimal MAX_UNIT_COST_14_4 = new BigDecimal("9999999999.9999");
    private static final Pattern UUID_REGEX = Pattern.compile(
            "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");
    private static final Pattern MONEY_NOISE = Pattern.compile("[,\\s]|kes|ksh|usd|\\$", Pattern.CASE_INSENSITIVE);
    /**
     * A quantity cell may be a display-formatted number ("2,200") or carry the unit
     * ("2boxes", "1BOX") because Excel rendered a text cell. Take the number at the
     * front and allow a trailing unit label; the unit itself is kept in unit_type.
     */
    private static final Pattern QUANTITY_TEXT = Pattern.compile(
            "([+-]?(?:\\d+(?:\\.\\d*)?|\\.\\d+))([a-zA-Z][a-zA-Z.]*)?");

    private final CatalogBootstrapService catalogBootstrapService;
    private final CatalogTaxonomyService catalogTaxonomyService;
    private final ItemCatalogService itemCatalogService;
    private final ItemRepository itemRepository;
    private final ItemTypeRepository itemTypeRepository;
    private final CategoryRepository categoryRepository;
    private final AisleRepository aisleRepository;
    private final SupplierService supplierService;
    private final SupplierRepository supplierRepository;
    private final ItemSupplierLinkService itemSupplierLinkService;
    private final BranchRepository branchRepository;
    private final InventoryLedgerService inventoryLedgerService;
    private final PricingService pricingService;

    public CsvImportResponse dryRunItems(String businessId, byte[] csvBytes) {
        return dryRunItems(businessId, csvBytes, false, ExistingItemAction.FAIL, CsvImportProgressSink.NONE);
    }

    public CsvImportResponse dryRunItems(String businessId, byte[] csvBytes, CsvImportProgressSink sink) {
        return dryRunItems(businessId, csvBytes, false, ExistingItemAction.FAIL, sink);
    }

    public CsvImportResponse dryRunItems(
            String businessId, byte[] csvBytes, boolean groupByName, CsvImportProgressSink sink) {
        return dryRunItems(businessId, csvBytes, groupByName, ExistingItemAction.FAIL, sink);
    }

    public CsvImportResponse dryRunItems(
            String businessId,
            byte[] csvBytes,
            boolean groupByName,
            ExistingItemAction onExisting,
            CsvImportProgressSink sink
    ) {
        CsvImportProgressSink s = sink == null ? CsvImportProgressSink.NONE : sink;
        ExistingItemAction action = onExisting == null ? ExistingItemAction.FAIL : onExisting;
        catalogBootstrapService.seedDefaultItemTypesIfMissing(businessId);
        List<SourceRow> rows = readCsv(csvBytes);
        s.onRowsParsed(rows.size());
        List<CsvImportLineError> warnings = new ArrayList<>();
        List<CsvImportLineError> errors = validateItemRows(businessId, rows, action, warnings);
        warnings.addAll(supplierWarnings(businessId, rows));
        warnings.addAll(missingItemTypeWarnings(businessId, rows));
        if (groupByName && errors.isEmpty()) {
            warnings.addAll(groupingPreview(rows));
        }
        s.onRowCommitted(rows.size());
        return new CsvImportResponse(true, rows.size(), errors, null, warnings);
    }

    /**
     * Non-blocking preview of how many families {@code groupByName} would form and how many rows
     * stay standalone — mirrors the bucketing rule used by {@link #commitItems}. Reported as a
     * single line-0 warning so the operator sees the shape before committing.
     */
    private List<CsvImportLineError> groupingPreview(List<SourceRow> rows) {
        Map<String, FamilyBucket> buckets = new java.util.LinkedHashMap<>();
        for (SourceRow sr : rows) {
            Map<String, String> c = sr.columns();
            String name = itemName(c);
            String variantLabel = firstPresent(c, "variant_name", "variant").trim();
            buckets.computeIfAbsent(familyKey(categoryName(c), name),
                            k -> new FamilyBucket(name, null, null))
                    .add("", variantLabel);
        }
        int families = 0;
        int variantsGrouped = 0;
        for (FamilyBucket b : buckets.values()) {
            if (b.qualifiesAsFamily()) {
                families++;
                // Only labelled members are folded in; blank-label rows stay standalone.
                for (FamilyBucket.Member m : b.members) {
                    if (!m.variantLabel().isEmpty()) {
                        variantsGrouped++;
                    }
                }
            }
        }
        int standalone = rows.size() - variantsGrouped;
        return List.of(new CsvImportLineError(
                0,
                "grouping on: " + families + " product famil" + (families == 1 ? "y" : "ies")
                        + " from " + variantsGrouped + " variant rows; "
                        + standalone + " standalone item" + (standalone == 1 ? "" : "s")));
    }

    public CsvImportResponse commitItems(String businessId, byte[] csvBytes, String actorUserId) {
        return commitItems(
                businessId, csvBytes, actorUserId, false, ExistingItemAction.FAIL, CsvImportProgressSink.NONE);
    }

    public CsvImportResponse commitItems(
            String businessId,
            byte[] csvBytes,
            String actorUserId,
            CsvImportProgressSink sink
    ) {
        return commitItems(businessId, csvBytes, actorUserId, false, ExistingItemAction.FAIL, sink);
    }

    /**
     * @param groupByName when true, rows sharing (category_name + name) are folded into a single
     *        parent + variant family once the bucket has at least two <em>distinct</em> non-blank
     *        {@code variant_name} values. Rows that are price-only duplicates (same variant name)
     *        or lack a variant name stay standalone.
     */
    @Transactional
    public CsvImportResponse commitItems(
            String businessId,
            byte[] csvBytes,
            String actorUserId,
            boolean groupByName,
            CsvImportProgressSink sink
    ) {
        return commitItems(businessId, csvBytes, actorUserId, groupByName, ExistingItemAction.FAIL, sink);
    }

    /**
     * @param groupByName when true, rows sharing (category_name + name) are folded into a single
     *        parent + variant family once the bucket has at least two <em>distinct</em> non-blank
     *        {@code variant_name} values. Rows that are price-only duplicates (same variant name)
     *        or lack a variant name stay standalone.
     * @param onExisting what to do when a row's SKU already belongs to a live item. REPLACE
     *        updates non-blank fields from the row, SKIP leaves the item alone, NEW_SKU creates
     *        another item with a suffixed SKU and FAIL keeps the historical validation error.
     */
    @Transactional
    public CsvImportResponse commitItems(
            String businessId,
            byte[] csvBytes,
            String actorUserId,
            boolean groupByName,
            ExistingItemAction onExisting,
            CsvImportProgressSink sink
    ) {
        CsvImportProgressSink s = sink == null ? CsvImportProgressSink.NONE : sink;
        ExistingItemAction action = onExisting == null ? ExistingItemAction.FAIL : onExisting;
        catalogBootstrapService.seedDefaultItemTypesIfMissing(businessId);
        List<SourceRow> rows = readCsv(csvBytes);
        s.onRowsParsed(rows.size());
        List<CsvImportLineError> warnings = new ArrayList<>();
        List<CsvImportLineError> errors = validateItemRows(businessId, rows, action, warnings);
        if (!errors.isEmpty()) {
            return new CsvImportResponse(false, rows.size(), errors, null);
        }
        LocalDate priceEffective = LocalDate.now(ZoneOffset.UTC);
        String defaultBranchId = branchRepository
                .findByBusinessIdAndDeletedAtIsNullOrderByNameAsc(businessId)
                .stream()
                .findFirst()
                .map(Branch::getId)
                .orElse(null);
        Map<String, String> categoryIdByNameLower = new java.util.HashMap<>();
        for (Category cat : categoryRepository.findByBusinessIdOrderByPositionAsc(businessId)) {
            if (cat.getName() != null && !cat.getName().isBlank()) {
                categoryIdByNameLower.putIfAbsent(cat.getName().trim().toLowerCase(Locale.ROOT), cat.getId());
            }
        }
        int n = 0;
        int processed = 0;
        Set<String> handledSkus = new HashSet<>();
        Set<String> handledBarcodes = new HashSet<>();
        Map<String, String> itemTypeIdByKey = ensureItemTypes(businessId, rows, warnings);
        SupplierIndex suppliers = SupplierIndex.of(businessId, supplierRepository);
        // Family buckets, built only when groupByName is on: key = normalized category|name,
        // value = the created item ids + their raw variant labels, in file order.
        Map<String, FamilyBucket> familyBuckets = groupByName ? new java.util.LinkedHashMap<>() : null;
        for (SourceRow sr : rows) {
            Map<String, String> c = sr.columns();
            String sku = col(c, "sku").trim();
            String name = itemName(c);
            String itemTypeId = itemTypeIdByKey.get(itemTypeKey(c));
            String barcodeRaw = col(c, "barcode").trim();
            String barcode = ItemCatalogService.normalizeBarcode(barcodeRaw);
            if (barcode != null && barcode.length() > MAX_BARCODE_LENGTH) {
                barcode = null;
            }
            String unitTypeValue = unitType(c);
            String unitTypeOrNull = unitTypeValue.isEmpty()
                    || unitTypeValue.length() > MAX_UNIT_TYPE_CHARS ? null : unitTypeValue;
            Boolean stocked = parseNullableTriBool(col(c, "is_stocked"));
            Boolean sellable = parseNullableTriBool(col(c, "is_sellable"));
            BigDecimal reorder = parsePositiveQty(col(c, "reorder_level"));
            BigDecimal minStock = parsePositiveQty(col(c, "min_stock_level"));
            // Optional — never fail the row on a bad cost; sanitize into DECIMAL(14,2) or skip.
            BigDecimal buyingPrice = sanitizeMoney14_2(
                    parseMoney(buyingPriceRaw(c)));
            String brand = clip(blankToNull(col(c, "brand")), MAX_BRAND_CHARS);
            String size = clip(blankToNull(col(c, "size")), MAX_SIZE_CHARS);
            String categoryId = resolveOrCreateCategoryId(
                    businessId, clip(categoryName(c), MAX_CATEGORY_NAME_CHARS), categoryIdByNameLower);
            String aisleId = resolveAisleId(businessId, col(c, "aisle_code").trim());

            // Optional supplier: exact code match, then exact name match. Unresolved supplier
            // names are reported as warnings and the item still imports unlinked.
            Supplier supplier = suppliers.resolve(c);
            String supplierValue = SupplierIndex.describedValue(c);
            if (supplier == null && !supplierValue.isEmpty()) {
                warnings.add(new CsvImportLineError(
                        sr.lineNumber(),
                        "supplier not found: " + supplierValue + " — item imported without a supplier"));
            }
            String imageUrl = col(c, "image_url").trim();
            if (imageUrl.length() > MAX_IMAGE_URL_CHARS) {
                imageUrl = "";
            }
            String imageKey = imageKeyOrNull(imageUrl);
            BigDecimal sellPrice = sanitizeMoney14_2(
                    parseMoney(sellingPriceRaw(c)));
            BigDecimal onHand = parsePositiveQty(firstPresent(
                    c, "on_hand", "stock", "quantity", "current_stock", "stock_qty"));

            Optional<Item> existingOpt = sku.isEmpty()
                    ? Optional.empty()
                    : itemRepository.findByBusinessIdAndSkuAndDeletedAtIsNull(businessId, sku);
            if (existingOpt.isPresent() && action == ExistingItemAction.SKIP) {
                warnings.add(new CsvImportLineError(
                        sr.lineNumber(), "skipped — sku already exists: " + sku));
                processed++;
                s.onRowCommitted(processed);
                continue;
            }
            if (existingOpt.isPresent() && action == ExistingItemAction.REPLACE) {
                Item existing = existingOpt.get();
                BigDecimal beforeStock = existing.getCurrentStock() == null
                        ? BigDecimal.ZERO : existing.getCurrentStock();
                // A blank cell in an update row means "leave this field alone"; a filled
                // cell replaces the current value.
                String rawType = firstPresent(c, "item_type_key", "item_type").trim();
                PatchItemRequest patch = new PatchItemRequest(
                        null, null, barcode, name, null, categoryId, aisleId,
                        rawType.isEmpty() ? null : itemTypeId, unitTypeOrNull,
                        null, null, sellable, stocked, null, null, null, null, null,
                        buyingPrice, null, minStock, reorder, null, null, null,
                        imageKey, null, null, brand, size, null, null);
                itemCatalogService.patchItem(businessId, existing.getId(), patch, actorUserId);

                if (supplier != null) {
                    try {
                        itemSupplierLinkService.addLink(
                                businessId,
                                existing.getId(),
                                new AddItemSupplierLinkRequest(
                                        supplier.getId(), null, null, null, null, Boolean.TRUE));
                    } catch (ResponseStatusException ex) {
                        warnings.add(new CsvImportLineError(
                                sr.lineNumber(),
                                "supplier " + supplier.getName() + " could not be linked: "
                                        + (ex.getReason() != null ? ex.getReason() : ex.getStatusCode())));
                    }
                }

                if (sellPrice != null && sellPrice.compareTo(new BigDecimal("0.01")) >= 0) {
                    pricingService.setSellingPrice(
                            businessId,
                            new PostSellingPriceRequest(existing.getId(), null, sellPrice, priceEffective, "csv import"),
                            actorUserId
                    );
                }

                // Stock is ledger-backed. Only post an opening balance when the item has no
                // stock yet; otherwise leave the movement history alone and tell the operator.
                if (onHand != null
                        && onHand.compareTo(QTY_EPS) > 0
                        && defaultBranchId != null
                        && !defaultBranchId.isBlank()) {
                    if (beforeStock.abs().compareTo(QTY_EPS) <= 0) {
                        BigDecimal costBasis = buyingPrice != null && buyingPrice.compareTo(MIN_UNIT_COST) >= 0
                                ? buyingPrice : existing.getBuyingPrice();
                        inventoryLedgerService.recordOpeningBalance(
                                businessId,
                                new PostOpeningBalanceRequest(
                                        defaultBranchId,
                                        existing.getId(),
                                        onHand,
                                        sanitizeUnitCost14_4(costBasis),
                                        "csv items import on_hand"),
                                actorUserId
                        );
                    } else if (beforeStock.compareTo(onHand) != 0) {
                        warnings.add(new CsvImportLineError(
                                sr.lineNumber(),
                                "on_hand not changed for existing sku " + sku
                                        + ": it already has " + beforeStock.stripTrailingZeros().toPlainString()
                                        + " on hand (file says " + onHand.stripTrailingZeros().toPlainString() + ")"));
                    }
                }
                n++;
                processed++;
                s.onRowCommitted(processed);
                continue;
            }

            // Creating a row. Under NEW_SKU, collisions are resolved by suffixing the SKU.
            String createSku = sku;
            if (!sku.isEmpty()
                    && (action == ExistingItemAction.NEW_SKU || sku.length() > MAX_SKU_LENGTH)) {
                String adjusted = allocateUniqueSku(businessId, sku, handledSkus);
                if (!adjusted.equals(sku)) {
                    warnings.add(new CsvImportLineError(
                            sr.lineNumber(),
                            "sku \"" + sku + "\" is already used or too long — imported as \"" + adjusted + "\""));
                }
                createSku = adjusted;
            } else if (!sku.isEmpty()) {
                handledSkus.add(sku.toLowerCase(Locale.ROOT));
            }
            if (action == ExistingItemAction.NEW_SKU && barcode != null) {
                if (handledBarcodes.contains(barcode)
                        || itemRepository.findByBusinessIdAndBarcodeAndDeletedAtIsNull(businessId, barcode).isPresent()) {
                    warnings.add(new CsvImportLineError(
                            sr.lineNumber(),
                            "barcode " + barcode + " is already used — new item imported without a barcode"));
                    barcode = null;
                } else {
                    handledBarcodes.add(barcode);
                }
            }

            CreateItemRequest req = new CreateItemRequest(
                    createSku,
                    barcode,
                    name,
                    null,
                    itemTypeId,
                    categoryId,
                    aisleId,
                    unitTypeOrNull,
                    null,
                    sellable,
                    stocked,
                    null,
                    null,
                    null,
                    null,
                    buyingPrice,
                    null,
                    minStock,
                    reorder,
                    null,
                    null,
                    null,
                    imageKey,
                    brand,
                    size,
                    null);
            ItemCreateResult created = itemCatalogService.createItem(businessId, req, null, actorUserId);
            String itemId = created.body().id();

            if (familyBuckets != null) {
                String variantLabel = firstPresent(c, "variant_name", "variant").trim();
                String bucketKey = familyKey(categoryName(c), name);
                familyBuckets
                        .computeIfAbsent(bucketKey, k -> new FamilyBucket(name, itemTypeId, categoryId))
                        .add(itemId, variantLabel);
            }

            if (supplier != null) {
                try {
                    itemSupplierLinkService.addLink(
                            businessId,
                            itemId,
                            new AddItemSupplierLinkRequest(
                                    supplier.getId(), null, null, null, null, Boolean.TRUE));
                } catch (ResponseStatusException ex) {
                    warnings.add(new CsvImportLineError(
                            sr.lineNumber(),
                            "supplier " + supplier.getName() + " could not be linked: "
                                    + (ex.getReason() != null ? ex.getReason() : ex.getStatusCode())));
                }
            }

            if (sellPrice != null && sellPrice.compareTo(new BigDecimal("0.01")) >= 0) {
                pricingService.setSellingPrice(
                        businessId,
                        new PostSellingPriceRequest(itemId, null, sellPrice, priceEffective, "csv import"),
                        actorUserId
                );
            }

            if (onHand != null
                    && onHand.compareTo(QTY_EPS) > 0
                    && defaultBranchId != null
                    && !defaultBranchId.isBlank()) {
                BigDecimal unitCost = sanitizeUnitCost14_4(
                        buyingPrice != null && buyingPrice.compareTo(MIN_UNIT_COST) >= 0
                                ? buyingPrice
                                : new BigDecimal("0.01"));
                inventoryLedgerService.recordOpeningBalance(
                        businessId,
                        new PostOpeningBalanceRequest(
                                defaultBranchId,
                                itemId,
                                onHand,
                                unitCost,
                                "csv items import on_hand"),
                        actorUserId
                );
            }
            n++;
            processed++;
            s.onRowCommitted(processed);
        }
        if (familyBuckets != null) {
            for (FamilyBucket bucket : familyBuckets.values()) {
                if (!bucket.qualifiesAsFamily()) {
                    continue;
                }
                // Only members that carry a variant label join the family; blank-label rows in a
                // mixed bucket stay standalone (never attached under a "fallback" label).
                List<AttachVariantLineRequest> lines = new ArrayList<>();
                for (FamilyBucket.Member m : bucket.members) {
                    if (!m.variantLabel().isEmpty()) {
                        lines.add(new AttachVariantLineRequest(
                                m.itemId(), m.variantLabel(), null, null, null));
                    }
                }
                itemCatalogService.createGroupFromItems(
                        businessId,
                        new CreateGroupFromItemsRequest(
                                bucket.name, bucket.itemTypeId, bucket.categoryId, null, lines),
                        actorUserId);
            }
        }
        return new CsvImportResponse(false, rows.size(), List.of(), n, warnings);
    }

    /** Normalized bucket key for family grouping: lowercased category + name, whitespace collapsed. */
    private static String familyKey(String categoryName, String name) {
        return normalizeForKey(categoryName) + "|" + normalizeForKey(name);
    }

    private static String normalizeForKey(String raw) {
        if (raw == null) {
            return "";
        }
        return raw.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
    }

    /**
     * Rows sharing a normalized (category + name) key, collected during the item create loop so a
     * post-pass can fold them into one parent + variant family. A bucket only becomes a family when
     * it holds at least two distinct, non-blank variant labels — price-only duplicates (same label)
     * and blank-label rows are left as standalone items.
     */
    private static final class FamilyBucket {
        private record Member(String itemId, String variantLabel) {
        }

        private final String name;
        private final String itemTypeId;
        private final String categoryId;
        private final List<Member> members = new ArrayList<>();

        FamilyBucket(String name, String itemTypeId, String categoryId) {
            this.name = name;
            this.itemTypeId = itemTypeId;
            this.categoryId = categoryId;
        }

        void add(String itemId, String variantLabel) {
            members.add(new Member(itemId, variantLabel == null ? "" : variantLabel.trim()));
        }

        /**
         * A bucket becomes a family only when at least two members carry <em>distinct</em>,
         * non-blank variant labels. Blank-label members never count toward this threshold and
         * are left standalone (see the grouping pass), so mixed buckets keep plain rows out.
         */
        boolean qualifiesAsFamily() {
            if (members.size() < 2) {
                return false;
            }
            Set<String> distinctLabels = new HashSet<>();
            for (Member m : members) {
                if (!m.variantLabel().isEmpty()) {
                    distinctLabels.add(m.variantLabel().toLowerCase(Locale.ROOT));
                }
            }
            return distinctLabels.size() >= 2;
        }
    }

    public CsvImportResponse dryRunSuppliers(String businessId, byte[] csvBytes) {
        return dryRunSuppliers(businessId, csvBytes, CsvImportProgressSink.NONE);
    }

    public CsvImportResponse dryRunSuppliers(String businessId, byte[] csvBytes, CsvImportProgressSink sink) {
        CsvImportProgressSink s = sink == null ? CsvImportProgressSink.NONE : sink;
        List<SourceRow> rows = readCsv(csvBytes);
        s.onRowsParsed(rows.size());
        List<CsvImportLineError> errors = validateSupplierRows(businessId, rows);
        s.onRowCommitted(rows.size());
        return new CsvImportResponse(true, rows.size(), errors, null);
    }

    public CsvImportResponse commitSuppliers(String businessId, byte[] csvBytes) {
        return commitSuppliers(businessId, csvBytes, CsvImportProgressSink.NONE);
    }

    @Transactional
    public CsvImportResponse commitSuppliers(String businessId, byte[] csvBytes, CsvImportProgressSink sink) {
        CsvImportProgressSink s = sink == null ? CsvImportProgressSink.NONE : sink;
        List<SourceRow> rows = readCsv(csvBytes);
        s.onRowsParsed(rows.size());
        List<CsvImportLineError> errors = validateSupplierRows(businessId, rows);
        if (!errors.isEmpty()) {
            return new CsvImportResponse(false, rows.size(), errors, null);
        }
        int n = 0;
        for (SourceRow sr : rows) {
            Map<String, String> c = sr.columns();
            String name = itemName(c);
            String codeRaw = col(c, "code").trim();
            String code = codeRaw.isEmpty() ? null : codeRaw;
            String supplierType = col(c, "supplier_type").trim();
            String vatPin = col(c, "vat_pin").trim();
            String status = col(c, "status").trim();
            String notes = col(c, "notes").trim();
            supplierService.createSupplier(
                    businessId,
                    new CreateSupplierRequest(
                            name,
                            code,
                            supplierType.isEmpty() ? null : supplierType,
                            vatPin.isEmpty() ? null : vatPin,
                            null,
                            null,
                            null,
                            status.isEmpty() ? null : status,
                            notes.isEmpty() ? null : notes,
                            null,
                            null,
                            null,
                            null,
                            null,
                            null,
                            null,
                            null
                    ),
                    null
            );
            n++;
            s.onRowCommitted(n);
        }
        return new CsvImportResponse(false, rows.size(), List.of(), n);
    }

    public CsvImportResponse dryRunOpeningStock(String businessId, byte[] csvBytes) {
        return dryRunOpeningStock(businessId, csvBytes, CsvImportProgressSink.NONE);
    }

    public CsvImportResponse dryRunOpeningStock(String businessId, byte[] csvBytes, CsvImportProgressSink sink) {
        CsvImportProgressSink s = sink == null ? CsvImportProgressSink.NONE : sink;
        List<SourceRow> rows = readCsv(csvBytes);
        s.onRowsParsed(rows.size());
        List<CsvImportLineError> errors = validateOpeningRows(businessId, rows);
        s.onRowCommitted(rows.size());
        return new CsvImportResponse(true, rows.size(), errors, null);
    }

    public CsvImportResponse commitOpeningStock(String businessId, byte[] csvBytes, String actorUserId) {
        return commitOpeningStock(businessId, csvBytes, actorUserId, CsvImportProgressSink.NONE);
    }

    @Transactional
    public CsvImportResponse commitOpeningStock(
            String businessId,
            byte[] csvBytes,
            String actorUserId,
            CsvImportProgressSink sink
    ) {
        CsvImportProgressSink s = sink == null ? CsvImportProgressSink.NONE : sink;
        List<SourceRow> rows = readCsv(csvBytes);
        s.onRowsParsed(rows.size());
        List<CsvImportLineError> errors = validateOpeningRows(businessId, rows);
        if (!errors.isEmpty()) {
            return new CsvImportResponse(false, rows.size(), errors, null);
        }
        int n = 0;
        for (SourceRow sr : rows) {
            Map<String, String> c = sr.columns();
            Branch branch = resolveBranch(businessId, col(c, "branch_name").trim()).orElseThrow();
            Item item = itemRepository.findByBusinessIdAndSkuAndDeletedAtIsNull(businessId, col(c, "sku").trim())
                    .orElseThrow();
            BigDecimal qty = parseRequiredQty(col(c, "quantity"));
            BigDecimal unitCost = sanitizeUnitCost14_4(parseRequiredMoney(col(c, "unit_cost")));
            String notesRaw = col(c, "notes").trim();
            inventoryLedgerService.recordOpeningBalance(
                    businessId,
                    new PostOpeningBalanceRequest(branch.getId(), item.getId(), qty, unitCost, notesRaw.isEmpty() ? null : notesRaw),
                    actorUserId
            );
            n++;
            s.onRowCommitted(n);
        }
        return new CsvImportResponse(false, rows.size(), List.of(), n);
    }

    private List<CsvImportLineError> validateItemRows(
            String businessId,
            List<SourceRow> rows,
            ExistingItemAction onExisting,
            List<CsvImportLineError> warnings
    ) {
        ExistingItemAction action = onExisting == null ? ExistingItemAction.FAIL : onExisting;
        List<CsvImportLineError> errors = new ArrayList<>();
        Set<String> seenSku = new HashSet<>();
        Set<String> seenBarcode = new HashSet<>();
        for (SourceRow sr : rows) {
            Map<String, String> c = sr.columns();
            int line = sr.lineNumber();
            String sku = col(c, "sku").trim();
            Optional<Item> skuClash = sku.isEmpty()
                    ? Optional.empty()
                    : itemRepository.findByBusinessIdAndSkuAndDeletedAtIsNull(businessId, sku);
            // "Skip existing" rows are intentional no-ops. Their other cells must not block
            // the rows that will be imported.
            if (action == ExistingItemAction.SKIP && skuClash.isPresent()) {
                seenSku.add(sku.toLowerCase(Locale.ROOT));
                continue;
            }
            String name = itemName(c);
            // SKU is optional: a blank SKU is auto-allocated downstream from the category
            // prefix by ItemCatalogService.createItem. Uniqueness is still enforced below,
            // but only for rows that actually carry a SKU.
            if (name.isEmpty()) {
                errors.add(new CsvImportLineError(line, "name is required"));
            } else if (isUuid(name)) {
                errors.add(new CsvImportLineError(
                        line,
                        "name must be a human-readable product name, not a UUID"));
            }
            if (name.length() > MAX_ITEM_NAME_CHARS) {
                errors.add(new CsvImportLineError(
                        line, "name is too long (max " + MAX_ITEM_NAME_CHARS + " characters)"));
            }
            // variant_name is written into Item.variant_name (VARCHAR(255)) when grouping is on;
            // bound it here so an over-long label is a clean per-line error, not a late DB flush
            // failure that aborts the whole import.
            String variantLabel = firstPresent(c, "variant_name", "variant").trim();
            if (variantLabel.length() > MAX_VARIANT_NAME_CHARS) {
                errors.add(new CsvImportLineError(
                        line, "variant_name is too long (max " + MAX_VARIANT_NAME_CHARS + " characters)"));
            }
            String rawType = firstPresent(c, "item_type_key", "item_type").trim();
            if (!rawType.isEmpty() && catalogTaxonomyService.canonicalItemTypeKey(rawType).isEmpty()) {
                errors.add(new CsvImportLineError(line, "invalid item_type_key: " + rawType));
            }
            String unitTypeValue = unitType(c);
            if (unitTypeValue.length() > MAX_UNIT_TYPE_CHARS) {
                warnings.add(new CsvImportLineError(
                        line, "unit_type \"" + unitTypeValue + "\" is longer than "
                                + MAX_UNIT_TYPE_CHARS + " characters and was ignored"));
            }
            String brandValue = blankToNull(col(c, "brand"));
            if (brandValue != null && brandValue.length() > MAX_BRAND_CHARS) {
                warnings.add(new CsvImportLineError(
                        line, "brand is longer than " + MAX_BRAND_CHARS
                                + " characters and was shortened"));
            }
            String sizeValue = blankToNull(col(c, "size"));
            if (sizeValue != null && sizeValue.length() > MAX_SIZE_CHARS) {
                warnings.add(new CsvImportLineError(
                        line, "size is longer than " + MAX_SIZE_CHARS
                                + " characters and was shortened"));
            }
            String categoryNameValue = categoryName(c);
            if (categoryNameValue.length() > MAX_CATEGORY_NAME_CHARS) {
                warnings.add(new CsvImportLineError(
                        line, "category_name is longer than " + MAX_CATEGORY_NAME_CHARS
                                + " characters and was shortened"));
            }
            if (!sku.isEmpty()) {
                String skuKey = sku.toLowerCase(Locale.ROOT);
                if (!seenSku.add(skuKey) && action != ExistingItemAction.NEW_SKU) {
                    errors.add(new CsvImportLineError(line, "duplicate sku in file: " + sku));
                }
                if (skuClash.isPresent() && action == ExistingItemAction.FAIL) {
                    errors.add(new CsvImportLineError(line, "sku already exists: " + sku));
                }
            }
            String rawBarcode = col(c, "barcode").trim();
            // Match ItemCatalogService.normalizeBarcode: only 4+ digit codes are stored, so a
            // product name accidentally typed into the barcode column is not a duplicate
            // barcode — the create path would silently store NULL for it anyway.
            String barcode = ItemCatalogService.normalizeBarcode(rawBarcode);
            if (!rawBarcode.isEmpty() && barcode == null) {
                warnings.add(new CsvImportLineError(
                        line, "barcode \"" + rawBarcode + "\" ignored: a barcode is 4+ digits"));
            }
            if (barcode != null && barcode.length() > MAX_BARCODE_LENGTH) {
                warnings.add(new CsvImportLineError(
                        line, "barcode is longer than " + MAX_BARCODE_LENGTH + " digits and was ignored"));
                barcode = null;
            }
            if (barcode != null) {
                if (!seenBarcode.add(barcode) && action != ExistingItemAction.NEW_SKU) {
                    errors.add(new CsvImportLineError(line, "duplicate barcode in file: " + barcode));
                }
                Optional<Item> clash = itemRepository.findByBusinessIdAndBarcodeAndDeletedAtIsNull(businessId, barcode);
                if (clash.isPresent()) {
                    boolean sameItemBeingReplaced = action == ExistingItemAction.REPLACE
                            && skuClash.isPresent()
                            && clash.get().getId().equals(skuClash.get().getId());
                    // NEW_SKU keeps the existing code for its owner and drops it from the new
                    // item during commit. REPLACE may re-state the item's own barcode.
                    if (action != ExistingItemAction.NEW_SKU && !sameItemBeingReplaced) {
                        errors.add(new CsvImportLineError(
                                line, "barcode already used by sku " + clash.get().getSku()));
                    }
                }
            }
            if (parseNullableTriBool(col(c, "is_stocked")) == Boolean.FALSE
                    && parseNullableTriBool(col(c, "is_sellable")) == Boolean.FALSE) {
                errors.add(new CsvImportLineError(line, "item cannot be both not-stocked and not-sellable"));
            }
            BigDecimal reorder = parsePositiveQty(col(c, "reorder_level"));
            if (reorder == null && !col(c, "reorder_level").trim().isEmpty()) {
                errors.add(new CsvImportLineError(line, "invalid reorder_level"));
            }
            BigDecimal minStock = parsePositiveQty(col(c, "min_stock_level"));
            if (minStock == null && !col(c, "min_stock_level").trim().isEmpty()) {
                errors.add(new CsvImportLineError(line, "invalid min_stock_level"));
            }
            BigDecimal sell = sanitizeMoney14_2(
                    parseMoney(sellingPriceRaw(c)));
            String sellRaw = sellingPriceRaw(c);
            // Zero (and anything under one cent) means "no shelf price yet". Excel fills
            // selling_price with 0.00 for products that are not priced. The row still imports;
            // commit skips posting a price below 0.01. A negative or unreadable cell is an error.
            if (!sellRaw.isEmpty() && sell == null) {
                errors.add(new CsvImportLineError(line, "invalid selling_price"));
            }
            BigDecimal buy = sanitizeMoney14_2(
                    parseMoney(buyingPriceRaw(c)));
            String buyRaw = buyingPriceRaw(c);
            if (!buyRaw.isEmpty() && buy == null) {
                // Optional field: warn via line error only when the cell is unparseable garbage.
                errors.add(new CsvImportLineError(
                        line,
                        "invalid buying_price (use a number up to 999999999999.99, or leave blank)"));
            }
            String onHandRaw = firstPresent(c, "on_hand", "stock", "quantity", "current_stock", "stock_qty");
            BigDecimal onHand = parsePositiveQty(onHandRaw);
            if (onHand == null && !onHandRaw.isEmpty()) {
                errors.add(new CsvImportLineError(line, "invalid on_hand"));
            }
            String aisleCode = col(c, "aisle_code").trim();
            if (!aisleCode.isEmpty()
                    && aisleRepository.findByBusinessIdAndCode(businessId, aisleCode).isEmpty()) {
                errors.add(new CsvImportLineError(line, "unknown aisle_code: " + aisleCode));
            }
            String imageUrlRaw = col(c, "image_url").trim();
            if (imageUrlRaw.length() > MAX_IMAGE_URL_CHARS) {
                warnings.add(new CsvImportLineError(
                        line, "image_url is longer than " + MAX_IMAGE_URL_CHARS
                                + " characters and was ignored"));
            }
        }
        return errors;
    }

    private List<CsvImportLineError> validateSupplierRows(String businessId, List<SourceRow> rows) {
        List<CsvImportLineError> errors = new ArrayList<>();
        Set<String> seenCode = new HashSet<>();
        Set<String> seenName = new HashSet<>();
        for (SourceRow sr : rows) {
            Map<String, String> c = sr.columns();
            int line = sr.lineNumber();
            String name = itemName(c);
            if (name.isEmpty()) {
                errors.add(new CsvImportLineError(line, "name is required"));
                continue;
            }
            String nk = name.toLowerCase(Locale.ROOT);
            if (!seenName.add(nk)) {
                errors.add(new CsvImportLineError(line, "duplicate supplier name in file: " + name));
            }
            if (supplierRepository.existsDuplicateName(businessId, name, null)) {
                errors.add(new CsvImportLineError(line, "supplier name already exists: " + name));
            }
            String code = col(c, "code").trim();
            if (!code.isEmpty()) {
                String ck = code.toLowerCase(Locale.ROOT);
                if (!seenCode.add(ck)) {
                    errors.add(new CsvImportLineError(line, "duplicate supplier code in file: " + code));
                }
                supplierRepository.findByBusinessIdAndCodeAndDeletedAtIsNull(businessId, code).ifPresent(s ->
                        errors.add(new CsvImportLineError(line, "supplier code already exists: " + code)));
            }
        }
        return errors;
    }

    private List<CsvImportLineError> validateOpeningRows(String businessId, List<SourceRow> rows) {
        List<CsvImportLineError> errors = new ArrayList<>();
        Set<String> seenPair = new HashSet<>();
        for (SourceRow sr : rows) {
            Map<String, String> c = sr.columns();
            int line = sr.lineNumber();
            String branchName = col(c, "branch_name").trim();
            String sku = col(c, "sku").trim();
            if (branchName.isEmpty()) {
                errors.add(new CsvImportLineError(line, "branch_name is required"));
            }
            if (sku.isEmpty()) {
                errors.add(new CsvImportLineError(line, "sku is required"));
            }
            Optional<Branch> branch = branchName.isEmpty()
                    ? Optional.empty()
                    : resolveBranch(businessId, branchName);
            if (!branchName.isEmpty() && branch.isEmpty()) {
                errors.add(new CsvImportLineError(line, "branch not found: " + branchName));
            }
            Optional<Item> item = sku.isEmpty()
                    ? Optional.empty()
                    : itemRepository.findByBusinessIdAndSkuAndDeletedAtIsNull(businessId, sku);
            if (!sku.isEmpty() && item.isEmpty()) {
                errors.add(new CsvImportLineError(line, "item sku not found: " + sku));
            }
            item.ifPresent(i -> {
                if (!i.isStocked()) {
                    errors.add(new CsvImportLineError(line, "item is not stocked: " + sku));
                }
                if (i.getCurrentStock() != null && i.getCurrentStock().abs().compareTo(QTY_EPS) > 0) {
                    errors.add(new CsvImportLineError(line,
                            "item already has on-hand stock; opening balance refused for sku " + sku));
                }
            });
            BigDecimal qty = parseRequiredQty(col(c, "quantity"));
            if (qty == null) {
                errors.add(new CsvImportLineError(line, "quantity must be a number > 0"));
            }
            BigDecimal unitCost = parseRequiredMoney(col(c, "unit_cost"));
            if (unitCost == null) {
                errors.add(new CsvImportLineError(line, "unit_cost must be a number > 0"));
            }
            if (branch.isPresent() && !sku.isEmpty()) {
                String key = branch.get().getId() + "|" + sku.toLowerCase(Locale.ROOT);
                if (!seenPair.add(key)) {
                    errors.add(new CsvImportLineError(line, "duplicate branch_name + sku in file"));
                }
            }
        }
        return errors;
    }

    private Optional<Branch> resolveBranch(String businessId, String branchName) {
        return branchRepository.findByBusinessIdAndDeletedAtIsNullOrderByNameAsc(businessId).stream()
                .filter(b -> b.getName().trim().equalsIgnoreCase(branchName.trim()))
                .findFirst();
    }

    /**
     * Non-blocking notices for supplier columns that could not be resolved. Mirrors the
     * resolution used by {@link #commitItems(String, byte[], String, CsvImportProgressSink)}
     * so a dry run shows the same warnings as the real import.
     */
    private List<CsvImportLineError> supplierWarnings(String businessId, List<SourceRow> rows) {
        SupplierIndex suppliers = SupplierIndex.of(businessId, supplierRepository);
        List<CsvImportLineError> warnings = new ArrayList<>();
        for (SourceRow sr : rows) {
            String value = SupplierIndex.describedValue(sr.columns());
            if (suppliers.resolve(sr.columns()) == null && !value.isEmpty()) {
                warnings.add(new CsvImportLineError(
                        sr.lineNumber(),
                        "supplier not found: " + value + " — item will import without a supplier"));
            }
        }
        return warnings;
    }

    /**
     * Case-insensitive lookup index over a business's suppliers, keyed by exact code first,
     * then exact name. Unknown supplier columns are never an import error (the item imports
     * unlinked) — they surface as warnings instead.
     */
    private static final class SupplierIndex {

        private final Map<String, Supplier> byCode;
        private final Map<String, Supplier> byName;

        private SupplierIndex(Map<String, Supplier> byCode, Map<String, Supplier> byName) {
            this.byCode = byCode;
            this.byName = byName;
        }

        static SupplierIndex of(String businessId, SupplierRepository repository) {
            Map<String, Supplier> byCode = new java.util.HashMap<>();
            Map<String, Supplier> byName = new java.util.HashMap<>();
            for (Supplier s : repository.findAllByBusinessIdNotDeleted(businessId)) {
                if (s.getCode() != null && !s.getCode().isBlank()) {
                    byCode.putIfAbsent(s.getCode().trim().toLowerCase(Locale.ROOT), s);
                }
                if (s.getName() != null && !s.getName().isBlank()) {
                    byName.putIfAbsent(s.getName().trim().toLowerCase(Locale.ROOT), s);
                }
            }
            return new SupplierIndex(byCode, byName);
        }

        /** Exact code match first, then exact name match. Returns null when unresolved. */
        Supplier resolve(Map<String, String> c) {
            String code = firstPresent(c, "supplier_code", "vendor_code").trim();
            if (!code.isEmpty()) {
                Supplier s = byCode.get(code.toLowerCase(Locale.ROOT));
                if (s != null) {
                    return s;
                }
            }
            String name = firstPresent(c, "supplier_name", "supplier", "vendor_name", "vendor").trim();
            if (!name.isEmpty()) {
                Supplier s = byName.get(name.toLowerCase(Locale.ROOT));
                if (s != null) {
                    return s;
                }
            }
            return null;
        }

        /** Human-readable supplier value for warnings — name preferred, code as fallback. */
        static String describedValue(Map<String, String> c) {
            String name = firstPresent(c, "supplier_name", "supplier", "vendor_name", "vendor").trim();
            if (!name.isEmpty()) {
                return name;
            }
            return firstPresent(c, "supplier_code", "vendor_code").trim();
        }
    }

    /** Accepts an http(s) URL (stored directly) or a Cloudinary-style key; mirrors legacy JSON import. */
    private static String imageKeyOrNull(String url) {
        String u = blankToNull(url);
        if (u == null) {
            return null;
        }
        if (u.startsWith("http://") || u.startsWith("https://")) {
            return u;
        }
        return u;
    }

    private static List<SourceRow> readCsv(byte[] csvBytes) {
        try {
            return CsvImportReader.readRows(new ByteArrayInputStream(csvBytes));
        } catch (IOException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Could not parse CSV: " + e.getMessage());
        }
    }

    private String resolveAisleId(String businessId, String aisleCode) {
        if (aisleCode == null || aisleCode.isBlank()) {
            return null;
        }
        return aisleRepository.findByBusinessIdAndCode(businessId, aisleCode.trim())
                .map(Aisle::getId)
                .orElse(null);
    }

    private String resolveOrCreateCategoryId(
            String businessId,
            String categoryName,
            Map<String, String> categoryIdByNameLower
    ) {
        if (categoryName == null || categoryName.isBlank()) {
            return null;
        }
        String key = categoryName.trim().toLowerCase(Locale.ROOT);
        String existing = categoryIdByNameLower.get(key);
        if (existing != null) {
            return existing;
        }
        var created = catalogTaxonomyService.createCategory(
                businessId,
                new CreateCategoryRequest(categoryName.trim(), null, null, null, null, null, null));
        categoryIdByNameLower.put(key, created.id());
        return created.id();
    }

    /**
     * Department key for the row. A blank cell means {@code goods}. Unknown keys are created
     * on commit ({@link #ensureItemTypes}); this only rejects a value that cannot be stored.
     */
    private String itemTypeKey(Map<String, String> cols) {
        String raw = firstPresent(cols, "item_type_key", "item_type").trim();
        if (raw.isEmpty()) {
            return "goods";
        }
        String key = catalogTaxonomyService.canonicalItemTypeKey(raw);
        return key.isEmpty() ? raw.toLowerCase(Locale.ROOT) : key;
    }

    /** One note per distinct item type the commit will insert. Dry-run does not write them. */
    private List<CsvImportLineError> missingItemTypeWarnings(String businessId, List<SourceRow> rows) {
        Set<String> seen = new HashSet<>();
        List<CsvImportLineError> out = new ArrayList<>();
        for (SourceRow sr : rows) {
            String raw = firstPresent(sr.columns(), "item_type_key", "item_type").trim();
            if (!raw.isEmpty() && catalogTaxonomyService.canonicalItemTypeKey(raw).isEmpty()) {
                continue;
            }
            String key = itemTypeKey(sr.columns());
            if (!seen.add(key)) {
                continue;
            }
            if (itemTypeRepository.findByBusinessIdAndTypeKey(businessId, key).isEmpty()) {
                out.add(new CsvImportLineError(
                        0,
                        "item type \"" + key + "\" does not exist and will be created on import"));
            }
        }
        return out;
    }

    /** Creates any item type the file names that this shop does not already have. */
    private Map<String, String> ensureItemTypes(
            String businessId,
            List<SourceRow> rows,
            List<CsvImportLineError> warnings
    ) {
        Map<String, String> ids = new java.util.LinkedHashMap<>();
        for (SourceRow sr : rows) {
            String key = itemTypeKey(sr.columns());
            if (ids.containsKey(key)) {
                continue;
            }
            boolean existed = itemTypeRepository.findByBusinessIdAndTypeKey(businessId, key).isPresent();
            ids.put(key, catalogTaxonomyService.ensureItemTypeId(businessId, key));
            if (!existed) {
                warnings.add(new CsvImportLineError(0, "created item type \"" + key + "\""));
            }
        }
        return ids;
    }

    /** Unit of measure. Templates use {@code unit_type}; some Excel exports use {@code unit_type_key}. */
    private static String unitType(Map<String, String> cols) {
        return firstPresent(cols, "unit_type", "unit_type_key", "unit").trim();
    }

    /** Product name, accepting common spreadsheet header variants alongside the canonical {@code name}. */
    private static String itemName(Map<String, String> cols) {
        return firstPresent(cols, "name", "item_name", "product_name");
    }

    /** Category, accepting {@code category} / {@code category_name} (the template uses category_name). */
    private static String categoryName(Map<String, String> cols) {
        return firstPresent(cols, "category_name", "category");
    }

    /** Selling/shelf price column. Header punctuation is normalized by CsvImportReader. */
    private static String sellingPriceRaw(Map<String, String> cols) {
        return firstPresent(cols, "selling_price", "sell_price", "shelf_price", "price");
    }

    /** Buying/cost price column, including the common Excel abbreviation "B_price". */
    private static String buyingPriceRaw(Map<String, String> cols) {
        return firstPresent(cols, "buying_price", "buy_price", "b_price", "cost_price", "unit_cost");
    }

    private static String col(Map<String, String> cols, String key) {
        return cols.getOrDefault(key, "");
    }

    /** First non-blank among alias keys (columns may be omitted entirely). */
    private static String firstPresent(Map<String, String> cols, String... keys) {
        for (String key : keys) {
            String v = col(cols, key).trim();
            if (!v.isEmpty()) {
                return v;
            }
        }
        return "";
    }

    private static String blankToNull(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return raw.trim();
    }

    /** Fits an optional text cell to its database column instead of aborting the import. */
    private static String clip(String raw, int maxChars) {
        if (raw == null) {
            return null;
        }
        String value = raw.trim();
        return value.length() <= maxChars ? value : value.substring(0, maxChars).trim();
    }

    private static Boolean parseNullableTriBool(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String v = raw.trim().toLowerCase(Locale.ROOT);
        return switch (v) {
            case "true", "yes", "y", "1" -> Boolean.TRUE;
            case "false", "no", "n", "0" -> Boolean.FALSE;
            default -> null;
        };
    }

    private static BigDecimal parseMoney(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        // Spreadsheet edits leave stray marks around a price ("`180", "180/-",
        // "KES 1,200"). Strip the common separators/currency words, then read the
        // numeric token rather than rejecting the whole cell.
        String cleaned = MONEY_NOISE.matcher(raw.trim()).replaceAll("");
        Matcher matcher = QUANTITY_TEXT.matcher(cleaned);
        if (!matcher.find()) {
            return null;
        }
        String number = matcher.group(1);
        if (number.startsWith("+")) {
            number = number.substring(1);
        }
        try {
            return new BigDecimal(number);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * Fits {@code DECIMAL(14,2)} on {@code items.buying_price} / sell money columns.
     * Negatives and overflows become {@code null} so optional import cells never blow up inserts.
     */
    private static BigDecimal sanitizeMoney14_2(BigDecimal v) {
        if (v == null) {
            return null;
        }
        BigDecimal x = v;
        if (x.signum() < 0) {
            return null;
        }
        if (x.compareTo(MAX_MONEY_14_2) > 0) {
            x = MAX_MONEY_14_2;
        }
        return x.setScale(2, RoundingMode.HALF_UP);
    }

    /** Fits {@code inventory_batches.unit_cost} {@code DECIMAL(14,4)}. */
    private static BigDecimal sanitizeUnitCost14_4(BigDecimal v) {
        BigDecimal x = v == null ? MIN_UNIT_COST : v;
        if (x.signum() < 0) {
            x = MIN_UNIT_COST;
        }
        if (x.compareTo(MAX_UNIT_COST_14_4) > 0) {
            x = MAX_UNIT_COST_14_4;
        }
        x = x.setScale(4, RoundingMode.HALF_UP);
        if (x.compareTo(MIN_UNIT_COST) < 0) {
            return MIN_UNIT_COST;
        }
        return x;
    }

    private static BigDecimal parseRequiredMoney(String raw) {
        BigDecimal v = sanitizeMoney14_2(parseMoney(raw));
        if (v == null) {
            return null;
        }
        return v.compareTo(BigDecimal.ZERO) > 0 ? v : null;
    }

    private static BigDecimal parseRequiredQty(String raw) {
        BigDecimal v = parseQuantityText(raw);
        if (v == null) {
            return null;
        }
        v = v.setScale(4, RoundingMode.HALF_UP);
        return v.compareTo(QTY_EPS) > 0 ? v : null;
    }

    /** Accepts blank → {@code null}; otherwise must be ≥ 0. */
    private static BigDecimal parsePositiveQty(String raw) {
        BigDecimal v = parseQuantityText(raw);
        if (v == null || v.compareTo(BigDecimal.ZERO) < 0) {
            return null;
        }
        return v.setScale(4, RoundingMode.HALF_UP);
    }

    /**
     * Reads the numeric part of a quantity cell. Excel's "2,200" number format and
     * text cells such as "2boxes" / "1BOX" are both accepted. Returns null for blank
     * or anything that does not start with a number.
     */
    private static BigDecimal parseQuantityText(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String cleaned = raw.trim().replace(",", "").replaceAll("\\s+", "");
        Matcher m = QUANTITY_TEXT.matcher(cleaned);
        if (!m.matches()) {
            return null;
        }
        try {
            return new BigDecimal(m.group(1));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * Returns {@code desired} when it is free, otherwise the first "base-2", "base-3" …
     * candidate that fits in the 191-character SKU column and is not used by any item
     * (including soft-deleted tombstones, which still occupy the unique index).
     */
    private String allocateUniqueSku(String businessId, String desired, Set<String> usedThisRun) {
        String base = desired.length() > MAX_SKU_LENGTH
                ? desired.substring(0, MAX_SKU_LENGTH)
                : desired;
        String candidate = base;
        int suffix = 2;
        while (usedThisRun.contains(candidate.toLowerCase(Locale.ROOT))
                || itemRepository.existsByBusinessIdAndSku(businessId, candidate)) {
            String suffixText = "-" + suffix++;
            int keep = Math.max(1, MAX_SKU_LENGTH - suffixText.length());
            String head = base.length() > keep ? base.substring(0, keep) : base;
            candidate = head + suffixText;
        }
        usedThisRun.add(candidate.toLowerCase(Locale.ROOT));
        return candidate;
    }

    private static boolean isUuid(String value) {
        return value != null && UUID_REGEX.matcher(value.trim()).matches();
    }
}
