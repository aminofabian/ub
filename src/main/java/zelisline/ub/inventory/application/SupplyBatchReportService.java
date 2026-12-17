package zelisline.ub.inventory.application;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Locale;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.persistence.Query;
import lombok.RequiredArgsConstructor;
import zelisline.ub.catalog.domain.Item;
import zelisline.ub.catalog.application.ProductDisplayName;
import zelisline.ub.catalog.repository.ItemRepository;
import zelisline.ub.inventory.InventoryConstants;
import zelisline.ub.inventory.api.dto.PatchSupplyBatchRequest;
import zelisline.ub.inventory.api.dto.PostSupplyBatchExpenseRequest;
import zelisline.ub.inventory.api.dto.SupplyBatchDetailResponse;
import zelisline.ub.inventory.api.dto.SupplyBatchExpenseResponse;
import zelisline.ub.inventory.api.dto.SupplyBatchItemSalesHistory;
import zelisline.ub.inventory.api.dto.SupplyBatchItemResponse;
import zelisline.ub.inventory.api.dto.SupplyBatchPageResponse;
import zelisline.ub.inventory.api.dto.SupplyBatchSaleLineResponse;
import zelisline.ub.inventory.api.dto.SupplyBatchSalesHistoryResponse;
import zelisline.ub.inventory.api.dto.SupplyBatchSummaryResponse;
import zelisline.ub.inventory.domain.SupplyBatch;
import zelisline.ub.inventory.domain.SupplyBatchExpense;
import zelisline.ub.inventory.repository.SupplyBatchExpenseRepository;
import zelisline.ub.inventory.repository.SupplyBatchRepository;
import zelisline.ub.purchasing.PurchasingConstants;
import zelisline.ub.purchasing.domain.InventoryBatch;
import zelisline.ub.purchasing.domain.StockMovement;
import zelisline.ub.purchasing.repository.InventoryBatchRepository;
import zelisline.ub.purchasing.repository.StockMovementRepository;
import zelisline.ub.pricing.application.PricingService;
import zelisline.ub.sales.SalesConstants;
import zelisline.ub.sales.domain.Sale;
import zelisline.ub.sales.domain.SaleItem;
import zelisline.ub.sales.repository.SaleRepository;
import zelisline.ub.sales.repository.SaleItemRepository;
import zelisline.ub.suppliers.domain.Supplier;
import zelisline.ub.suppliers.repository.SupplierRepository;

@Service
@RequiredArgsConstructor
public class SupplyBatchReportService {

    private static final BigDecimal ONE_HUNDRED = BigDecimal.valueOf(100);
    private static final int QTY_SCALE = 4;

    private final SupplyBatchRepository supplyBatchRepository;
    private final InventoryBatchRepository inventoryBatchRepository;
    private final StockMovementRepository stockMovementRepository;
    private final ItemRepository itemRepository;
    private final SupplierRepository supplierRepository;
    private final SaleItemRepository saleItemRepository;
    private final SaleRepository saleRepository;
    private final PricingService pricingService;
    private final SupplyBatchExpenseRepository supplyBatchExpenseRepository;

    @PersistenceContext
    private EntityManager entityManager;

    public List<SupplyBatchSummaryResponse> listSupplyBatches(
            String businessId,
            String branchId,
            String supplierId,
            String status
    ) {
        String effectiveStatus = (status != null && !status.isBlank()) ? status : null;
        List<SupplyBatch> batches = supplyBatchRepository.findByFilters(
                businessId, branchId, supplierId, effectiveStatus);
        return toSummaries(businessId, batches);
    }

    /**
     * One server-side page of supply-batch summaries.
     *
     * <p>The list used to return every batch and build each summary with its
     * own handful of queries. This returns a slice, and the summary fields for
     * that slice are loaded in bulk. Status counts cover the whole filter (but
     * not the status filter itself) so the filter chips stay meaningful
     * without loading every row.</p>
     */
    @Transactional(readOnly = true)
    public SupplyBatchPageResponse listSupplyBatchPage(
            String businessId,
            String branchId,
            String supplierId,
            String status,
            String search,
            int page,
            int size,
            String sortBy,
            String sortDir
    ) {
        String branch = blankToNull(branchId);
        String supplier = blankToNull(supplierId);
        String effectiveStatus = blankToNull(status);
        String query = blankToNull(search);
        int safePage = Math.max(page, 0);
        int safeSize = Math.min(Math.max(size, 1), MAX_PAGE_SIZE);
        boolean ascending = "asc".equalsIgnoreCase(sortDir);

        long total = countSupplyBatches(businessId, branch, supplier, effectiveStatus, query);
        List<String> ids = total == 0
                ? List.of()
                : findSupplyBatchIds(businessId, branch, supplier, effectiveStatus, query,
                        safePage, safeSize, sortBy, ascending);

        List<SupplyBatch> ordered = new ArrayList<>();
        if (!ids.isEmpty()) {
            Map<String, SupplyBatch> byId = new HashMap<>();
            for (SupplyBatch sb : supplyBatchRepository.findAllById(ids)) {
                byId.put(sb.getId(), sb);
            }
            for (String id : ids) {
                SupplyBatch sb = byId.get(id);
                if (sb != null) {
                    ordered.add(sb);
                }
            }
        }
        List<SupplyBatchSummaryResponse> content = toSummaries(businessId, ordered);

        int totalPages = total == 0 ? 0 : (int) ((total + safeSize - 1) / safeSize);
        boolean hasMore = (long) (safePage + 1) * safeSize < total;
        SupplyBatchPageResponse.StatusCounts statusCounts =
                countSupplyBatchesByStatus(businessId, branch, supplier, query);

        return new SupplyBatchPageResponse(
                content, total, safePage, safeSize, totalPages, hasMore, statusCounts);
    }

    private static final int MAX_PAGE_SIZE = 100;

    private static String blankToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static final String SUPPLY_BATCH_LIST_FROM = """
            FROM supply_batches sb
            LEFT JOIN suppliers sup ON sup.id = sb.supplier_id
                 AND sup.business_id = sb.business_id
                 AND sup.deleted_at IS NULL
            """;

    private String supplyBatchListWhere(
            String businessId,
            String branchId,
            String supplierId,
            String status,
            String search,
            Map<String, Object> params
    ) {
        StringBuilder where = new StringBuilder(" WHERE sb.business_id = :businessId ");
        params.put("businessId", businessId);
        if (branchId != null) {
            where.append(" AND sb.branch_id = :branchId ");
            params.put("branchId", branchId);
        }
        if (supplierId != null) {
            where.append(" AND sb.supplier_id = :supplierId ");
            params.put("supplierId", supplierId);
        }
        if (status != null) {
            where.append(" AND sb.status = :status ");
            params.put("status", status);
        }
        if (search != null) {
            where.append(" AND (LOWER(sb.batch_number) LIKE :search ")
                    .append(" OR LOWER(COALESCE(sb.batch_name, '')) LIKE :search ")
                    .append(" OR LOWER(COALESCE(sup.name, '')) LIKE :search) ");
            params.put("search", "%" + search.toLowerCase(Locale.ROOT) + "%");
        }
        return where.toString();
    }

    private static void bindParameters(Query query, Map<String, Object> params) {
        for (Map.Entry<String, Object> entry : params.entrySet()) {
            query.setParameter(entry.getKey(), entry.getValue());
        }
    }

    private long countSupplyBatches(
            String businessId,
            String branchId,
            String supplierId,
            String status,
            String search
    ) {
        Map<String, Object> params = new HashMap<>();
        String where = supplyBatchListWhere(businessId, branchId, supplierId, status, search, params);
        Query q = entityManager.createNativeQuery(
                "SELECT COUNT(*) " + SUPPLY_BATCH_LIST_FROM + where);
        bindParameters(q, params);
        return ((Number) q.getSingleResult()).longValue();
    }

    private List<String> findSupplyBatchIds(
            String businessId,
            String branchId,
            String supplierId,
            String status,
            String search,
            int page,
            int size,
            String sortBy,
            boolean ascending
    ) {
        Map<String, Object> params = new HashMap<>();
        String where = supplyBatchListWhere(businessId, branchId, supplierId, status, search, params);
        String order = sortExpression(sortBy)
                + (ascending ? " ASC" : " DESC")
                + ", sb.id ASC";
        Query q = entityManager.createNativeQuery(
                "SELECT sb.id " + SUPPLY_BATCH_LIST_FROM + where
                        + " ORDER BY " + order + " LIMIT :limit OFFSET :offset");
        bindParameters(q, params);
        q.setParameter("limit", size);
        q.setParameter("offset", (long) page * size);
        List<?> rows = q.getResultList();
        List<String> ids = new ArrayList<>(rows.size());
        for (Object row : rows) {
            ids.add(row.toString());
        }
        return ids;
    }

    private static String sortExpression(String sortBy) {
        String key = sortBy == null ? "" : sortBy;
        return switch (key) {
            case "batchNumber" -> "sb.batch_number";
            case "batchName" -> "LOWER(COALESCE(sb.batch_name, ''))";
            case "supplierName" -> "LOWER(COALESCE(sup.name, ''))";
            case "itemCount" -> "sb.item_count";
            case "soldPercentage" -> "(CASE WHEN COALESCE((SELECT SUM(ib.initial_quantity) FROM inventory_batches ib WHERE ib.supply_batch_id = sb.id AND ib.business_id = sb.business_id), 0) > 0 THEN ROUND(GREATEST(COALESCE((SELECT SUM(ib.initial_quantity) FROM inventory_batches ib WHERE ib.supply_batch_id = sb.id AND ib.business_id = sb.business_id), 0) - COALESCE((SELECT SUM(ib.quantity_remaining) FROM inventory_batches ib WHERE ib.supply_batch_id = sb.id AND ib.business_id = sb.business_id), 0), 0) * 100.0 / (SELECT SUM(ib.initial_quantity) FROM inventory_batches ib WHERE ib.supply_batch_id = sb.id AND ib.business_id = sb.business_id), 0) ELSE 0 END)";
            case "totalCost" -> "(SELECT COALESCE(SUM(ib.initial_quantity * ib.unit_cost), 0) FROM inventory_batches ib WHERE ib.supply_batch_id = sb.id AND ib.business_id = sb.business_id)";
            case "totalRevenue" -> "(SELECT COALESCE(SUM(si.line_total), 0) FROM sale_items si JOIN inventory_batches ib ON ib.id = si.batch_id WHERE ib.supply_batch_id = sb.id AND ib.business_id = sb.business_id)";
            case "totalAssociatedCosts" -> "(SELECT COALESCE(SUM(e.amount), 0) FROM supply_batch_expenses e WHERE e.supply_batch_id = sb.id AND e.business_id = sb.business_id)";
            case "totalRemainingQuantity" -> "sb.total_remaining_quantity";
            case "status" -> "sb.status";
            default -> "sb.received_at";
        };
    }

    private SupplyBatchPageResponse.StatusCounts countSupplyBatchesByStatus(
            String businessId,
            String branchId,
            String supplierId,
            String search
    ) {
        Map<String, Object> params = new HashMap<>();
        String where = supplyBatchListWhere(businessId, branchId, supplierId, null, search, params);
        Query q = entityManager.createNativeQuery(
                "SELECT sb.status, COUNT(*) " + SUPPLY_BATCH_LIST_FROM
                        + where + " GROUP BY sb.status");
        bindParameters(q, params);
        long total = 0;
        long active = 0;
        long soldout = 0;
        long closed = 0;
        for (Object row : q.getResultList()) {
            Object[] parts = (Object[]) row;
            String st = parts[0] == null ? "" : parts[0].toString().toLowerCase(Locale.ROOT);
            long count = ((Number) parts[1]).longValue();
            total += count;
            switch (st) {
                case "active" -> active += count;
                case "soldout", "sold_out", "sold out" -> soldout += count;
                case "closed" -> closed += count;
                default -> {
                }
            }
        }
        return new SupplyBatchPageResponse.StatusCounts(total, active, soldout, closed);
    }

    public SupplyBatchDetailResponse getSupplyBatchDetail(String businessId, String batchId) {
        SupplyBatch sb = supplyBatchRepository.findByIdAndBusinessId(batchId, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Supply batch not found"));

        List<InventoryBatch> lines = inventoryBatchRepository.findBySupplyBatchId(batchId);

        List<SupplyBatchItemResponse> items = lines.stream()
                .map(this::toItemResponse)
                .toList();

        String supplierName = resolveSupplierName(businessId, sb.getSupplierId());

        // ── Compute financials ──────────────────────────────────────
        BigDecimal totalCost = computeTotalCost(lines);
        BigDecimal totalRevenue = supplyBatchRepository.sumRevenueBySupplyBatchId(batchId, businessId);
        List<SupplyBatchExpense> expenses = supplyBatchExpenseRepository.findBySupplyBatchIdOrderByCreatedAtAsc(batchId);
        BigDecimal totalAssociatedCosts = expenses.stream()
                .map(SupplyBatchExpense::getAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        int soldPercentage = computeSoldPercentage(lines);

        List<SupplyBatchExpenseResponse> expenseResponses = expenses.stream()
                .map(e -> new SupplyBatchExpenseResponse(
                        e.getId(), e.getSupplyBatchId(), e.getCategory(),
                        e.getAmount(), e.getDescription(), e.getCreatedAt(), e.getCreatedBy()))
                .toList();

        return new SupplyBatchDetailResponse(
                sb.getId(),
                sb.getBatchNumber(),
                sb.getBatchName(),
                sb.getSupplierId(),
                supplierName,
                sb.getBranchId(),
                sb.getReceivedAt(),
                sb.getStatus(),
                sb.getSourceType(),
                sb.getItemCount(),
                sb.getTotalInitialQuantity(),
                sb.getTotalRemainingQuantity(),
                sb.getClosedAt(),
                sb.getClosedBy(),
                items,
                totalCost,
                totalRevenue,
                totalAssociatedCosts,
                soldPercentage,
                expenseResponses
        );
    }

    /**
     * The selling story behind each item line in a supply batch.
     *
     * <p>Only completed, non-voided sales count. Voided receipts are left out
     * of both the history and the per-line sold quantity, even though the
     * legacy batch summary still calls {@code calculateSold} without that
     * filter. Each line's history is oldest first so a client can read it as a
     * timeline.</p>
     */
    public SupplyBatchSalesHistoryResponse getSupplyBatchSalesHistory(
            String businessId,
            String batchId
    ) {
        SupplyBatch sb = supplyBatchRepository.findByIdAndBusinessId(batchId, businessId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Supply batch not found"));

        List<InventoryBatch> lines = inventoryBatchRepository.findBySupplyBatchId(batchId);
        List<String> inventoryBatchIds = lines.stream().map(InventoryBatch::getId).toList();
        List<SaleItem> batchSaleItems = inventoryBatchIds.isEmpty()
                ? List.of()
                : saleItemRepository.findByBatchIdIn(inventoryBatchIds);

        Set<String> saleIds = batchSaleItems.stream()
                .map(SaleItem::getSaleId)
                .collect(Collectors.toSet());
        Map<String, Sale> validSales = new HashMap<>();
        if (!saleIds.isEmpty()) {
            for (Sale sale : saleRepository.findAllById(saleIds)) {
                boolean belongsToTenant = businessId.equals(sale.getBusinessId());
                boolean isVoided = sale.getVoidedAt() != null
                        || SalesConstants.SALE_STATUS_VOIDED.equals(sale.getStatus());
                if (belongsToTenant && !isVoided) {
                    validSales.put(sale.getId(), sale);
                }
            }
        }

        Map<String, List<SaleItem>> validItemsByBatch = batchSaleItems.stream()
                .filter(item -> item.getBatchId() != null
                        && validSales.containsKey(item.getSaleId()))
                .collect(Collectors.groupingBy(SaleItem::getBatchId));

        Map<String, BigDecimal> currentSellingPrices =
                pricingService.getCurrentOpenSellingPricesForItems(
                        businessId,
                        sb.getBranchId(),
                        lines.stream()
                                .map(InventoryBatch::getItemId)
                                .filter(itemId -> itemId != null && !itemId.isBlank())
                                .toList()
                );

        List<SupplyBatchItemSalesHistory> items = lines.stream().map(line -> {
            SupplyBatchItemResponse item = toItemResponse(line);
            List<SaleItem> itemSales = validItemsByBatch
                    .getOrDefault(line.getId(), List.of())
                    .stream()
                    .sorted(Comparator
                            .comparing((SaleItem si) -> validSales.get(si.getSaleId()).getSoldAt())
                            .thenComparing(SaleItem::getSaleId)
                            .thenComparingInt(SaleItem::getLineIndex))
                    .toList();

            BigDecimal quantitySold = itemSales.stream()
                    .map(SaleItem::getQuantity)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            BigDecimal revenue = itemSales.stream()
                    .map(SaleItem::getLineTotal)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            BigDecimal costOfGoods = itemSales.stream()
                    .map(SaleItem::getCostTotal)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            BigDecimal grossProfit = itemSales.stream()
                    .map(SaleItem::getProfit)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            List<SupplyBatchSaleLineResponse> sales = itemSales.stream()
                    .map(si -> {
                        Sale sale = validSales.get(si.getSaleId());
                        return new SupplyBatchSaleLineResponse(
                                si.getId(),
                                si.getSaleId(),
                                sale.getReceiptNo(),
                                sale.getSoldAt(),
                                si.getQuantity(),
                                si.getUnitPrice(),
                                si.getLineTotal(),
                                sale.getStatus()
                        );
                    })
                    .toList();

            return new SupplyBatchItemSalesHistory(
                    item.inventoryBatchId(),
                    item.itemId(),
                    item.itemName(),
                    item.itemSku(),
                    item.parentName(),
                    item.variantName(),
                    item.batchNumber(),
                    item.initialQuantity(),
                    quantitySold,
                    item.quantityRemaining(),
                    item.quantityWasted(),
                    item.unitCost(),
                    item.expiryDate(),
                    item.status(),
                    currentSellingPrices.get(item.itemId()),
                    revenue,
                    costOfGoods,
                    grossProfit,
                    sales
            );
        }).toList();

        return new SupplyBatchSalesHistoryResponse(
                sb.getId(),
                sb.getBatchNumber(),
                items
        );
    }

    private List<SupplyBatchSummaryResponse> toSummaries(String businessId, List<SupplyBatch> batches) {
        if (batches.isEmpty()) {
            return List.of();
        }
        List<String> batchIds = batches.stream().map(SupplyBatch::getId).toList();

        Map<String, List<InventoryBatch>> linesByBatch = inventoryBatchRepository
                .findBySupplyBatchIdIn(batchIds).stream()
                .collect(Collectors.groupingBy(InventoryBatch::getSupplyBatchId));
        Map<String, BigDecimal> revenueByBatch = toAmountMap(
                supplyBatchRepository.sumRevenueBySupplyBatchIds(batchIds, businessId));
        Map<String, BigDecimal> costsByBatch = toAmountMap(
                supplyBatchExpenseRepository.sumBySupplyBatchIds(batchIds, businessId));
        Map<String, String> supplierNames = loadSupplierNames(businessId, batches);
        Map<String, String> itemNames = loadItemNames(linesByBatch);

        return batches.stream().map(sb -> {
            List<InventoryBatch> lines = linesByBatch.getOrDefault(sb.getId(), List.of());
            return new SupplyBatchSummaryResponse(
                    sb.getId(),
                    sb.getBatchNumber(),
                    sb.getBatchName(),
                    sb.getSupplierId(),
                    sb.getSupplierId() == null ? null : supplierNames.get(sb.getSupplierId()),
                    sb.getBranchId(),
                    sb.getReceivedAt(),
                    sb.getStatus(),
                    sb.getItemCount(),
                    resolveItemNames(lines, itemNames),
                    sb.getTotalInitialQuantity(),
                    sb.getTotalRemainingQuantity(),
                    sb.getClosedAt(),
                    sb.getClosedBy(),
                    computeTotalCost(lines),
                    revenueByBatch.getOrDefault(sb.getId(), BigDecimal.ZERO),
                    costsByBatch.getOrDefault(sb.getId(), BigDecimal.ZERO),
                    computeSoldPercentage(lines)
            );
        }).toList();
    }

    /** Names for the list preview — one batched query per page, capped per batch. */
    private static final int ITEM_NAME_PREVIEW_LIMIT = 5;

    private static List<String> previewItemIds(List<InventoryBatch> lines) {
        return lines.stream()
                .map(InventoryBatch::getItemId)
                .filter(id -> id != null && !id.isBlank())
                .distinct()
                .limit(ITEM_NAME_PREVIEW_LIMIT)
                .toList();
    }

    private Map<String, String> loadItemNames(Map<String, List<InventoryBatch>> linesByBatch) {
        Set<String> itemIds = linesByBatch.values().stream()
                .flatMap(lines -> previewItemIds(lines).stream())
                .collect(Collectors.toSet());
        if (itemIds.isEmpty()) {
            return Map.of();
        }
        return itemRepository.findAllById(itemIds).stream()
                .collect(Collectors.toMap(Item::getId, Item::getName, (a, b) -> a));
    }

    private List<String> resolveItemNames(List<InventoryBatch> lines, Map<String, String> namesById) {
        return previewItemIds(lines).stream()
                .map(id -> namesById.getOrDefault(id, "Unknown item"))
                .toList();
    }

    private Map<String, String> loadSupplierNames(String businessId, List<SupplyBatch> batches) {
        Set<String> supplierIds = batches.stream()
                .map(SupplyBatch::getSupplierId)
                .filter(id -> id != null && !id.isBlank())
                .collect(Collectors.toSet());
        if (supplierIds.isEmpty()) {
            return Map.of();
        }
        return supplierRepository.findAllById(supplierIds).stream()
                .filter(s -> businessId.equals(s.getBusinessId()) && s.getDeletedAt() == null)
                .collect(Collectors.toMap(Supplier::getId, Supplier::getName, (a, b) -> a));
    }

    private static Map<String, BigDecimal> toAmountMap(List<Object[]> rows) {
        Map<String, BigDecimal> amounts = new HashMap<>();
        for (Object[] row : rows) {
            if (row[0] == null) {
                continue;
            }
            Object value = row[1];
            BigDecimal amount = value == null
                    ? BigDecimal.ZERO
                    : value instanceof BigDecimal bd
                            ? bd
                            : new BigDecimal(value.toString());
            amounts.put(row[0].toString(), amount);
        }
        return amounts;
    }

    // ── Financial helpers ─────────────────────────────────────────

    private BigDecimal computeTotalCost(List<InventoryBatch> lines) {
        return lines.stream()
                .map(ib -> ib.getInitialQuantity().multiply(ib.getUnitCost()))
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .setScale(2, RoundingMode.HALF_UP);
    }

    private int computeSoldPercentage(List<InventoryBatch> lines) {
        BigDecimal totalInitial = lines.stream()
                .map(InventoryBatch::getInitialQuantity)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal totalRemaining = lines.stream()
                .map(InventoryBatch::getQuantityRemaining)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        if (totalInitial.signum() <= 0) return 0;
        BigDecimal sold = totalInitial.subtract(totalRemaining).max(BigDecimal.ZERO);
        return sold.multiply(ONE_HUNDRED)
                .divide(totalInitial, 0, RoundingMode.HALF_UP)
                .intValue();
    }

    private String resolveSupplierName(String businessId, String supplierId) {
        if (supplierId == null) {
            return null;
        }
        return supplierRepository.findByIdAndBusinessIdAndDeletedAtIsNull(supplierId, businessId)
                .map(Supplier::getName)
                .orElse(null);
    }

    private SupplyBatchItemResponse toItemResponse(InventoryBatch ib) {
        Item item = itemRepository.findByIdAndBusinessIdAndDeletedAtIsNull(ib.getItemId(), ib.getBusinessId())
                .orElse(null);
        String parentName = parentNameOf(item);
        String variantName = item != null ? item.getVariantName() : null;
        String itemName = null;
        if (item != null) {
            String composed = ProductDisplayName.forVariant(item, parentName);
            itemName = composed.isBlank() ? item.getName() : composed;
        }
        String itemSku = item != null ? item.getSku() : null;

        BigDecimal sold = calculateSold(ib.getId());
        BigDecimal wasted = calculateWasted(ib.getId());

        return new SupplyBatchItemResponse(
                ib.getId(),
                ib.getItemId(),
                itemName,
                itemSku,
                parentName,
                variantName,
                ib.getBatchNumber(),
                ib.getInitialQuantity(),
                ib.getQuantityRemaining(),
                sold,
                wasted,
                ib.getUnitCost(),
                ib.getExpiryDate() != null ? ib.getExpiryDate().toString() : null,
                ib.getStatus()
        );
    }

    private String parentNameOf(Item item) {
        if (item == null
                || item.getVariantOfItemId() == null
                || item.getVariantOfItemId().isBlank()
                || item.getBusinessId() == null) {
            return null;
        }
        return itemRepository.findByIdAndBusinessIdAndDeletedAtIsNull(
                        item.getVariantOfItemId(), item.getBusinessId())
                .map(Item::getName)
                .orElse(null);
    }

    private BigDecimal calculateSold(String inventoryBatchId) {
        List<SaleItem> saleItems = saleItemRepository.findByBatchId(inventoryBatchId);
        return saleItems.stream()
                .map(SaleItem::getQuantity)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private BigDecimal calculateWasted(String inventoryBatchId) {
        List<StockMovement> moves = stockMovementRepository.findByBatchIdAndMovementType(
                inventoryBatchId, PurchasingConstants.MOVEMENT_WASTAGE);
        List<StockMovement> clearanceMoves = stockMovementRepository.findByBatchIdAndMovementType(
                inventoryBatchId, InventoryConstants.MOVEMENT_BATCH_CLEARANCE);
        BigDecimal wasteTotal = moves.stream()
                .map(m -> m.getQuantityDelta().abs())
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal clearanceTotal = clearanceMoves.stream()
                .map(m -> m.getQuantityDelta().abs())
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        return wasteTotal.add(clearanceTotal);
    }

    @Transactional
    public SupplyBatchExpenseResponse addExpense(
            String businessId, String batchId,
            PostSupplyBatchExpenseRequest req, String userId
    ) {
        SupplyBatch sb = supplyBatchRepository.findByIdAndBusinessId(batchId, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Supply batch not found"));
        if (InventoryConstants.SUPPLY_BATCH_STATUS_CLOSED.equals(sb.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Cannot add expenses to a closed batch.");
        }
        SupplyBatchExpense e = new SupplyBatchExpense();
        e.setBusinessId(businessId);
        e.setSupplyBatchId(batchId);
        e.setCategory(req.category().trim().toLowerCase());
        e.setAmount(req.amount().setScale(2, RoundingMode.HALF_UP));
        e.setDescription(req.description() != null ? req.description().trim() : null);
        e.setCreatedBy(userId);
        supplyBatchExpenseRepository.save(e);
        return new SupplyBatchExpenseResponse(
                e.getId(), e.getSupplyBatchId(), e.getCategory(),
                e.getAmount(), e.getDescription(), e.getCreatedAt(), e.getCreatedBy()
        );
    }

    @Transactional
    public void deleteExpense(String businessId, String batchId, String expenseId) {
        SupplyBatch sb = supplyBatchRepository.findByIdAndBusinessId(batchId, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Supply batch not found"));
        if (InventoryConstants.SUPPLY_BATCH_STATUS_CLOSED.equals(sb.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Cannot delete expenses from a closed batch.");
        }
        SupplyBatchExpense e = supplyBatchExpenseRepository.findById(expenseId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Expense not found"));
        if (!e.getSupplyBatchId().equals(batchId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Expense does not belong to this batch.");
        }
        supplyBatchExpenseRepository.delete(e);
    }

    /**
     * Updates editable fields on a SupplyBatch.
     */
    public void patchSupplyBatch(String businessId, String batchId, PatchSupplyBatchRequest req) {
        SupplyBatch sb = supplyBatchRepository.findByIdAndBusinessId(batchId, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Supply batch not found"));
        if (InventoryConstants.SUPPLY_BATCH_STATUS_CLOSED.equals(sb.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Closed batches cannot be edited.");
        }
        if (req.batchName() != null) {
            sb.setBatchName(req.batchName().trim().isEmpty() ? null : req.batchName().trim());
        }
        if (req.status() != null && !req.status().isBlank()) {
            sb.setStatus(req.status().trim().toLowerCase());
        }
        supplyBatchRepository.save(sb);
    }

    /**
     * Recalculates and updates the aggregate totals on a SupplyBatch
     * from its linked InventoryBatch rows.
     */
    public void recalculateTotals(String businessId, String batchId) {
        SupplyBatch sb = supplyBatchRepository.findByIdAndBusinessId(batchId, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Supply batch not found"));
        List<InventoryBatch> lines = inventoryBatchRepository.findBySupplyBatchId(batchId);
        int itemCount = lines.size();
        BigDecimal totalInitial = lines.stream()
                .map(InventoryBatch::getInitialQuantity)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal totalRemaining = lines.stream()
                .map(InventoryBatch::getQuantityRemaining)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        sb.setItemCount(itemCount);
        sb.setTotalInitialQuantity(totalInitial);
        sb.setTotalRemainingQuantity(totalRemaining);
        supplyBatchRepository.save(sb);
    }
}
