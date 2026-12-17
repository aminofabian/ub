package zelisline.ub.inventory.application;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import lombok.RequiredArgsConstructor;
import zelisline.ub.audit.AuditEventTypes;
import zelisline.ub.audit.application.AuditEventBuilder;
import zelisline.ub.audit.application.AuditEventPublisher;
import zelisline.ub.audit.domain.AuditEventActorType;
import zelisline.ub.audit.domain.AuditEventCategory;
import zelisline.ub.audit.domain.AuditEventSeverity;
import zelisline.ub.catalog.application.ProductDisplayName;
import zelisline.ub.catalog.domain.Item;
import zelisline.ub.catalog.repository.ItemRepository;
import zelisline.ub.inventory.api.dto.AdjustItemCostRequest;
import zelisline.ub.inventory.api.dto.CostIssueRowResponse;
import zelisline.ub.inventory.api.dto.CostIssuesResponse;
import zelisline.ub.inventory.api.dto.StockCostSyncResponse;
import zelisline.ub.inventory.repository.CostAuditRepository;
import zelisline.ub.inventory.repository.CostAuditRepository.CostIssueRow;
import zelisline.ub.pricing.application.PricingService;
import zelisline.ub.purchasing.application.SupplyCostDefaultsService;
import zelisline.ub.purchasing.domain.InventoryBatch;
import zelisline.ub.purchasing.repository.InventoryBatchRepository;
import zelisline.ub.tenancy.repository.BranchRepository;

/**
 * Finds and corrects items with abnormal cost (missing/zero, at-or-above sell price, thin
 * margin, or exaggerated/high margin). Correcting an item rewrites active batch unit costs
 * (the COGS driver) and the item's reference {@code buying_price}, and can optionally set the
 * selling price — all audited.
 */
@Service
@RequiredArgsConstructor
public class CostAuditService {

    private static final int MONEY_SCALE = 2;
    private static final int COST_SCALE = 4;
    private static final BigDecimal HUNDRED = new BigDecimal("100");
    private static final BigDecimal DEFAULT_THIN_MARGIN_PCT = new BigDecimal("5");
    private static final BigDecimal DEFAULT_HIGH_MARGIN_PCT = new BigDecimal("50");
    private static final int MAX_ROWS = 500;

    private final CostAuditRepository costAuditRepository;
    private final InventoryBatchRepository inventoryBatchRepository;
    private final ItemRepository itemRepository;
    private final PricingService pricingService;
    private final SupplyCostDefaultsService supplyCostDefaultsService;
    private final BranchRepository branchRepository;
    private final AuditEventPublisher auditEventPublisher;
    private final AuditEventBuilder auditEventBuilder;

    @Transactional(readOnly = true)
    public CostIssuesResponse listCostIssues(
            String businessId,
            String branchId,
            BigDecimal thinMarginPct,
            BigDecimal highMarginPct
    ) {
        String brId = blankToNull(branchId);
        if (brId != null) {
            requireBranch(businessId, brId);
        }
        BigDecimal thinPct = clampMarginPct(thinMarginPct, DEFAULT_THIN_MARGIN_PCT);
        BigDecimal highPct = clampMarginPct(highMarginPct, DEFAULT_HIGH_MARGIN_PCT);
        if (highPct.compareTo(thinPct) <= 0) {
            highPct = DEFAULT_HIGH_MARGIN_PCT;
            if (highPct.compareTo(thinPct) <= 0) {
                highPct = HUNDRED;
            }
        }
        BigDecimal thinFraction = thinPct.divide(HUNDRED, 6, RoundingMode.HALF_UP);
        BigDecimal highFraction = highPct.divide(HUNDRED, 6, RoundingMode.HALF_UP);

        List<CostIssueRow> rows = costAuditRepository.findCostIssues(
                businessId, brId, thinFraction, highFraction, MAX_ROWS);
        List<CostIssueRowResponse> items = new ArrayList<>(rows.size());
        int zeroCount = 0;
        int lossCount = 0;
        int thinCount = 0;
        int highCount = 0;
        for (CostIssueRow row : rows) {
            CostIssueRowResponse mapped = buildRow(
                    row.getItemId(),
                    ProductDisplayName.join(
                            row.getName(),
                            firstNonBlank(row.getVariantName(), row.getSize())),
                    row.getSku(),
                    row.getUnitType(),
                    row.getCurrentStock(),
                    row.getActiveQty(),
                    row.getActiveBatchCount() == null ? 0L : row.getActiveBatchCount(),
                    row.getBatchWac(),
                    row.getBuyingPrice(),
                    row.getEffectiveCost(),
                    row.getSellPrice(),
                    thinPct,
                    highPct
            );
            switch (mapped.primaryIssue()) {
                case "zero_cost" -> zeroCount++;
                case "sells_at_loss" -> lossCount++;
                case "thin_margin" -> thinCount++;
                case "high_margin" -> highCount++;
                default -> { /* no-op */ }
            }
            items.add(mapped);
        }
        return new CostIssuesResponse(
                brId, thinPct, highPct, items.size(), zeroCount, lossCount, thinCount, highCount, items);
    }

    @Transactional
    public CostIssueRowResponse adjustCost(
            String businessId,
            String itemId,
            AdjustItemCostRequest req,
            String actorUserId
    ) {
        Item item = itemRepository.findByIdAndBusinessIdAndDeletedAtIsNull(itemId, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Item not found"));

        BigDecimal newCost = req.unitCost();
        if (newCost == null || newCost.signum() <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unit cost must be greater than zero");
        }
        BigDecimal cost4 = newCost.setScale(COST_SCALE, RoundingMode.HALF_UP);
        BigDecimal cost2 = newCost.setScale(MONEY_SCALE, RoundingMode.HALF_UP);
        String brId = blankToNull(req.branchId());
        if (brId != null) {
            requireBranch(businessId, brId);
        }

        BigDecimal oldBuyingPrice = item.getBuyingPrice();

        // 1. Rewrite the corrected cost across active on-hand batches (drives future COGS).
        List<InventoryBatch> batches =
                inventoryBatchRepository.findActiveBatchesForCostRewrite(businessId, itemId, brId);
        BigDecimal activeQty = BigDecimal.ZERO;
        int batchesUpdated = 0;
        for (InventoryBatch batch : batches) {
            activeQty = activeQty.add(nz(batch.getQuantityRemaining()));
            if (batch.getUnitCost() == null || batch.getUnitCost().compareTo(cost4) != 0) {
                batch.setUnitCost(cost4);
                inventoryBatchRepository.save(batch);
                batchesUpdated++;
            }
        }

        // 2. Item reference cost.
        item.setBuyingPrice(cost2);

        // 3. Optional selling price (keeps bundle_price + open selling price aligned).
        BigDecimal oldSellPrice = null;
        BigDecimal newSellPrice = req.sellPrice();
        boolean sellChanged = false;
        if (newSellPrice != null && newSellPrice.signum() > 0) {
            oldSellPrice = pricingService.getCurrentOpenSellingPrice(businessId, itemId, null);
            BigDecimal sell2 = newSellPrice.setScale(MONEY_SCALE, RoundingMode.HALF_UP);
            item.setBundlePrice(sell2);
            itemRepository.save(item);
            pricingService.syncSellingPriceFromBundle(businessId, itemId, sell2, actorUserId);
            sellChanged = true;
        } else {
            itemRepository.save(item);
        }
        supplyCostDefaultsService.recordCatalogBuyingPrice(businessId, itemId, cost2);

        publishAdjustAudit(businessId, brId, item, actorUserId, oldBuyingPrice, cost2,
                batchesUpdated, batches.size(), oldSellPrice, sellChanged ? item.getBundlePrice() : null,
                req.reason());

        // 4. Recompute the row so the client can update/remove it in place.
        BigDecimal effectiveCost = batches.isEmpty() ? cost2 : cost4;
        BigDecimal batchWac = batches.isEmpty() ? null : cost4;
        BigDecimal resolvedSell = pricingService.getCurrentOpenSellingPrice(businessId, itemId, brId);
        return buildRow(
                item.getId(),
                ProductDisplayName.forItem(item),
                item.getSku(),
                item.getUnitType(),
                item.getCurrentStock(),
                activeQty,
                (long) batches.size(),
                batchWac,
                item.getBuyingPrice(),
                effectiveCost,
                resolvedSell,
                DEFAULT_THIN_MARGIN_PCT,
                DEFAULT_HIGH_MARGIN_PCT
        );
    }

    // ── Bulk stock-cost sync ────────────────────────────────────────────────

    /**
     * What a bulk "sync stock costs to buying price" would do. Writes nothing — the caller
     * confirms against these counts and the before/after extension value first.
     */
    @Transactional(readOnly = true)
    public StockCostSyncResponse previewStockCostSync(
            String businessId, List<String> itemIds, String branchId) {
        return planStockCostSync(businessId, itemIds, branchId).response();
    }

    /**
     * Set the unit cost of each selected item's active on-hand batches to that item's current
     * buying price. Only batches with quantity remaining are touched; the buying price itself is
     * already the reference and is left as is. Each affected item is audited.
     */
    @Transactional
    public StockCostSyncResponse syncStockCosts(
            String businessId, String actorUserId, List<String> itemIds, String branchId) {
        StockCostSyncPlan plan = planStockCostSync(businessId, itemIds, branchId);
        if (plan.changedByItem().isEmpty()) {
            return plan.response();
        }
        String brId = blankToNull(branchId);
        for (Item item : plan.items()) {
            Integer changed = plan.changedByItem().get(item.getId());
            if (changed == null) {
                continue;
            }
            List<InventoryBatch> batches = plan.batchesByItem().get(item.getId());
            BigDecimal newCost = item.getBuyingPrice().setScale(COST_SCALE, RoundingMode.HALF_UP);
            for (InventoryBatch batch : batches) {
                if (batch.getUnitCost() == null || batch.getUnitCost().compareTo(newCost) != 0) {
                    batch.setUnitCost(newCost);
                }
            }
            inventoryBatchRepository.saveAll(batches);
            publishAdjustAudit(
                    businessId, brId, item, actorUserId,
                    item.getBuyingPrice(), newCost, changed, batches.size(),
                    null, null, "Bulk stock cost sync to buying price");
        }
        return plan.response();
    }

    private StockCostSyncPlan planStockCostSync(
            String businessId, List<String> rawItemIds, String branchId) {
        String brId = blankToNull(branchId);
        if (brId != null) {
            requireBranch(businessId, brId);
        }
        List<String> ids = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        if (rawItemIds != null) {
            for (String raw : rawItemIds) {
                if (raw == null) {
                    continue;
                }
                String id = raw.trim();
                if (!id.isEmpty() && seen.add(id)) {
                    ids.add(id);
                }
            }
        }
        if (ids.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Select at least one item.");
        }
        if (ids.size() > MAX_ROWS) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Select at most " + MAX_ROWS + " items at a time.");
        }

        List<Item> items = itemRepository.findByIdInAndBusinessIdAndDeletedAtIsNull(ids, businessId);
        if (items.isEmpty()) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "None of the selected items are in this catalog.");
        }

        Map<String, List<InventoryBatch>> batchesByItem = new LinkedHashMap<>();
        for (InventoryBatch batch : inventoryBatchRepository.findActiveOnHandBatchesForCostSync(
                businessId, ids, brId)) {
            batchesByItem.computeIfAbsent(batch.getItemId(), key -> new ArrayList<>()).add(batch);
        }

        Map<String, Integer> changedByItem = new LinkedHashMap<>();
        BigDecimal valueBefore = BigDecimal.ZERO;
        BigDecimal valueAfter = BigDecimal.ZERO;
        int itemsRecosted = 0;
        int itemsAlreadyInSync = 0;
        int itemsWithoutBuyingPrice = 0;
        int itemsWithoutStock = 0;
        int batchesRecosted = 0;

        for (Item item : items) {
            List<InventoryBatch> batches = batchesByItem.getOrDefault(item.getId(), List.of());
            if (batches.isEmpty()) {
                itemsWithoutStock++;
                continue;
            }
            BigDecimal itemBefore = BigDecimal.ZERO;
            for (InventoryBatch batch : batches) {
                itemBefore = itemBefore.add(nz(batch.getQuantityRemaining()).multiply(nz(batch.getUnitCost())));
            }
            valueBefore = valueBefore.add(itemBefore);

            BigDecimal buying = item.getBuyingPrice();
            if (buying == null || buying.signum() <= 0) {
                itemsWithoutBuyingPrice++;
                valueAfter = valueAfter.add(itemBefore);
                continue;
            }

            BigDecimal newCost = buying.setScale(COST_SCALE, RoundingMode.HALF_UP);
            int changed = 0;
            for (InventoryBatch batch : batches) {
                BigDecimal qty = nz(batch.getQuantityRemaining());
                valueAfter = valueAfter.add(qty.multiply(newCost));
                if (nz(batch.getUnitCost()).compareTo(newCost) != 0) {
                    changed++;
                }
            }
            if (changed > 0) {
                itemsRecosted++;
                batchesRecosted += changed;
                changedByItem.put(item.getId(), changed);
            } else {
                itemsAlreadyInSync++;
            }
        }

        StockCostSyncResponse response = new StockCostSyncResponse(
                items.size(),
                ids.size() - items.size(),
                itemsRecosted,
                itemsAlreadyInSync,
                itemsWithoutBuyingPrice,
                itemsWithoutStock,
                batchesRecosted,
                valueBefore.setScale(MONEY_SCALE, RoundingMode.HALF_UP),
                valueAfter.setScale(MONEY_SCALE, RoundingMode.HALF_UP));
        return new StockCostSyncPlan(List.copyOf(items), batchesByItem, changedByItem, response);
    }

    private record StockCostSyncPlan(
            List<Item> items,
            Map<String, List<InventoryBatch>> batchesByItem,
            Map<String, Integer> changedByItem,
            StockCostSyncResponse response
    ) {
    }

    private CostIssueRowResponse buildRow(
            String itemId,
            String name,
            String sku,
            String unitType,
            BigDecimal currentStock,
            BigDecimal activeQty,
            long activeBatchCount,
            BigDecimal batchWac,
            BigDecimal buyingPrice,
            BigDecimal effectiveCost,
            BigDecimal sellPrice,
            BigDecimal thinMarginPct,
            BigDecimal highMarginPct
    ) {
        BigDecimal cost = effectiveCost;
        BigDecimal sell = sellPrice;
        boolean hasSell = sell != null && sell.signum() > 0;
        boolean zeroCost = cost == null || cost.signum() <= 0;
        boolean sellsAtLoss = !zeroCost && hasSell && cost.compareTo(sell) >= 0;

        BigDecimal marginPct = null;
        if (hasSell && cost != null) {
            marginPct = sell.subtract(cost)
                    .multiply(HUNDRED)
                    .divide(sell, MONEY_SCALE, RoundingMode.HALF_UP);
        }
        boolean thinMargin = !zeroCost
                && !sellsAtLoss
                && hasSell
                && cost.signum() > 0
                && marginPct != null
                && marginPct.compareTo(thinMarginPct) < 0;
        boolean highMargin = !zeroCost
                && !sellsAtLoss
                && !thinMargin
                && hasSell
                && cost.signum() > 0
                && marginPct != null
                && marginPct.compareTo(highMarginPct) > 0;

        String primaryIssue;
        if (zeroCost) {
            primaryIssue = "zero_cost";
        } else if (sellsAtLoss) {
            primaryIssue = "sells_at_loss";
        } else if (thinMargin) {
            primaryIssue = "thin_margin";
        } else if (highMargin) {
            primaryIssue = "high_margin";
        } else {
            primaryIssue = "ok";
        }
        String costSource = batchWac != null
                ? "batch"
                : (buyingPrice != null && buyingPrice.signum() > 0 ? "reference" : "none");

        return new CostIssueRowResponse(
                itemId,
                name,
                sku,
                unitType,
                scaleOrNull(currentStock, COST_SCALE),
                scaleOrNull(activeQty, COST_SCALE),
                activeBatchCount,
                scaleOrNull(effectiveCost, MONEY_SCALE),
                scaleOrNull(batchWac, COST_SCALE),
                scaleOrNull(buyingPrice, MONEY_SCALE),
                scaleOrNull(sellPrice, MONEY_SCALE),
                marginPct,
                costSource,
                primaryIssue,
                zeroCost,
                sellsAtLoss,
                thinMargin,
                highMargin
        );
    }

    private void publishAdjustAudit(
            String businessId,
            String branchId,
            Item item,
            String actorUserId,
            BigDecimal oldBuyingPrice,
            BigDecimal newCost,
            int batchesUpdated,
            int batchesConsidered,
            BigDecimal oldSellPrice,
            BigDecimal newSellPrice,
            String reason
    ) {
        Map<String, Object> oldState = new LinkedHashMap<>();
        oldState.put("buyingPrice", oldBuyingPrice == null ? null : oldBuyingPrice.toPlainString());
        if (oldSellPrice != null) {
            oldState.put("sellPrice", oldSellPrice.toPlainString());
        }

        Map<String, Object> newState = new LinkedHashMap<>();
        newState.put("unitCost", newCost.toPlainString());
        newState.put("batchesUpdated", batchesUpdated);
        newState.put("activeBatches", batchesConsidered);
        if (newSellPrice != null) {
            newState.put("sellPrice", newSellPrice.toPlainString());
        }
        if (branchId != null) {
            newState.put("branchId", branchId);
        }

        auditEventPublisher.publish(auditEventBuilder
                .builder(AuditEventCategory.INVENTORY, AuditEventTypes.ITEM_COST_ADJUSTED, AuditEventSeverity.INFO)
                .businessId(businessId)
                .branchId(branchId)
                .actor(actorUserId, actorUserId != null && !actorUserId.isBlank()
                        ? AuditEventActorType.USER
                        : AuditEventActorType.SYSTEM)
                .target("item", item.getId())
                .targetLabel(item.getName())
                .oldState(oldState)
                .newState(newState)
                .reason(reason)
                .source("cost_audit")
                .build());
    }

    private void requireBranch(String businessId, String branchId) {
        branchRepository.findByIdAndBusinessIdAndDeletedAtIsNull(branchId, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Branch not found"));
    }

    private static BigDecimal clampMarginPct(BigDecimal marginPct, BigDecimal defaultPct) {
        if (marginPct == null) {
            return defaultPct;
        }
        if (marginPct.signum() < 0) {
            return BigDecimal.ZERO;
        }
        if (marginPct.compareTo(HUNDRED) > 0) {
            return HUNDRED;
        }
        return marginPct;
    }

    private static String firstNonBlank(String a, String b) {
        if (a != null && !a.isBlank()) {
            return a.trim();
        }
        if (b != null && !b.isBlank()) {
            return b.trim();
        }
        return null;
    }

    private static BigDecimal scaleOrNull(BigDecimal value, int scale) {
        return value == null ? null : value.setScale(scale, RoundingMode.HALF_UP);
    }

    private static BigDecimal nz(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }

    private static String blankToNull(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.trim();
    }
}
