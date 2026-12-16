package zelisline.ub.catalog.api.dto;

import java.math.BigDecimal;

public record ItemSummaryResponse(
        String id,
        String sku,
        String barcode,
        String name,
        String variantName,
        String categoryId,
        String categoryName,
        String imageKey,
        /** HTTPS URL for list thumbnails; first gallery image when {@code imageKey} is not a URL. */
        String thumbnailUrl,
        boolean active,
        boolean webPublished,
        String variantOfItemId,
        /**
         * When true, this row is a non-sellable parent that only groups variant SKUs
         * (not a sellable or stock-holding line on its own).
         * Always false for variant rows, standalone products, and sellable/stocked bases
         * that have package or option children (e.g. Eggs).
         */
        boolean groupLabelOnly,
        /** False for family/group parents and any SKU with sellable turned off. */
        boolean isSellable,
        /**
         * On-hand quantity at the branch when {@code branchId} was passed to the list endpoint; otherwise null.
         * This is in-store / branch stock (active batch sum). Prefer over {@code Item#currentStock} for branch UIs.
         * For package variants this is available whole packages; see {@link #baseStockQty}.
         */
        BigDecimal stockQty,
        /** When true, this SKU sells as a package and stock is held on the parent item. */
        boolean packageVariant,
        /** Base units consumed per one package sold (e.g. 30 eggs per tray). */
        BigDecimal packageUnitsPerSale,
        /**
         * Parent/base on-hand in base units when {@code packageVariant} and branch stock was requested.
         */
        BigDecimal baseStockQty,
        String brand,
        String size,
        /** Catalog shelf / bundle price on the item record (POS may use branch selling price). */
        BigDecimal bundlePrice,
        /** Reference buying / cost price on the item record. */
        BigDecimal buyingPrice,
        /**
         * Effective shelf sell price for list UIs: open {@code SellingPrice} row when present,
         * otherwise {@link #bundlePrice}. Matches price-cleanup “selling set” semantics.
         */
        BigDecimal sellingPrice,
        /** Department / item type ID. */
        String itemTypeId,
        /** Optional shelf zone (aisle) ID. */
        String aisleId,
        /** Short shelf zone code for list badges. */
        String aisleCode,
        /** Shelf zone display name. */
        String aisleName,
        /** True when the item is sold by weight (kg, g, lb). */
        boolean isWeighed,
        /** True when below-cost sales are allowed (clearance / loss-leader). */
        boolean isClearance,
        /** Unit of measure: each, kg, g, lb, etc. */
        String unitType,
        /**
         * Current parent item name when this row is a variant ({@link #variantOfItemId} set).
         * Lets POS and list UIs show the live family title after a parent rename without
         * waiting for every child {@link #name} copy to be patched.
         */
        String parentName,
        /** Shelf word for one pack (carton, crate, tray). Null when this row is not named as a pack. */
        String packagingUnitName
) {
}
