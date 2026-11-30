package zelisline.ub.sales.application;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import lombok.RequiredArgsConstructor;
import zelisline.ub.catalog.api.dto.ItemResponse;
import zelisline.ub.catalog.api.dto.PatchItemRequest;
import zelisline.ub.catalog.application.ItemCatalogService;
import zelisline.ub.catalog.application.ItemWeightValidation;
import zelisline.ub.catalog.application.PackageVariantStockResolver;
import zelisline.ub.catalog.domain.Item;
import zelisline.ub.catalog.repository.ItemRepository;
import zelisline.ub.identity.application.RequestPermissionService;
import zelisline.ub.sales.api.dto.PosSetItemWeighedRequest;
import zelisline.ub.tenancy.application.FeatureFlagService;

@Service
@RequiredArgsConstructor
public class PosSetItemWeighedService {

    private static final String CATALOG_WRITE = "catalog.items.write";

    private final FeatureFlagService featureFlagService;
    private final RequestPermissionService requestPermissionService;
    private final ItemCatalogService itemCatalogService;
    private final PackageVariantStockResolver packageVariantStockResolver;
    private final ItemRepository itemRepository;

    @Transactional
    public ItemResponse setWeighed(
            String businessId,
            String roleId,
            String actorUserId,
            String itemId,
            PosSetItemWeighedRequest req
    ) {
        boolean canWrite = roleId != null
                && requestPermissionService.hasPermission(roleId, CATALOG_WRITE);
        // Absent flag defaults ON so cashiers can mark kg sales; admin can set false to disable.
        Boolean weighedFlag = featureFlagService
                .allFlags(businessId)
                .get(FeatureFlagService.FLAG_POS_CASHIER_WEIGHED_TOGGLE);
        boolean flagOn = !Boolean.FALSE.equals(weighedFlag);
        if (!canWrite && !flagOn) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "Marking items as weighted from cashier is not enabled"
            );
        }

        String id = itemId == null ? "" : itemId.trim();
        if (id.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Item id is required");
        }

        boolean weighed = Boolean.TRUE.equals(req.weighed());
        if (weighed) {
            // A pack/shared-stock SKU must not be sold by weight: the sale path would
            // multiply the kg by unitsPerSale, booking a spurious loss.
            Item item = itemRepository.findByIdAndBusinessIdAndDeletedAtIsNull(id, businessId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Item not found"));
            if (ItemWeightValidation.isPackSellSku(item)
                    || packageVariantStockResolver.sharesParentStock(item)) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "This product sells as a pack. Mark the base product as weighed instead, or create a separate weighed SKU."
                );
            }
        }
        String currentUnit = weighed
                ? null
                : itemRepository.findByIdAndBusinessIdAndDeletedAtIsNull(id, businessId)
                        .map(Item::getUnitType)
                        .orElse(null);
        String nextUnit = unitAfterWeighedChange(weighed, currentUnit);

        return itemCatalogService.patchItem(
                businessId,
                id,
                new PatchItemRequest(
                        null, // expectedUpdatedAt
                        null, // sku
                        null, // barcode
                        null, // name
                        null, // description
                        null, // categoryId
                        null, // aisleId
                        null, // itemTypeId
                        nextUnit,
                        weighed,
                        null, // isClearance
                        null, // isSellable
                        null, // isStocked
                        null, // packageVariant
                        null, // packagingUnitName
                        null, // packagingUnitQty
                        null, // bundleQty
                        null, // bundlePrice
                        null, // buyingPrice
                        null, // bundleName
                        null, // minStockLevel
                        null, // reorderLevel
                        null, // reorderQty
                        null, // expiresAfterDays
                        null, // hasExpiry
                        null, // imageKey
                        null, // active
                        null, // webPublished
                        null, // brand
                        null, // size
                        null, // variantName
                        null // pluCode
                ),
                actorUserId
        );
    }

    /**
     * The unit to save with the weighed flag; null leaves the unit as it is.
     *
     * <p>Marking weighed sets kg (the sale API accepts weighed quantities in kg only).
     * Clearing it puts a kg unit back to each: marking is what set it to kg, and a product
     * left as "kg, not weighed" reads as sold by weight on screens that go by the unit. Any
     * other unit (a bottle, a pack) was the shop's own choice and is kept.
     */
    static String unitAfterWeighedChange(boolean weighed, String currentUnit) {
        if (weighed) {
            return "kg";
        }
        return currentUnit != null && "kg".equalsIgnoreCase(currentUnit.trim()) ? "each" : null;
    }
}
