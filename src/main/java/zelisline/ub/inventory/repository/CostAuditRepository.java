package zelisline.ub.inventory.repository;

import java.math.BigDecimal;
import java.util.List;

import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import zelisline.ub.catalog.domain.Item;

/**
 * Read-only detection query for the cost-audit tool: finds sellable items whose effective
 * cost is missing/zero, at or above the sell price (would sell at a loss), leaves a very
 * thin margin, or shows an exaggerated (high) margin — often an understated cost.
 *
 * <p>Effective cost = the catalog buying price — the latest supplier-linked buying price — falling
 * back to the weighted average of active on-hand batch unit costs. {@code batchWac} remains the
 * actual COGS reference. Effective sell price = open branch selling price → open business-wide
 * selling price → {@code items.bundle_price} (matches {@code PricingService#getCurrentOpenSellingPrice}).</p>
 */
public interface CostAuditRepository extends Repository<Item, String> {

    interface CostIssueRow {
        String getItemId();
        String getName();
        String getVariantName();
        String getSize();
        String getSku();
        String getUnitType();
        BigDecimal getCurrentStock();
        BigDecimal getBuyingPrice();
        BigDecimal getBundlePrice();
        BigDecimal getActiveQty();
        Long getActiveBatchCount();
        BigDecimal getBatchWac();
        BigDecimal getEffectiveCost();
        BigDecimal getSellPrice();
    }

    @Query(value = """
            select t.itemId            as itemId,
                   t.name              as name,
                   t.variantName       as variantName,
                   t.size              as size,
                   t.sku               as sku,
                   t.unitType          as unitType,
                   t.currentStock      as currentStock,
                   t.buyingPrice       as buyingPrice,
                   t.bundlePrice       as bundlePrice,
                   t.activeQty         as activeQty,
                   t.activeBatchCount  as activeBatchCount,
                   t.batchWac          as batchWac,
                   t.effectiveCost     as effectiveCost,
                   t.sellPrice         as sellPrice
              from (
                select
                    i.id            as itemId,
                    i.name          as name,
                    i.variant_name  as variantName,
                    i.size          as size,
                    i.sku           as sku,
                    i.unit_type     as unitType,
                    i.current_stock as currentStock,
                    i.buying_price  as buyingPrice,
                    i.bundle_price  as bundlePrice,
                    coalesce(agg.active_qty, 0)   as activeQty,
                    coalesce(agg.batch_count, 0)  as activeBatchCount,
                    agg.wac                        as batchWac,
                    case when i.buying_price is not null and i.buying_price > 0
                         then i.buying_price else agg.wac end as effectiveCost,
                    coalesce(
                      (select sp.price from selling_prices sp
                        where sp.business_id = i.business_id and sp.item_id = i.id
                          and :branchId is not null and sp.branch_id = :branchId
                          and sp.effective_to is null
                        order by sp.effective_from desc limit 1),
                      (select sp.price from selling_prices sp
                        where sp.business_id = i.business_id and sp.item_id = i.id
                          and sp.branch_id is null and sp.effective_to is null
                        order by sp.effective_from desc limit 1),
                      i.bundle_price
                    ) as sellPrice
                  from items i
                  left join (
                    select ib.item_id as item_id,
                           sum(ib.quantity_remaining) as active_qty,
                           sum(ib.quantity_remaining * ib.unit_cost)
                             / nullif(sum(ib.quantity_remaining), 0) as wac,
                           count(*) as batch_count
                      from inventory_batches ib
                     where ib.business_id = :businessId
                       and ib.status = 'active'
                       and ib.quantity_remaining > 0
                       and (:branchId is null or ib.branch_id = :branchId)
                     group by ib.item_id
                  ) agg on agg.item_id = i.id
                 where i.business_id = :businessId
                   and i.deleted_at is null
                   and i.active = true
                   and i.is_sellable = true
              ) t
             where (
                    -- Holding stock with no cost recorded (understates COGS).
                    (t.activeQty > 0 and (t.effectiveCost is null or t.effectiveCost <= 0))
                    -- Cost at or above the sell price (would sell at a loss).
                 or (t.sellPrice is not null and t.sellPrice > 0
                     and t.effectiveCost is not null and t.effectiveCost > 0
                     and t.effectiveCost >= t.sellPrice)
                    -- Thin margin.
                 or (t.sellPrice is not null and t.sellPrice > 0
                     and t.effectiveCost is not null and t.effectiveCost > 0
                     and (t.sellPrice - t.effectiveCost) < t.sellPrice * :thinFraction)
                    -- Exaggerated / high margin (often an understated cost).
                 or (t.sellPrice is not null and t.sellPrice > 0
                     and t.effectiveCost is not null and t.effectiveCost > 0
                     and (t.sellPrice - t.effectiveCost) > t.sellPrice * :highFraction)
               )
             order by
               case when t.activeQty > 0 and (t.effectiveCost is null or t.effectiveCost <= 0) then 0
                    when t.sellPrice is not null and t.sellPrice > 0
                         and t.effectiveCost is not null and t.effectiveCost > 0
                         and t.effectiveCost >= t.sellPrice then 1
                    when t.sellPrice is not null and t.sellPrice > 0
                         and t.effectiveCost is not null and t.effectiveCost > 0
                         and (t.sellPrice - t.effectiveCost) < t.sellPrice * :thinFraction then 2
                    else 3 end,
               t.activeQty desc,
               t.name asc
             limit :maxRows
            """, nativeQuery = true)
    List<CostIssueRow> findCostIssues(
            @Param("businessId") String businessId,
            @Param("branchId") String branchId,
            @Param("thinFraction") BigDecimal thinFraction,
            @Param("highFraction") BigDecimal highFraction,
            @Param("maxRows") int maxRows
    );
}
