package zelisline.ub.suppliers.api.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

public record SupplierItemLinkResponse(
        String id,
        String itemId,
        String itemName,
        String sku,
        String barcode,
        /** HTTPS URL for list / till thumbnails when the catalog item has an image. */
        String thumbnailUrl,
        BigDecimal currentStock,
        boolean primary,
        String supplierSku,
        BigDecimal defaultCostPrice,
        BigDecimal lastCostPrice,
        /** Catalog item buying price — used when link cost fields are unset. */
        BigDecimal catalogBuyingPrice,
        /** Catalog bundle/shelf price — draft retail when no open selling price is available. */
        BigDecimal catalogShelfPrice,
        BigDecimal packSize,
        String packUnit,
        boolean active,
        /** When set, this catalog row is a variant/pack of another product. */
        String variantOfItemId,
        /** Display name of the parent product when {@link #variantOfItemId} is set. */
        String parentItemName,
        /** Variant option label (e.g. Medium, Pink) when this row is a variant. */
        String variantName,
        boolean packageVariant,
        /** Base units in one of this SKU (30 for a tray, 1 for a single). Null when the item has no pack size. */
        BigDecimal packageUnitsPerSale,
        /** Catalog department (item type) of the linked item — used to scope clerks. */
        String itemTypeId,
        /** Merchandising category of the linked item. Null when the product has none. */
        String categoryId,
        long version,
        Instant createdAt,
        Instant updatedAt,
        /** Offered pack shapes for this link (item defaults merged with link offers). */
        List<ItemSupplierLinkResponse.ItemPackOfferPreview> packs
) {
}
