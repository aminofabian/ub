package zelisline.ub.purchasing.application;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import lombok.RequiredArgsConstructor;
import zelisline.ub.catalog.repository.ItemRepository;
import zelisline.ub.pricing.PricingConstants;
import zelisline.ub.pricing.domain.BuyingPrice;
import zelisline.ub.pricing.repository.BuyingPriceRepository;
import zelisline.ub.suppliers.domain.SupplierProduct;
import zelisline.ub.suppliers.repository.SupplierProductRepository;

/**
 * Records a supplier's price for a product and keeps the derived "current cost" caches in step.
 *
 * <p>A supply receipt and any supplier-linked cost edit append a row to {@code buying_prices} with the
 * supplier on it. That history is the source of the item's current buying price: the latest inserted
 * row wins, regardless of a back-dated {@code effective_from}. The item's {@code buying_price} and the
 * supplier link's {@code default_cost_price} are copies written here so the product list, product detail
 * margin, restock view and the pricing suggestion all read the same value.
 *
 * <p>A zero or negative cost (free goods) is recorded as the last cost but never overwrites the defaults.
 */
@Service
@RequiredArgsConstructor
public class SupplyCostDefaultsService {

    /** {@code items.buying_price} is {@code decimal(14,2)}. */
    private static final int CATALOG_PRICE_SCALE = 2;
    private static final int COST_SCALE = 4;

    private final SupplierProductRepository supplierProductRepository;
    private final ItemRepository itemRepository;
    private final BuyingPriceRepository buyingPriceRepository;

    /**
     * @param unitCost what one catalog unit of {@code itemId} cost on this supply (a tray, not an egg). A zero or
     *                 negative cost (free goods) is recorded as the last cost but never overwrites the defaults.
     */
    @Transactional
    public void recordSupplyCost(String businessId, String supplierId, String itemId, BigDecimal unitCost) {
        boolean paid = unitCost != null && unitCost.signum() > 0;

        supplierProductRepository.findBySupplierIdAndItemId(supplierId, itemId)
                .filter(sp -> sp.getDeletedAt() == null && sp.isActive())
                .ifPresent(sp -> {
                    sp.setLastCostPrice(unitCost);
                    sp.setLastPurchaseAt(Instant.now());
                    if (paid) {
                        sp.setDefaultCostPrice(unitCost);
                    }
                    supplierProductRepository.save(sp);
                });

        if (!paid) {
            return;
        }
        BigDecimal catalogPrice = unitCost.setScale(CATALOG_PRICE_SCALE, RoundingMode.HALF_UP);
        if (catalogPrice.signum() <= 0) {
            return;
        }
        appendBuyingPriceHistory(
                businessId, itemId, supplierId, unitCost,
                PricingConstants.BUYING_SOURCE_SUPPLY_RECEIPT, "Supply receipt");
        itemRepository.findByIdAndBusinessIdAndDeletedAtIsNull(itemId, businessId).ifPresent(item -> {
            item.setBuyingPrice(catalogPrice);
            itemRepository.save(item);
        });
    }

    /**
     * A catalog-level buying-price edit. If the product has an active supplier link, the new cost is
     * recorded against its primary supplier (falling back to the first active link), so the cost still
     * has a supplier source and wins as the latest added price.
     */
    @Transactional
    public void recordCatalogBuyingPrice(String businessId, String itemId, BigDecimal unitCost) {
        if (unitCost == null || unitCost.signum() < 0) {
            return;
        }
        SupplierProduct link = activePrimaryLink(businessId, itemId);
        if (link != null) {
            BigDecimal cost4 = unitCost.setScale(COST_SCALE, RoundingMode.HALF_UP);
            link.setDefaultCostPrice(cost4);
            supplierProductRepository.save(link);
            appendBuyingPriceHistory(
                    businessId, itemId, link.getSupplierId(), cost4,
                    PricingConstants.BUYING_SOURCE_CATALOG_EDIT, "Catalog buying price edit");
        }
        setCatalogBuyingPrice(businessId, itemId, unitCost);
    }

    /**
     * A supplier link's default cost was edited directly. Record that price for that supplier and make
     * it the item's current buying price (the latest added price is the default).
     */
    @Transactional
    public void recordSupplierDefaultPrice(
            String businessId, String itemId, String supplierId, BigDecimal unitCost) {
        if (unitCost == null || unitCost.signum() < 0) {
            return;
        }
        SupplierProduct link = supplierProductRepository.findBySupplierIdAndItemId(supplierId, itemId)
                .orElse(null);
        if (link == null || link.getDeletedAt() != null) {
            return;
        }
        BigDecimal cost4 = unitCost.setScale(COST_SCALE, RoundingMode.HALF_UP);
        link.setDefaultCostPrice(cost4);
        supplierProductRepository.save(link);
        appendBuyingPriceHistory(
                businessId, itemId, supplierId, cost4,
                PricingConstants.BUYING_SOURCE_SUPPLIER_LINK, "Supplier default cost edited");
        setCatalogBuyingPrice(businessId, itemId, cost4);
    }

    /**
     * Keep the derived caches aligned after a price row was written elsewhere (the pricing API /
     * legacy buying-price import). Does not append another history row.
     */
    @Transactional
    public void applySupplierPriceCaches(
            String businessId, String itemId, String supplierId, BigDecimal unitCost) {
        if (unitCost == null) {
            return;
        }
        BigDecimal cost4 = unitCost.setScale(COST_SCALE, RoundingMode.HALF_UP);
        supplierProductRepository.findBySupplierIdAndItemId(supplierId, itemId)
                .filter(sp -> sp.getDeletedAt() == null && sp.isActive())
                .ifPresent(sp -> {
                    sp.setDefaultCostPrice(cost4);
                    supplierProductRepository.save(sp);
                });
        setCatalogBuyingPrice(businessId, itemId, cost4);
    }

    private SupplierProduct activePrimaryLink(String businessId, String itemId) {
        List<SupplierProduct> links = supplierProductRepository.listForItem(businessId, itemId);
        for (SupplierProduct link : links) {
            if (link.isActive() && link.getDeletedAt() == null) {
                return link;
            }
        }
        return null;
    }

    private void setCatalogBuyingPrice(String businessId, String itemId, BigDecimal unitCost) {
        BigDecimal catalogPrice = unitCost.setScale(CATALOG_PRICE_SCALE, RoundingMode.HALF_UP);
        if (catalogPrice.signum() <= 0) {
            return;
        }
        itemRepository.findByIdAndBusinessIdAndDeletedAtIsNull(itemId, businessId).ifPresent(item -> {
            if (item.getBuyingPrice() == null || item.getBuyingPrice().compareTo(catalogPrice) != 0) {
                item.setBuyingPrice(catalogPrice);
                itemRepository.save(item);
            }
        });
    }

    /**
     * Append the supplier price and close the previous open-ended row for that supplier. The newest
     * inserted row is the current price; effective dates are kept for history only.
     */
    private void appendBuyingPriceHistory(
            String businessId,
            String itemId,
            String supplierId,
            BigDecimal unitCost,
            String sourceType,
            String notes
    ) {
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        List<BuyingPrice> open = buyingPriceRepository.findOpenEnded(businessId, itemId, supplierId);
        for (BuyingPrice previous : open) {
            previous.setEffectiveTo(today);
            buyingPriceRepository.save(previous);
        }
        BuyingPrice row = new BuyingPrice();
        row.setBusinessId(businessId);
        row.setItemId(itemId);
        row.setSupplierId(supplierId);
        row.setUnitCost(unitCost.setScale(COST_SCALE, RoundingMode.HALF_UP));
        row.setEffectiveFrom(today);
        row.setSourceType(sourceType);
        row.setNotes(notes);
        buyingPriceRepository.save(row);
    }
}
