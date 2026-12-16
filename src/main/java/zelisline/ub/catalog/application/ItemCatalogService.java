package zelisline.ub.catalog.application;

import java.math.BigDecimal;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.JpaSort;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import zelisline.ub.audit.AuditEventTypes;
import zelisline.ub.audit.application.AuditEventBuilder;
import zelisline.ub.audit.application.AuditEventPublisher;
import zelisline.ub.audit.domain.AuditEventActorType;
import zelisline.ub.audit.domain.AuditEventCategory;
import zelisline.ub.audit.domain.AuditEventSeverity;
import zelisline.ub.catalog.api.dto.CatalogListScope;
import zelisline.ub.catalog.api.dto.CatalogListSort;
import zelisline.ub.catalog.api.dto.CatalogRowType;
import zelisline.ub.catalog.api.dto.CatalogRowTypeSum;
import zelisline.ub.catalog.api.dto.CatalogRowTypeCountsResponse;
import zelisline.ub.catalog.api.dto.PriceStatusCountsResponse;
import zelisline.ub.sales.application.VariableWeightBarcodeService;
import zelisline.ub.catalog.api.dto.AttachVariantLineRequest;
import zelisline.ub.catalog.api.dto.AttachVariantsRequest;
import zelisline.ub.catalog.api.dto.CreateGroupFromItemsRequest;
import zelisline.ub.catalog.api.dto.CreateItemRequest;
import zelisline.ub.catalog.api.dto.CreateVariantRequest;
import zelisline.ub.catalog.api.dto.ItemImageResponse;
import zelisline.ub.catalog.api.dto.ItemPackOptionResponse;
import zelisline.ub.catalog.api.dto.ItemResponse;
import zelisline.ub.catalog.api.dto.ItemSummaryResponse;
import zelisline.ub.catalog.api.dto.PatchItemRequest;
import zelisline.ub.catalog.api.dto.RegisterItemImageRequest;
import zelisline.ub.catalog.domain.Aisle;
import zelisline.ub.catalog.domain.Category;
import zelisline.ub.catalog.domain.IdempotencyKey;
import zelisline.ub.catalog.domain.Item;
import zelisline.ub.catalog.domain.ItemImage;
import zelisline.ub.catalog.domain.ItemImageStorageProvider;
import zelisline.ub.catalog.repository.AisleRepository;
import zelisline.ub.catalog.repository.ItemBarcodeClaimRepository;
import zelisline.ub.catalog.repository.CategoryRepository;
import zelisline.ub.catalog.repository.IdempotencyKeyRepository;
import zelisline.ub.catalog.repository.ItemImageRepository;
import zelisline.ub.catalog.repository.ItemPackOptionRepository;
import zelisline.ub.catalog.repository.ItemRepository;
import zelisline.ub.catalog.repository.ItemTypeRepository;
import zelisline.ub.catalog.application.ItemWeightValidation;
import zelisline.ub.identity.application.TokenHasher;
import zelisline.ub.platform.media.CloudinaryUploadResult;
import zelisline.ub.platform.media.MediaStore;
import zelisline.ub.pricing.application.PricingService;
import zelisline.ub.inventory.repository.StockTakeChecklistItemRepository;
import zelisline.ub.purchasing.repository.InventoryBatchRepository;
import zelisline.ub.suppliers.application.SupplierLinkProvisioner;
import zelisline.ub.sync.application.SyncConflictService;
import zelisline.ub.sales.repository.SaleItemRepository;
import zelisline.ub.storeroom.application.StoreItemService;
import zelisline.ub.tenancy.repository.BranchRepository;

@Service
@RequiredArgsConstructor
public class ItemCatalogService {

    public static final String ROUTE_POST_ITEMS = "POST /api/v1/items";

    private static final Logger log = LoggerFactory.getLogger(ItemCatalogService.class);
    /** Legacy flat attention level — only used for items with no reorder / min level set. */
    private static final BigDecimal CATALOG_LOW_STOCK_THRESHOLD = new BigDecimal("10");
    /** Default max margin % for {@code poorMargin} (sell ≥ buy but thin). */
    private static final BigDecimal DEFAULT_POOR_MARGIN_MAX_PCT = new BigDecimal("15");

    private final ItemRepository itemRepository;
    private final ItemBarcodeClaimRepository itemBarcodeClaimRepository;
    private final ItemImageRepository itemImageRepository;
    private final ItemPackOptionRepository itemPackOptionRepository;
    private final CategoryRepository categoryRepository;
    private final AisleRepository aisleRepository;
    private final ItemTypeRepository itemTypeRepository;
    private final IdempotencyKeyRepository idempotencyKeyRepository;
    private final ObjectMapper objectMapper;
    private final SupplierLinkProvisioner supplierLinkProvisioner;
    private final MediaStore cloudinaryImageService;
    private final BranchRepository branchRepository;
    private final InventoryBatchRepository inventoryBatchRepository;
    private final StockTakeChecklistItemRepository stockTakeChecklistItemRepository;
    private final PricingService pricingService;
    private final SkuGenerationService skuGenerationService;
    private final SyncConflictService syncConflictService;
    private final PackageVariantStockResolver packageVariantStockResolver;
    private final SaleItemRepository saleItemRepository;
    private final StoreItemService storeItemService;
    private final AuditEventPublisher auditEventPublisher;
    private final AuditEventBuilder auditEventBuilder;
    private final ObjectProvider<zelisline.ub.onboarding.sequence.application.MerchantOnboardingSequenceService>
            onboardingSequence;
    private final ObjectProvider<zelisline.ub.onboarding.progress.application.SetupProgressInvalidatePublisher>
            setupProgressInvalidate;
    private final ObjectProvider<zelisline.ub.billing.application.SubscriptionPlanLimitGuard>
            planLimitGuard;

    @Transactional(readOnly = true)
    public Page<ItemSummaryResponse> listItems(
            String businessId,
            String search,
            String barcodeExact,
            String categoryId,
            boolean includeCategoryDescendants,
            boolean noBarcode,
            boolean includeInactive,
            CatalogListScope catalogListScope,
            String excludeLinkedSupplierId,
            String branchIdForStock,
            String itemTypeId,
            Pageable pageable
    ) {
        return listItems(
                businessId,
                search,
                barcodeExact,
                categoryId,
                includeCategoryDescendants,
                noBarcode,
                includeInactive,
                catalogListScope,
                null,
                excludeLinkedSupplierId,
                branchIdForStock,
                itemTypeId,
                null,
                false,
                false,
                false,
                false,
                false,
                false,
                false,
                false,
                null,
                null,
                null,
                false,
                null,
                null,
                null,
                pageable);
    }

    /**
     * Same as {@link #listItems(String, String, String, String, boolean,
     * boolean, boolean, CatalogListScope, String, String, String, Pageable)}
     * but additionally AND-s the given {@code allowedItemTypeIds} into the
     * query. Used to enforce per-user department restrictions for the
     * {@code grocery_clerk} role. Pass {@code null} to skip restriction; an
     * empty (non-null) list short-circuits to an empty page.
     */
    @Transactional(readOnly = true)
    public Page<ItemSummaryResponse> listItems(
            String businessId,
            String search,
            String barcodeExact,
            String categoryId,
            boolean includeCategoryDescendants,
            boolean noBarcode,
            boolean includeInactive,
            CatalogListScope catalogListScope,
            String excludeLinkedSupplierId,
            String branchIdForStock,
            String itemTypeId,
            Collection<String> allowedItemTypeIds,
            Pageable pageable
    ) {
        return listItems(
                businessId,
                search,
                barcodeExact,
                categoryId,
                includeCategoryDescendants,
                noBarcode,
                includeInactive,
                catalogListScope,
                null,
                excludeLinkedSupplierId,
                branchIdForStock,
                itemTypeId,
                allowedItemTypeIds,
                false,
                false,
                false,
                false,
                false,
                false,
                false,
                false,
                null,
                null,
                null,
                false,
                null,
                null,
                null,
                pageable);
    }

    @Transactional(readOnly = true)
    public Page<ItemSummaryResponse> listItems(
            String businessId,
            String search,
            String barcodeExact,
            String categoryId,
            boolean includeCategoryDescendants,
            boolean noBarcode,
            boolean includeInactive,
            CatalogListScope catalogListScope,
            List<CatalogRowType> catalogRowTypes,
            String excludeLinkedSupplierId,
            String branchIdForStock,
            String itemTypeId,
            Collection<String> allowedItemTypeIds,
            boolean filterNoPrice,
            boolean filterZeroStock,
            boolean filterLowStock,
            boolean inactiveOnly,
            Boolean isWeighed,
            String aisleId,
            boolean aisleUnset,
            Pageable pageable
    ) {
        return listItems(
                businessId,
                search,
                barcodeExact,
                categoryId,
                includeCategoryDescendants,
                noBarcode,
                includeInactive,
                catalogListScope,
                catalogRowTypes,
                excludeLinkedSupplierId,
                branchIdForStock,
                itemTypeId,
                allowedItemTypeIds,
                filterNoPrice,
                filterZeroStock,
                filterLowStock,
                false,
                inactiveOnly,
                false,
                false,
                false,
                null,
                isWeighed,
                aisleId,
                aisleUnset,
                null,
                null,
                null,
                pageable);
    }

    @Transactional(readOnly = true)
    public Page<ItemSummaryResponse> listItems(
            String businessId,
            String search,
            String barcodeExact,
            String categoryId,
            boolean includeCategoryDescendants,
            boolean noBarcode,
            boolean includeInactive,
            CatalogListScope catalogListScope,
            List<CatalogRowType> catalogRowTypes,
            String excludeLinkedSupplierId,
            String branchIdForStock,
            String itemTypeId,
            Collection<String> allowedItemTypeIds,
            boolean filterNoPrice,
            boolean filterZeroStock,
            boolean filterLowStock,
            boolean filterInStock,
            boolean inactiveOnly,
            boolean filterNoBuyingPrice,
            boolean filterPriceLoss,
            boolean filterPoorMargin,
            BigDecimal poorMarginMaxPct,
            Boolean isWeighed,
            String aisleId,
            boolean aisleUnset,
            String priceStatus,
            CatalogListSort listSort,
            String linkedSupplierId,
            Pageable pageable
    ) {
        final String priceStatusFilter = normalizePriceStatus(priceStatus);
        CatalogListQueryContext ctx = resolveCatalogListQuery(
                businessId,
                search,
                barcodeExact,
                categoryId,
                includeCategoryDescendants,
                noBarcode,
                includeInactive,
                catalogListScope,
                catalogRowTypes,
                excludeLinkedSupplierId,
                linkedSupplierId,
                itemTypeId,
                allowedItemTypeIds,
                isWeighed,
                aisleId,
                aisleUnset,
                listSort,
                pageable);
        if (ctx.emptyResult()) {
            return Page.empty(ctx.pageable());
        }
        Collection<String> restrictItemIds = List.of("");
        boolean restrictItemIdsUnset = true;
        if (filterZeroStock || filterLowStock || filterInStock) {
            StockAttentionSnapshot stockAttention = computeStockAttention(
                    businessId,
                    branchIdForStock,
                    ctx,
                    noBarcode,
                    filterNoPrice,
                    inactiveOnly);
            Set<String> stockFilterIds = new HashSet<>();
            if (filterZeroStock) {
                stockFilterIds.addAll(stockAttention.zeroStockIds());
            }
            if (filterLowStock) {
                stockFilterIds.addAll(stockAttention.lowStockIds());
            }
            if (filterInStock) {
                stockFilterIds.addAll(stockAttention.inStockIds());
            }
            if (stockFilterIds.isEmpty()) {
                return Page.empty(ctx.pageable());
            }
            restrictItemIds = stockFilterIds;
            restrictItemIdsUnset = false;
        }
        final Collection<String> restrictIds = restrictItemIds;
        final boolean restrictIdsUnset = restrictItemIdsUnset;
        final BigDecimal marginCap = resolvePoorMarginMaxPct(poorMarginMaxPct);
        boolean intelligentSearch = ctx.q() != null && !CatalogSearchSupport.isBlankQuery(ctx.q());
        String searchCandidate = intelligentSearch ? dbSearchToken(ctx.q()) : ctx.q();
        Pageable fetchPageable = intelligentSearch
                ? PageRequest.of(0, CatalogSearchSupport.CANDIDATE_FETCH_SIZE)
                : ctx.pageable();
        Page<Item> page = itemRepository.search(
                businessId,
                searchCandidate,
                ctx.barcodeExact(),
                ctx.catUnset(),
                ctx.categoryIds(),
                noBarcode,
                includeInactive,
                inactiveOnly,
                ctx.includeAllScopes(),
                ctx.parentsOnly(),
                ctx.variantsOnly(),
                ctx.skusOnly(),
                ctx.filterByCatalogRowTypes(),
                ctx.includeParentRows(),
                ctx.includeVariantRows(),
                ctx.includeStandaloneRows(),
                ctx.excludeLinkedSupplierId(),
                ctx.linkedSupplierId(),
                ctx.squashParentGroupsForSearch(),
                ctx.itemTypeUnset(),
                ctx.itemTypeId(),
                ctx.restrictByAllowedItemTypes(),
                ctx.allowedItemTypeIds(),
                ctx.aisleFilterUnset(),
                ctx.filterAisleUnset(),
                ctx.aisleId(),
                filterNoPrice,
                filterNoBuyingPrice,
                filterPriceLoss,
                filterPoorMargin,
                marginCap,
                restrictIdsUnset,
                restrictIds,
                ctx.isWeighedUnset(),
                ctx.isWeighed(),
                priceStatusFilter,
                fetchPageable);
        if (intelligentSearch) {
            page = rankCatalogSearchPage(businessId, page, ctx.q(), ctx.pageable(), fuzzyToken -> itemRepository.search(
                    businessId,
                    fuzzyToken,
                    ctx.barcodeExact(),
                    ctx.catUnset(),
                    ctx.categoryIds(),
                    noBarcode,
                    includeInactive,
                    inactiveOnly,
                    ctx.includeAllScopes(),
                    ctx.parentsOnly(),
                    ctx.variantsOnly(),
                    ctx.skusOnly(),
                    ctx.filterByCatalogRowTypes(),
                    ctx.includeParentRows(),
                    ctx.includeVariantRows(),
                    ctx.includeStandaloneRows(),
                    ctx.excludeLinkedSupplierId(),
                    ctx.linkedSupplierId(),
                    ctx.squashParentGroupsForSearch(),
                    ctx.itemTypeUnset(),
                    ctx.itemTypeId(),
                    ctx.restrictByAllowedItemTypes(),
                    ctx.allowedItemTypeIds(),
                    ctx.aisleFilterUnset(),
                    ctx.filterAisleUnset(),
                    ctx.aisleId(),
                    filterNoPrice,
                    filterNoBuyingPrice,
                    filterPriceLoss,
                    filterPoorMargin,
                    marginCap,
                    restrictIdsUnset,
                    restrictIds,
                    ctx.isWeighedUnset(),
                    ctx.isWeighed(),
                    priceStatusFilter,
                    PageRequest.of(0, CatalogSearchSupport.CANDIDATE_FETCH_SIZE)));
        }
        List<String> ids = page.getContent().stream().map(Item::getId).toList();
        Map<String, String> thumbs = firstGalleryImageUrlByItemId(ids);
        String stockBranch = blankToNull(branchIdForStock);
        Map<String, BigDecimal> sellingByItemId = pricingService.getCurrentOpenSellingPricesForItems(
                businessId, stockBranch, ids);
        Set<String> catIds = page.getContent().stream()
                .map(Item::getCategoryId)
                .filter(id -> id != null && !id.isBlank())
                .collect(Collectors.toCollection(HashSet::new));
        Map<String, String> catNames = categoryNamesById(catIds);
        Set<String> aisleIdsOnPage = page.getContent().stream()
                .map(Item::getAisleId)
                .filter(id -> id != null && !id.isBlank())
                .collect(Collectors.toCollection(HashSet::new));
        Map<String, Aisle> aisleById = aisleIdsOnPage.isEmpty()
                ? Map.of()
                : aisleRepository.findByBusinessIdAndIdIn(businessId, aisleIdsOnPage).stream()
                        .collect(Collectors.toMap(Aisle::getId, a -> a, (a, b) -> a, LinkedHashMap::new));
        Set<String> parentIdsOnPage = page.getContent().stream()
                .filter(i -> i.getVariantOfItemId() == null)
                .map(Item::getId)
                .collect(Collectors.toCollection(HashSet::new));
        Set<String> parentsWithChildren = parentIdsOnPage.isEmpty()
                ? Set.of()
                : new HashSet<>(itemRepository.findParentIdsHavingVariants(businessId, parentIdsOnPage));
        Map<String, BigDecimal> stockByItemId = Map.of();
        if (stockBranch != null) {
            branchRepository.findByIdAndBusinessIdAndDeletedAtIsNull(stockBranch, businessId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Branch not found"));
            Set<String> stockIds = new HashSet<>(ids);
            for (Item row : page.getContent()) {
                stockIds.addAll(packageVariantStockResolver.branchStockPoolItemIds(businessId, row));
            }
            if (!stockIds.isEmpty()) {
                stockByItemId = new HashMap<>();
                for (Object[] row : inventoryBatchRepository.sumQuantityRemainingForItemsAtBranch(
                        businessId, stockBranch, "active", stockIds)) {
                    stockByItemId.put((String) row[0], (BigDecimal) row[1]);
                }
            }
        }
        final Map<String, BigDecimal> stockMap = stockByItemId;
        final boolean includeStock = stockBranch != null;
        Set<String> variantParentIds = page.getContent().stream()
                .map(Item::getVariantOfItemId)
                .filter(id -> id != null && !id.isBlank())
                .collect(Collectors.toCollection(HashSet::new));
        Map<String, String> parentNameById = parentNamesById(businessId, variantParentIds);
        return page.map(item -> {
            BigDecimal holderStock = null;
            BigDecimal displayStock = null;
            BigDecimal baseStock = null;
            if (includeStock) {
                holderStock = packageVariantStockResolver.sumPoolStock(item, stockMap);
                displayStock = packageVariantStockResolver.displayStockQty(item, holderStock);
                baseStock = packageVariantStockResolver.unitsPerSale(item) != null ? holderStock : null;
            }
            // Only non-sellable parents are "group labels". Stocked sellable bases
            // (e.g. Eggs with tray/piece options) remain linkable inventory SKUs.
            boolean groupLabelOnly = item.getVariantOfItemId() == null
                    && parentsWithChildren.contains(item.getId())
                    && !item.isSellable();
            String parentName = blankToNull(item.getVariantOfItemId()) != null
                    ? parentNameById.get(item.getVariantOfItemId())
                    : null;
            Aisle aisle = blankToNull(item.getAisleId()) != null
                    ? aisleById.get(item.getAisleId())
                    : null;
            return toSummary(
                    item,
                    thumbs,
                    categoryNameFor(catNames, item.getCategoryId()),
                    groupLabelOnly,
                    displayStock,
                    baseStock,
                    parentName,
                    aisle,
                    sellingByItemId.get(item.getId()));
        });
    }

    @Transactional(readOnly = true)
    public PriceStatusCountsResponse countPriceStatuses(
            String businessId,
            String search,
            String barcodeExact,
            String categoryId,
            boolean includeCategoryDescendants,
            boolean noBarcode,
            boolean includeInactive,
            boolean inactiveOnly,
            boolean filterNoPrice,
            boolean filterZeroStock,
            boolean filterLowStock,
            boolean filterInStock,
            boolean filterNoBuyingPrice,
            boolean filterPriceLoss,
            boolean filterPoorMargin,
            BigDecimal poorMarginMaxPct,
            String linkedSupplierId,
            CatalogListScope catalogListScope,
            List<CatalogRowType> catalogRowTypes,
            String branchIdForStock,
            String itemTypeId,
            Collection<String> allowedItemTypeIds,
            String aisleId,
            boolean aisleUnset
    ) {
        CatalogListQueryContext ctx = resolveCatalogListQuery(
                businessId,
                search,
                barcodeExact,
                categoryId,
                includeCategoryDescendants,
                noBarcode,
                includeInactive,
                catalogListScope,
                catalogRowTypes,
                null,
                linkedSupplierId,
                itemTypeId,
                allowedItemTypeIds,
                null,
                aisleId,
                aisleUnset,
                PageRequest.of(0, 1));
        if (ctx.emptyResult()) {
            return PriceStatusCountsResponse.zeros();
        }
        Collection<String> restrictItemIds = List.of("");
        boolean restrictItemIdsUnset = true;
        if (filterZeroStock || filterLowStock || filterInStock) {
            StockAttentionSnapshot stockAttention = computeStockAttention(
                    businessId,
                    branchIdForStock,
                    ctx,
                    noBarcode,
                    filterNoPrice,
                    inactiveOnly);
            Set<String> stockFilterIds = new HashSet<>();
            if (filterZeroStock) {
                stockFilterIds.addAll(stockAttention.zeroStockIds());
            }
            if (filterLowStock) {
                stockFilterIds.addAll(stockAttention.lowStockIds());
            }
            if (filterInStock) {
                stockFilterIds.addAll(stockAttention.inStockIds());
            }
            if (stockFilterIds.isEmpty()) {
                return PriceStatusCountsResponse.zeros();
            }
            restrictItemIds = stockFilterIds;
            restrictItemIdsUnset = false;
        }
        BigDecimal marginCap = resolvePoorMarginMaxPct(poorMarginMaxPct);
        String token = dbSearchToken(ctx.q());
        return new PriceStatusCountsResponse(
                countPriceStatus(businessId, ctx, token, noBarcode, includeInactive, inactiveOnly, filterNoPrice,
                        filterNoBuyingPrice, filterPriceLoss, filterPoorMargin,
                        restrictItemIdsUnset, restrictItemIds, marginCap, "MISSING_BUYING"),
                countPriceStatus(businessId, ctx, token, noBarcode, includeInactive, inactiveOnly, filterNoPrice,
                        filterNoBuyingPrice, filterPriceLoss, filterPoorMargin,
                        restrictItemIdsUnset, restrictItemIds, marginCap, "MISSING_SELLING"),
                countPriceStatus(businessId, ctx, token, noBarcode, includeInactive, inactiveOnly, filterNoPrice,
                        filterNoBuyingPrice, filterPriceLoss, filterPoorMargin,
                        restrictItemIdsUnset, restrictItemIds, marginCap, "BOTH_MISSING"),
                countPriceStatus(businessId, ctx, token, noBarcode, includeInactive, inactiveOnly, filterNoPrice,
                        filterNoBuyingPrice, filterPriceLoss, filterPoorMargin,
                        restrictItemIdsUnset, restrictItemIds, marginCap, "BOTH_SET"));
    }

    private long countPriceStatus(
            String businessId,
            CatalogListQueryContext ctx,
            String token,
            boolean noBarcode,
            boolean includeInactive,
            boolean inactiveOnly,
            boolean filterNoPrice,
            boolean filterNoBuyingPrice,
            boolean filterPriceLoss,
            boolean filterPoorMargin,
            boolean restrictItemIdsUnset,
            Collection<String> restrictItemIds,
            BigDecimal marginCap,
            String priceStatus
    ) {
        return itemRepository.search(
                businessId,
                token,
                ctx.barcodeExact(),
                ctx.catUnset(),
                ctx.categoryIds(),
                noBarcode,
                includeInactive,
                inactiveOnly,
                ctx.includeAllScopes(),
                ctx.parentsOnly(),
                ctx.variantsOnly(),
                ctx.skusOnly(),
                // A family row only groups its packs and carries no price of its own, so the
                // price tallies count packs and standalone items only.
                true,
                false,
                !ctx.filterByCatalogRowTypes() || ctx.includeVariantRows(),
                !ctx.filterByCatalogRowTypes() || ctx.includeStandaloneRows(),
                ctx.excludeLinkedSupplierId(),
                ctx.linkedSupplierId(),
                ctx.squashParentGroupsForSearch(),
                ctx.itemTypeUnset(),
                ctx.itemTypeId(),
                ctx.restrictByAllowedItemTypes(),
                ctx.allowedItemTypeIds(),
                ctx.aisleFilterUnset(),
                ctx.filterAisleUnset(),
                ctx.aisleId(),
                filterNoPrice,
                filterNoBuyingPrice,
                filterPriceLoss,
                filterPoorMargin,
                marginCap,
                restrictItemIdsUnset,
                restrictItemIds,
                ctx.isWeighedUnset(),
                ctx.isWeighed(),
                priceStatus,
                PageRequest.of(0, 1)).getTotalElements();
    }

    private static String normalizePriceStatus(String priceStatus) {
        if (priceStatus == null || priceStatus.isBlank()) {
            return "ALL";
        }
        String status = priceStatus.trim().toUpperCase(Locale.ROOT);
        return switch (status) {
            case "ALL", "MISSING_BUYING", "MISSING_SELLING", "BOTH_MISSING", "BOTH_SET" -> status;
            default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown price status");
        };
    }

    @Transactional(readOnly = true)
    public CatalogRowTypeCountsResponse countCatalogRowTypes(
            String businessId,
            String search,
            String barcodeExact,
            String categoryId,
            boolean includeCategoryDescendants,
            boolean noBarcode,
            boolean includeInactive,
            CatalogListScope catalogListScope,
            String excludeLinkedSupplierId,
            String branchIdForStock,
            String itemTypeId,
            Collection<String> allowedItemTypeIds,
            String aisleId,
            boolean aisleUnset
    ) {
        CatalogListQueryContext ctx = resolveCatalogListQuery(
                businessId,
                search,
                barcodeExact,
                categoryId,
                includeCategoryDescendants,
                noBarcode,
                includeInactive,
                catalogListScope,
                null,
                excludeLinkedSupplierId,
                null,
                itemTypeId,
                allowedItemTypeIds,
                null,
                aisleId,
                aisleUnset,
                PageRequest.of(0, 1));
        if (ctx.emptyResult()) {
            return new CatalogRowTypeCountsResponse(0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
        }
        CatalogRowTypeSum rowTypes = itemRepository.sumCatalogRowTypes(
                businessId,
                dbSearchToken(ctx.q()),
                ctx.barcodeExact(),
                ctx.catUnset(),
                ctx.categoryIds(),
                false,
                true,
                false,
                ctx.includeAllScopes(),
                ctx.parentsOnly(),
                ctx.variantsOnly(),
                ctx.skusOnly(),
                ctx.excludeLinkedSupplierId(),
                ctx.itemTypeUnset(),
                ctx.itemTypeId(),
                ctx.restrictByAllowedItemTypes(),
                ctx.allowedItemTypeIds(),
                ctx.aisleFilterUnset(),
                ctx.filterAisleUnset(),
                ctx.aisleId());
        long missingBarcode = itemRepository.countCatalogMissingBarcodes(
                businessId,
                dbSearchToken(ctx.q()),
                ctx.barcodeExact(),
                ctx.catUnset(),
                ctx.categoryIds(),
                false,
                true,
                false,
                ctx.includeAllScopes(),
                ctx.parentsOnly(),
                ctx.variantsOnly(),
                ctx.skusOnly(),
                ctx.excludeLinkedSupplierId(),
                ctx.itemTypeUnset(),
                ctx.itemTypeId(),
                ctx.restrictByAllowedItemTypes(),
                ctx.allowedItemTypeIds(),
                ctx.aisleFilterUnset(),
                ctx.filterAisleUnset(),
                ctx.aisleId());
        long inactive = itemRepository.countCatalogInactive(
                businessId,
                dbSearchToken(ctx.q()),
                ctx.barcodeExact(),
                ctx.catUnset(),
                ctx.categoryIds(),
                ctx.includeAllScopes(),
                ctx.parentsOnly(),
                ctx.variantsOnly(),
                ctx.skusOnly(),
                ctx.excludeLinkedSupplierId(),
                ctx.itemTypeUnset(),
                ctx.itemTypeId(),
                ctx.restrictByAllowedItemTypes(),
                ctx.allowedItemTypeIds(),
                ctx.aisleFilterUnset(),
                ctx.filterAisleUnset(),
                ctx.aisleId());
        long priceLoss = itemRepository.countCatalogPriceLoss(
                businessId,
                dbSearchToken(ctx.q()),
                ctx.barcodeExact(),
                ctx.catUnset(),
                ctx.categoryIds(),
                false,
                true,
                false,
                ctx.includeAllScopes(),
                ctx.parentsOnly(),
                ctx.variantsOnly(),
                ctx.skusOnly(),
                ctx.excludeLinkedSupplierId(),
                ctx.itemTypeUnset(),
                ctx.itemTypeId(),
                ctx.restrictByAllowedItemTypes(),
                ctx.allowedItemTypeIds(),
                ctx.aisleFilterUnset(),
                ctx.filterAisleUnset(),
                ctx.aisleId());
        long missingPrice = itemRepository.countCatalogMissingPrices(
                businessId,
                dbSearchToken(ctx.q()),
                ctx.barcodeExact(),
                ctx.catUnset(),
                ctx.categoryIds(),
                false,
                true,
                false,
                ctx.includeAllScopes(),
                ctx.parentsOnly(),
                ctx.variantsOnly(),
                ctx.skusOnly(),
                ctx.excludeLinkedSupplierId(),
                ctx.itemTypeUnset(),
                ctx.itemTypeId(),
                ctx.restrictByAllowedItemTypes(),
                ctx.allowedItemTypeIds(),
                ctx.aisleFilterUnset(),
                ctx.filterAisleUnset(),
                ctx.aisleId());
        StockAttentionSnapshot stockAttention = computeStockAttention(
                businessId,
                branchIdForStock,
                ctx,
                false,
                false,
                false);
        if (rowTypes == null) {
            return new CatalogRowTypeCountsResponse(
                    0,
                    0,
                    0,
                    missingBarcode,
                    inactive,
                    missingPrice,
                    stockAttention.zeroStockCount(),
                    stockAttention.lowStockCount(),
                    0,
                    priceLoss);
        }
        return new CatalogRowTypeCountsResponse(
                rowTypes.parents(),
                rowTypes.variants(),
                rowTypes.standalones(),
                missingBarcode,
                inactive,
                missingPrice,
                stockAttention.zeroStockCount(),
                stockAttention.lowStockCount(),
                rowTypes.variants() + rowTypes.standalones(),
                priceLoss);
    }

    @Transactional(readOnly = true)
    public ItemResponse getItem(String businessId, String itemId) {
        return getItem(businessId, itemId, null);
    }

    @Transactional(readOnly = true)
    public ItemResponse getItem(String businessId, String itemId, String branchIdForStock) {
        Item item = itemRepository.findByIdAndBusinessIdAndDeletedAtIsNull(itemId, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Item not found"));
        String stockBranch = blankToNull(branchIdForStock);
        Set<String> detailStockIds = new HashSet<>(packageVariantStockResolver.branchStockPoolItemIds(businessId, item));
        List<ItemSummaryResponse> variants = List.of();
        if (item.getVariantOfItemId() == null) {
            List<Item> variantRows = itemRepository.findByBusinessIdAndVariantOfItemIdAndDeletedAtIsNullOrderBySkuAsc(
                    businessId, item.getId());
            List<String> variantIds = variantRows.stream().map(Item::getId).toList();
            Set<String> variantStockIds = new HashSet<>(detailStockIds);
            for (Item v : variantRows) {
                variantStockIds.addAll(packageVariantStockResolver.branchStockPoolItemIds(businessId, v));
            }
            Map<String, BigDecimal> variantStock = branchStockMap(businessId, stockBranch, variantStockIds);
            Map<String, String> vthumbs = firstGalleryImageUrlByItemId(variantIds);
            Map<String, BigDecimal> variantSelling = pricingService.getCurrentOpenSellingPricesForItems(
                    businessId, stockBranch, variantIds);
            List<Item> forCat = new ArrayList<>();
            forCat.add(item);
            forCat.addAll(variantRows);
            Map<String, String> catMap = categoryNamesById(forCat.stream().map(Item::getCategoryId).toList());
            final boolean includeStock = stockBranch != null;
            variants = variantRows.stream()
                    .map(v -> {
                        BigDecimal holder = null;
                        BigDecimal display = null;
                        BigDecimal base = null;
                        if (includeStock) {
                            holder = packageVariantStockResolver.sumPoolStock(v, variantStock);
                            display = packageVariantStockResolver.displayStockQty(v, holder);
                            base = packageVariantStockResolver.unitsPerSale(v) != null ? holder : null;
                        }
                        return toSummary(
                                v,
                                vthumbs,
                                categoryNameFor(catMap, v.getCategoryId()),
                                false,
                                display,
                                base,
                                item.getName(),
                                null,
                                variantSelling.get(v.getId()));
                    })
                    .toList();
        }
        BigDecimal holderStock = null;
        BigDecimal stockQty = null;
        BigDecimal baseStockQty = null;
        if (stockBranch != null) {
            Map<String, BigDecimal> detailStock = branchStockMap(businessId, stockBranch, detailStockIds);
            holderStock = packageVariantStockResolver.sumPoolStock(item, detailStock);
            stockQty = packageVariantStockResolver.displayStockQty(item, holderStock);
            baseStockQty = packageVariantStockResolver.unitsPerSale(item) != null ? holderStock : null;
        }
        return toResponse(item, variants, stockQty, baseStockQty);
    }

    private Map<String, BigDecimal> branchStockMap(
            String businessId,
            String stockBranch,
            Collection<String> itemIds
    ) {
        if (stockBranch == null || itemIds == null || itemIds.isEmpty()) {
            return Map.of();
        }
        branchRepository.findByIdAndBusinessIdAndDeletedAtIsNull(stockBranch, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Branch not found"));
        Map<String, BigDecimal> stockByItemId = new HashMap<>();
        for (Object[] row : inventoryBatchRepository.sumQuantityRemainingForItemsAtBranch(
                businessId,
                stockBranch,
                "active",
                itemIds)) {
            stockByItemId.put((String) row[0], (BigDecimal) row[1]);
        }
        return stockByItemId;
    }

    @Transactional
    public ItemCreateResult createItem(String businessId, CreateItemRequest request, String idempotencyKeyRaw) {
        return createItem(businessId, request, idempotencyKeyRaw, null);
    }

    @Transactional
    public ItemCreateResult createItem(String businessId, CreateItemRequest request, String idempotencyKeyRaw, String actorUserId) {
        if (idempotencyKeyRaw != null && !idempotencyKeyRaw.isBlank()) {
            return createItemIdempotent(businessId, request, idempotencyKeyRaw.trim(), actorUserId);
        }
        assertCanAddProduct(businessId);
        Item item = newItemFromCreate(businessId, request);
        try {
            itemRepository.save(item);
        } catch (DataIntegrityViolationException ex) {
            throw translateDuplicateSku(ex);
        }
        supplierLinkProvisioner.afterItemChanged(businessId, item);
        publishItemEvent(businessId, item, actorUserId, AuditEventTypes.ITEM_CREATED, null);
        notifyOnboardingCatalogChanged(businessId);
        return new ItemCreateResult(HttpStatus.CREATED.value(), toResponse(item, List.of(), null, null));
    }

    private void assertCanAddProduct(String businessId) {
        var guard = planLimitGuard != null ? planLimitGuard.getIfAvailable() : null;
        if (guard != null) {
            guard.assertCanAddProduct(businessId);
        }
    }

    private void notifyOnboardingCatalogChanged(String businessId) {
        try {
            var seq = onboardingSequence.getIfAvailable();
            if (seq != null) {
                seq.onCatalogChanged(businessId);
            }
            var progress = setupProgressInvalidate.getIfAvailable();
            if (progress != null) {
                progress.invalidate(businessId);
            }
        } catch (RuntimeException ex) {
            log.debug("onboarding catalog hook skipped businessId={}", businessId, ex);
        }
    }

    private ItemCreateResult createItemIdempotent(String businessId, CreateItemRequest request, String keyRaw, String actorUserId) {
        String keyHash = TokenHasher.sha256Hex(keyRaw);
        synchronized ((businessId + "|" + keyHash).intern()) {
            String bodyJson;
            try {
                bodyJson = objectMapper.writeValueAsString(request);
            } catch (JsonProcessingException e) {
                throw new IllegalStateException(e);
            }
            String bodyHash = TokenHasher.sha256Hex(bodyJson);

            Optional<IdempotencyKey> existing = idempotencyKeyRepository.findByBusinessIdAndKeyHashAndRoute(
                    businessId, keyHash, ROUTE_POST_ITEMS);
            if (existing.isPresent()) {
                IdempotencyKey row = existing.get();
                if (!row.getBodyHash().equals(bodyHash)) {
                    throw new ResponseStatusException(
                            HttpStatus.CONFLICT,
                            "Idempotency key already used with a different request body"
                    );
                }
                try {
                    return new ItemCreateResult(
                            row.getHttpStatus(),
                            objectMapper.readValue(row.getResponseJson(), ItemResponse.class)
                    );
                } catch (JsonProcessingException e) {
                    throw new IllegalStateException(e);
                }
            }

            assertCanAddProduct(businessId);
            Item item = newItemFromCreate(businessId, request);
            try {
                itemRepository.saveAndFlush(item);
            } catch (DataIntegrityViolationException ex) {
                throw translateDuplicateSku(ex);
            }
            supplierLinkProvisioner.afterItemChanged(businessId, item);
            ItemResponse body = toResponse(item, List.of(), null, null);
            persistIdempotency(businessId, keyHash, bodyHash, HttpStatus.CREATED.value(), body);
            publishItemEvent(businessId, item, actorUserId, AuditEventTypes.ITEM_CREATED, null);
            notifyOnboardingCatalogChanged(businessId);
            return new ItemCreateResult(HttpStatus.CREATED.value(), body);
        }
    }

    private void persistIdempotency(String businessId, String keyHash, String bodyHash, int httpStatus, ItemResponse body) {
        String json;
        try {
            json = objectMapper.writeValueAsString(body);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
        IdempotencyKey row = new IdempotencyKey();
        row.setBusinessId(businessId);
        row.setKeyHash(keyHash);
        row.setRoute(ROUTE_POST_ITEMS);
        row.setBodyHash(bodyHash);
        row.setHttpStatus(httpStatus);
        row.setResponseJson(json);
        try {
            idempotencyKeyRepository.save(row);
        } catch (DataIntegrityViolationException e) {
            IdempotencyKey replay = idempotencyKeyRepository
                    .findByBusinessIdAndKeyHashAndRoute(businessId, keyHash, ROUTE_POST_ITEMS)
                    .orElseThrow(() -> e);
            if (!replay.getBodyHash().equals(bodyHash)) {
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT,
                        "Idempotency key already used with a different request body"
                );
            }
        }
    }

    @Transactional
    public ItemResponse patchItem(String businessId, String itemId, PatchItemRequest patch) {
        return patchItem(businessId, itemId, patch, null);
    }

    /**
     * Sets or clears one item's barcode and nothing else: what the till may do with
     * {@code catalog.items.barcode}. Unlike {@link #patchItem}, a code that would not scan is refused rather
     * than stored as "no barcode".
     */
    @Transactional
    public ItemResponse setItemBarcode(String businessId, String itemId, String rawBarcode, String actorUserId) {
        Item item = itemRepository.findByIdAndBusinessIdAndDeletedAtIsNull(itemId, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Item not found"));
        String next = null;
        if (rawBarcode != null && !rawBarcode.isBlank()) {
            next = normalizeBarcode(rawBarcode);
            if (next == null) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST, "A barcode is numbers only, at least 4 digits");
            }
        }
        if (java.util.Objects.equals(next, item.getBarcode())) {
            return toResponseWithVariants(businessId, item);
        }
        Map<String, Object> oldState = itemSnapshot(item);
        assertBarcodeAvailable(businessId, next, item.getId());
        item.setBarcode(next);
        itemRepository.save(item);
        supplierLinkProvisioner.afterItemChanged(businessId, item);
        Map<String, Object> newState = itemSnapshot(item);
        publishItemEvent(businessId, item, actorUserId, AuditEventTypes.ITEM_UPDATED, compactDiff(oldState, newState));
        return toResponseWithVariants(businessId, item);
    }

    @Transactional
    public ItemResponse patchItem(
            String businessId,
            String itemId,
            PatchItemRequest patch,
            String actorUserId
    ) {
        Item item = itemRepository.findByIdAndBusinessIdAndDeletedAtIsNull(itemId, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Item not found"));
        Map<String, Object> oldState = itemSnapshot(item);

        // Phase 9: Offline conflict detection — reject stale edits when the client's
        // expectedUpdatedAt does not match the server's current updatedAt.
        if (patch.expectedUpdatedAt() != null && !patch.expectedUpdatedAt().isBlank()) {
            String serverUpdatedAt = item.getUpdatedAt().toString();
            if (!serverUpdatedAt.equals(patch.expectedUpdatedAt().trim())) {
                try {
                    syncConflictService.recordConflict(
                            businessId,
                            "item",
                            itemId,
                            actorUserId,
                            java.time.Instant.parse(patch.expectedUpdatedAt().trim()).atOffset(java.time.ZoneOffset.UTC).toLocalDateTime(),
                            item.getUpdatedAt().atOffset(java.time.ZoneOffset.UTC).toLocalDateTime(),
                            objectMapper.writeValueAsString(patch),
                            objectMapper.writeValueAsString(item)
                    );
                } catch (Exception e) {
                    log.warn("Failed to record sync conflict for item {}: {}", itemId, e.getMessage());
                }
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT,
                        "Item was modified by another session. Expected updatedAt="
                                + patch.expectedUpdatedAt().trim()
                                + " but server has " + serverUpdatedAt
                                + ". Refresh and retry."
                );
            }
        }

        if (patch.sku() != null) {
            String next = patch.sku().trim();
            if (!next.isEmpty() && !next.equals(item.getSku())) {
                reclaimSkuFromSoftDeletedTombstone(businessId, next);
                if (itemRepository.existsByBusinessIdAndSku(businessId, next)) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "SKU already in use");
                }
                item.setSku(next);
            }
        }
        if (patch.barcode() != null) {
            String next = normalizeBarcode(patch.barcode());
            assertBarcodeAvailable(businessId, next, item.getId());
            item.setBarcode(next);
        }
        if (patch.pluCode() != null) {
            String next = VariableWeightBarcodeService.normalizePluCode(patch.pluCode());
            assertPluAvailable(businessId, next, item.getId());
            item.setPluCode(next);
        }
        if (patch.name() != null && !patch.name().isBlank()) {
            if (item.getVariantOfItemId() == null) {
                String nextName = patch.name().trim();
                item.setName(nextName);
            }
            // Variant display names are composed from family + option below —
            // a client-supplied name is ignored so receipts, POS, and sales stay aligned.
        }
        if (patch.description() != null) {
            item.setDescription(blankToNull(patch.description()));
        }
        if (patch.categoryId() != null) {
            String cid = blankToNull(patch.categoryId());
            if (cid != null) {
                categoryRepository.findByIdAndBusinessId(cid, businessId)
                        .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Category not found"));
            }
            item.setCategoryId(cid);
        }
        if (patch.aisleId() != null) {
            String aid = blankToNull(patch.aisleId());
            if (aid != null) {
                aisleRepository.findByIdAndBusinessId(aid, businessId)
                        .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Aisle not found"));
            }
            item.setAisleId(aid);
        }
        if (patch.itemTypeId() != null) {
            String tid = blankToNull(patch.itemTypeId());
            if (tid == null) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST, "Department cannot be blank");
            }
            itemTypeRepository.findByIdAndBusinessId(tid, businessId)
                    .orElseThrow(() -> new ResponseStatusException(
                            HttpStatus.BAD_REQUEST, "Department not found"));
            item.setItemTypeId(tid);
        }
        if (patch.unitType() != null && !patch.unitType().isBlank()) {
            item.setUnitType(patch.unitType().trim());
        }
        if (patch.isWeighed() != null) {
            item.setWeighed(patch.isWeighed());
        }
        if (patch.isClearance() != null) {
            item.setClearance(patch.isClearance());
        }
        if (patch.isSellable() != null) {
            item.setSellable(patch.isSellable());
        }
        if (patch.isStocked() != null) {
            item.setStocked(patch.isStocked());
        }
        if (patch.packageVariant() != null) {
            item.setPackageVariant(patch.packageVariant());
            if (patch.packageVariant()) {
                item.setStocked(false);
                // Pack and weighed are mutually exclusive.
                item.setWeighed(false);
            }
        }
        if (patch.packagingUnitName() != null) {
            item.setPackagingUnitName(blankToNull(patch.packagingUnitName()));
        }
        if (patch.packagingUnitQty() != null) {
            BigDecimal next = patch.packagingUnitQty();
            BigDecimal prev = item.getPackagingUnitQty();
            if (prev != null && next.compareTo(prev) != 0
                    && saleItemRepository.countByBusinessIdAndItemId(businessId, itemId) > 0) {
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT,
                        "Cannot change units per package after sales exist for this SKU. "
                                + "Historical sales used the previous conversion (" + prev.stripTrailingZeros().toPlainString()
                                + " base units per unit sold)."
                );
            }
            item.setPackagingUnitQty(next);
            if (blankToNull(item.getVariantOfItemId()) != null && next.signum() > 0) {
                item.setStocked(false);
            }
        }
        if (patch.bundleQty() != null) {
            item.setBundleQty(patch.bundleQty());
        }
        if (patch.bundlePrice() != null) {
            item.setBundlePrice(patch.bundlePrice());
            pricingService.syncSellingPriceFromBundle(
                    businessId, itemId, patch.bundlePrice(), actorUserId);
        }
        if (patch.buyingPrice() != null) {
            item.setBuyingPrice(sanitizeMoney14_2(patch.buyingPrice()));
        }
        if (patch.bundleName() != null) {
            item.setBundleName(blankToNull(patch.bundleName()));
        }
        if (patch.minStockLevel() != null) {
            item.setMinStockLevel(patch.minStockLevel());
        }
        if (patch.reorderLevel() != null) {
            item.setReorderLevel(patch.reorderLevel());
        }
        if (patch.reorderQty() != null) {
            item.setReorderQty(patch.reorderQty());
        }
        if (patch.expiresAfterDays() != null) {
            item.setExpiresAfterDays(patch.expiresAfterDays());
        }
        if (patch.hasExpiry() != null) {
            item.setHasExpiry(patch.hasExpiry());
        }
        if (patch.imageKey() != null) {
            item.setImageKey(blankToNull(patch.imageKey()));
        }
        if (patch.active() != null) {
            item.setActive(patch.active());
        }
        if (patch.webPublished() != null) {
            item.setWebPublished(patch.webPublished());
        }
        if (patch.brand() != null) {
            item.setBrand(blankToNull(patch.brand()));
        }
        if (patch.size() != null) {
            item.setSize(blankToNull(patch.size()));
        }
        if (patch.variantName() != null && item.getVariantOfItemId() != null && !item.getVariantOfItemId().isBlank()) {
            String raw = patch.variantName().trim();
            if (raw.isEmpty()) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST, "Variant label cannot be empty");
            }
            item.setVariantName(raw);
        }

        ItemWeightValidation.validate(item);

        if (item.getVariantOfItemId() != null && !item.getVariantOfItemId().isBlank()) {
            String parentName = parentNamesById(businessId, List.of(item.getVariantOfItemId()))
                    .get(item.getVariantOfItemId());
            syncVariantStoredDisplayName(item, parentName);
        } else if (patch.name() != null && !patch.name().isBlank()) {
            propagateParentNameToVariants(businessId, item.getId(), item.getName());
        }

        try {
            itemRepository.save(item);
        } catch (DataIntegrityViolationException ex) {
            throw translateDuplicateSku(ex);
        }
        supplierLinkProvisioner.afterItemChanged(businessId, item);
        Map<String, Object> newState = itemSnapshot(item);
        publishItemEvent(businessId, item, actorUserId, AuditEventTypes.ITEM_UPDATED, compactDiff(oldState, newState));
        return toResponseWithVariants(businessId, item);
    }

    @Transactional
    public void deleteItem(String businessId, String itemId, boolean cascadeVariants) {
        deleteItem(businessId, itemId, cascadeVariants, null);
    }

    @Transactional
    public void deleteItem(String businessId, String itemId, boolean cascadeVariants, String actorUserId) {
        Item item = itemRepository.findByIdAndBusinessIdAndDeletedAtIsNull(itemId, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Item not found"));
        List<String> deletedItemIds = new ArrayList<>();
        if (cascadeVariants && item.getVariantOfItemId() == null) {
            List<Item> children = itemRepository.findByBusinessIdAndVariantOfItemIdAndDeletedAtIsNullOrderBySkuAsc(
                    businessId, item.getId());
            for (Item child : children) {
                softDeleteItem(child);
                removeFromStockTakeChecklist(businessId, child.getId());
                deletedItemIds.add(child.getId());
                publishItemEvent(businessId, child, actorUserId, AuditEventTypes.ITEM_DELETED, null);
            }
            itemRepository.saveAll(children);
        }
        softDeleteItem(item);
        itemRepository.save(item);
        removeFromStockTakeChecklist(businessId, item.getId());
        deletedItemIds.add(item.getId());
        // A store-room row mirrors its product; leaving it pointing at a tombstone makes
        // the row open a product that no longer exists. Movement history stays (the FK
        // nulls store_item_id rather than cascading).
        storeItemService.deleteLinkedToItems(businessId, deletedItemIds);
        publishItemEvent(businessId, item, actorUserId, AuditEventTypes.ITEM_DELETED, null);
    }

    /**
     * Soft-deletes every active item for a business (used by empty-shop catalog replace).
     * Emits one audit event for the batch rather than per-item noise.
     *
     * <p>Runs in {@link Propagation#REQUIRES_NEW} so a subsequent adopt (also
     * {@code REQUIRES_NEW} per line) can see vacated SKUs / soft-deleted rows.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public int softDeleteAllActiveItems(String businessId, String actorUserId) {
        List<Item> items = itemRepository.findByBusinessIdAndDeletedAtIsNull(businessId);
        if (items.isEmpty()) {
            return 0;
        }
        java.time.Instant now = java.time.Instant.now();
        for (Item item : items) {
            item.setDeletedAt(now);
            item.setBarcode(null);
            item.setActive(false);
            // Vacate SKU so a later adopt can reuse the template SKU (unique index is business-wide).
            item.setSku("del-" + item.getId());
            item.setGlobalProductSourceId(null);
            removeFromStockTakeChecklist(businessId, item.getId());
        }
        itemRepository.saveAll(items);
        storeItemService.deleteLinkedToItems(
                businessId, items.stream().map(Item::getId).toList());
        AuditEventActorType actorType = actorUserId != null && !actorUserId.isBlank()
                ? AuditEventActorType.USER
                : AuditEventActorType.SYSTEM;
        auditEventPublisher.publish(auditEventBuilder.builder(
                        AuditEventCategory.PRODUCTS,
                        AuditEventTypes.ITEM_DELETED,
                        AuditEventSeverity.INFO)
                .businessId(businessId)
                .actor(actorUserId, actorType)
                .target("catalog", businessId)
                .targetLabel("Catalog replace — soft-deleted " + items.size() + " items")
                .source("web_admin")
                .reason("global_catalog_replace")
                .metadata(map("softDeletedCount", items.size()))
                .build());
        return items.size();
    }

    private void removeFromStockTakeChecklist(String businessId, String itemId) {
        stockTakeChecklistItemRepository.deleteByBusinessIdAndItemId(businessId, itemId);
    }

    private void softDeleteItem(Item item) {
        item.setDeletedAt(java.time.Instant.now());
        item.setBarcode(null);
        item.setActive(false);
        // Vacate SKU — uq_items_business_sku is not filtered by deleted_at, so a later
        // import/create with the same SKU would otherwise conflict with the tombstone.
        vacateSkuOnSoftDelete(item);
    }

    private static void vacateSkuOnSoftDelete(Item item) {
        String sku = item.getSku();
        if (sku == null || sku.isBlank()) {
            return;
        }
        if (sku.startsWith("del-")) {
            return;
        }
        item.setSku("del-" + item.getId());
    }

    /**
     * Soft-deleted rows still occupy the business-wide SKU unique index. Before creating
     * an item with an explicit SKU, rename any tombstone that still holds it.
     */
    private void reclaimSkuFromSoftDeletedTombstone(String businessId, String sku) {
        if (sku == null || sku.isBlank()) {
            return;
        }
        itemRepository.findByBusinessIdAndSku(businessId, sku).ifPresent(existing -> {
            if (existing.getDeletedAt() == null) {
                return;
            }
            vacateSkuOnSoftDelete(existing);
            existing.setBarcode(null);
            itemRepository.saveAndFlush(existing);
        });
    }

    @Transactional
    public ItemResponse createVariant(String businessId, String parentId, CreateVariantRequest request) {
        return createVariant(businessId, parentId, request, null);
    }

    @Transactional
    public ItemResponse createVariant(String businessId, String parentId, CreateVariantRequest request, String actorUserId) {
        Item parent = itemRepository.findByIdAndBusinessIdAndDeletedAtIsNull(parentId, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Parent item not found"));
        if (parent.getVariantOfItemId() != null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Cannot create a variant of a variant");
        }
        String rawSku = request.sku() == null ? "" : request.sku().trim();
        String sku;
        if (rawSku.isEmpty()) {
            if (parent.getSku() != null && !parent.getSku().isBlank()) {
                sku = allocateVariantSku(businessId, parent.getSku(), request.variantName());
            } else {
                // Parent is a group/label — generate standalone SKU for variant
                String cid = blankToNull(parent.getCategoryId());
                String vBrand = firstNonBlank(request.brand(), parent.getBrand());
                String vSize = firstNonBlank(request.size(), request.variantName());
                if (vBrand != null && !vBrand.isBlank() && vSize != null && !vSize.isBlank()) {
                    sku = skuGenerationService.generateSku(businessId, cid, vBrand, vSize, null);
                } else {
                    sku = peekNextStructuredParentSku(businessId, cid);
                }
            }
        } else {
            sku = rawSku;
        }
        reclaimSkuFromSoftDeletedTombstone(businessId, sku);
        if (itemRepository.existsByBusinessIdAndSku(businessId, sku)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "SKU already in use");
        }
        String barcode = normalizeBarcode(request.barcode());
        assertBarcodeAvailable(businessId, barcode, null);

        Item child = new Item();
        child.setBusinessId(businessId);
        child.setSku(sku);
        child.setBarcode(barcode);
        child.setVariantOfItemId(parent.getId());
        child.setVariantName(request.variantName().trim());
        child.setDescription(firstNonBlank(request.description(), parent.getDescription()));
        child.setItemTypeId(parent.getItemTypeId());
        child.setCategoryId(resolveOptionalCategory(businessId, request.categoryId(), parent.getCategoryId()));
        child.setAisleId(resolveOptionalAisle(businessId, request.aisleId(), parent.getAisleId()));
        child.setUnitType(firstNonBlank(request.unitType(), parent.getUnitType()));
        boolean packageVariant = Boolean.TRUE.equals(request.packageVariant());
        child.setPackageVariant(packageVariant);
        child.setSellable(request.isSellable() != null ? request.isSellable() : true);
        if (packageVariant) {
            // Packs sell whole units from the parent pool — never by weight.
            child.setWeighed(false);
            if (request.packagingUnitQty() == null || request.packagingUnitQty().signum() <= 0) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "Base units per package must be a positive number"
                );
            }
            child.setPackagingUnitQty(request.packagingUnitQty());
            child.setPackagingUnitName(
                    firstNonBlank(request.packagingUnitName(), request.variantName().trim()));
            child.setStocked(false);
            child.setBundleQty(request.bundleQty() != null ? request.bundleQty() : 1);
            if (request.bundlePrice() != null) {
                child.setBundlePrice(sanitizeMoney14_2(request.bundlePrice()));
            }
            if (request.buyingPrice() != null) {
                child.setBuyingPrice(sanitizeMoney14_2(request.buyingPrice()));
            }
            if (request.bundleName() != null) {
                child.setBundleName(blankToNull(request.bundleName()));
            }
        } else {
            child.setWeighed(request.isWeighed() != null ? request.isWeighed() : parent.isWeighed());
            child.setStocked(request.isStocked() != null ? request.isStocked() : parent.isStocked());
            child.setPackagingUnitName(parent.getPackagingUnitName());
            child.setPackagingUnitQty(parent.getPackagingUnitQty());
            child.setBundleQty(parent.getBundleQty());
            child.setBundlePrice(parent.getBundlePrice());
            child.setBuyingPrice(sanitizeMoney14_2(
                    request.buyingPrice() != null ? request.buyingPrice() : parent.getBuyingPrice()));
            child.setBundleName(parent.getBundleName());
        }
        if (request.minStockLevel() != null) {
            child.setMinStockLevel(request.minStockLevel());
        }
        if (request.reorderLevel() != null) {
            child.setReorderLevel(request.reorderLevel());
        }
        if (request.reorderQty() != null) {
            child.setReorderQty(request.reorderQty());
        }
        child.setExpiresAfterDays(parent.getExpiresAfterDays());
        child.setHasExpiry(parent.isHasExpiry());
        child.setImageKey(firstNonBlank(request.imageKey(), parent.getImageKey()));
        child.setBrand(firstNonBlank(request.brand(), parent.getBrand()));
        child.setSize(firstNonBlank(request.size(), parent.getSize()));
        child.setWebPublished(true);
        syncVariantStoredDisplayName(child, parent.getName());
        ItemWeightValidation.validate(child);

        try {
            itemRepository.save(child);
        } catch (DataIntegrityViolationException ex) {
            throw translateDuplicateSku(ex);
        }
        supplierLinkProvisioner.afterItemChanged(businessId, child);
        publishItemEvent(businessId, child, actorUserId, AuditEventTypes.ITEM_CREATED, null);
        return toResponse(child, List.of(), null, null);
    }

    /**
     * Nest products under {@code parentId} as option variants.
     * Accepts standalones and variants already in another family (re-parent).
     * Preserves each child's id, SKU, stock batches, and sales history.
     */
    @Transactional
    public ItemResponse attachVariants(
            String businessId,
            String parentId,
            AttachVariantsRequest request,
            String actorUserId
    ) {
        Item parent = itemRepository.findByIdAndBusinessIdAndDeletedAtIsNull(parentId, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Parent item not found"));
        if (parent.getVariantOfItemId() != null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Cannot attach variants under a variant");
        }

        List<AttachVariantLineRequest> lines = request.items();
        if (lines == null || lines.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Select at least one product to attach");
        }

        LinkedHashSet<String> seenIds = new LinkedHashSet<>();
        for (AttachVariantLineRequest line : lines) {
            String itemId = line.itemId() == null ? "" : line.itemId().trim();
            if (itemId.isEmpty()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Each line needs an itemId");
            }
            if (!seenIds.add(itemId)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Duplicate item in attach list: " + itemId);
            }
            if (itemId.equals(parent.getId())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Cannot attach a product to itself");
            }
            String label = line.variantName() == null ? "" : line.variantName().trim();
            if (label.isEmpty()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Each option needs a label");
            }
        }

        for (AttachVariantLineRequest line : lines) {
            String itemId = line.itemId().trim();
            Item child = itemRepository.findByIdAndBusinessIdAndDeletedAtIsNull(itemId, businessId)
                    .orElseThrow(() -> new ResponseStatusException(
                            HttpStatus.NOT_FOUND, "Product not found: " + itemId));
            if (itemRepository.existsByBusinessIdAndVariantOfItemIdAndDeletedAtIsNull(businessId, child.getId())) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "Already a family parent: " + displayItemLabel(child)
                                + ". Pick products that are not families themselves.");
            }

            Map<String, Object> oldState = itemSnapshot(child);
            child.setVariantOfItemId(parent.getId());
            child.setVariantName(line.variantName().trim());
            syncVariantStoredDisplayName(child, parent.getName());
            // Keep department aligned with the family when attaching / moving.
            if (parent.getItemTypeId() != null && !parent.getItemTypeId().isBlank()) {
                child.setItemTypeId(parent.getItemTypeId());
            }
            applyAttachSellShape(child, line);
            itemRepository.save(child);
            supplierLinkProvisioner.afterItemChanged(businessId, child);
            publishItemEvent(
                    businessId,
                    child,
                    actorUserId,
                    AuditEventTypes.ITEM_UPDATED,
                    compactDiff(oldState, itemSnapshot(child)));
        }

        // Shared selling units (pack lines) deduct from the PARENT's pool, so the base
        // must stay/become a stock holder; pure option families keep the label row unstocked.
        boolean hasSharedUnits = lines.stream().anyMatch(l ->
                l.unitsPerPack() != null || Boolean.TRUE.equals(l.sellsAsPack()));

        boolean makeNonSellable = request.makeParentNonSellable() == null || Boolean.TRUE.equals(request.makeParentNonSellable());
        Map<String, Object> parentOld = itemSnapshot(parent);
        boolean wasSellable = parent.isSellable();
        boolean parentChanged = false;
        if (makeNonSellable && wasSellable) {
            parent.setSellable(false);
            parentChanged = true;
        }
        if (hasSharedUnits) {
            if (!parent.isStocked()) {
                parent.setStocked(true);
                parentChanged = true;
            }
        } else if (makeNonSellable && wasSellable && parent.isStocked()) {
            // Family label rows are not stock holders for option-variant catalogs.
            parent.setStocked(false);
            parentChanged = true;
        }
        if (parentChanged) {
            itemRepository.save(parent);
            publishItemEvent(
                    businessId,
                    parent,
                    actorUserId,
                    AuditEventTypes.ITEM_UPDATED,
                    compactDiff(parentOld, itemSnapshot(parent)));
        }

        notifyOnboardingCatalogChanged(businessId);
        return toResponseWithVariants(businessId, parent);
    }

    /** Regroup pack shape (PACKAGE_FLOW_GAPS G1): mirrors the UI's variantSellShape rules. */
    // Package-private for unit tests.
    static void applyAttachSellShape(Item child, AttachVariantLineRequest line) {
        BigDecimal units = line.unitsPerPack();
        boolean explicitPack = Boolean.TRUE.equals(line.sellsAsPack());
        if (units == null && !explicitPack) {
            return; // plain flavor option — keeps its own stock
        }
        BigDecimal qty = units == null || units.signum() <= 0 ? BigDecimal.ONE : units;
        child.setPackageVariant(explicitPack || qty.compareTo(BigDecimal.ONE) > 0);
        child.setPackagingUnitQty(qty);
        String unitName = line.packUnitName() != null && !line.packUnitName().isBlank()
                ? line.packUnitName().trim()
                : (line.variantName() == null ? null : line.variantName().trim());
        child.setPackagingUnitName(unitName);
        // Shared selling units never hold their own stock — the base pool does.
        child.setStocked(false);
        if (qty.compareTo(BigDecimal.ONE) > 0) {
            child.setWeighed(false);
        }
    }

    /**
     * Create a non-sellable family parent and attach existing standalones under it.
     * Child ids / SKUs / stock / history are preserved.
     */
    @Transactional
    public ItemResponse createGroupFromItems(
            String businessId,
            CreateGroupFromItemsRequest request,
            String actorUserId
    ) {
        String name = request.name() == null ? "" : request.name().trim();
        if (name.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Family name is required");
        }
        CreateItemRequest parentCreate = new CreateItemRequest(
                null,
                null,
                name,
                null,
                request.itemTypeId(),
                request.categoryId(),
                request.aisleId(),
                "each",
                false,
                false,
                false,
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
                null
        );
        ItemCreateResult created = createItem(businessId, parentCreate, null, actorUserId);
        String parentId = created.body().id();
        AttachVariantsRequest attach = new AttachVariantsRequest(request.items(), true);
        return attachVariants(businessId, parentId, attach, actorUserId);
    }

    private static String displayItemLabel(Item item) {
        String name = item.getName() == null ? "" : item.getName().trim();
        String sku = item.getSku() == null ? "" : item.getSku().trim();
        if (!name.isEmpty() && !sku.isEmpty()) {
            return name + " (" + sku + ")";
        }
        if (!name.isEmpty()) {
            return name;
        }
        return sku.isEmpty() ? item.getId() : sku;
    }

    @Transactional
    public ItemImageResponse registerItemImage(String businessId, String itemId, RegisterItemImageRequest request) {
        Item item = itemRepository.findByIdAndBusinessIdAndDeletedAtIsNull(itemId, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Item not found"));
        String legacyKey = blankToNull(request.s3Key());
        String pubId = blankToNull(request.cloudinaryPublicId());
        String secure = blankToNull(request.secureUrl());
        boolean cloudinaryMeta = pubId != null && secure != null;
        if (!cloudinaryMeta && legacyKey == null) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Provide s3Key (legacy storage) or both secureUrl and cloudinaryPublicId"
            );
        }
        if (cloudinaryMeta && legacyKey != null) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Use either legacy s3Key or Cloudinary fields, not both"
            );
        }
        int sortOrder = request.sortOrder() != null
                ? request.sortOrder()
                : itemImageRepository.maxSortOrderForItem(itemId) + 1;
        ItemImage img = new ItemImage();
        img.setItemId(itemId);
        img.setSortOrder(sortOrder);
        img.setWidth(request.width());
        img.setHeight(request.height());
        img.setContentType(blankToNull(request.contentType()));
        img.setAltText(blankToNull(request.altText()));
        if (cloudinaryMeta) {
            img.setProvider(ItemImageStorageProvider.CLOUDINARY);
            img.setCloudinaryPublicId(pubId);
            img.setSecureUrl(secure);
            img.setS3Key(pubId);
            img.setBytes(request.bytes());
            img.setFormat(blankToNull(request.format()));
            img.setAssetSignature(blankToNull(request.assetSignature()));
            img.setPredominantColorHex(normalizeHex(blankToNull(request.predominantColorHex())));
            img.setPhash(blankToNull(request.phash()));
        } else {
            img.setProvider(ItemImageStorageProvider.LEGACY);
            img.setS3Key(legacyKey);
        }
        itemImageRepository.save(img);
        if (Boolean.TRUE.equals(request.primary())) {
            String cover = cloudinaryMeta ? secure : legacyKey;
            item.setImageKey(cover);
            itemRepository.save(item);
        }
        return toImageResponse(img);
    }

    @Transactional
    public ItemImageResponse uploadItemImageCloudinary(
            String businessId,
            String itemId,
            byte[] bytes,
            String originalFilename,
            String altText,
            boolean primary
    ) {
        if (!cloudinaryImageService.isConfigured()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Image storage not configured");
        }
        Item item = itemRepository.findByIdAndBusinessIdAndDeletedAtIsNull(itemId, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Item not found"));
        CloudinaryUploadResult r = cloudinaryImageService.uploadImage(bytes, originalFilename, businessId, itemId);
        int sortOrder = itemImageRepository.maxSortOrderForItem(itemId) + 1;
        ItemImage img = new ItemImage();
        img.setItemId(itemId);
        img.setProvider(ItemImageStorageProvider.CLOUDINARY);
        img.setCloudinaryPublicId(r.publicId());
        img.setSecureUrl(r.secureUrl());
        img.setS3Key(r.publicId());
        img.setWidth(r.width());
        img.setHeight(r.height());
        img.setBytes(r.bytes());
        img.setFormat(r.format());
        img.setContentType(r.contentType());
        img.setAssetSignature(r.versionSignature());
        img.setPredominantColorHex(normalizeHex(r.predominantColorHex()));
        img.setPhash(r.phash());
        img.setAltText(blankToNull(altText));
        img.setSortOrder(sortOrder);
        itemImageRepository.save(img);
        if (primary) {
            item.setImageKey(r.secureUrl());
            itemRepository.save(item);
        }
        return toImageResponse(img);
    }

    @Transactional
    public void deleteItemImage(String businessId, String itemId, String imageId) {
        Item item = itemRepository.findByIdAndBusinessIdAndDeletedAtIsNull(itemId, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Item not found"));
        ItemImage img = itemImageRepository.findByIdAndItemId(imageId, itemId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Image not found"));
        String matchUrl = img.getSecureUrl();
        String matchKey = img.getS3Key();
        if (ItemImageStorageProvider.CLOUDINARY.equals(img.getProvider())) {
            String pid = img.getCloudinaryPublicId();
            if (pid != null && !pid.isBlank() && cloudinaryImageService.isConfigured()) {
                try {
                    cloudinaryImageService.destroyImage(pid);
                } catch (Exception ex) {
                    log.warn("Cloudinary destroy failed for public_id={}: {}", pid, ex.toString());
                }
            }
        }
        itemImageRepository.delete(img);
        boolean matchesPrimary = item.getImageKey() != null
                && ((matchUrl != null && matchUrl.equals(item.getImageKey()))
                || (matchKey != null && matchKey.equals(item.getImageKey())));
        if (matchesPrimary) {
            item.setImageKey(null);
            itemRepository.save(item);
        }
    }

    /**
     * Performance harness for Slice 5 DoD (1k rows in one transaction).
     */
    @Transactional
    public void bulkCreateSimpleItemsForPerfTest(String businessId, String itemTypeId, int count) {
        itemTypeRepository.findByIdAndBusinessId(itemTypeId, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Item type not found"));
        List<Item> batch = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            Item it = new Item();
            it.setBusinessId(businessId);
            it.setSku("perf-" + i);
            it.setName("Perf Item " + i);
            it.setItemTypeId(itemTypeId);
            it.setUnitType("each");
            batch.add(it);
        }
        itemRepository.saveAll(batch);
    }

    @Transactional(readOnly = true)
    public String suggestNextSku(
            String businessId,
            String categoryIdRaw,
            String parentItemIdRaw,
            String variantNameRaw,
            String brand,
            String size
    ) {
        String pid = blankToNull(parentItemIdRaw);
        if (pid != null) {
            Item parent = itemRepository.findByIdAndBusinessIdAndDeletedAtIsNull(pid, businessId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Parent item not found"));
            if (parent.getVariantOfItemId() != null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "parentItemId must be a parent product");
            }
            if (parent.getSku() != null && !parent.getSku().isBlank()) {
                String variantSku = skuGenerationService.generateVariantSku(businessId, parent.getSku(), variantNameRaw);
                if (variantSku != null) {
                    return variantSku;
                }
                return firstAvailableVariantSku(businessId, parent.getSku(), variantNameRaw);
            }
            // Parent has no SKU (group/label) — generate standalone SKU for variant
            String cid = blankToNull(parent.getCategoryId());
            String vBrand = firstNonBlank(brand, parent.getBrand());
            String vSize = firstNonBlank(size, variantNameRaw);
            if (vBrand != null && !vBrand.isBlank() && vSize != null && !vSize.isBlank()) {
                String structured = skuGenerationService.generateSku(businessId, cid, vBrand, vSize, null);
                if (structured != null) {
                    return structured;
                }
            }
            return peekNextStructuredParentSku(businessId, cid);
        }
        String cid = blankToNull(categoryIdRaw);
        String structuredSku = skuGenerationService.generateSku(businessId, cid, brand, size, null);
        if (structuredSku != null) {
            return structuredSku;
        }
        return peekNextStructuredParentSku(businessId, cid);
    }

    private static final long STRUCTURED_SEQ_START = 10_001L;
    private static final int MAX_CATEGORY_PREFIX_CHARS = 6;
    private static final int MAX_VARIANT_SEGMENT_CHARS = 20;
    private static final int MAX_SKU_LEN = 191;
    private static final int MAX_VARIANT_SKU_TARGET = 180;

    private String peekNextStructuredParentSku(String businessId, String categoryId) {
        String prefix = categoryPrefixFromCategoryId(businessId, categoryId);
        return nextSequenceSkuForPrefix(businessId, prefix, false);
    }

    private String allocateStructuredParentSku(String businessId, String categoryId) {
        String prefix = categoryPrefixFromCategoryId(businessId, categoryId);
        return nextSequenceSkuForPrefix(businessId, prefix, true);
    }

    private String categoryPrefixFromCategoryId(String businessId, String categoryId) {
        if (categoryId == null || categoryId.isBlank()) {
            return "SKU";
        }
        return categoryRepository.findByIdAndBusinessId(categoryId, businessId)
                .map(c -> slugToCategoryPrefix(c.getSlug()))
                .orElse("SKU");
    }

    private static String slugToCategoryPrefix(String slug) {
        if (slug == null || slug.isBlank()) {
            return "SKU";
        }
        String u = slug.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", "");
        if (u.length() < 3) {
            u = ("CAT" + u).toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", "");
        }
        if (u.isEmpty()) {
            return "SKU";
        }
        return u.length() > MAX_CATEGORY_PREFIX_CHARS
                ? u.substring(0, MAX_CATEGORY_PREFIX_CHARS)
                : u;
    }

    private String nextSequenceSkuForPrefix(String businessId, String prefix, boolean claim) {
        String pfx = prefix.toUpperCase(Locale.ROOT) + "-";
        long max = 0;
        boolean any = false;
        // Include soft-deleted SKUs: uq_items_business_sku is not filtered by deleted_at.
        for (String sku : itemRepository.findSkusByBusinessIdAll(businessId)) {
            if (sku == null || sku.isBlank() || !sku.startsWith(pfx)) {
                continue;
            }
            String tail = sku.substring(pfx.length());
            if (!isAllAsciiDigits(tail)) {
                continue;
            }
            try {
                long v = Long.parseLong(tail);
                if (v > max) {
                    max = v;
                }
                any = true;
            } catch (NumberFormatException ignored) {
                // skip
            }
        }
        long candidate = any ? max + 1 : STRUCTURED_SEQ_START;
        if (candidate < STRUCTURED_SEQ_START) {
            candidate = STRUCTURED_SEQ_START;
        }
        if (!claim) {
            return pfx + candidate;
        }
        int guard = 0;
        while (itemRepository.existsByBusinessIdAndSku(businessId, pfx + candidate)) {
            candidate++;
            if (++guard > 10_000) {
                throw new ResponseStatusException(
                        HttpStatus.INTERNAL_SERVER_ERROR,
                        "Could not allocate a unique SKU for prefix " + prefix
                );
            }
        }
        return pfx + candidate;
    }

    private String firstAvailableVariantSku(String businessId, String parentSku, String variantNameRaw) {
        String segment = variantNameToSkuSegment(variantNameRaw);
        String base = buildVariantSkuBase(parentSku, segment);
        for (int i = 0; i < 5000; i++) {
            String candidate = i == 0 ? base : base + "-" + (i + 1);
            if (candidate.length() > MAX_SKU_LEN) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "Variant SKU would exceed max length; shorten the parent SKU or the option label."
                );
            }
            if (!itemRepository.existsByBusinessIdAndSku(businessId, candidate)) {
                return candidate;
            }
        }
        throw new ResponseStatusException(
                HttpStatus.INTERNAL_SERVER_ERROR,
                "Could not allocate a unique variant SKU"
        );
    }

    private String allocateVariantSku(String businessId, String parentSku, String variantName) {
        String structured = skuGenerationService.generateVariantSku(businessId, parentSku, variantName);
        if (structured != null) {
            return structured;
        }
        return firstAvailableVariantSku(businessId, parentSku, variantName);
    }

    private static String variantNameToSkuSegment(String variantName) {
        if (variantName == null || variantName.isBlank()) {
            return "OPT";
        }
        String s = variantName.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]+", "-");
        s = s.replaceAll("-+", "-");
        if (s.startsWith("-")) {
            s = s.substring(1);
        }
        if (s.endsWith("-")) {
            s = s.substring(0, s.length() - 1);
        }
        if (s.isBlank()) {
            return "OPT";
        }
        if (s.length() > MAX_VARIANT_SEGMENT_CHARS) {
            return s.substring(0, MAX_VARIANT_SEGMENT_CHARS);
        }
        return s;
    }

    private static String buildVariantSkuBase(String parentSku, String segment) {
        String ps = parentSku == null ? "" : parentSku.trim();
        if (ps.isEmpty()) {
            ps = "PARENT";
        }
        String sep = "-";
        String candidate = ps + sep + segment;
        if (candidate.length() <= MAX_VARIANT_SKU_TARGET) {
            return candidate;
        }
        int budget = MAX_VARIANT_SKU_TARGET - sep.length() - segment.length();
        if (budget < 4) {
            budget = 4;
        }
        String p = ps.length() <= budget ? ps : ps.substring(0, budget);
        return p + sep + segment;
    }

    private static boolean isAllAsciiDigits(String s) {
        if (s.isEmpty()) {
            return false;
        }
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        return true;
    }

    private Item newItemFromCreate(String businessId, CreateItemRequest request) {
        String itemTypeId = request.itemTypeId().trim();
        itemTypeRepository.findByIdAndBusinessId(itemTypeId, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Item type not found"));

        String categoryId = blankToNull(request.categoryId());
        if (categoryId != null) {
            categoryRepository.findByIdAndBusinessId(categoryId, businessId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Category not found"));
        }

        String rawSku = request.sku() == null ? "" : request.sku().trim();
        String sku;
        if (rawSku.isEmpty()) {
            String generated = skuGenerationService.generateSku(businessId, categoryId, request.brand(), request.size(), null);
            sku = generated != null ? generated : allocateStructuredParentSku(businessId, categoryId);
        } else {
            sku = rawSku;
        }
        reclaimSkuFromSoftDeletedTombstone(businessId, sku);
        if (itemRepository.existsByBusinessIdAndSku(businessId, sku)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "SKU already in use");
        }
        String barcode = normalizeBarcode(request.barcode());
        assertBarcodeAvailable(businessId, barcode, null);
        String pluCode = VariableWeightBarcodeService.normalizePluCode(request.pluCode());
        assertPluAvailable(businessId, pluCode, null);

        String aisleId = blankToNull(request.aisleId());
        if (aisleId != null) {
            aisleRepository.findByIdAndBusinessId(aisleId, businessId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Aisle not found"));
        }

        Item item = new Item();
        item.setBusinessId(businessId);
        item.setSku(sku);
        item.setBarcode(barcode);
        item.setPluCode(pluCode);
        item.setName(request.name().trim());
        item.setDescription(blankToNull(request.description()));
        item.setItemTypeId(itemTypeId);
        item.setCategoryId(categoryId);
        item.setAisleId(aisleId);
        item.setUnitType(request.unitType() != null && !request.unitType().isBlank()
                ? request.unitType().trim()
                : "each");
        item.setWeighed(Boolean.TRUE.equals(request.isWeighed()));
        item.setSellable(request.isSellable() == null || request.isSellable());
        item.setStocked(request.isStocked() == null || request.isStocked());
        item.setPackagingUnitName(blankToNull(request.packagingUnitName()));
        item.setPackagingUnitQty(request.packagingUnitQty());
        item.setBundleQty(request.bundleQty());
        item.setBundlePrice(sanitizeMoney14_2(request.bundlePrice()));
        item.setBuyingPrice(sanitizeMoney14_2(request.buyingPrice()));
        item.setBundleName(blankToNull(request.bundleName()));
        item.setMinStockLevel(request.minStockLevel());
        item.setReorderLevel(request.reorderLevel());
        item.setReorderQty(request.reorderQty());
        item.setExpiresAfterDays(request.expiresAfterDays());
        item.setHasExpiry(Boolean.TRUE.equals(request.hasExpiry()));
        item.setImageKey(blankToNull(request.imageKey()));
        item.setBrand(blankToNull(request.brand()));
        item.setSize(blankToNull(request.size()));
        item.setWebPublished(true);
        ItemWeightValidation.validate(item);
        return item;
    }

    private ItemResponse toResponseWithVariants(String businessId, Item item) {
        List<ItemSummaryResponse> variants = List.of();
        if (item.getVariantOfItemId() == null) {
            List<Item> variantRows = itemRepository.findByBusinessIdAndVariantOfItemIdAndDeletedAtIsNullOrderBySkuAsc(
                    businessId, item.getId());
            List<String> variantIds = variantRows.stream().map(Item::getId).toList();
            Map<String, String> vthumbs = firstGalleryImageUrlByItemId(variantIds);
            Map<String, BigDecimal> variantSelling = pricingService.getCurrentOpenSellingPricesForItems(
                    businessId, null, variantIds);
            List<Item> forCat = new ArrayList<>();
            forCat.add(item);
            forCat.addAll(variantRows);
            Map<String, String> catMap = categoryNamesById(forCat.stream().map(Item::getCategoryId).toList());
            variants = variantRows.stream()
                    .map(v -> toSummary(
                            v,
                            vthumbs,
                            categoryNameFor(catMap, v.getCategoryId()),
                            false,
                            null,
                            null,
                            item.getName(),
                            null,
                            variantSelling.get(v.getId())))
                    .toList();
        }
        return toResponse(item, variants, null, null);
    }

    /**
     * Resolve display thumbnail URLs for the given item IDs. Returns a map
     * keyed by item id; items without a thumbnail are simply omitted. Used by
     * downstream features (e.g. the grocery counter's "Top sellers" panel)
     * that already know which items to load.
     */
    @Transactional(readOnly = true)
    public Map<String, String> resolveThumbnailUrls(String businessId, Collection<String> itemIds) {
        if (itemIds == null || itemIds.isEmpty() || businessId == null || businessId.isBlank()) {
            return Map.of();
        }
        Map<String, String> gallery = firstGalleryImageUrlByItemId(itemIds);
        List<Item> items = itemRepository.findAllById(itemIds);
        Map<String, String> out = new LinkedHashMap<>();
        for (Item item : items) {
            if (!businessId.equals(item.getBusinessId())) {
                continue;
            }
            String thumb = resolveListThumbnail(item, gallery);
            if (thumb != null && !thumb.isBlank()) {
                out.put(item.getId(), thumb);
            }
        }
        return out;
    }

    private Map<String, String> firstGalleryImageUrlByItemId(Collection<String> itemIds) {
        if (itemIds == null || itemIds.isEmpty()) {
            return Map.of();
        }
        Sort galleryOrder = Sort.by(Sort.Order.asc("itemId"), Sort.Order.asc("sortOrder"), Sort.Order.asc("id"));
        List<ItemImage> rows = itemImageRepository.findByItemIdIn(itemIds, galleryOrder);
        Map<String, String> out = new LinkedHashMap<>();
        for (ItemImage img : rows) {
            String url = resolveImageRowPublicUrl(img);
            if (url == null) {
                continue;
            }
            out.putIfAbsent(img.getItemId(), url);
        }
        return out;
    }

    private static String resolveImageRowPublicUrl(ItemImage img) {
        String secure = img.getSecureUrl();
        if (secure != null && !secure.isBlank()) {
            return secure.trim();
        }
        String key = img.getS3Key();
        if (key != null) {
            String k = key.trim();
            if (k.startsWith("http://") || k.startsWith("https://")) {
                return k;
            }
        }
        return null;
    }

    private static String resolveListThumbnail(Item i, Map<String, String> galleryFirstUrlByItemId) {
        String k = i.getImageKey();
        if (k != null && (k.startsWith("http://") || k.startsWith("https://"))) {
            return k.trim();
        }
        return galleryFirstUrlByItemId.get(i.getId());
    }

    private Map<String, String> categoryNamesById(Collection<String> categoryIds) {
        if (categoryIds == null || categoryIds.isEmpty()) {
            return Map.of();
        }
        List<String> distinct = categoryIds.stream()
                .filter(Objects::nonNull)
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .distinct()
                .toList();
        if (distinct.isEmpty()) {
            return Map.of();
        }
        Map<String, String> out = new LinkedHashMap<>();
        categoryRepository.findAllById(distinct).forEach(c -> out.put(c.getId(), c.getName()));
        return out;
    }

    private static String categoryNameFor(Map<String, String> namesById, String categoryId) {
        if (categoryId == null || categoryId.isBlank()) {
            return null;
        }
        return namesById.get(categoryId);
    }

    private ItemSummaryResponse toSummary(
            Item i,
            Map<String, String> galleryFirstUrlByItemId,
            String categoryName,
            boolean groupLabelOnly,
            BigDecimal stockQty,
            BigDecimal baseStockQty,
            String parentName,
            Aisle aisle,
            BigDecimal sellingPrice
    ) {
        BigDecimal bundle = i.getBundlePrice();
        BigDecimal effectiveSell = sellingPrice != null && sellingPrice.signum() > 0
                ? sellingPrice
                : (bundle != null && bundle.signum() > 0 ? bundle : null);
        return new ItemSummaryResponse(
                i.getId(),
                i.getSku(),
                i.getBarcode(),
                ProductDisplayName.forVariant(i, parentName),
                i.getVariantName(),
                i.getCategoryId(),
                categoryName,
                i.getImageKey(),
                resolveListThumbnail(i, galleryFirstUrlByItemId),
                i.isActive(),
                i.isWebPublished(),
                i.getVariantOfItemId(),
                groupLabelOnly,
                i.isSellable(),
                stockQty,
                i.isPackageVariant(),
                packageVariantStockResolver.unitsPerPackage(i),
                baseStockQty,
                i.getBrand(),
                i.getSize(),
                bundle,
                i.getBuyingPrice(),
                effectiveSell,
                i.getItemTypeId(),
                aisle != null ? aisle.getId() : null,
                aisle != null ? aisle.getCode() : null,
                aisle != null ? aisle.getName() : null,
                i.isWeighed(),
                i.isClearance(),
                i.getUnitType(),
                blankToNull(parentName),
                blankToNull(i.getPackagingUnitName())
        );
    }

    private Map<String, String> parentNamesById(String businessId, Collection<String> parentIds) {
        if (parentIds == null || parentIds.isEmpty()) {
            return Map.of();
        }
        Map<String, String> out = new LinkedHashMap<>();
        for (Item parent : itemRepository.findByIdInAndBusinessIdAndDeletedAtIsNull(parentIds, businessId)) {
            out.put(parent.getId(), parent.getName() != null ? parent.getName() : "");
        }
        return out;
    }

    /**
     * Variant display names are always family + option (with duplicate-family
     * folding), matching PDF receipts and POS. Parent renames recompute every child.
     */
    private void propagateParentNameToVariants(
            String businessId,
            String parentId,
            String nextName
    ) {
        List<Item> variants = itemRepository.findByBusinessIdAndVariantOfItemIdAndDeletedAtIsNullOrderBySkuAsc(
                businessId, parentId);
        if (variants.isEmpty()) {
            return;
        }
        List<Item> toSave = new ArrayList<>();
        for (Item variant : variants) {
            String current = variant.getName();
            syncVariantStoredDisplayName(variant, nextName);
            if (!Objects.equals(current, variant.getName())) {
                toSave.add(variant);
            }
        }
        if (!toSave.isEmpty()) {
            itemRepository.saveAll(toSave);
        }
    }

    /** Persist the same title PDF receipts print: join(family, option), never duplicated. */
    private static void syncVariantStoredDisplayName(Item variant, String parentName) {
        if (variant.getVariantOfItemId() == null || variant.getVariantOfItemId().isBlank()) {
            return;
        }
        String composed = ProductDisplayName.forVariant(variant, parentName);
        if (!composed.isBlank()) {
            variant.setName(composed);
        }
    }

    private ItemResponse toResponse(
            Item i,
            List<ItemSummaryResponse> variants,
            BigDecimal stockQty,
            BigDecimal baseStockQty
    ) {
        String parentName = null;
        if (i.getVariantOfItemId() != null && !i.getVariantOfItemId().isBlank()
                && i.getBusinessId() != null) {
            parentName = parentNamesById(i.getBusinessId(), List.of(i.getVariantOfItemId()))
                    .get(i.getVariantOfItemId());
        }
        return new ItemResponse(
                i.getId(),
                i.getSku(),
                i.getBarcode(),
                i.getPluCode(),
                ProductDisplayName.forVariant(i, parentName),
                i.getDescription(),
                i.getVariantOfItemId(),
                i.getVariantName(),
                i.getCategoryId(),
                i.getAisleId(),
                i.getItemTypeId(),
                i.getUnitType(),
                i.isWeighed(),
                i.isClearance(),
                i.isSellable(),
                i.isStocked(),
                i.isPackageVariant(),
                i.getCurrentStock(),
                i.getPackagingUnitName(),
                i.getPackagingUnitQty(),
                i.getBundleQty(),
                i.getBundlePrice(),
                i.getBuyingPrice(),
                i.getBundleName(),
                i.getMinStockLevel(),
                i.getReorderLevel(),
                i.getReorderQty(),
                i.getExpiresAfterDays(),
                i.isHasExpiry(),
                i.getImageKey(),
                i.isActive(),
                i.isWebPublished(),
                i.getVersion(),
                loadImageResponses(i.getId()),
                variants,
                i.getBrand(),
                i.getSize(),
                stockQty,
                baseStockQty,
                loadPackOptionResponses(i.getId())
        );
    }

    private List<ItemPackOptionResponse> loadPackOptionResponses(String itemId) {
        return itemPackOptionRepository.findByItemIdAndActiveTrueOrderBySortOrderAscIdAsc(itemId).stream()
                .map(ItemPackOptionResponse::from)
                .toList();
    }

    private List<ItemImageResponse> loadImageResponses(String itemId) {
        return itemImageRepository.findByItemIdOrderBySortOrderAscIdAsc(itemId).stream()
                .map(this::toImageResponse)
                .toList();
    }

    private ItemImageResponse toImageResponse(ItemImage img) {
        return new ItemImageResponse(
                img.getId(),
                img.getS3Key(),
                img.getSecureUrl(),
                img.getCloudinaryPublicId(),
                img.getProvider(),
                img.getWidth(),
                img.getHeight(),
                img.getSortOrder(),
                img.getContentType(),
                img.getAltText(),
                img.getBytes(),
                img.getFormat(),
                img.getAssetSignature(),
                img.getPredominantColorHex(),
                img.getPhash(),
                img.getCreatedAt()
        );
    }

    private List<String> resolveCategorySubtreeIds(String businessId, String categoryId, boolean includeDescendants) {
        if (categoryRepository.findByIdAndBusinessId(categoryId, businessId).isEmpty()) {
            return List.of();
        }
        if (!includeDescendants) {
            return List.of(categoryId);
        }
        List<Category> all = categoryRepository.findByBusinessIdOrderByPositionAsc(businessId);
        Map<String, List<String>> childrenByParent = new LinkedHashMap<>();
        for (Category c : all) {
            String pk = c.getParentId() == null ? "" : c.getParentId();
            childrenByParent.computeIfAbsent(pk, k -> new ArrayList<>()).add(c.getId());
        }
        List<String> out = new ArrayList<>();
        ArrayDeque<String> dq = new ArrayDeque<>();
        dq.add(categoryId);
        while (!dq.isEmpty()) {
            String cur = dq.poll();
            out.add(cur);
            for (String child : childrenByParent.getOrDefault(cur, List.of())) {
                dq.add(child);
            }
        }
        return out;
    }

    private record CatalogListQueryContext(
            String q,
            String barcodeExact,
            boolean catUnset,
            Collection<String> categoryIds,
            boolean includeAllScopes,
            boolean parentsOnly,
            boolean variantsOnly,
            boolean skusOnly,
            boolean filterByCatalogRowTypes,
            boolean includeParentRows,
            boolean includeVariantRows,
            boolean includeStandaloneRows,
            String excludeLinkedSupplierId,
            String linkedSupplierId,
            boolean squashParentGroupsForSearch,
            boolean itemTypeUnset,
            String itemTypeId,
            boolean restrictByAllowedItemTypes,
            Collection<String> allowedItemTypeIds,
            boolean isWeighedUnset,
            boolean isWeighed,
            boolean aisleFilterUnset,
            boolean filterAisleUnset,
            String aisleId,
            Pageable pageable,
            boolean emptyResult
    ) {
    }

    private CatalogListQueryContext resolveCatalogListQuery(
            String businessId,
            String search,
            String barcodeExact,
            String categoryId,
            boolean includeCategoryDescendants,
            boolean noBarcode,
            boolean includeInactive,
            CatalogListScope catalogListScope,
            List<CatalogRowType> catalogRowTypes,
            String excludeLinkedSupplierId,
            String linkedSupplierId,
            String itemTypeId,
            Collection<String> allowedItemTypeIds,
            Boolean isWeighed,
            String aisleId,
            boolean aisleUnset,
            Pageable pageable
    ) {
        return resolveCatalogListQuery(
                businessId,
                search,
                barcodeExact,
                categoryId,
                includeCategoryDescendants,
                noBarcode,
                includeInactive,
                catalogListScope,
                catalogRowTypes,
                excludeLinkedSupplierId,
                linkedSupplierId,
                itemTypeId,
                allowedItemTypeIds,
                isWeighed,
                aisleId,
                aisleUnset,
                null,
                pageable);
    }

    private CatalogListQueryContext resolveCatalogListQuery(
            String businessId,
            String search,
            String barcodeExact,
            String categoryId,
            boolean includeCategoryDescendants,
            boolean noBarcode,
            boolean includeInactive,
            CatalogListScope catalogListScope,
            List<CatalogRowType> catalogRowTypes,
            String excludeLinkedSupplierId,
            String linkedSupplierId,
            String itemTypeId,
            Collection<String> allowedItemTypeIds,
            Boolean isWeighed,
            String aisleId,
            boolean aisleUnset,
            CatalogListSort listSort,
            Pageable pageable
    ) {
        String q = blankToNull(search);
        String bc = blankToNull(barcodeExact);
        String cat = blankToNull(categoryId);
        CatalogListScope scope = catalogListScope != null ? catalogListScope : CatalogListScope.ALL;
        boolean includeAllScopes = scope == CatalogListScope.ALL;
        boolean parentsOnly = scope == CatalogListScope.PARENTS_ONLY;
        boolean variantsOnly = scope == CatalogListScope.VARIANTS_ONLY;
        boolean skusOnly = scope == CatalogListScope.SKUS_ONLY;
        boolean filterByCatalogRowTypes = false;
        boolean includeParentRows = false;
        boolean includeVariantRows = false;
        boolean includeStandaloneRows = false;
        if (includeAllScopes && catalogRowTypes != null && !catalogRowTypes.isEmpty()) {
            Set<CatalogRowType> types = new HashSet<>(catalogRowTypes);
            if (types.size() < CatalogRowType.values().length) {
                filterByCatalogRowTypes = true;
                includeParentRows = types.contains(CatalogRowType.PARENT);
                includeVariantRows = types.contains(CatalogRowType.VARIANT);
                includeStandaloneRows = types.contains(CatalogRowType.STANDALONE);
            }
        }
        Sort defaultSort = Sort.by(
                Sort.Order.asc("name").ignoreCase(),
                Sort.Order.asc("sku").ignoreCase());
        Sort resolvedSort = listSort != null
                ? sortForCatalogList(listSort)
                : (pageable.getSort().isSorted() ? pageable.getSort() : defaultSort);
        Pageable pg = PageRequest.of(
                pageable.getPageNumber(),
                pageable.getPageSize(),
                resolvedSort);
        boolean catUnset = cat == null;
        Collection<String> categoryIds = List.of("");
        if (!catUnset) {
            categoryIds = resolveCategorySubtreeIds(businessId, cat, includeCategoryDescendants);
            if (categoryIds.isEmpty()) {
                return new CatalogListQueryContext(
                        q, bc, catUnset, categoryIds,
                        includeAllScopes, parentsOnly, variantsOnly, skusOnly,
                        filterByCatalogRowTypes, includeParentRows, includeVariantRows, includeStandaloneRows,
                        blankToNull(excludeLinkedSupplierId),
                        null,
                        includeAllScopes && q != null,
                        true, "", false, List.of(""),
                        isWeighed == null, isWeighed != null && isWeighed,
                        true, false, "", pg, true);
            }
        }
        boolean squashParentGroupsForSearch = includeAllScopes && q != null;
        String itemType = blankToNull(itemTypeId);
        boolean itemTypeUnset = itemType == null;
        boolean restrictByAllowedItemTypes = allowedItemTypeIds != null;
        String aisle = blankToNull(aisleId);
        boolean aisleFilterUnset = !aisleUnset && aisle == null;
        boolean filterAisleUnset = aisleUnset;
        String aisleFilterId = aisle != null ? aisle : "";
        if (restrictByAllowedItemTypes && allowedItemTypeIds.isEmpty()) {
            return new CatalogListQueryContext(
                    q, bc, catUnset, categoryIds,
                    includeAllScopes, parentsOnly, variantsOnly, skusOnly,
                    filterByCatalogRowTypes, includeParentRows, includeVariantRows, includeStandaloneRows,
                    blankToNull(excludeLinkedSupplierId),
                    blankToNull(linkedSupplierId),
                    squashParentGroupsForSearch,
                    itemTypeUnset, itemType != null ? itemType : "",
                    restrictByAllowedItemTypes,
                    List.of(""),
                    isWeighed == null, isWeighed != null && isWeighed,
                    aisleFilterUnset, filterAisleUnset, aisleFilterId, pg, true);
        }
        Collection<String> safeAllowedItemTypes = restrictByAllowedItemTypes
                ? allowedItemTypeIds
                : List.of("");
        return new CatalogListQueryContext(
                q, bc, catUnset, categoryIds,
                includeAllScopes, parentsOnly, variantsOnly, skusOnly,
                filterByCatalogRowTypes, includeParentRows, includeVariantRows, includeStandaloneRows,
                blankToNull(excludeLinkedSupplierId),
                blankToNull(linkedSupplierId),
                squashParentGroupsForSearch,
                itemTypeUnset, itemType != null ? itemType : "",
                restrictByAllowedItemTypes, safeAllowedItemTypes,
                isWeighed == null, isWeighed != null && isWeighed,
                aisleFilterUnset, filterAisleUnset, aisleFilterId, pg, false);
    }

    private static String blankToNull(String s) {
        if (s == null || s.isBlank()) {
            return null;
        }
        return s.trim();
    }

    private static BigDecimal resolvePoorMarginMaxPct(BigDecimal requested) {
        if (requested == null || requested.signum() <= 0) {
            return DEFAULT_POOR_MARGIN_MAX_PCT;
        }
        BigDecimal max = new BigDecimal("100");
        return requested.compareTo(max) > 0 ? max : requested;
    }

    /**
     * Maps {@link CatalogListSort} to a Spring Data {@link Sort}. Profit / margin
     * use unsafe JPQL expressions so ordering is done in SQL across the full page.
     * Expressions must use the {@code i} alias from {@code ItemRepository.search}.
     */
    static Sort sortForCatalogList(CatalogListSort listSort) {
        Sort byName = Sort.by(Sort.Order.asc("name").ignoreCase());
        return switch (listSort) {
            case NAME_ASC -> Sort.by(
                    Sort.Order.asc("name").ignoreCase(),
                    Sort.Order.asc("sku").ignoreCase());
            case NAME_DESC -> Sort.by(
                    Sort.Order.desc("name").ignoreCase(),
                    Sort.Order.asc("sku").ignoreCase());
            case SELL_ASC -> Sort.by(Sort.Order.asc("bundlePrice")).and(byName);
            case SELL_DESC -> Sort.by(Sort.Order.desc("bundlePrice")).and(byName);
            case BUY_ASC -> Sort.by(Sort.Order.asc("buyingPrice")).and(byName);
            case BUY_DESC -> Sort.by(Sort.Order.desc("buyingPrice")).and(byName);
            case PROFIT_DESC -> JpaSort.unsafe(
                            Sort.Direction.DESC,
                            "(coalesce(i.bundlePrice, 0) - coalesce(i.buyingPrice, 0))")
                    .and(byName);
            case PROFIT_ASC -> JpaSort.unsafe(
                            Sort.Direction.ASC,
                            "(coalesce(i.bundlePrice, 0) - coalesce(i.buyingPrice, 0))")
                    .and(byName);
            case MARGIN_DESC -> JpaSort.unsafe(
                            Sort.Direction.DESC,
                            "(case when coalesce(i.buyingPrice, 0) <= 0 then null"
                                    + " else (coalesce(i.bundlePrice, 0) - i.buyingPrice)"
                                    + " / i.buyingPrice end)")
                    .and(byName);
            case MARGIN_ASC -> JpaSort.unsafe(
                            Sort.Direction.ASC,
                            "(case when coalesce(i.buyingPrice, 0) <= 0 then null"
                                    + " else (coalesce(i.bundlePrice, 0) - i.buyingPrice)"
                                    + " / i.buyingPrice end)")
                    .and(byName);
        };
    }

    /** Fits {@code items.buying_price} / {@code bundle_price} {@code DECIMAL(14,2)}. */
    private static BigDecimal sanitizeMoney14_2(BigDecimal v) {
        if (v == null) {
            return null;
        }
        BigDecimal x = v;
        if (x.signum() < 0) {
            return null;
        }
        BigDecimal max = new BigDecimal("999999999999.99");
        if (x.compareTo(max) > 0) {
            x = max;
        }
        return x.setScale(2, java.math.RoundingMode.HALF_UP);
    }

    /** Broad {@code LIKE} token for SQL candidate fetch (longest query token). */
    private static String dbSearchToken(String query) {
        if (query == null || CatalogSearchSupport.isBlankQuery(query)) {
            return query;
        }
        String token = CatalogSearchSupport.candidateToken(query);
        return token != null ? token : query;
    }

    private Page<Item> rankCatalogSearchPage(
            String businessId,
            Page<Item> candidates,
            String query,
            Pageable pageable,
            java.util.function.Function<String, Page<Item>> candidateFallback
    ) {
        List<Item> ranked = rankSearchHits(businessId, candidates.getContent(), query);
        if (ranked.isEmpty()) {
            LinkedHashSet<String> tried = new LinkedHashSet<>();
            String first = dbSearchToken(query);
            if (first != null) {
                tried.add(first);
            }
            for (String token : CatalogSearchSupport.dbCandidateTokens(query)) {
                if (!tried.add(token)) {
                    continue;
                }
                Page<Item> next = candidateFallback.apply(token);
                ranked = rankSearchHits(businessId, next.getContent(), query);
                if (!ranked.isEmpty()) {
                    break;
                }
            }
        }
        if (pageable.isUnpaged()) {
            return new PageImpl<>(ranked);
        }
        int from = (int) Math.min(pageable.getOffset(), ranked.size());
        int to = Math.min(from + pageable.getPageSize(), ranked.size());
        return new PageImpl<>(ranked.subList(from, to), pageable, ranked.size());
    }

    private List<Item> rankSearchHits(String businessId, List<Item> candidates, String query) {
        LinkedHashSet<String> parentIds = new LinkedHashSet<>();
        for (Item item : candidates) {
            String parentId = blankToNull(item.getVariantOfItemId());
            if (parentId != null) {
                parentIds.add(parentId);
            }
        }
        Map<String, String> parentNames = parentNamesById(businessId, parentIds);
        return CatalogSearchSupport.rankAndFilter(
                candidates,
                item -> {
                    String parentId = blankToNull(item.getVariantOfItemId());
                    String parentName = parentId != null ? parentNames.get(parentId) : null;
                    return CatalogSearchSupport.SearchableText.of(
                            item.getName(),
                            item.getVariantName(),
                            item.getSku(),
                            item.getBarcode(),
                            item.getDescription(),
                            item.getBrand(),
                            item.getSize(),
                            parentName);
                },
                query);
    }

    private static String firstNonBlank(String preferred, String fallback) {
        if (preferred != null && !preferred.isBlank()) {
            return preferred.trim();
        }
        return fallback;
    }

    private static String firstNonBlank(String preferred, String second, String fallback) {
        if (preferred != null && !preferred.isBlank()) {
            return preferred.trim();
        }
        if (second != null && !second.isBlank()) {
            return second.trim();
        }
        return fallback;
    }

    /**
     * Normalises a barcode for storage and lookup. Must match the frontend
     * {@code parseBarcode} logic so that a scanned code always hits the DB row.
     *
     * <ul>
     *   <li>Strips whitespace, hyphens, dots, and underscores.</li>
     *   <li>Returns {@code null} when the result is blank or shorter than 4 chars.</li>
     *   <li>Returns {@code null} when the result contains non-digit characters.</li>
     * </ul>
     */
    public static String normalizeBarcode(String barcode) {
        if (barcode == null || barcode.isBlank()) {
            return null;
        }
        String clean = barcode.trim().replaceAll("[\\s\\-._]", "");
        if (clean.length() < 4) {
            return null;
        }
        if (!clean.matches("\\d+")) {
            return null;
        }
        return clean;
    }

    private static String normalizeHex(String hex) {
        if (hex == null || hex.isBlank()) {
            return null;
        }
        String t = hex.trim();
        if (t.startsWith("#")) {
            return t.length() > 9 ? t.substring(0, 7) : t;
        }
        return "#" + t.replace("#", "");
    }

    private record StockAttentionSnapshot(
            long zeroStockCount,
            long lowStockCount,
            Set<String> zeroStockIds,
            Set<String> lowStockIds,
            Set<String> inStockIds
    ) {
        private static StockAttentionSnapshot empty() {
            return new StockAttentionSnapshot(0, 0, Set.of(), Set.of(), Set.of());
        }
    }

    private StockAttentionSnapshot computeStockAttention(
            String businessId,
            String branchIdForStock,
            CatalogListQueryContext ctx,
            boolean noBarcode,
            boolean filterNoPrice,
            boolean inactiveOnly
    ) {
        String stockBranch = blankToNull(branchIdForStock);
        if (stockBranch == null) {
            return StockAttentionSnapshot.empty();
        }
        branchRepository.findByIdAndBusinessIdAndDeletedAtIsNull(stockBranch, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Branch not found"));
        List<String> candidateIds = itemRepository.findCatalogStockAttentionItemIds(
                businessId,
                dbSearchToken(ctx.q()),
                ctx.barcodeExact(),
                ctx.catUnset(),
                ctx.categoryIds(),
                noBarcode,
                filterNoPrice,
                inactiveOnly,
                ctx.includeAllScopes(),
                ctx.parentsOnly(),
                ctx.variantsOnly(),
                ctx.skusOnly(),
                ctx.filterByCatalogRowTypes(),
                ctx.includeParentRows(),
                ctx.includeVariantRows(),
                ctx.includeStandaloneRows(),
                ctx.excludeLinkedSupplierId(),
                ctx.linkedSupplierId(),
                ctx.squashParentGroupsForSearch(),
                ctx.itemTypeUnset(),
                ctx.itemTypeId(),
                ctx.restrictByAllowedItemTypes(),
                ctx.allowedItemTypeIds(),
                ctx.aisleFilterUnset(),
                ctx.filterAisleUnset(),
                ctx.aisleId());
        if (candidateIds.isEmpty()) {
            return StockAttentionSnapshot.empty();
        }
        List<Item> candidates = itemRepository.findByIdInAndBusinessIdAndDeletedAtIsNull(candidateIds, businessId);
        if (candidates.isEmpty()) {
            return StockAttentionSnapshot.empty();
        }
        Set<String> poolIds = new HashSet<>();
        for (Item item : candidates) {
            poolIds.addAll(packageVariantStockResolver.branchStockPoolItemIds(businessId, item));
        }
        Map<String, BigDecimal> stockMap = new HashMap<>();
        if (!poolIds.isEmpty()) {
            for (Object[] row : inventoryBatchRepository.sumQuantityRemainingForItemsAtBranch(
                    businessId, stockBranch, "active", poolIds)) {
                stockMap.put((String) row[0], (BigDecimal) row[1]);
            }
        }
        Set<String> zeroStockIds = new HashSet<>();
        Set<String> lowStockIds = new HashSet<>();
        Set<String> inStockIds = new HashSet<>();
        for (Item item : candidates) {
            BigDecimal holderStock = packageVariantStockResolver.sumPoolStock(item, stockMap);
            BigDecimal displayStock = packageVariantStockResolver.displayStockQty(item, holderStock);
            if (displayStock.compareTo(BigDecimal.ZERO) <= 0) {
                zeroStockIds.add(item.getId());
            } else if (isCatalogLowStock(displayStock, item)) {
                lowStockIds.add(item.getId());
            } else {
                inStockIds.add(item.getId());
            }
        }
        return new StockAttentionSnapshot(
                zeroStockIds.size(),
                lowStockIds.size(),
                zeroStockIds,
                lowStockIds,
                inStockIds);
    }

    /**
     * Low-stock threshold aligned with the restock engine (Phase 4): low = on-hand ≤
     * reorder level, falling back to the min level like {@code RestockDigestService}.
     * Items with no threshold at all keep the legacy flat attention level so stores
     * that never set reorder levels don't lose the filter.
     */
    static BigDecimal lowStockThreshold(Item item) {
        if (item.getReorderLevel() != null) {
            return item.getReorderLevel();
        }
        if (item.getMinStockLevel() != null) {
            return item.getMinStockLevel();
        }
        return CATALOG_LOW_STOCK_THRESHOLD;
    }

    static boolean isCatalogLowStock(BigDecimal displayStock, Item item) {
        return displayStock != null && displayStock.compareTo(lowStockThreshold(item)) <= 0;
    }

    /**
     * Refuses a barcode another live item in the business already carries. Must run inside the transaction that
     * then writes the barcode: it first takes the business+barcode claim lock, so a concurrent writer of the same
     * code waits until this transaction ends, and then reads with a share lock so it sees the latest committed
     * items rather than an older REPEATABLE READ snapshot (ADR 0067).
     */
    private void assertBarcodeAvailable(String businessId, String barcode, String ignoreItemId) {
        if (barcode == null) {
            return;
        }
        itemBarcodeClaimRepository.claim(businessId, barcode, java.time.Instant.now());
        boolean takenByAnother = itemRepository.lockLiveByBusinessIdAndBarcode(businessId, barcode).stream()
                .anyMatch(other -> ignoreItemId == null || !other.getId().equals(ignoreItemId));
        if (takenByAnother) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Barcode already in use");
        }
    }

    private void assertPluAvailable(String businessId, String pluCode, String ignoreItemId) {
        if (pluCode == null) {
            return;
        }
        itemRepository.findByBusinessIdAndPluCodeAndDeletedAtIsNull(businessId, pluCode)
                .filter(other -> ignoreItemId == null || !other.getId().equals(ignoreItemId))
                .ifPresent(other -> {
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "PLU code already in use");
                });
    }

    private static ResponseStatusException translateDuplicateSku(DataIntegrityViolationException ex) {
        String m = String.valueOf(ex.getMostSpecificCause().getMessage()) + " " + ex.getMessage();
        if (m.contains("uq_items_business_sku") || m.toLowerCase().contains("business_sku")) {
            return new ResponseStatusException(HttpStatus.CONFLICT, "SKU already in use");
        }
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, "Could not save item", ex);
    }

    private String resolveOptionalCategory(String businessId, String requestId, String inherited) {
        if (requestId == null) {
            return inherited;
        }
        String cid = blankToNull(requestId);
        if (cid == null) {
            return null;
        }
        categoryRepository.findByIdAndBusinessId(cid, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Category not found"));
        return cid;
    }

    private String resolveOptionalAisle(String businessId, String requestId, String inherited) {
        if (requestId == null) {
            return inherited;
        }
        String aid = blankToNull(requestId);
        if (aid == null) {
            return null;
        }
        aisleRepository.findByIdAndBusinessId(aid, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Aisle not found"));
        return aid;
    }

    private Map<String, Object> itemSnapshot(Item item) {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("sku", item.getSku());
        snapshot.put("barcode", item.getBarcode());
        snapshot.put("name", item.getName());
        snapshot.put("categoryId", item.getCategoryId());
        snapshot.put("aisleId", item.getAisleId());
        snapshot.put("itemTypeId", item.getItemTypeId());
        snapshot.put("unitType", item.getUnitType());
        snapshot.put("isWeighed", item.isWeighed());
        snapshot.put("isSellable", item.isSellable());
        snapshot.put("isStocked", item.isStocked());
        snapshot.put("isPackageVariant", item.isPackageVariant());
        snapshot.put("packagingUnitQty", item.getPackagingUnitQty());
        snapshot.put("bundleQty", item.getBundleQty());
        snapshot.put("bundlePrice", item.getBundlePrice());
        snapshot.put("buyingPrice", item.getBuyingPrice());
        snapshot.put("minStockLevel", item.getMinStockLevel());
        snapshot.put("reorderLevel", item.getReorderLevel());
        snapshot.put("reorderQty", item.getReorderQty());
        snapshot.put("expiresAfterDays", item.getExpiresAfterDays());
        snapshot.put("hasExpiry", item.isHasExpiry());
        snapshot.put("active", item.isActive());
        snapshot.put("webPublished", item.isWebPublished());
        snapshot.put("brand", item.getBrand());
        snapshot.put("size", item.getSize());
        snapshot.put("variantOfItemId", item.getVariantOfItemId());
        snapshot.put("variantName", item.getVariantName());
        return snapshot;
    }

    private Map<String, Object> compactDiff(Map<String, Object> oldState, Map<String, Object> newState) {
        Map<String, Object> diff = new LinkedHashMap<>();
        for (String key : oldState.keySet()) {
            Object oldVal = oldState.get(key);
            Object newVal = newState.get(key);
            if (!Objects.equals(oldVal, newVal)) {
                diff.put(key, map("old", oldVal, "new", newVal));
            }
        }
        return diff;
    }

    private static Map<String, Object> map(Object... entries) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < entries.length; i += 2) {
            map.put((String) entries[i], entries[i + 1]);
        }
        return map;
    }

    private void publishItemEvent(String businessId, Item item, String actorUserId, String eventType, Object diff) {
        AuditEventActorType actorType = actorUserId != null && !actorUserId.isBlank()
                ? AuditEventActorType.USER
                : AuditEventActorType.SYSTEM;
        auditEventPublisher.publish(auditEventBuilder.builder(AuditEventCategory.PRODUCTS, eventType, AuditEventSeverity.INFO)
                .businessId(businessId)
                .actor(actorUserId, actorType)
                .target("item", item.getId())
                .targetLabel(item.getSku() + " — " + item.getName())
                .source("web_admin")
                .metadata(map(
                        "sku", item.getSku(),
                        "name", item.getName(),
                        "barcode", item.getBarcode(),
                        "categoryId", item.getCategoryId(),
                        "active", item.isActive()
                ))
                .diff(diff)
                .build());
    }
}
