package zelisline.ub.sales.application;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import lombok.RequiredArgsConstructor;
import zelisline.ub.catalog.api.dto.CatalogListScope;
import zelisline.ub.catalog.api.dto.ItemSummaryResponse;
import zelisline.ub.catalog.application.ItemCatalogService;
import zelisline.ub.catalog.application.ProductDisplayName;
import zelisline.ub.catalog.domain.Item;
import zelisline.ub.catalog.repository.ItemRepository;
import zelisline.ub.sales.api.dto.PosTopProductResponse;
import zelisline.ub.sales.repository.SaleItemRepository;

@Service
@RequiredArgsConstructor
public class PosTopProductsService {

    private final SaleItemRepository saleItemRepository;
    private final ItemRepository itemRepository;
    private final ItemCatalogService itemCatalogService;

    /**
     * Top items sold at the given branch, ranked by units sold (sum of
     * quantities) across completed, non-voided sales.
     */
    @Transactional(readOnly = true)
    public List<PosTopProductResponse> topProductsForBranch(
            String businessId,
            String branchId,
            String itemTypeId,
            int limit
    ) {
        if (businessId == null || businessId.isBlank()
                || branchId == null || branchId.isBlank()) {
            return List.of();
        }
        int bounded = Math.max(1, Math.min(limit, 100));
        String scopedType = itemTypeId != null && !itemTypeId.isBlank() ? itemTypeId.trim() : null;
        // Over-fetch so skipping group-label parents still fills the shelf.
        List<Object[]> rows = saleItemRepository.topItemsByUnitsSold(
                businessId,
                branchId,
                scopedType,
                PageRequest.of(0, Math.min(bounded * 3, 300)));
        if (rows.isEmpty()) {
            // Fresh install (or a branch with no sales yet): fall back to the
            // sellable catalog so the till's main shelf isn't empty after a
            // connect/sync. Ranked by name — the moment sales land, the real
            // top-seller list takes over.
            return fallbackCatalog(businessId, branchId, scopedType, bounded);
        }
        List<String> itemIds = new ArrayList<>(rows.size());
        for (Object[] row : rows) {
            itemIds.add((String) row[0]);
        }
        Map<String, Item> itemsById = new LinkedHashMap<>();
        for (Item item : itemRepository.findAllById(itemIds)) {
            if (businessId.equals(item.getBusinessId())) {
                itemsById.put(item.getId(), item);
            }
        }
        Set<String> groupParentIds = groupLabelParentIds(businessId, itemsById.values());
        Map<String, String> thumbs = itemCatalogService.resolveThumbnailUrls(businessId, itemIds);
        Set<String> parentIds = new HashSet<>();
        for (Item item : itemsById.values()) {
            String parentId = item.getVariantOfItemId();
            if (parentId != null && !parentId.isBlank()) {
                parentIds.add(parentId);
            }
        }
        Map<String, String> parentNameById = new LinkedHashMap<>();
        if (!parentIds.isEmpty()) {
            for (Item parent : itemRepository.findByIdInAndBusinessIdAndDeletedAtIsNull(parentIds, businessId)) {
                parentNameById.put(parent.getId(), parent.getName());
            }
        }

        List<PosTopProductResponse> out = new ArrayList<>(bounded);
        for (Object[] row : rows) {
            if (out.size() >= bounded) {
                break;
            }
            String itemId = (String) row[0];
            Item item = itemsById.get(itemId);
            if (item == null || groupParentIds.contains(itemId) || !item.isSellable()) {
                continue;
            }
            String parentName = item.getVariantOfItemId() != null
                    ? parentNameById.get(item.getVariantOfItemId())
                    : null;
            String name = ProductDisplayName.forVariant(item, parentName);
            if (name == null || name.isBlank()) {
                name = item.getName() != null ? item.getName() : itemId;
            }
            String sku = item.getSku();
            String thumb = thumbs.get(itemId);
            long saleCount = ((Number) row[1]).longValue();
            BigDecimal totalQty = row[2] instanceof BigDecimal bd
                    ? bd
                    : BigDecimal.valueOf(((Number) row[2]).doubleValue());
            Instant lastAt = (Instant) row[3];
            BigDecimal packUnits = item.getPackagingUnitQty();
            out.add(new PosTopProductResponse(
                    itemId,
                    name,
                    sku,
                    thumb,
                    saleCount,
                    totalQty,
                    lastAt,
                    blankToNull(item.getVariantName()),
                    blankToNull(item.getBrand()),
                    blankToNull(item.getSize()),
                    blankToNull(item.getVariantOfItemId()),
                    item.isPackageVariant() ? Boolean.TRUE : Boolean.FALSE,
                    packUnits,
                    item.isWeighed(),
                    blankToNull(item.getUnitType()),
                    blankToNull(parentName)
            ));
        }
        return out;
    }

    /** Root items that only group variant SKUs — not sellable POS tiles. */
    private Set<String> groupLabelParentIds(String businessId, Iterable<Item> items) {
        Set<String> rootIds = new HashSet<>();
        for (Item item : items) {
            if (item.getVariantOfItemId() == null) {
                rootIds.add(item.getId());
            }
        }
        if (rootIds.isEmpty()) {
            return Set.of();
        }
        return new HashSet<>(itemRepository.findParentIdsHavingVariants(businessId, rootIds));
    }

    /**
     * Sellable-catalog fill for the POS shelf when the branch has no sales yet.
     * Uses the same {@code SKUS_ONLY} scope as the cashier's product search so
     * group-label parents stay hidden.
     */
    private List<PosTopProductResponse> fallbackCatalog(
            String businessId,
            String branchId,
            String itemTypeId,
            int limit) {
        Page<ItemSummaryResponse> page = itemCatalogService.listItems(
                businessId,
                null,
                null,
                null,
                false,
                false,
                false,
                CatalogListScope.SKUS_ONLY,
                null,
                branchId,
                itemTypeId,
                PageRequest.of(0, limit));
        List<PosTopProductResponse> out = new ArrayList<>(limit);
        for (ItemSummaryResponse row : page.getContent()) {
            if (row.groupLabelOnly()) {
                continue; // defensive — SKUS_ONLY already excludes these
            }
            out.add(new PosTopProductResponse(
                    row.id(),
                    row.name(),
                    row.sku(),
                    row.thumbnailUrl(),
                    0L,
                    BigDecimal.ZERO,
                    null,
                    blankToNull(row.variantName()),
                    blankToNull(row.brand()),
                    blankToNull(row.size()),
                    blankToNull(row.variantOfItemId()),
                    row.packageVariant() ? Boolean.TRUE : Boolean.FALSE,
                    row.packageUnitsPerSale(),
                    row.isWeighed(),
                    blankToNull(row.unitType()),
                    blankToNull(row.parentName())
            ));
        }
        return out;
    }

    private static String blankToNull(String raw) {
        if (raw == null) {
            return null;
        }
        String t = raw.trim();
        return t.isEmpty() ? null : t;
    }
}
