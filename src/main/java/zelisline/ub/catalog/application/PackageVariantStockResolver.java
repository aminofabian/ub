package zelisline.ub.catalog.application;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import lombok.RequiredArgsConstructor;
import zelisline.ub.catalog.domain.Item;
import zelisline.ub.catalog.repository.ItemRepository;

/**
 * Parent-child inventory for package / selling-unit variants.
 * <p>
 * The base (parent) product is the single source of truth for on-hand quantity.
 * Variant SKUs (single, tray, crate, …) sell in different units but always deduct
 * {@code soldQty × packagingUnitQty} from the parent's batches and {@code current_stock}.
 */
@Service
@RequiredArgsConstructor
public class PackageVariantStockResolver {

    private static final int QTY_SCALE = 4;

    private final ItemRepository itemRepository;

    public record StockPickResolution(
            String stockItemId,
            BigDecimal stockQuantity,
            boolean packageSale
    ) {
    }

    private static final int UNIT_COST_SCALE = 4;

    /**
     * Converts catalog-line unit cost to per-stock-unit cost after {@link #resolveInbound}
     * expands quantity into base units. Preserves extension value:
     * {@code catalogQty × catalogUnitCost ≈ stockQty × result}.
     * <p>
     * Example: receive 2 trays @ 300/tray with 30 units/tray → stock qty 60, unit cost 10.
     */
    public static BigDecimal toStockUnitCost(
            BigDecimal catalogQuantity,
            BigDecimal catalogUnitCost,
            StockPickResolution inbound
    ) {
        BigDecimal cost = catalogUnitCost == null ? BigDecimal.ZERO : catalogUnitCost;
        BigDecimal stockQty = inbound == null ? null : inbound.stockQuantity();
        if (stockQty == null || stockQty.signum() <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Stock quantity must be positive");
        }
        BigDecimal catalogQty = catalogQuantity == null ? BigDecimal.ZERO : catalogQuantity;
        if (catalogQty.compareTo(stockQty) == 0) {
            return cost.setScale(UNIT_COST_SCALE, RoundingMode.HALF_UP);
        }
        BigDecimal money = catalogQty.multiply(cost);
        return money.divide(stockQty, UNIT_COST_SCALE, RoundingMode.HALF_UP);
    }

    /** Catalog-line extension money (qty × unit cost at catalog units), money scale 2. */
    public static BigDecimal catalogExtensionMoney(BigDecimal catalogQuantity, BigDecimal catalogUnitCost) {
        BigDecimal qty = catalogQuantity == null ? BigDecimal.ZERO : catalogQuantity;
        BigDecimal cost = catalogUnitCost == null ? BigDecimal.ZERO : catalogUnitCost;
        return qty.multiply(cost).setScale(2, RoundingMode.HALF_UP);
    }

    public Item requireSellableItem(String businessId, String itemId) {
        Item item = itemRepository.findByIdAndBusinessIdAndDeletedAtIsNull(itemId, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Item not found: " + itemId));
        String violation = ItemSellability.sellabilityViolation(item);
        if (violation != null) {
            if (!item.isSellable() && blankToNull(item.getVariantOfItemId()) == null) {
                var children = itemRepository
                        .findByBusinessIdAndVariantOfItemIdAndDeletedAtIsNullOrderBySkuAsc(
                                businessId, item.getId());
                if (!children.isEmpty()) {
                    String options = children.stream()
                            .limit(6)
                            .map(child -> {
                                String name = blankToNull(child.getVariantName());
                                if (name == null) {
                                    name = blankToNull(child.getName());
                                }
                                return name != null ? name : child.getSku();
                            })
                            .filter(n -> n != null && !n.isBlank())
                            .reduce((a, b) -> a + ", " + b)
                            .orElse("its variants");
                    throw new ResponseStatusException(
                            HttpStatus.BAD_REQUEST,
                            ItemSellability.itemLabel(item)
                                    + " is a product group. Edit or sell one of its options instead: "
                                    + options);
                }
            }
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, violation);
        }
        return item;
    }

    /**
     * Resolves catalog line quantity to physical stock movement on the holder item (parent or self).
     */
    public StockPickResolution resolvePick(String businessId, String soldItemId, BigDecimal soldQuantity) {
        Item sold = requireSellableItem(businessId, soldItemId);
        BigDecimal qty = soldQuantity == null ? BigDecimal.ZERO : soldQuantity.setScale(QTY_SCALE, RoundingMode.HALF_UP);
        if (qty.signum() <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Quantity must be positive");
        }
        BigDecimal unitsPerSale = unitsPerSale(sold);
        if (unitsPerSale != null) {
            String parentId = blankToNull(sold.getVariantOfItemId());
            if (parentId == null) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "This sellable unit must be linked to a base product"
                );
            }
            Item parent = itemRepository.findByIdAndBusinessIdAndDeletedAtIsNull(parentId, businessId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Base product not found"));
            if (!parent.isStocked()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Base product is not stocked");
            }
            BigDecimal stockQty = qty.multiply(unitsPerSale).setScale(QTY_SCALE, RoundingMode.HALF_UP);
            return new StockPickResolution(parentId, stockQty, true);
        }
        if (!sold.isStocked()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Item is not stocked");
        }
        return new StockPickResolution(soldItemId, qty, false);
    }

    /**
     * Resolves quantity for admin stock set / stock-take write-downs.
     * Unlike {@link #resolvePick}, this allows non-sellable stocked bases (e.g. Eggs) whose
     * package options sell from the parent's on-hand.
     */
    public StockPickResolution resolveStockAdjustment(
            String businessId,
            String catalogItemId,
            BigDecimal catalogQuantity
    ) {
        Item catalog = itemRepository.findByIdAndBusinessIdAndDeletedAtIsNull(catalogItemId, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Item not found"));
        BigDecimal qty = catalogQuantity == null
                ? BigDecimal.ZERO
                : catalogQuantity.setScale(QTY_SCALE, RoundingMode.HALF_UP);
        if (qty.signum() <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Quantity must be positive");
        }

        // Package / selling-unit SKUs still convert into base units on the parent.
        BigDecimal units = unitsPerSale(catalog);
        if (units != null) {
            String parentId = blankToNull(catalog.getVariantOfItemId());
            if (parentId == null) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "This unit must be linked to a base product");
            }
            Item parent = itemRepository.findByIdAndBusinessIdAndDeletedAtIsNull(parentId, businessId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Base product not found"));
            if (!parent.isStocked()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Base product is not stocked");
            }
            return new StockPickResolution(
                    parentId,
                    qty.multiply(units).setScale(QTY_SCALE, RoundingMode.HALF_UP),
                    true);
        }

        if (catalog.isStocked()) {
            return new StockPickResolution(catalog.getId(), qty, false);
        }

        // Unstocked label-only group — point at options instead of a dead-end error.
        if (blankToNull(catalog.getVariantOfItemId()) == null) {
            var children = itemRepository
                    .findByBusinessIdAndVariantOfItemIdAndDeletedAtIsNullOrderBySkuAsc(
                            businessId, catalog.getId());
            if (!children.isEmpty()) {
                String options = children.stream()
                        .limit(6)
                        .map(child -> {
                            String name = blankToNull(child.getVariantName());
                            if (name == null) {
                                name = blankToNull(child.getName());
                            }
                            return name != null ? name : child.getSku();
                        })
                        .filter(n -> n != null && !n.isBlank())
                        .reduce((a, b) -> a + ", " + b)
                        .orElse("its variants");
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        ItemSellability.itemLabel(catalog)
                                + " is a product group with no base stock. Edit one of its options: "
                                + options);
            }
        }
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Item is not stocked");
    }

    /**
     * Converts inbound catalog quantity to holder stock (parent base units when applicable).
     * Does not require the catalog row to be sellable (e.g. opening balance on base product).
     */
    public StockPickResolution resolveInbound(String businessId, String catalogItemId, BigDecimal catalogQuantity) {
        Item catalog = itemRepository.findByIdAndBusinessIdAndDeletedAtIsNull(catalogItemId, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Item not found"));
        BigDecimal qty = catalogQuantity == null ? BigDecimal.ZERO : catalogQuantity.setScale(QTY_SCALE, RoundingMode.HALF_UP);
        if (qty.signum() <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Quantity must be positive");
        }
        BigDecimal units = unitsPerSale(catalog);
        if (units != null) {
            String parentId = blankToNull(catalog.getVariantOfItemId());
            if (parentId == null) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "This unit must be linked to a base product"
                );
            }
            Item parent = itemRepository.findByIdAndBusinessIdAndDeletedAtIsNull(parentId, businessId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Base product not found"));
            if (!parent.isStocked()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Base product is not stocked");
            }
            BigDecimal stockQty = qty.multiply(units).setScale(QTY_SCALE, RoundingMode.HALF_UP);
            return new StockPickResolution(parentId, stockQty, true);
        }
        if (!catalog.isStocked()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Item is not stocked");
        }
        return new StockPickResolution(catalog.getId(), qty, false);
    }

    /**
     * Base units deducted per one catalog unit sold (e.g. 30 eggs per tray, 1 egg per single).
     * Null when the SKU keeps its own stock.
     * <p>
     * A base product that sells a pack is one shelf (ADR 0054): every other option under it
     * takes one base unit per sale from that same pool, however the option was created.
     */
    public BigDecimal unitsPerSale(Item item) {
        return unitsPerSale(item, null);
    }

    /** {@code packFamily}: the answer for this item's parent when the caller already knows it. */
    private BigDecimal unitsPerSale(Item item, Boolean packFamily) {
        if (item.isPackageVariant()) {
            return positiveUnits(item.getPackagingUnitQty());
        }
        String parentId = blankToNull(item.getVariantOfItemId());
        if (parentId == null) {
            return null;
        }
        BigDecimal packaged = positiveUnits(item.getPackagingUnitQty());
        if (packaged != null && (!item.isStocked() || packaged.compareTo(BigDecimal.ONE) > 0)) {
            return packaged;
        }
        // Weighed options are never shared-stock SKUs (see ItemWeightValidation).
        if (item.isWeighed()) {
            return null;
        }
        boolean shelf = packFamily != null ? packFamily : isPackFamily(item.getBusinessId(), parentId);
        return shelf ? BigDecimal.ONE : null;
    }

    private boolean isPackFamily(String businessId, String parentId) {
        if (businessId == null || parentId == null) {
            return false;
        }
        return itemRepository.existsPackOnStockedParent(businessId, parentId);
    }

    /**
     * True when one of this SKU already holds several base units (a tray of 30 eggs).
     * {@link #resolveInbound} expands such a SKU into base units, so a buying pack on top of it
     * (2 trays as "packs of 30" = 60, then ×30 again) would book the stock twice over.
     * A one-unit Single is not one, even when stored as a package variant.
     */
    public boolean isMultiUnitPack(Item item) {
        BigDecimal units = item == null ? null : unitsPerSale(item);
        return units != null && units.compareTo(BigDecimal.ONE) > 0;
    }

    /**
     * Rejects a buying pack ({@code unitsPerPack > 1}) on a SKU that is itself a multi-unit pack.
     * The fix for the operator is to enter how many of that SKU arrived, or to buy the packs
     * against the base product instead.
     */
    public void rejectBuyingPackOnPackSku(Item item, BigDecimal unitsPerBuyingPack) {
        if (unitsPerBuyingPack == null || unitsPerBuyingPack.compareTo(BigDecimal.ONE) <= 0) {
            return;
        }
        if (!isMultiUnitPack(item)) {
            return;
        }
        throw new ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                ItemSellability.itemLabel(item) + " is already a pack of "
                        + unitsPerSale(item).stripTrailingZeros().toPlainString()
                        + ". Enter how many of it you received without a pack size,"
                        + " or receive the packs on its base product.");
    }

    /** True when this SKU sells from the parent's shared batch pool (package / bundle variants only). */
    public boolean sharesParentStock(Item item) {
        return unitsPerSale(item) != null && blankToNull(item.getVariantOfItemId()) != null;
    }

    /** Whether branch stock queries should aggregate a parent + package-variant pool. */
    public boolean usesSharedStockPool(Item item) {
        return sharesParentStock(item);
    }

    /** Item row that owns {@code inventory_batches} and {@code current_stock} for this catalog SKU. */
    public String stockHolderItemId(Item item) {
        if (sharesParentStock(item)) {
            return blankToNull(item.getVariantOfItemId());
        }
        return item.getId();
    }

    /**
     * Loaded holder item for ledger / transfer / purchase inbound. Catalog SKU may be a package variant.
     */
    public Item requireInventoryHolder(String businessId, String catalogItemId) {
        Item catalog = itemRepository.findByIdAndBusinessIdAndDeletedAtIsNull(catalogItemId, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Item not found"));
        String holderId = stockHolderItemId(catalog);
        Item holder = catalog;
        if (!holderId.equals(catalog.getId())) {
            holder = itemRepository.findByIdAndBusinessIdAndDeletedAtIsNull(holderId, businessId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Base product not found"));
        }
        if (!holder.isStocked()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Base product is not stocked");
        }
        return holder;
    }

    /**
     * For list/detail display when {@code branchId} stock is requested: package rows show
     * how many whole packages are available; base rows show raw units.
     */
    public BigDecimal displayStockQty(Item item, BigDecimal holderStock) {
        BigDecimal base = holderStock == null ? BigDecimal.ZERO : holderStock;
        BigDecimal units = unitsPerSale(item);
        if (units == null) {
            return base;
        }
        return base.divide(units, 0, RoundingMode.FLOOR);
    }

    public BigDecimal unitsPerPackage(Item item) {
        return unitsPerSale(item);
    }

    /**
     * Item ids whose active batches count toward on-hand for this catalog row.
     * <ul>
     *   <li>Normal variants / standalone products: only {@code catalogItem.id}</li>
     *   <li>Package / shared-stock selling units: parent + this SKU + other package variants on the same parent</li>
     *   <li>Parent product row: self + package-variant children (not independent option variants)</li>
     * </ul>
     */
    public Set<String> branchStockPoolItemIds(String businessId, Item catalogItem) {
        if (!usesSharedStockPool(catalogItem)) {
            String parentId = blankToNull(catalogItem.getVariantOfItemId());
            if (parentId == null) {
                Set<String> pool = new LinkedHashSet<>();
                pool.add(catalogItem.getId());
                List<Item> children = itemRepository.findByBusinessIdAndVariantOfItemIdAndDeletedAtIsNullOrderBySkuAsc(
                        businessId, catalogItem.getId());
                boolean packFamily = !children.isEmpty() && isPackFamily(businessId, catalogItem.getId());
                for (Item child : children) {
                    if (unitsPerSale(child, packFamily) != null) {
                        pool.add(child.getId());
                    }
                }
                return pool;
            }
            return Set.of(catalogItem.getId());
        }
        String parentId = blankToNull(catalogItem.getVariantOfItemId());
        Set<String> pool = new LinkedHashSet<>();
        pool.add(parentId);
        pool.add(catalogItem.getId());
        List<Item> siblings = itemRepository.findByBusinessIdAndVariantOfItemIdAndDeletedAtIsNullOrderBySkuAsc(
                businessId, parentId);
        boolean packFamily = isPackFamily(businessId, parentId);
        for (Item sibling : siblings) {
            if (unitsPerSale(sibling, packFamily) != null) {
                pool.add(sibling.getId());
            }
        }
        return pool;
    }

    /** Sum on-hand at a branch across the shared pool (batch totals keyed by item id). */
    public BigDecimal sumPoolStock(Item catalogItem, java.util.Map<String, BigDecimal> stockByItemId) {
        if (stockByItemId == null || stockByItemId.isEmpty()) {
            return BigDecimal.ZERO;
        }
        String businessId = catalogItem.getBusinessId();
        BigDecimal sum = BigDecimal.ZERO;
        for (String id : branchStockPoolItemIds(businessId, catalogItem)) {
            sum = sum.add(stockByItemId.getOrDefault(id, BigDecimal.ZERO));
        }
        return sum.setScale(QTY_SCALE, RoundingMode.HALF_UP);
    }

    private static BigDecimal positiveUnits(BigDecimal units) {
        if (units == null || units.signum() <= 0) {
            return null;
        }
        return units;
    }

    private static String blankToNull(String s) {
        if (s == null || s.isBlank()) {
            return null;
        }
        return s.trim();
    }
}
