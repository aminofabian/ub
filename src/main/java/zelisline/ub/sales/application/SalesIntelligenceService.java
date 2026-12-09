package zelisline.ub.sales.application;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import lombok.RequiredArgsConstructor;
import zelisline.ub.catalog.application.ProductDisplayName;
import zelisline.ub.catalog.application.PackageVariantStockResolver;
import zelisline.ub.catalog.domain.Item;
import zelisline.ub.catalog.repository.ItemRepository;
import zelisline.ub.finance.BusinessTimeZones;
import zelisline.ub.tenancy.repository.BusinessRepository;
import zelisline.ub.inventory.InventoryConstants;
import zelisline.ub.purchasing.PurchasingConstants;
import zelisline.ub.purchasing.domain.StockMovement;
import zelisline.ub.pricing.application.PricingService;
import zelisline.ub.purchasing.repository.InventoryBatchRepository;
import zelisline.ub.purchasing.repository.StockMovementRepository;
import zelisline.ub.reporting.repository.MvSalesDailyRepository;
import zelisline.ub.reporting.repository.MvSalesDailyRepository.ItemDailyRollup;
import zelisline.ub.credits.domain.MaskedMsisdn;
import zelisline.ub.sales.SalesConstants;
import zelisline.ub.sales.api.dto.BranchCogsRow;
import zelisline.ub.sales.api.dto.CaptureHealthResponse;
import zelisline.ub.sales.api.dto.CategoryDailyRevenueRow;
import zelisline.ub.sales.api.dto.CustomerProductSegmentRow;
import zelisline.ub.sales.api.dto.CustomerSpendResponse;
import zelisline.ub.sales.api.dto.CustomerSpendRow;
import zelisline.ub.sales.api.dto.CustomerTrendResponse;
import zelisline.ub.sales.api.dto.ItemActivityResponse;
import zelisline.ub.sales.api.dto.ItemActivitySummary;
import zelisline.ub.sales.api.dto.ItemDailySalesRow;
import zelisline.ub.sales.api.dto.ItemPeriodBuckets;
import zelisline.ub.sales.api.dto.ItemRevenueRow;
import zelisline.ub.sales.api.dto.MarginLeakRow;
import zelisline.ub.sales.api.dto.MarginLeaksResponse;
import zelisline.ub.sales.api.dto.ItemStockInRow;
import zelisline.ub.sales.api.dto.ItemVelocityRow;
import zelisline.ub.sales.api.dto.MonthlyCustomerRow;
import zelisline.ub.sales.api.dto.PaymentLedgerRow;
import zelisline.ub.sales.api.dto.PaymentMethodBreakdownRow;
import zelisline.ub.sales.api.dto.RecentSaleRow;
import zelisline.ub.sales.api.dto.RevenueByCategoryRow;
import zelisline.ub.sales.api.dto.SalesByHourResponse;
import zelisline.ub.sales.application.HourlySalesBuckets.Stamp;
import zelisline.ub.sales.api.dto.StaffPerformanceRow;
import zelisline.ub.sales.application.ItemVelocityMerge.ItemMeta;
import zelisline.ub.sales.application.ItemVelocityMerge.PastBuckets;
import zelisline.ub.sales.application.ItemVelocityMerge.TodayTotals;

@Service
@RequiredArgsConstructor
public class SalesIntelligenceService {

    private static final BigDecimal ZERO = BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
    private static final BigDecimal QTY_ZERO = BigDecimal.ZERO.setScale(4, RoundingMode.HALF_UP);
    private static final BigDecimal HUNDRED = new BigDecimal("100");
    private static final int DEFAULT_VELOCITY_LIMIT = 100;
    private static final int MAX_VELOCITY_LIMIT = 500;
    private static final int DEFAULT_PROFIT_ITEM_LIMIT = 10;
    /** A month of sold SKUs. The query already aggregates every item; this only caps the response. */
    private static final int MAX_PROFIT_ITEM_LIMIT = 500;
    private static final int STOCK_IN_LIMIT = 40;
    private static final int ITEM_RECENT_SALES_LIMIT = 80;
    /** Third status placeholder when the caller does not want voided lines. */
    private static final String RECENT_SALE_STATUS_NONE = "excluded";
    private static final int DEFAULT_CUSTOMER_SPEND_LIMIT = 400;
    private static final int MAX_CUSTOMER_SPEND_LIMIT = 800;
    private static final List<String> STOCK_IN_TYPES = List.of(
            PurchasingConstants.MOVEMENT_RECEIPT,
            InventoryConstants.MOVEMENT_OPENING,
            InventoryConstants.MOVEMENT_TRANSFER_IN
    );

    private final JdbcTemplate jdbc;
    private final MvSalesDailyRepository mvSalesDailyRepository;
    private final ItemRepository itemRepository;
    private final zelisline.ub.pharmacy.application.MedicineRegistry medicineRegistry;
    private final StockMovementRepository stockMovementRepository;
    private final InventoryBatchRepository inventoryBatchRepository;
    private final PackageVariantStockResolver packageVariantStockResolver;
    private final BusinessRepository businessRepository;
    private final PricingService pricingService;

    private static final String Q_GROSS = """
            SELECT COALESCE(i.category_id, '_none') AS category_id,
                   COALESCE(c.name, 'Uncategorised') AS category_name,
                   COALESCE(SUM(sil.line_total), 0) AS amt,
                   COALESCE(SUM(sil.profit), 0) AS profit_amt
              FROM sale_items sil
              JOIN sales s ON s.id = sil.sale_id
              JOIN items i ON i.id = sil.item_id AND i.business_id = s.business_id AND i.deleted_at IS NULL
         LEFT JOIN categories c ON c.id = i.category_id AND c.business_id = s.business_id
             WHERE s.business_id = ?
               AND s.status IN (?, ?)
               AND s.sold_at >= ? AND s.sold_at < ?
               AND (? IS NULL OR i.category_id = ?)
               AND (? IS NULL OR s.branch_id = ?)
               AND (? IS NULL OR i.item_type_id = ?)
          GROUP BY COALESCE(i.category_id, '_none'), COALESCE(c.name, 'Uncategorised')
            """;

    private static final String Q_REFUNDS = """
            SELECT COALESCE(i.category_id, '_none') AS category_id,
                   COALESCE(c.name, 'Uncategorised') AS category_name,
                   COALESCE(SUM(rl.amount), 0) AS amt,
                   COALESCE(SUM(sil.profit * (rl.quantity / NULLIF(sil.quantity, 0))), 0) AS profit_amt
              FROM refund_lines rl
              JOIN refunds r ON r.id = rl.refund_id
              JOIN sale_items sil ON sil.id = rl.sale_item_id
              JOIN sales s ON s.id = sil.sale_id
              JOIN items i ON i.id = sil.item_id AND i.business_id = r.business_id AND i.deleted_at IS NULL
         LEFT JOIN categories c ON c.id = i.category_id AND c.business_id = r.business_id
             WHERE r.business_id = ?
               AND r.status = ?
               AND r.refunded_at >= ? AND r.refunded_at < ?
               AND (? IS NULL OR i.category_id = ?)
               AND (? IS NULL OR s.branch_id = ?)
               AND (? IS NULL OR i.item_type_id = ?)
          GROUP BY COALESCE(i.category_id, '_none'), COALESCE(c.name, 'Uncategorised')
            """;

    private static final String Q_DAILY = """
            SELECT s.sold_at AS sold_at,
                   sil.line_total AS line_total,
                   sil.profit AS profit
              FROM sale_items sil
              JOIN sales s ON s.id = sil.sale_id
              JOIN items i ON i.id = sil.item_id AND i.business_id = s.business_id AND i.deleted_at IS NULL
             WHERE s.business_id = ?
               AND s.status IN (?, ?)
               AND s.sold_at >= ? AND s.sold_at < ?
               AND i.category_id = ?
            """;

    private static final String Q_DAILY_REFUNDS = """
            SELECT r.refunded_at AS refunded_at,
                   rl.amount AS amount,
                   sil.profit * (rl.quantity / NULLIF(sil.quantity, 0)) AS profit_refund
              FROM refund_lines rl
              JOIN refunds r ON r.id = rl.refund_id
              JOIN sale_items sil ON sil.id = rl.sale_item_id
              JOIN sales s ON s.id = sil.sale_id
              JOIN items i ON i.id = sil.item_id AND i.business_id = r.business_id AND i.deleted_at IS NULL
             WHERE r.business_id = ?
               AND r.status = ?
               AND r.refunded_at >= ? AND r.refunded_at < ?
               AND i.category_id = ?
            """;

    private static final String Q_ITEMS = """
            SELECT sil.item_id,
                   i.name AS item_name,
                   i.variant_name AS variant_name,
                   i.size AS item_size,
                   parent.name AS parent_name,
                   i.sku,
                   i.sku AS item_sku,
                   COALESCE(SUM(sil.quantity), 0) AS qty_sold,
                   COALESCE(SUM(sil.line_total), 0) AS gross,
                   COALESCE(SUM(sil.profit), 0) AS profit_gross
              FROM sale_items sil
              JOIN sales s ON s.id = sil.sale_id
              JOIN items i ON i.id = sil.item_id AND i.business_id = s.business_id AND i.deleted_at IS NULL
         LEFT JOIN items parent ON parent.id = i.variant_of_item_id
                               AND parent.business_id = i.business_id
                               AND parent.deleted_at IS NULL
             WHERE s.business_id = ?
               AND s.status IN (?, ?)
               AND s.sold_at >= ? AND s.sold_at < ?
               AND i.category_id = ?
          GROUP BY sil.item_id, i.name, i.sku, i.variant_name, i.size, parent.name
            """;

    private static final String Q_ITEMS_REFUNDS = """
            SELECT sil.item_id,
                   COALESCE(SUM(rl.quantity), 0) AS qty_refunded,
                   COALESCE(SUM(rl.amount), 0) AS refund_amt,
                   COALESCE(SUM(sil.profit * (rl.quantity / NULLIF(sil.quantity, 0))), 0) AS profit_refund
              FROM refund_lines rl
              JOIN refunds r ON r.id = rl.refund_id
              JOIN sale_items sil ON sil.id = rl.sale_item_id
              JOIN sales s ON s.id = sil.sale_id
              JOIN items i ON i.id = sil.item_id AND i.business_id = r.business_id AND i.deleted_at IS NULL
             WHERE r.business_id = ?
               AND r.status = ?
               AND r.refunded_at >= ? AND r.refunded_at < ?
               AND i.category_id = ?
          GROUP BY sil.item_id
            """;

    private static final String Q_ITEMS_BY_DATE = """
            SELECT sil.item_id,
                   COALESCE(SUM(sil.quantity), 0) AS qty_sold
              FROM sale_items sil
              JOIN sales s ON s.id = sil.sale_id
              JOIN items i ON i.id = sil.item_id AND i.business_id = s.business_id AND i.deleted_at IS NULL
             WHERE s.business_id = ?
               AND s.status IN (?, ?)
               AND s.sold_at >= ? AND s.sold_at < ?
          GROUP BY sil.item_id
            """;

    private static final String Q_ITEMS_REFUNDS_BY_DATE = """
            SELECT sil.item_id,
                   COALESCE(SUM(rl.quantity), 0) AS qty_refunded
              FROM refund_lines rl
              JOIN refunds r ON r.id = rl.refund_id
              JOIN sale_items sil ON sil.id = rl.sale_item_id
              JOIN sales s ON s.id = sil.sale_id
              JOIN items i ON i.id = sil.item_id AND i.business_id = r.business_id AND i.deleted_at IS NULL
             WHERE r.business_id = ?
               AND r.status = ?
               AND r.refunded_at >= ? AND r.refunded_at < ?
          GROUP BY sil.item_id
            """;

    private static final String Q_VELOCITY_PAST = """
            SELECT i.id AS item_id,
                   i.name AS item_name,
                   i.sku AS sku,
                   i.current_stock AS current_stock,
                   i.buying_price AS buying_price,
                   i.bundle_price AS selling_price,
                   i.image_key AS image_key,
                   COALESCE(SUM(CASE WHEN s.sold_at >= ? AND s.sold_at < ? THEN si.quantity ELSE 0 END), 0) AS yesterday_qty,
                   COALESCE(SUM(CASE WHEN s.sold_at >= ? AND s.sold_at < ? THEN si.line_total ELSE 0 END), 0) AS yesterday_revenue,
                   COALESCE(SUM(CASE WHEN s.sold_at >= ? AND s.sold_at < ? THEN si.quantity ELSE 0 END), 0) AS last3_past_qty,
                   COALESCE(SUM(CASE WHEN s.sold_at >= ? AND s.sold_at < ? THEN si.line_total ELSE 0 END), 0) AS last3_past_revenue,
                   COALESCE(SUM(CASE WHEN s.sold_at >= ? AND s.sold_at < ? THEN si.quantity ELSE 0 END), 0) AS last7_past_qty,
                   COALESCE(SUM(CASE WHEN s.sold_at >= ? AND s.sold_at < ? THEN si.line_total ELSE 0 END), 0) AS last7_past_revenue,
                   COALESCE(SUM(CASE WHEN s.sold_at >= ? AND s.sold_at < ? THEN si.quantity ELSE 0 END), 0) AS last30_past_qty,
                   COALESCE(SUM(CASE WHEN s.sold_at >= ? AND s.sold_at < ? THEN si.line_total ELSE 0 END), 0) AS last30_past_revenue
              FROM sales s
              JOIN sale_items si ON si.sale_id = s.id
              JOIN items i ON i.id = si.item_id AND i.business_id = s.business_id AND i.deleted_at IS NULL
             WHERE s.business_id = ?
               AND s.status = 'completed'
               AND s.sold_at >= ? AND s.sold_at < ?
               AND (? IS NULL OR s.branch_id = ?)
               AND (? IS NULL OR i.item_type_id = ?)
             GROUP BY i.id, i.name, i.sku, i.current_stock, i.buying_price, i.bundle_price, i.image_key
            HAVING COALESCE(SUM(si.quantity), 0) > 0
             ORDER BY last30_past_qty DESC
             LIMIT ?
            """;

    private static final String Q_VELOCITY_TODAY = """
            SELECT si.item_id AS item_id,
                   COALESCE(SUM(si.quantity), 0) AS qty,
                   COALESCE(SUM(si.line_total), 0) AS revenue
              FROM sales s
              JOIN sale_items si ON si.sale_id = s.id
              JOIN items i ON i.id = si.item_id AND i.business_id = s.business_id AND i.deleted_at IS NULL
             WHERE s.business_id = ?
               AND s.status = 'completed'
               AND s.sold_at >= ? AND s.sold_at < ?
               AND (? IS NULL OR s.branch_id = ?)
               AND (? IS NULL OR i.item_type_id = ?)
             GROUP BY si.item_id
            """;

    @Transactional(readOnly = true)
    public List<RevenueByCategoryRow> netRevenueByCategory(
            String businessId,
            LocalDate fromInclusive,
            LocalDate toInclusive,
            String categoryId,
            String branchId,
            String itemTypeId
    ) {
        ProfitWindow w = profitWindow(businessId, fromInclusive, toInclusive);
        Timestamp from = utcBound(w.startInclusive());
        Timestamp to = utcBound(w.endExclusive());
        String catFilter = (categoryId != null && !categoryId.isBlank()) ? categoryId : null;
        String branchFilter = (branchId != null && !branchId.isBlank()) ? branchId : null;
        String typeFilter = blankToNull(itemTypeId);

        Map<String, Agg> byCat = new HashMap<>();

        jdbc.query(
                Q_GROSS,
                rs -> {
                    String id = rs.getString("category_id");
                    String name = rs.getString("category_name");
                    BigDecimal amt = rs.getBigDecimal("amt").setScale(2, RoundingMode.HALF_UP);
                    BigDecimal profit = rs.getBigDecimal("profit_amt").setScale(2, RoundingMode.HALF_UP);
                    byCat.merge(id, new Agg(name, amt, ZERO, profit, ZERO), SalesIntelligenceService::combineAgg);
                },
                businessId,
                SalesConstants.SALE_STATUS_COMPLETED,
                SalesConstants.SALE_STATUS_REFUNDED,
                from,
                to,
                catFilter,
                catFilter,
                branchFilter,
                branchFilter,
                typeFilter,
                typeFilter);

        jdbc.query(
                Q_REFUNDS,
                rs -> {
                    String id = rs.getString("category_id");
                    String name = rs.getString("category_name");
                    BigDecimal amt = rs.getBigDecimal("amt").setScale(2, RoundingMode.HALF_UP);
                    BigDecimal profit = rs.getBigDecimal("profit_amt").setScale(2, RoundingMode.HALF_UP);
                    byCat.merge(id, new Agg(name, ZERO, amt, ZERO, profit), SalesIntelligenceService::combineAgg);
                },
                businessId,
                SalesConstants.REFUND_STATUS_COMPLETED,
                from,
                to,
                catFilter,
                catFilter,
                branchFilter,
                branchFilter,
                typeFilter,
                typeFilter);

        List<RevenueByCategoryRow> out = new ArrayList<>();
        for (Map.Entry<String, Agg> e : byCat.entrySet()) {
            Agg a = e.getValue();
            BigDecimal net = a.gross.subtract(a.refunds).setScale(2, RoundingMode.HALF_UP);
            BigDecimal netProfit = a.profitGross.subtract(a.profitRefunds).setScale(2, RoundingMode.HALF_UP);
            if (net.signum() == 0 && netProfit.signum() == 0) {
                continue;
            }
            out.add(new RevenueByCategoryRow(e.getKey(), a.name, net, netProfit));
        }
        out.sort(Comparator.comparing(RevenueByCategoryRow::netRevenue).reversed());
        return out;
    }

    @Transactional(readOnly = true)
    public List<CategoryDailyRevenueRow> dailyRevenueByCategory(
            String businessId,
            String categoryId,
            LocalDate fromInclusive,
            LocalDate toInclusive
    ) {
        if (categoryId == null || categoryId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "categoryId is required");
        }
        ProfitWindow w = profitWindow(businessId, fromInclusive, toInclusive);
        Timestamp from = utcBound(w.startInclusive());
        Timestamp to = utcBound(w.endExclusive());
        ZoneId zone = businessZone(businessId);

        Map<LocalDate, DailyAgg> byDay = new HashMap<>();

        jdbc.query(
                Q_DAILY,
                rs -> {
                    LocalDate d = businessDate(rs.getTimestamp("sold_at"), zone);
                    BigDecimal gross = rs.getBigDecimal("line_total").setScale(2, RoundingMode.HALF_UP);
                    BigDecimal profit = rs.getBigDecimal("profit").setScale(2, RoundingMode.HALF_UP);
                    byDay.merge(d, new DailyAgg(gross, ZERO, profit, ZERO), SalesIntelligenceService::combineDaily);
                },
                businessId,
                SalesConstants.SALE_STATUS_COMPLETED,
                SalesConstants.SALE_STATUS_REFUNDED,
                from,
                to,
                categoryId);

        jdbc.query(
                Q_DAILY_REFUNDS,
                rs -> {
                    LocalDate d = businessDate(rs.getTimestamp("refunded_at"), zone);
                    BigDecimal refund = rs.getBigDecimal("amount").setScale(2, RoundingMode.HALF_UP);
                    BigDecimal profit = rs.getBigDecimal("profit_refund").setScale(2, RoundingMode.HALF_UP);
                    byDay.merge(d, new DailyAgg(ZERO, refund, ZERO, profit), SalesIntelligenceService::combineDaily);
                },
                businessId,
                SalesConstants.REFUND_STATUS_COMPLETED,
                from,
                to,
                categoryId);

        List<CategoryDailyRevenueRow> out = new ArrayList<>();
        for (Map.Entry<LocalDate, DailyAgg> e : byDay.entrySet()) {
            DailyAgg a = e.getValue();
            BigDecimal net = a.gross.subtract(a.refunds).setScale(2, RoundingMode.HALF_UP);
            BigDecimal netProfit = a.profitGross.subtract(a.profitRefunds).setScale(2, RoundingMode.HALF_UP);
            out.add(new CategoryDailyRevenueRow(e.getKey(), a.gross, a.refunds, net, netProfit));
        }
        out.sort(Comparator.comparing(CategoryDailyRevenueRow::date));
        return out;
    }

    @Transactional(readOnly = true)
    public List<ItemRevenueRow> revenueByCategoryItems(
            String businessId,
            String categoryId,
            LocalDate fromInclusive,
            LocalDate toInclusive
    ) {
        if (categoryId == null || categoryId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "categoryId is required");
        }
        ProfitWindow w = profitWindow(businessId, fromInclusive, toInclusive);
        Timestamp from = utcBound(w.startInclusive());
        Timestamp to = utcBound(w.endExclusive());

        Map<String, ItemAgg> byItem = new HashMap<>();

        jdbc.query(
                Q_ITEMS,
                rs -> {
                    String id = rs.getString("item_id");
                    String name = composedItemName(rs);
                    String sku = rs.getString("sku");
                    BigDecimal qty = rs.getBigDecimal("qty_sold").setScale(4, RoundingMode.HALF_UP);
                    BigDecimal gross = rs.getBigDecimal("gross").setScale(2, RoundingMode.HALF_UP);
                    BigDecimal profit = rs.getBigDecimal("profit_gross").setScale(2, RoundingMode.HALF_UP);
                    byItem.merge(id, new ItemAgg(name, sku, qty, gross, ZERO, profit, ZERO), SalesIntelligenceService::combineItem);
                },
                businessId,
                SalesConstants.SALE_STATUS_COMPLETED,
                SalesConstants.SALE_STATUS_REFUNDED,
                from,
                to,
                categoryId);

        jdbc.query(
                Q_ITEMS_REFUNDS,
                rs -> {
                    String id = rs.getString("item_id");
                    BigDecimal qty = rs.getBigDecimal("qty_refunded").setScale(4, RoundingMode.HALF_UP);
                    BigDecimal refund = rs.getBigDecimal("refund_amt").setScale(2, RoundingMode.HALF_UP);
                    BigDecimal profit = rs.getBigDecimal("profit_refund").setScale(2, RoundingMode.HALF_UP);
                    byItem.merge(id, new ItemAgg(null, null, qty.negate(), ZERO, refund, ZERO, profit), SalesIntelligenceService::combineItem);
                },
                businessId,
                SalesConstants.REFUND_STATUS_COMPLETED,
                from,
                to,
                categoryId);

        List<ItemRevenueRow> out = new ArrayList<>();
        for (Map.Entry<String, ItemAgg> e : byItem.entrySet()) {
            ItemAgg a = e.getValue();
            BigDecimal net = a.gross.subtract(a.refunds).setScale(2, RoundingMode.HALF_UP);
            BigDecimal netProfit = a.profitGross.subtract(a.profitRefunds).setScale(2, RoundingMode.HALF_UP);
            if (net.signum() == 0 && netProfit.signum() == 0) {
                continue;
            }
            out.add(new ItemRevenueRow(e.getKey(), a.name, a.sku, a.qty, a.gross, a.refunds, net, netProfit));
        }
        out.sort(Comparator.comparing(ItemRevenueRow::netRevenue).reversed());
        return out;
    }

    /**
     * Returns a map of itemId → net quantity sold (gross minus refunds) for the
     * given date range, across all categories. Used by stock-take reconciliation.
     */
    @Transactional(readOnly = true)
    public Map<String, BigDecimal> quantitySoldByItem(
            String businessId,
            LocalDate fromInclusive,
            LocalDate toInclusive
    ) {
        ProfitWindow w = profitWindow(businessId, fromInclusive, toInclusive);
        Timestamp from = utcBound(w.startInclusive());
        Timestamp to = utcBound(w.endExclusive());

        Map<String, BigDecimal> byItem = new HashMap<>();

        jdbc.query(
                Q_ITEMS_BY_DATE,
                rs -> {
                    String id = rs.getString("item_id");
                    BigDecimal qty = rs.getBigDecimal("qty_sold").setScale(4, RoundingMode.HALF_UP);
                    byItem.merge(id, qty, BigDecimal::add);
                },
                businessId,
                SalesConstants.SALE_STATUS_COMPLETED,
                SalesConstants.SALE_STATUS_REFUNDED,
                from,
                to);

        jdbc.query(
                Q_ITEMS_REFUNDS_BY_DATE,
                rs -> {
                    String id = rs.getString("item_id");
                    BigDecimal qty = rs.getBigDecimal("qty_refunded").setScale(4, RoundingMode.HALF_UP);
                    byItem.merge(id, qty.negate(), BigDecimal::add);
                },
                businessId,
                SalesConstants.REFUND_STATUS_COMPLETED,
                from,
                to);

        return byItem;
    }

    /**
     * Till payer for a sale, via the sale's M-Pesa receipt. Both joins are pinned to a
     * single row — one sale can carry several receipts (split tender) and joining them
     * all would duplicate sale lines and double-count spend.
     */
    private static final String JOIN_SALE_MPESA_PAYER = """
             LEFT JOIN sale_payments sp_mp ON sp_mp.id = (
                        SELECT sp_pick.id
                          FROM sale_payments sp_pick
                         WHERE sp_pick.sale_id = s.id
                           AND sp_pick.gateway_txn_id IS NOT NULL
                           AND TRIM(sp_pick.gateway_txn_id) <> ''
                         ORDER BY sp_pick.sort_order ASC
                         LIMIT 1
                   )
             LEFT JOIN inbound_till_payments itp
                    ON itp.business_id = s.business_id
                   AND itp.mpesa_receipt = sp_mp.gateway_txn_id
            """;

    /** Credit customer when the cashier picked one, else the resolved till payer. */
    private static final String PAYER_CUSTOMER_ID =
            "COALESCE(NULLIF(TRIM(s.customer_id), ''), itp.linked_customer_id)";

    /**
     * Grouping key for the shopper ranking. Till payers with no customer record yet still
     * rank, keyed by name plus masked number so two different Johns stay apart.
     */
    private static final String PAYER_GROUP_KEY = """
            COALESCE(
                NULLIF(TRIM(s.customer_id), ''),
                itp.linked_customer_id,
                CONCAT('mpesa:',
                       UPPER(TRIM(COALESCE(itp.payer_first_name, ''))), '|',
                       UPPER(TRIM(COALESCE(itp.payer_last_name, ''))), '|',
                       COALESCE(itp.masked_msisdn, ''))
            )""";

    /** A sale counts as identified when it has a customer or a named till payer. */
    private static final String PAYER_IDENTIFIED = """
            (
                 NULLIF(TRIM(s.customer_id), '') IS NOT NULL
                 OR itp.linked_customer_id IS NOT NULL
                 OR NULLIF(TRIM(itp.payer_first_name), '') IS NOT NULL
            )""";

    private static final String Q_RECENT_SALES = """
            SELECT s.id AS sale_id,
                   s.receipt_no,
                   s.sold_at,
                   COALESCE(NULLIF(TRIM(u.name), ''), u.email, s.sold_by) AS cashier_name,
                   COALESCE(
                       NULLIF(TRIM(cu.name), ''),
                       NULLIF(TRIM(CONCAT_WS(' ', itp.payer_first_name, itp.payer_last_name)), ''),
                       ''
                   ) AS customer_name,
                   (SELECT CASE
                        WHEN COUNT(DISTINCT sp2.method) > 1 THEN 'split'
                        ELSE COALESCE(MAX(sp2.method), 'unknown')
                    END
                      FROM sale_payments sp2
                     WHERE sp2.sale_id = s.id) AS payment_method,
                   (SELECT GROUP_CONCAT(DISTINCT sp2.method ORDER BY sp2.method SEPARATOR ',')
                      FROM sale_payments sp2
                     WHERE sp2.sale_id = s.id) AS payment_methods,
                   (SELECT GROUP_CONCAT(DISTINCT NULLIF(TRIM(sp2.reference), '')
                                         ORDER BY NULLIF(TRIM(sp2.reference), '') SEPARATOR ',')
                      FROM sale_payments sp2
                     WHERE sp2.sale_id = s.id
                       AND sp2.reference IS NOT NULL) AS payment_references,
                   sil.item_id,
                   i.name AS item_name,
                   sil.display_name AS display_name,
                   i.sku AS item_sku,
                   i.barcode AS item_barcode,
                   i.variant_name AS variant_name,
                   i.size AS item_size,
                   parent.name AS parent_name,
                   sil.quantity,
                   sil.unit_price,
                   sil.line_total,
                   sil.profit,
                   s.status,
                   'walk_in' AS channel,
                   EXISTS (
                       SELECT 1 FROM sale_payments spv
                        WHERE spv.sale_id = s.id
                          AND spv.gateway_txn_id IS NOT NULL
                          AND TRIM(spv.gateway_txn_id) <> ''
                   ) AS mpesa_verified,
                   """ + PAYER_CUSTOMER_ID + """
                    AS customer_id,
                   cu.customer_no,
                   COALESCE(
                       (SELECT p.masked_msisdn
                          FROM customer_phones p
                         WHERE p.customer_id = cu.id
                         ORDER BY p.is_primary DESC, p.created_at ASC
                         LIMIT 1),
                       itp.masked_msisdn
                   ) AS customer_masked_msisdn,
                   (SELECT p.verified_at IS NOT NULL AND p.phone IS NOT NULL AND TRIM(p.phone) <> ''
                      FROM customer_phones p
                     WHERE p.customer_id = cu.id
                     ORDER BY p.is_primary DESC, p.created_at ASC
                     LIMIT 1) AS customer_phone_verified
              FROM sale_items sil
              JOIN sales s ON s.id = sil.sale_id
              JOIN items i ON i.id = sil.item_id AND i.business_id = s.business_id AND i.deleted_at IS NULL
         LEFT JOIN items parent ON parent.id = i.variant_of_item_id
                               AND parent.business_id = i.business_id
                               AND parent.deleted_at IS NULL
         LEFT JOIN users u ON u.id = s.sold_by AND u.business_id = s.business_id AND u.deleted_at IS NULL
            """ + JOIN_SALE_MPESA_PAYER + """
         LEFT JOIN customers cu ON cu.id = """ + PAYER_CUSTOMER_ID + """
                               AND cu.business_id = s.business_id
             WHERE s.business_id = ?
               AND s.status IN (?, ?, ?)
               AND s.sold_at >= ? AND s.sold_at < ?
               AND (? IS NULL OR s.branch_id = ?)
               AND (? IS NULL OR i.item_type_id = ?)
               AND (? IS NULL OR sil.item_id = ?)
          ORDER BY s.sold_at DESC
             LIMIT ?
            """;

    private static final String Q_RECENT_WEB_ORDER_LINES = """
            SELECT wo.id AS sale_id,
                   wo.created_at AS sold_at,
                   '' AS cashier_name,
                   COALESCE(wo.customer_name, '') AS customer_name,
                   'online' AS payment_method,
                   'online' AS payment_methods,
                   wol.item_id,
                   wol.item_name,
                   i.sku AS item_sku,
                   i.barcode AS item_barcode,
                   wol.quantity,
                   wol.unit_price,
                   wol.line_total,
                   0 AS profit,
                   wo.status,
                   'online_store' AS channel
              FROM web_order_lines wol
              JOIN web_orders wo ON wo.id = wol.order_id
         LEFT JOIN items i ON i.id = wol.item_id
                          AND i.business_id = wo.business_id
                          AND i.deleted_at IS NULL
             WHERE wo.business_id = ?
               AND wo.created_at >= ? AND wo.created_at < ?
               AND (? IS NULL OR wo.catalog_branch_id = ?)
               AND (? IS NULL OR i.item_type_id = ?)
          ORDER BY wo.created_at DESC
             LIMIT 500
            """;

    private static final String Q_PAYMENT_METHODS = """
            SELECT sp.method,
                   COUNT(DISTINCT s.id) AS txn_count,
                   COALESCE(SUM(
                     CASE
                       WHEN ? IS NULL THEN sp.amount
                       ELSE sp.amount * (
                         SELECT COALESCE(SUM(sil.line_total), 0)
                           FROM sale_items sil
                           JOIN items i ON i.id = sil.item_id
                                          AND i.business_id = s.business_id
                                          AND i.deleted_at IS NULL
                          WHERE sil.sale_id = s.id
                            AND i.item_type_id = ?
                       ) / NULLIF((
                         SELECT COALESCE(SUM(sil2.line_total), 0)
                           FROM sale_items sil2
                          WHERE sil2.sale_id = s.id
                       ), 0)
                     END
                   ), 0) AS total_amount
              FROM sale_payments sp
              JOIN sales s ON s.id = sp.sale_id
             WHERE s.business_id = ?
               AND s.status IN (?, ?)
               AND s.sold_at >= ? AND s.sold_at < ?
               AND (? IS NULL OR s.branch_id = ?)
               AND (? IS NULL OR EXISTS (
                     SELECT 1
                       FROM sale_items sil
                       JOIN items i ON i.id = sil.item_id
                                      AND i.business_id = s.business_id
                                      AND i.deleted_at IS NULL
                      WHERE sil.sale_id = s.id
                        AND i.item_type_id = ?
                   ))
          GROUP BY sp.method
          ORDER BY total_amount DESC
            """;

    /** Chronological tender lines for a day (or short range) — one row per sale_payments. */
    private static final String Q_PAYMENT_LEDGER = """
            SELECT sp.id AS payment_id,
                   sp.sale_id,
                   s.receipt_no,
                   s.sold_at,
                   sp.method,
                   sp.amount,
                   sp.reference,
                   sp.sort_order,
                   s.status,
                   s.branch_id,
                   COALESCE(NULLIF(TRIM(u.name), ''), u.email, s.sold_by) AS cashier_name,
                   COALESCE(cu.name, '') AS customer_name,
                   s.grand_total,
                   CASE
                       WHEN sp.gateway_txn_id IS NOT NULL AND TRIM(sp.gateway_txn_id) <> ''
                       THEN TRUE ELSE FALSE
                   END AS mpesa_verified
              FROM sale_payments sp
              JOIN sales s ON s.id = sp.sale_id
         LEFT JOIN users u ON u.id = s.sold_by AND u.business_id = s.business_id AND u.deleted_at IS NULL
         LEFT JOIN customers cu ON cu.id = s.customer_id AND cu.business_id = s.business_id
             WHERE s.business_id = ?
               AND s.status IN (?, ?)
               AND s.sold_at >= ? AND s.sold_at < ?
               AND (? IS NULL OR s.branch_id = ?)
          ORDER BY s.sold_at ASC, sp.sort_order ASC
             LIMIT 3000
            """;

    private static final String Q_STAFF_PERFORMANCE = """
            SELECT s.sold_by AS user_id,
                   COALESCE(NULLIF(TRIM(u.name), ''), u.email, s.sold_by) AS user_name,
                   COUNT(DISTINCT s.id) AS sale_count,
                   COALESCE(SUM(sil.quantity), 0) AS item_count,
                   COALESCE(SUM(sil.line_total), 0) AS total_revenue,
                   COALESCE(SUM(sil.profit), 0) AS total_profit
              FROM sales s
              JOIN sale_items sil ON sil.sale_id = s.id
              JOIN items i ON i.id = sil.item_id AND i.business_id = s.business_id AND i.deleted_at IS NULL
         LEFT JOIN users u ON u.id = s.sold_by AND u.business_id = s.business_id AND u.deleted_at IS NULL
             WHERE s.business_id = ?
               AND s.status IN (?, ?)
               AND s.sold_at >= ? AND s.sold_at < ?
               AND (? IS NULL OR s.branch_id = ?)
               AND (? IS NULL OR i.item_type_id = ?)
          GROUP BY s.sold_by, COALESCE(NULLIF(TRIM(u.name), ''), u.email, s.sold_by)
          ORDER BY total_revenue DESC
            """;

    private static final String Q_ITEMS_FILTERED = """
            SELECT sil.item_id,
                   i.name AS item_name,
                   i.variant_name AS variant_name,
                   i.size AS item_size,
                   parent.name AS parent_name,
                   i.sku,
                   i.sku AS item_sku,
                   COALESCE(SUM(sil.quantity), 0) AS qty_sold,
                   COALESCE(SUM(sil.line_total), 0) AS gross,
                   COALESCE(SUM(sil.profit), 0) AS profit_gross
              FROM sale_items sil
              JOIN sales s ON s.id = sil.sale_id
              JOIN items i ON i.id = sil.item_id AND i.business_id = s.business_id AND i.deleted_at IS NULL
         LEFT JOIN items parent ON parent.id = i.variant_of_item_id
                               AND parent.business_id = i.business_id
                               AND parent.deleted_at IS NULL
             WHERE s.business_id = ?
               AND s.status IN (?, ?)
               AND s.sold_at >= ? AND s.sold_at < ?
               AND (? IS NULL OR i.category_id = ?)
               AND (? IS NULL OR s.branch_id = ?)
               AND (? IS NULL OR i.item_type_id = ?)
          GROUP BY sil.item_id, i.name, i.sku, i.variant_name, i.size, parent.name
            """;

    private static final String Q_ITEMS_REFUNDS_FILTERED = """
            SELECT sil.item_id,
                   COALESCE(SUM(rl.quantity), 0) AS qty_refunded,
                   COALESCE(SUM(rl.amount), 0) AS refund_amt,
                   COALESCE(SUM(sil.profit * (rl.quantity / NULLIF(sil.quantity, 0))), 0) AS profit_refund
              FROM refund_lines rl
              JOIN refunds r ON r.id = rl.refund_id
              JOIN sale_items sil ON sil.id = rl.sale_item_id
              JOIN sales s ON s.id = sil.sale_id
              JOIN items i ON i.id = sil.item_id AND i.business_id = r.business_id AND i.deleted_at IS NULL
             WHERE r.business_id = ?
               AND r.status = ?
               AND r.refunded_at >= ? AND r.refunded_at < ?
               AND (? IS NULL OR i.category_id = ?)
               AND (? IS NULL OR s.branch_id = ?)
               AND (? IS NULL OR i.item_type_id = ?)
          GROUP BY sil.item_id
            """;

    /** Bridge totals for the “Why negative?” drawer — see {@link MarginLeaksResponse}. */
    private static final String Q_MARGIN_BRIDGE = """
            SELECT COALESCE(SUM(si.profit), 0) AS total_profit,
                   COALESCE(SUM(CASE WHEN si.item_id IS NULL THEN si.profit ELSE 0 END), 0) AS airtime_profit,
                   COALESCE(SUM(CASE WHEN si.item_id IS NOT NULL AND i.id IS NULL THEN si.profit ELSE 0 END), 0) AS removed_profit
              FROM sale_items si
              JOIN sales s ON s.id = si.sale_id
         LEFT JOIN items i ON i.id = si.item_id AND i.business_id = s.business_id AND i.deleted_at IS NULL
             WHERE s.business_id = ?
               AND s.status IN (?, ?)
               AND s.sold_at >= ? AND s.sold_at < ?
               AND (? IS NULL OR s.branch_id = ?)
               AND (? IS NULL OR i.item_type_id = ?)
            """;

    /** Profit reversed by refunds in the window (live items only, matching the item ranking). */
    private static final String Q_MARGIN_BRIDGE_REFUNDS = """
            SELECT COALESCE(SUM(sil.profit * (rl.quantity / NULLIF(sil.quantity, 0))), 0) AS profit_refund
              FROM refund_lines rl
              JOIN refunds r ON r.id = rl.refund_id
              JOIN sale_items sil ON sil.id = rl.sale_item_id
              JOIN sales s ON s.id = sil.sale_id
              JOIN items i ON i.id = sil.item_id AND i.business_id = r.business_id AND i.deleted_at IS NULL
             WHERE r.business_id = ?
               AND r.status = ?
               AND r.refunded_at >= ? AND r.refunded_at < ?
               AND (? IS NULL OR s.branch_id = ?)
               AND (? IS NULL OR i.item_type_id = ?)
            """;

    private static final String Q_COGS_BY_BRANCH = """
            SELECT s.branch_id AS branch_id,
                   COALESCE(NULLIF(TRIM(b.name), ''), s.branch_id) AS branch_name,
                   COALESCE(SUM(sil.cost_total), 0) AS cogs
              FROM sales s
              JOIN sale_items sil ON sil.sale_id = s.id
              JOIN items i ON i.id = sil.item_id AND i.business_id = s.business_id AND i.deleted_at IS NULL
         LEFT JOIN branches b ON b.id = s.branch_id AND b.business_id = s.business_id
             WHERE s.business_id = ?
               AND s.status IN (?, ?)
               AND s.sold_at >= ? AND s.sold_at < ?
               AND (? IS NULL OR i.category_id = ?)
               AND (? IS NULL OR s.branch_id = ?)
               AND (? IS NULL OR i.item_type_id = ?)
          GROUP BY s.branch_id, COALESCE(NULLIF(TRIM(b.name), ''), s.branch_id)
          ORDER BY cogs DESC
            """;

    private static final String Q_COGS_REFUNDS_BY_BRANCH = """
            SELECT s.branch_id AS branch_id,
                   COALESCE(SUM(sil.cost_total * (rl.quantity / NULLIF(sil.quantity, 0))), 0) AS cogs_refund
              FROM refund_lines rl
              JOIN refunds r ON r.id = rl.refund_id
              JOIN sale_items sil ON sil.id = rl.sale_item_id
              JOIN sales s ON s.id = sil.sale_id
              JOIN items i ON i.id = sil.item_id AND i.business_id = r.business_id AND i.deleted_at IS NULL
             WHERE r.business_id = ?
               AND r.status = ?
               AND r.refunded_at >= ? AND r.refunded_at < ?
               AND (? IS NULL OR i.category_id = ?)
               AND (? IS NULL OR s.branch_id = ?)
               AND (? IS NULL OR i.item_type_id = ?)
          GROUP BY s.branch_id
            """;

    private static final String Q_CUSTOMERS_DISTINCT = """
            SELECT COUNT(*) AS customer_count
              FROM sales s
             WHERE s.business_id = ?
               AND s.status IN (?, ?)
               AND s.sold_at >= ? AND s.sold_at < ?
               AND (? IS NULL OR s.branch_id = ?)
            """;

    private static final String Q_CUSTOMER_SPEND = "SELECT " + PAYER_GROUP_KEY + """
             AS customer_id,
                   c.customer_no,
                   COALESCE(
                       NULLIF(TRIM(c.name), ''),
                       NULLIF(TRIM(MAX(CONCAT_WS(' ', itp.payer_first_name, itp.payer_last_name))), '')
                   ) AS name,
                   c.first_name,
                   c.last_name,
                   COALESCE(NULLIF(TRIM(c.origin), ''), 'mpesa_inferred') AS origin,
                   COUNT(DISTINCT s.id) AS sale_count,
                   COALESCE(SUM(s.grand_total), 0) AS spend,
                   MIN(s.sold_at) AS first_visit_at,
                   MAX(s.sold_at) AS last_visit_at,
                   COALESCE(
                       (SELECT p.masked_msisdn
                          FROM customer_phones p
                         WHERE p.customer_id = c.id
                         ORDER BY p.is_primary DESC, p.created_at ASC
                         LIMIT 1),
                       MAX(itp.masked_msisdn)
                   ) AS masked_msisdn,
                   (SELECT p.verified_at IS NOT NULL AND p.phone IS NOT NULL AND TRIM(p.phone) <> ''
                      FROM customer_phones p
                     WHERE p.customer_id = c.id
                     ORDER BY p.is_primary DESC, p.created_at ASC
                     LIMIT 1) AS phone_verified,
                   COALESCE(c.tags LIKE '%\"wholesale\"%', FALSE) AS wholesale_pinned
              FROM sales s
            """ + JOIN_SALE_MPESA_PAYER
            + "    LEFT JOIN customers c ON c.id = " + PAYER_CUSTOMER_ID + """
                               AND c.business_id = s.business_id
                               AND c.deleted_at IS NULL
                WHERE s.business_id = ?
                  AND s.status IN (?, ?)
                  AND s.sold_at >= ? AND s.sold_at < ?
                  AND (? IS NULL OR s.branch_id = ?)
                  AND """ + PAYER_IDENTIFIED
            + " GROUP BY " + PAYER_GROUP_KEY + """
            ,
                     c.id, c.customer_no, c.name, c.first_name, c.last_name, c.origin, c.tags
            """;

    private static final String Q_CUSTOMER_VISIT_DAYS = "SELECT " + PAYER_GROUP_KEY + """
             AS customer_id,
                   s.sold_at AS sold_at
              FROM sales s
            """ + JOIN_SALE_MPESA_PAYER + """
                WHERE s.business_id = ?
                  AND s.status IN (?, ?)
                  AND s.sold_at >= ? AND s.sold_at < ?
                  AND (? IS NULL OR s.branch_id = ?)
                  AND """ + PAYER_IDENTIFIED
            + " GROUP BY " + PAYER_GROUP_KEY + ", s.sold_at";

    private static final String Q_WALK_IN_SPEND = """
            SELECT COUNT(*) AS sale_count,
                   COALESCE(SUM(s.grand_total), 0) AS spend
              FROM sales s
            """ + JOIN_SALE_MPESA_PAYER + """
                WHERE s.business_id = ?
                  AND s.status IN (?, ?)
                  AND s.sold_at >= ? AND s.sold_at < ?
                  AND (? IS NULL OR s.branch_id = ?)
                  AND NOT """ + PAYER_IDENTIFIED;

    private static final String Q_CAPTURE_TOTAL = """
            SELECT COUNT(*) AS total_sales,
               COALESCE(SUM(CASE WHEN NULLIF(TRIM(s.customer_id), '') IS NOT NULL
                                 THEN 1 ELSE 0 END), 0) AS identified_sales
              FROM sales s
             WHERE s.business_id = ?
               AND s.status IN (?, ?)
               AND s.sold_at >= ? AND s.sold_at < ?
               AND (? IS NULL OR s.branch_id = ?)
            """;

    private static final String Q_CAPTURE_BY_TENDER = """
            SELECT sp.method,
                   COUNT(DISTINCT s.id) AS total_sales,
                   COUNT(DISTINCT CASE WHEN NULLIF(TRIM(s.customer_id), '') IS NOT NULL
                                       THEN s.id END) AS identified_sales
              FROM sale_payments sp
              JOIN sales s ON s.id = sp.sale_id
             WHERE s.business_id = ?
               AND s.status IN (?, ?)
               AND s.sold_at >= ? AND s.sold_at < ?
               AND (? IS NULL OR s.branch_id = ?)
             GROUP BY sp.method
            """;

    /**
     * Latest sale lines for the till's "Recent sales" panel: the last seven
     * business-local days at one branch (or all, for HQ users), newest first.
     */
    @Transactional(readOnly = true)
    public List<RecentSaleRow> recentSalesForTill(String businessId, String branchId, int rowLimit) {
        LocalDate today = LocalDate.now(businessZone(businessId));
        return recentSales(businessId, today.minusDays(6), today, branchId, null, null, rowLimit, false);
    }

    @Transactional(readOnly = true)
    public List<RecentSaleRow> recentSales(
            String businessId,
            LocalDate fromInclusive,
            LocalDate toInclusive,
            String branchId,
            String itemTypeId
    ) {
        return recentSales(businessId, fromInclusive, toInclusive, branchId, itemTypeId, null, 500, false);
    }

    @Transactional(readOnly = true)
    public List<RecentSaleRow> recentSales(
            String businessId,
            LocalDate fromInclusive,
            LocalDate toInclusive,
            String branchId,
            String itemTypeId,
            String itemId,
            int limit
    ) {
        return recentSales(businessId, fromInclusive, toInclusive, branchId, itemTypeId, itemId, limit, false);
    }

    @Transactional(readOnly = true)
    public List<RecentSaleRow> recentSales(
            String businessId,
            LocalDate fromInclusive,
            LocalDate toInclusive,
            String branchId,
            String itemTypeId,
            String itemId,
            int limit,
            boolean includeVoided
    ) {
        ProfitWindow w = profitWindow(businessId, fromInclusive, toInclusive);
        Timestamp from = utcBound(w.startInclusive());
        Timestamp to = utcBound(w.endExclusive());
        String branchFilter = (branchId != null && !branchId.isBlank()) ? branchId : null;
        String typeFilter = blankToNull(itemTypeId);
        String itemFilter = blankToNull(itemId);
        int rowLimit = Math.max(1, Math.min(limit, 500));

        List<RecentSaleRow> out = new ArrayList<>();
        jdbc.query(
                Q_RECENT_SALES,
                rs -> {
                    long receiptNo = rs.getLong("receipt_no");
                    Long receiptNoOrNull = rs.wasNull() ? null : receiptNo;
                    long customerNo = rs.getLong("customer_no");
                    Long customerNoOrNull = rs.wasNull() ? null : customerNo;
                    String masked = rs.getString("customer_masked_msisdn");
                    Boolean phoneVerified = rs.getObject("customer_phone_verified") == null
                            ? null
                            : rs.getBoolean("customer_phone_verified");
                    out.add(new RecentSaleRow(
                            rs.getString("sale_id"),
                            receiptNoOrNull,
                            rs.getTimestamp("sold_at").toInstant(),
                            rs.getString("cashier_name"),
                            rs.getString("customer_name"),
                            rs.getString("payment_method"),
                            rs.getString("payment_methods"),
                            rs.getString("item_id"),
                            recentSaleItemName(rs),
                            rs.getString("item_sku"),
                            rs.getString("item_barcode"),
                            rs.getBigDecimal("quantity").setScale(4, RoundingMode.HALF_UP),
                            rs.getBigDecimal("unit_price").setScale(4, RoundingMode.HALF_UP),
                            rs.getBigDecimal("line_total").setScale(2, RoundingMode.HALF_UP),
                            rs.getBigDecimal("profit").setScale(2, RoundingMode.HALF_UP),
                            rs.getString("status"),
                            rs.getString("channel"),
                            rs.getBoolean("mpesa_verified"),
                            rs.getString("customer_id"),
                            customerNoOrNull,
                            masked != null ? MaskedMsisdn.displayMasked(masked) : null,
                            phoneVerified,
                            rs.getString("payment_references")
                    ));
                },
                businessId,
                SalesConstants.SALE_STATUS_COMPLETED,
                SalesConstants.SALE_STATUS_REFUNDED,
                includeVoided ? SalesConstants.SALE_STATUS_VOIDED : RECENT_SALE_STATUS_NONE,
                from,
                to,
                branchFilter,
                branchFilter,
                typeFilter,
                typeFilter,
                itemFilter,
                itemFilter,
                rowLimit);
        return out;
    }

    @Transactional(readOnly = true)
    public List<ItemVelocityRow> itemVelocity(
            String businessId,
            String branchId,
            String itemTypeId,
            Integer limit
    ) {
        int rowLimit = limit == null ? DEFAULT_VELOCITY_LIMIT : Math.max(1, Math.min(limit, MAX_VELOCITY_LIMIT));
        String branchFilter = blankToNull(branchId);
        String typeFilter = blankToNull(itemTypeId);
        ZoneId zone = businessZone(businessId);
        LocalDate today = LocalDate.now(zone);
        Timestamp todayStart = utcBound(today.atStartOfDay(zone).toInstant());
        Timestamp tomorrowStart = utcBound(today.plusDays(1).atStartOfDay(zone).toInstant());
        Timestamp yesterdayStart = utcBound(today.minusDays(1).atStartOfDay(zone).toInstant());
        Timestamp last3Start = utcBound(today.minusDays(2).atStartOfDay(zone).toInstant());
        Timestamp last7Start = utcBound(today.minusDays(6).atStartOfDay(zone).toInstant());
        Timestamp last30Start = utcBound(today.minusDays(29).atStartOfDay(zone).toInstant());

        // mv_sales_daily labels rows with the UTC date, so its "day" buckets drift
        // by the tenant's UTC offset. This board needs business-local days, so the
        // rolling buckets come from OLTP with explicit half-open UTC bounds.
        List<PastBuckets> past = jdbc.query(
                Q_VELOCITY_PAST,
                (rs, rowNum) -> new PastBuckets(
                        rs.getString("item_id"),
                        rs.getString("item_name"),
                        rs.getString("sku"),
                        rs.getBigDecimal("current_stock"),
                        rs.getBigDecimal("buying_price"),
                        rs.getBigDecimal("selling_price"),
                        rs.getString("image_key"),
                        rs.getBigDecimal("yesterday_qty"),
                        rs.getBigDecimal("yesterday_revenue"),
                        rs.getBigDecimal("last3_past_qty"),
                        rs.getBigDecimal("last3_past_revenue"),
                        rs.getBigDecimal("last7_past_qty"),
                        rs.getBigDecimal("last7_past_revenue"),
                        rs.getBigDecimal("last30_past_qty"),
                        rs.getBigDecimal("last30_past_revenue")
                ),
                yesterdayStart, todayStart,
                yesterdayStart, todayStart,
                last3Start, todayStart,
                last3Start, todayStart,
                last7Start, todayStart,
                last7Start, todayStart,
                last30Start, todayStart,
                last30Start, todayStart,
                businessId, last30Start, todayStart,
                branchFilter, branchFilter,
                typeFilter, typeFilter,
                rowLimit);

        Map<String, TodayTotals> todayByItem = new HashMap<>();
        List<Map.Entry<String, TodayTotals>> todayRows = jdbc.query(
                Q_VELOCITY_TODAY,
                (rs, rowNum) -> Map.entry(
                        rs.getString("item_id"),
                        new TodayTotals(
                                qtyOrZero(rs.getBigDecimal("qty")),
                                moneyOrZero(rs.getBigDecimal("revenue")))),
                businessId, todayStart, tomorrowStart,
                branchFilter, branchFilter,
                typeFilter, typeFilter);
        for (Map.Entry<String, TodayTotals> entry : todayRows) {
            todayByItem.put(entry.getKey(), entry.getValue());
        }

        Map<String, ItemMeta> todayOnlyMeta = loadItemMeta(businessId, todayByItem.keySet(), past);
        List<ItemVelocityRow> rows = ItemVelocityMerge.merge(past, todayByItem, todayOnlyMeta, rowLimit);
        // The catalog sells from the open selling price (branch first, then
        // business-wide), and only falls back to bundle_price. The board must
        // quote the same price the till charges.
        Map<String, BigDecimal> effectiveSelling = pricingService.getCurrentOpenSellingPricesForItems(
                businessId,
                branchFilter,
                rows.stream().map(ItemVelocityRow::itemId).toList());
        List<ItemVelocityRow> pricedRows = rows.stream()
                .map(row -> withSellingPrice(row, effectiveSelling.get(row.itemId())))
                .toList();
        // Match Products page: when a branch is selected, Stock is branch on-hand
        // (active batch sum / package display qty), not denormalized items.current_stock.
        return overlayBranchStock(businessId, branchFilter, pricedRows);
    }

    private static ItemVelocityRow withSellingPrice(ItemVelocityRow row, BigDecimal sellingPrice) {
        BigDecimal effective = sellingPrice != null && sellingPrice.signum() > 0
                ? sellingPrice
                : row.sellingPrice();
        return new ItemVelocityRow(
                row.itemId(),
                row.itemName(),
                row.sku(),
                row.currentStock(),
                row.todayQty(),
                row.todayRevenue(),
                row.yesterdayQty(),
                row.yesterdayRevenue(),
                row.last3Qty(),
                row.last3Revenue(),
                row.last7Qty(),
                row.last7Revenue(),
                row.last30Qty(),
                row.last30Revenue(),
                row.buyingPrice(),
                effective,
                row.imageKey());
    }

    @Transactional(readOnly = true)
    public ItemActivityResponse itemActivity(
            String businessId,
            String itemId,
            String branchId,
            LocalDate fromInclusive,
            LocalDate toInclusive
    ) {
        Item item = itemRepository.findByIdAndBusinessIdAndDeletedAtIsNull(itemId, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Item not found"));
        String branchFilter = blankToNull(branchId);
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        LocalDate[] seriesWindow = resolveWindow(
                fromInclusive != null ? fromInclusive : today.minusDays(29),
                toInclusive != null ? toInclusive : today
        );
        LocalDate seriesFrom = seriesWindow[0];
        LocalDate seriesTo = seriesWindow[1];

        ItemPeriodBuckets periods = periodsForItem(businessId, itemId, branchFilter, today);
        List<ItemDailySalesRow> daily = dailyForItem(businessId, itemId, branchFilter, seriesFrom, seriesTo, today);

        List<StockMovement> inbound = stockMovementRepository.findInboundForItem(
                businessId,
                itemId,
                branchFilter,
                STOCK_IN_TYPES,
                PageRequest.of(0, STOCK_IN_LIMIT)
        );
        List<ItemStockInRow> stockIns = inbound.stream()
                .map(m -> new ItemStockInRow(
                        m.getId(),
                        m.getMovementType(),
                        qtyOrZero(m.getQuantityDelta()),
                        m.getBranchId(),
                        m.getReason(),
                        m.getNotes(),
                        m.getCreatedAt()
                ))
                .toList();

        Instant lastReceiptAt = null;
        BigDecimal lastReceiptQty = null;
        if (!inbound.isEmpty()) {
            StockMovement last = inbound.get(0);
            lastReceiptAt = last.getCreatedAt();
            lastReceiptQty = qtyOrZero(last.getQuantityDelta());
        }

        BigDecimal soldSinceLastReceipt = QTY_ZERO;
        BigDecimal sellThroughPct = null;
        if (lastReceiptAt != null && lastReceiptQty != null && lastReceiptQty.compareTo(BigDecimal.ZERO) > 0) {
            soldSinceLastReceipt = qtySoldSince(businessId, itemId, branchFilter, lastReceiptAt);
            sellThroughPct = soldSinceLastReceipt
                    .multiply(BigDecimal.valueOf(100))
                    .divide(lastReceiptQty, 1, RoundingMode.HALF_UP);
        }

        BigDecimal avgUnitsPerDay7d = periods.last7Qty()
                .divide(BigDecimal.valueOf(7), 4, RoundingMode.HALF_UP);

        ItemActivitySummary summary = new ItemActivitySummary(
                item.getId(),
                composedItemName(item),
                item.getSku(),
                resolveItemDisplayStock(businessId, branchFilter, item),
                moneyOrZero(item.getBuyingPrice()),
                moneyOrZero(item.getBundlePrice()),
                item.getImageKey(),
                lastReceiptAt,
                lastReceiptQty,
                soldSinceLastReceipt,
                sellThroughPct,
                avgUnitsPerDay7d
        );

        List<RecentSaleRow> recent = recentSales(
                businessId,
                seriesFrom,
                seriesTo,
                branchFilter,
                null,
                itemId,
                ITEM_RECENT_SALES_LIMIT,
                true
        );

        return new ItemActivityResponse(summary, periods, daily, stockIns, recent);
    }

    private ItemPeriodBuckets periodsForItem(
            String businessId,
            String itemId,
            String branchFilter,
            LocalDate today
    ) {
        LocalDate yesterday = today.minusDays(1);
        LocalDate last3From = today.minusDays(2);
        LocalDate last7From = today.minusDays(6);
        LocalDate last30From = today.minusDays(29);

        Map<LocalDate, ItemDailyRollup> byDay = new HashMap<>();
        for (ItemDailyRollup row : mvSalesDailyRepository.sumByDayForItem(
                businessId, itemId, last30From, yesterday, branchFilter)) {
            byDay.put(row.getBusinessDay(), row);
        }
        for (ItemDailyRollup row : mvSalesDailyRepository.sumOltpByDayForItem(
                businessId, itemId, last30From, yesterday, branchFilter)) {
            byDay.putIfAbsent(row.getBusinessDay(), row);
        }

        TodayTotals todayTotals = TodayTotals.zero();
        for (ItemDailyRollup row : mvSalesDailyRepository.sumOltpForItemDay(
                businessId, itemId, today, branchFilter)) {
            todayTotals = new TodayTotals(qtyOrZero(row.getQty()), moneyOrZero(row.getRevenue()));
        }

        BigDecimal yesterdayQty = dayQty(byDay, yesterday);
        BigDecimal yesterdayRev = dayRev(byDay, yesterday);
        BigDecimal last3Past = sumQty(byDay, last3From, yesterday);
        BigDecimal last3PastRev = sumRev(byDay, last3From, yesterday);
        BigDecimal last7Past = sumQty(byDay, last7From, yesterday);
        BigDecimal last7PastRev = sumRev(byDay, last7From, yesterday);
        BigDecimal last30Past = sumQty(byDay, last30From, yesterday);
        BigDecimal last30PastRev = sumRev(byDay, last30From, yesterday);

        return new ItemPeriodBuckets(
                todayTotals.qty(),
                todayTotals.revenue(),
                yesterdayQty,
                yesterdayRev,
                last3Past.add(todayTotals.qty()),
                last3PastRev.add(todayTotals.revenue()),
                last7Past.add(todayTotals.qty()),
                last7PastRev.add(todayTotals.revenue()),
                last30Past.add(todayTotals.qty()),
                last30PastRev.add(todayTotals.revenue())
        );
    }

    private List<ItemDailySalesRow> dailyForItem(
            String businessId,
            String itemId,
            String branchFilter,
            LocalDate from,
            LocalDate to,
            LocalDate today
    ) {
        LocalDate mvUpper = to.isBefore(today) ? to : today.minusDays(1);
        Map<LocalDate, ItemDailyRollup> byDay = new HashMap<>();
        if (!mvUpper.isBefore(from)) {
            for (ItemDailyRollup row : mvSalesDailyRepository.sumByDayForItem(
                    businessId, itemId, from, mvUpper, branchFilter)) {
                byDay.put(row.getBusinessDay(), row);
            }
            for (ItemDailyRollup row : mvSalesDailyRepository.sumOltpByDayForItem(
                    businessId, itemId, from, mvUpper, branchFilter)) {
                byDay.putIfAbsent(row.getBusinessDay(), row);
            }
        }
        if (!today.isBefore(from) && !today.isAfter(to)) {
            for (ItemDailyRollup row : mvSalesDailyRepository.sumOltpForItemDay(
                    businessId, itemId, today, branchFilter)) {
                byDay.put(row.getBusinessDay(), row);
            }
        }

        List<ItemDailySalesRow> out = new ArrayList<>();
        for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
            ItemDailyRollup row = byDay.get(d);
            if (row == null) {
                out.add(new ItemDailySalesRow(d, QTY_ZERO, ZERO, ZERO, ZERO));
            } else {
                out.add(new ItemDailySalesRow(
                        d,
                        qtyOrZero(row.getQty()),
                        moneyOrZero(row.getRevenue()),
                        moneyOrZero(row.getCost()),
                        moneyOrZero(row.getProfit())
                ));
            }
        }
        return out;
    }

    private BigDecimal qtySoldSince(
            String businessId,
            String itemId,
            String branchFilter,
            Instant since
    ) {
        String sql = """
                SELECT COALESCE(SUM(si.quantity), 0)
                  FROM sale_items si
                  JOIN sales s ON s.id = si.sale_id
                 WHERE s.business_id = ?
                   AND si.item_id = ?
                   AND s.status = ?
                   AND s.sold_at >= ?
                   AND (? IS NULL OR s.branch_id = ?)
                """;
        BigDecimal qty = jdbc.queryForObject(
                sql,
                BigDecimal.class,
                businessId,
                itemId,
                SalesConstants.SALE_STATUS_COMPLETED,
                java.sql.Timestamp.from(since),
                branchFilter,
                branchFilter
        );
        return qtyOrZero(qty);
    }

    private Map<String, ItemMeta> loadItemMeta(
            String businessId,
            Set<String> todayItemIds,
            List<PastBuckets> past
    ) {
        Set<String> known = new HashSet<>();
        for (PastBuckets p : past) {
            known.add(p.itemId());
        }
        Set<String> missing = new HashSet<>();
        for (String id : todayItemIds) {
            if (!known.contains(id)) {
                missing.add(id);
            }
        }
        Map<String, ItemMeta> meta = new HashMap<>();
        if (missing.isEmpty()) {
            return meta;
        }
        for (Item item : itemRepository.findAllById(missing)) {
            if (!businessId.equals(item.getBusinessId()) || item.getDeletedAt() != null) {
                continue;
            }
            meta.put(item.getId(), new ItemMeta(
                    item.getId(),
                    composedItemName(item),
                    item.getSku(),
                    qtyOrZero(item.getCurrentStock()),
                    moneyOrZero(item.getBuyingPrice()),
                    moneyOrZero(item.getBundlePrice()),
                    item.getImageKey()
            ));
        }
        return meta;
    }

    /**
     * Replace denormalized {@code items.current_stock} with branch on-hand so Activity
     * matches the Products catalog {@code stockQty} column.
     */
    private List<ItemVelocityRow> overlayBranchStock(
            String businessId,
            String branchId,
            List<ItemVelocityRow> rows
    ) {
        if (branchId == null || rows.isEmpty()) {
            return rows;
        }
        Set<String> itemIds = rows.stream().map(ItemVelocityRow::itemId).collect(Collectors.toSet());
        Map<String, Item> itemsById = loadItemsById(businessId, itemIds);
        Map<String, BigDecimal> displayByItemId = resolveDisplayStockByItemId(businessId, branchId, itemsById);
        List<ItemVelocityRow> out = new ArrayList<>(rows.size());
        for (ItemVelocityRow row : rows) {
            BigDecimal stock = displayByItemId.getOrDefault(row.itemId(), QTY_ZERO);
            out.add(new ItemVelocityRow(
                    row.itemId(),
                    row.itemName(),
                    row.sku(),
                    stock,
                    row.todayQty(),
                    row.todayRevenue(),
                    row.yesterdayQty(),
                    row.yesterdayRevenue(),
                    row.last3Qty(),
                    row.last3Revenue(),
                    row.last7Qty(),
                    row.last7Revenue(),
                    row.last30Qty(),
                    row.last30Revenue(),
                    row.buyingPrice(),
                    row.sellingPrice(),
                    row.imageKey()
            ));
        }
        return out;
    }

    private BigDecimal resolveItemDisplayStock(String businessId, String branchId, Item item) {
        if (branchId == null) {
            return qtyOrZero(item.getCurrentStock());
        }
        Map<String, BigDecimal> byId = resolveDisplayStockByItemId(
                businessId, branchId, Map.of(item.getId(), item));
        return byId.getOrDefault(item.getId(), QTY_ZERO);
    }

    private Map<String, BigDecimal> resolveDisplayStockByItemId(
            String businessId,
            String branchId,
            Map<String, Item> itemsById
    ) {
        if (itemsById.isEmpty()) {
            return Map.of();
        }
        Set<String> poolIds = new HashSet<>();
        for (Item item : itemsById.values()) {
            poolIds.addAll(packageVariantStockResolver.branchStockPoolItemIds(businessId, item));
        }
        Map<String, BigDecimal> rawByItemId = Map.of();
        if (!poolIds.isEmpty()) {
            Map<String, BigDecimal> raw = new HashMap<>();
            for (Object[] row : inventoryBatchRepository.sumQuantityRemainingForItemsAtBranch(
                    businessId, branchId, InventoryConstants.BATCH_STATUS_ACTIVE, poolIds)) {
                raw.put((String) row[0], (BigDecimal) row[1]);
            }
            rawByItemId = raw;
        }
        Map<String, BigDecimal> display = new HashMap<>();
        for (Item item : itemsById.values()) {
            BigDecimal holderStock = packageVariantStockResolver.sumPoolStock(item, rawByItemId);
            display.put(item.getId(), qtyOrZero(packageVariantStockResolver.displayStockQty(item, holderStock)));
        }
        return display;
    }

    private Map<String, Item> loadItemsById(String businessId, Collection<String> itemIds) {
        if (itemIds == null || itemIds.isEmpty()) {
            return Map.of();
        }
        Map<String, Item> out = new HashMap<>();
        for (Item item : itemRepository.findAllById(itemIds)) {
            if (businessId.equals(item.getBusinessId()) && item.getDeletedAt() == null) {
                out.put(item.getId(), item);
            }
        }
        return out;
    }

    private static BigDecimal dayQty(Map<LocalDate, ItemDailyRollup> byDay, LocalDate day) {
        ItemDailyRollup row = byDay.get(day);
        return row == null ? QTY_ZERO : qtyOrZero(row.getQty());
    }

    private static BigDecimal dayRev(Map<LocalDate, ItemDailyRollup> byDay, LocalDate day) {
        ItemDailyRollup row = byDay.get(day);
        return row == null ? ZERO : moneyOrZero(row.getRevenue());
    }

    private static BigDecimal sumQty(Map<LocalDate, ItemDailyRollup> byDay, LocalDate from, LocalDate to) {
        BigDecimal total = QTY_ZERO;
        for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
            total = total.add(dayQty(byDay, d));
        }
        return total;
    }

    private static BigDecimal sumRev(Map<LocalDate, ItemDailyRollup> byDay, LocalDate from, LocalDate to) {
        BigDecimal total = ZERO;
        for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
            total = total.add(dayRev(byDay, d));
        }
        return total;
    }

    private static BigDecimal qtyOrZero(BigDecimal v) {
        return v == null ? QTY_ZERO : v.setScale(4, RoundingMode.HALF_UP);
    }

    private static BigDecimal moneyOrZero(BigDecimal v) {
        return v == null ? ZERO : v.setScale(2, RoundingMode.HALF_UP);
    }

    @Transactional(readOnly = true)
    public List<RecentSaleRow> recentWebOrderLines(
            String businessId,
            LocalDate fromInclusive,
            LocalDate toInclusive,
            String branchId,
            String itemTypeId
    ) {
        ProfitWindow w = profitWindow(businessId, fromInclusive, toInclusive);
        Timestamp from = utcBound(w.startInclusive());
        Timestamp to = utcBound(w.endExclusive());
        String branchFilter = (branchId != null && !branchId.isBlank()) ? branchId : null;
        String typeFilter = blankToNull(itemTypeId);

        List<RecentSaleRow> out = new ArrayList<>();
        jdbc.query(
                Q_RECENT_WEB_ORDER_LINES,
                rs -> {
                    out.add(new RecentSaleRow(
                            rs.getString("sale_id"),
                            null,
                            rs.getTimestamp("sold_at").toInstant(),
                            rs.getString("cashier_name"),
                            rs.getString("customer_name"),
                            rs.getString("payment_method"),
                            rs.getString("payment_methods"),
                            rs.getString("item_id"),
                            rs.getString("item_name"),
                            rs.getString("item_sku"),
                            rs.getString("item_barcode"),
                            rs.getBigDecimal("quantity").setScale(4, RoundingMode.HALF_UP),
                            rs.getBigDecimal("unit_price").setScale(4, RoundingMode.HALF_UP),
                            rs.getBigDecimal("line_total").setScale(2, RoundingMode.HALF_UP),
                            rs.getBigDecimal("profit").setScale(2, RoundingMode.HALF_UP),
                            rs.getString("status"),
                            rs.getString("channel"),
                            false,
                            null,
                            null,
                            null,
                            null,
                            null
                    ));
                },
                businessId,
                from,
                to,
                branchFilter,
                branchFilter,
                typeFilter,
                typeFilter);
        return out;
    }

    @Transactional(readOnly = true)
    public List<PaymentMethodBreakdownRow> paymentsByMethod(
            String businessId,
            LocalDate fromInclusive,
            LocalDate toInclusive,
            String branchId,
            String itemTypeId
    ) {
        ProfitWindow w = profitWindow(businessId, fromInclusive, toInclusive);
        Timestamp from = utcBound(w.startInclusive());
        Timestamp to = utcBound(w.endExclusive());
        String branchFilter = (branchId != null && !branchId.isBlank()) ? branchId : null;
        String typeFilter = blankToNull(itemTypeId);

        List<PaymentMethodBreakdownRow> out = new ArrayList<>();
        jdbc.query(
                Q_PAYMENT_METHODS,
                rs -> {
                    out.add(new PaymentMethodBreakdownRow(
                            rs.getString("method"),
                            rs.getLong("txn_count"),
                            rs.getBigDecimal("total_amount").setScale(2, RoundingMode.HALF_UP)
                    ));
                },
                typeFilter,
                typeFilter,
                businessId,
                SalesConstants.SALE_STATUS_COMPLETED,
                SalesConstants.SALE_STATUS_REFUNDED,
                from,
                to,
                branchFilter,
                branchFilter,
                typeFilter,
                typeFilter);
        return out;
    }

    @Transactional(readOnly = true)
    public List<PaymentLedgerRow> paymentLedger(
            String businessId,
            LocalDate fromInclusive,
            LocalDate toInclusive,
            String branchId
    ) {
        ProfitWindow w = profitWindow(businessId, fromInclusive, toInclusive);
        Timestamp from = utcBound(w.startInclusive());
        Timestamp to = utcBound(w.endExclusive());
        String branchFilter = (branchId != null && !branchId.isBlank()) ? branchId : null;

        List<PaymentLedgerRow> out = new ArrayList<>();
        jdbc.query(
                Q_PAYMENT_LEDGER,
                rs -> {
                    long receiptNoRaw = rs.getLong("receipt_no");
                    Long receiptNo = rs.wasNull() ? null : receiptNoRaw;
                    out.add(new PaymentLedgerRow(
                            rs.getString("payment_id"),
                            rs.getString("sale_id"),
                            receiptNo,
                            rs.getTimestamp("sold_at").toInstant(),
                            rs.getString("method"),
                            rs.getBigDecimal("amount").setScale(2, RoundingMode.HALF_UP),
                            rs.getString("reference"),
                            rs.getInt("sort_order"),
                            rs.getString("status"),
                            rs.getString("branch_id"),
                            rs.getString("cashier_name"),
                            rs.getString("customer_name"),
                            rs.getBigDecimal("grand_total").setScale(2, RoundingMode.HALF_UP),
                            rs.getBoolean("mpesa_verified")
                    ));
                },
                businessId,
                SalesConstants.SALE_STATUS_COMPLETED,
                SalesConstants.SALE_STATUS_REFUNDED,
                from,
                to,
                branchFilter,
                branchFilter);
        return out;
    }

    @Transactional(readOnly = true)
    public List<StaffPerformanceRow> staffPerformance(
            String businessId,
            LocalDate fromInclusive,
            LocalDate toInclusive,
            String branchId,
            String itemTypeId
    ) {
        ProfitWindow w = profitWindow(businessId, fromInclusive, toInclusive);
        Timestamp from = utcBound(w.startInclusive());
        Timestamp to = utcBound(w.endExclusive());
        String branchFilter = (branchId != null && !branchId.isBlank()) ? branchId : null;
        String typeFilter = blankToNull(itemTypeId);

        List<StaffPerformanceRow> out = new ArrayList<>();
        jdbc.query(
                Q_STAFF_PERFORMANCE,
                rs -> {
                    out.add(new StaffPerformanceRow(
                            rs.getString("user_id"),
                            rs.getString("user_name"),
                            rs.getLong("sale_count"),
                            rs.getLong("item_count"),
                            rs.getBigDecimal("total_revenue").setScale(2, RoundingMode.HALF_UP),
                            rs.getBigDecimal("total_profit").setScale(2, RoundingMode.HALF_UP)
                    ));
                },
                businessId,
                SalesConstants.SALE_STATUS_COMPLETED,
                SalesConstants.SALE_STATUS_REFUNDED,
                from,
                to,
                branchFilter,
                branchFilter,
                typeFilter,
                typeFilter);
        return out;
    }

    @Transactional(readOnly = true)
    public List<ItemRevenueRow> itemsByProfit(
            String businessId,
            LocalDate fromInclusive,
            LocalDate toInclusive,
            String categoryId,
            String branchId,
            String itemTypeId,
            Integer limit
    ) {
        int cap = limit == null
                ? DEFAULT_PROFIT_ITEM_LIMIT
                : Math.max(1, Math.min(limit, MAX_PROFIT_ITEM_LIMIT));
        List<ItemRevenueRow> all = sortedItemsByProfit(
                businessId, profitWindow(businessId, fromInclusive, toInclusive), categoryId, branchId, itemTypeId);
        if (all.size() > cap) {
            return new ArrayList<>(all.subList(0, cap));
        }
        return all;
    }

    /**
     * Full per-item profit ranking for the window, highest profit first, with no cap.
     * Loss-makers sort to the tail, so callers that need them must use this rather than
     * {@link #itemsByProfit}, whose cap would truncate negatives away.
     */
    private List<ItemRevenueRow> sortedItemsByProfit(
            String businessId,
            ProfitWindow w,
            String categoryId,
            String branchId,
            String itemTypeId
    ) {
        Timestamp from = utcBound(w.startInclusive());
        Timestamp to = utcBound(w.endExclusive());
        String catFilter = blankToNull(categoryId);
        String branchFilter = blankToNull(branchId);
        String typeFilter = blankToNull(itemTypeId);

        Map<String, ItemAgg> byItem = new HashMap<>();
        jdbc.query(
                Q_ITEMS_FILTERED,
                rs -> {
                    String id = rs.getString("item_id");
                    String name = composedItemName(rs);
                    String sku = rs.getString("sku");
                    BigDecimal qty = rs.getBigDecimal("qty_sold").setScale(4, RoundingMode.HALF_UP);
                    BigDecimal gross = rs.getBigDecimal("gross").setScale(2, RoundingMode.HALF_UP);
                    BigDecimal profit = rs.getBigDecimal("profit_gross").setScale(2, RoundingMode.HALF_UP);
                    byItem.merge(id, new ItemAgg(name, sku, qty, gross, ZERO, profit, ZERO), SalesIntelligenceService::combineItem);
                },
                businessId,
                SalesConstants.SALE_STATUS_COMPLETED,
                SalesConstants.SALE_STATUS_REFUNDED,
                from,
                to,
                catFilter,
                catFilter,
                branchFilter,
                branchFilter,
                typeFilter,
                typeFilter);

        jdbc.query(
                Q_ITEMS_REFUNDS_FILTERED,
                rs -> {
                    String id = rs.getString("item_id");
                    BigDecimal qty = rs.getBigDecimal("qty_refunded").setScale(4, RoundingMode.HALF_UP);
                    BigDecimal refund = rs.getBigDecimal("refund_amt").setScale(2, RoundingMode.HALF_UP);
                    BigDecimal profit = rs.getBigDecimal("profit_refund").setScale(2, RoundingMode.HALF_UP);
                    byItem.merge(id, new ItemAgg(null, null, qty.negate(), ZERO, refund, ZERO, profit), SalesIntelligenceService::combineItem);
                },
                businessId,
                SalesConstants.REFUND_STATUS_COMPLETED,
                from,
                to,
                catFilter,
                catFilter,
                branchFilter,
                branchFilter,
                typeFilter,
                typeFilter);

        List<ItemRevenueRow> out = new ArrayList<>();
        for (Map.Entry<String, ItemAgg> e : byItem.entrySet()) {
            ItemAgg a = e.getValue();
            BigDecimal net = a.gross.subtract(a.refunds).setScale(2, RoundingMode.HALF_UP);
            BigDecimal netProfit = a.profitGross.subtract(a.profitRefunds).setScale(2, RoundingMode.HALF_UP);
            if (net.signum() == 0 && netProfit.signum() == 0) {
                continue;
            }
            out.add(new ItemRevenueRow(e.getKey(), a.name, a.sku, a.qty, a.gross, a.refunds, net, netProfit));
        }
        out.sort(Comparator.comparing(ItemRevenueRow::netProfit).reversed());
        return out;
    }

    /**
     * Items that lost money in the window, worst first, plus the reconciliation bridge —
     * for Hub “Why negative?”. See {@link MarginLeaksResponse}.
     */
    @Transactional(readOnly = true)
    public MarginLeaksResponse marginLeaks(
            String businessId,
            LocalDate fromInclusive,
            LocalDate toInclusive,
            String branchId,
            String itemTypeId,
            Integer limit
    ) {
        ProfitWindow w = profitWindow(businessId, fromInclusive, toInclusive);
        String branchFilter = blankToNull(branchId);
        String typeFilter = blankToNull(itemTypeId);
        int cap = limit == null
                ? DEFAULT_PROFIT_ITEM_LIMIT
                : Math.max(1, Math.min(limit, MAX_PROFIT_ITEM_LIMIT));
        // Full ranking (uncapped): loss-makers sort to the tail, so a capped fetch would drop them.
        List<ItemRevenueRow> all = sortedItemsByProfit(
                businessId, w, null, branchId, itemTypeId);
        List<ItemRevenueRow> losses = all.stream()
                .filter(r -> r.netProfit() != null && r.netProfit().signum() < 0)
                .sorted(Comparator.comparing(ItemRevenueRow::netProfit))
                .toList();
        BigDecimal totalLoss = losses.stream()
                .map(ItemRevenueRow::netProfit)
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .abs();
        List<ItemRevenueRow> shown = losses.size() > cap ? losses.subList(0, cap) : losses;
        Map<String, Item> soldItems = packContextById(businessId, shown);
        Map<String, String> parentNames = parentNamesForPacks(businessId, soldItems.values());
        List<MarginLeakRow> out = new ArrayList<>();
        for (ItemRevenueRow row : shown) {
            BigDecimal lossAbs = row.netProfit().abs();
            BigDecimal share = totalLoss.signum() == 0
                    ? BigDecimal.ZERO
                    : lossAbs.multiply(HUNDRED).divide(totalLoss, 1, RoundingMode.HALF_UP);
            List<String> reasons = new ArrayList<>();
            if (row.netRevenue() != null && row.netRevenue().signum() > 0) {
                reasons.add("below_cost");
            }
            if (row.refundAmount() != null && row.refundAmount().signum() > 0) {
                reasons.add("refund");
            }
            if (reasons.isEmpty()) {
                reasons.add("margin_loss");
            }
            Item sold = soldItems.get(row.itemId());
            BigDecimal unitsPerPack = null;
            String stockSourceName = null;
            if (sold != null && packageVariantStockResolver.sharesParentStock(sold)) {
                unitsPerPack = packageVariantStockResolver.unitsPerSale(sold);
                String parentId = sold.getVariantOfItemId();
                stockSourceName = parentId == null ? null : parentNames.get(parentId);
            }
            out.add(new MarginLeakRow(
                    row.itemId(),
                    row.itemName(),
                    row.sku(),
                    row.quantitySold(),
                    row.netRevenue(),
                    row.netProfit(),
                    share,
                    List.copyOf(reasons),
                    unitsPerPack,
                    stockSourceName));
        }
        BigDecimal listedProfit = all.stream()
                .map(ItemRevenueRow::netProfit)
                .filter(p -> p != null)
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .setScale(2, RoundingMode.HALF_UP);
        MarginBridge bridge = marginBridge(businessId, w, branchFilter, typeFilter);
        return new MarginLeaksResponse(
                w.from(),
                w.to(),
                branchFilter,
                bridge.grossProfit(),
                listedProfit,
                bridge.refundsInWindow(),
                bridge.removedItemsProfit(),
                bridge.airtimeProfit(),
                List.copyOf(out));
    }

    private record MarginBridge(
            BigDecimal grossProfit,
            BigDecimal refundsInWindow,
            BigDecimal removedItemsProfit,
            BigDecimal airtimeProfit) {
    }

    /**
     * Components the card counts but the item list cannot attribute to a live catalog item,
     * so the drawer can reconcile: {@code grossProfit = listed + refunds + removed + airtime}.
     */
    private MarginBridge marginBridge(
            String businessId,
            ProfitWindow w,
            String branchFilter,
            String typeFilter
    ) {
        Timestamp fromDate = utcBound(w.startInclusive());
        Timestamp toDate = utcBound(w.endExclusive());
        BigDecimal[] totals = {ZERO, ZERO, ZERO};
        jdbc.query(
                Q_MARGIN_BRIDGE,
                rs -> {
                    totals[0] = rs.getBigDecimal("total_profit").setScale(2, RoundingMode.HALF_UP);
                    totals[1] = rs.getBigDecimal("airtime_profit").setScale(2, RoundingMode.HALF_UP);
                    totals[2] = rs.getBigDecimal("removed_profit").setScale(2, RoundingMode.HALF_UP);
                },
                businessId,
                SalesConstants.SALE_STATUS_COMPLETED,
                SalesConstants.SALE_STATUS_REFUNDED,
                fromDate,
                toDate,
                branchFilter,
                branchFilter,
                typeFilter,
                typeFilter);
        BigDecimal[] refunds = {ZERO};
        jdbc.query(
                Q_MARGIN_BRIDGE_REFUNDS,
                rs -> {
                    refunds[0] = rs.getBigDecimal("profit_refund").setScale(2, RoundingMode.HALF_UP);
                },
                businessId,
                SalesConstants.REFUND_STATUS_COMPLETED,
                fromDate,
                toDate,
                branchFilter,
                branchFilter,
                typeFilter,
                typeFilter);
        return new MarginBridge(totals[0], refunds[0], totals[2], totals[1]);
    }

    private Map<String, Item> packContextById(String businessId, List<ItemRevenueRow> rows) {
        List<String> ids = rows.stream().map(ItemRevenueRow::itemId).filter(id -> id != null && !id.isBlank()).toList();
        if (ids.isEmpty()) {
            return Map.of();
        }
        return itemRepository.findByIdInAndBusinessIdAndDeletedAtIsNull(ids, businessId).stream()
                .collect(Collectors.toMap(Item::getId, item -> item, (a, b) -> a));
    }

    private Map<String, String> parentNamesForPacks(String businessId, Collection<Item> soldItems) {
        List<String> parentIds = soldItems.stream()
                .filter(packageVariantStockResolver::sharesParentStock)
                .map(Item::getVariantOfItemId)
                .filter(id -> id != null && !id.isBlank())
                .distinct()
                .toList();
        if (parentIds.isEmpty()) {
            return Map.of();
        }
        Map<String, String> names = new HashMap<>();
        for (Item parent : itemRepository.findByIdInAndBusinessIdAndDeletedAtIsNull(parentIds, businessId)) {
            String name = parent.getName();
            if (name != null && !name.isBlank()) {
                names.put(parent.getId(), name.trim());
            }
        }
        return names;
    }

    @Transactional(readOnly = true)
    public List<BranchCogsRow> cogsByBranch(
            String businessId,
            LocalDate fromInclusive,
            LocalDate toInclusive,
            String categoryId,
            String branchId,
            String itemTypeId
    ) {
        ProfitWindow w = profitWindow(businessId, fromInclusive, toInclusive);
        Timestamp from = utcBound(w.startInclusive());
        Timestamp to = utcBound(w.endExclusive());
        String catFilter = blankToNull(categoryId);
        String branchFilter = blankToNull(branchId);
        String typeFilter = blankToNull(itemTypeId);

        Map<String, BranchCogsAgg> byBranch = new HashMap<>();
        jdbc.query(
                Q_COGS_BY_BRANCH,
                rs -> {
                    String id = rs.getString("branch_id");
                    String name = rs.getString("branch_name");
                    BigDecimal cogs = rs.getBigDecimal("cogs").setScale(2, RoundingMode.HALF_UP);
                    byBranch.merge(id, new BranchCogsAgg(name, cogs, ZERO), SalesIntelligenceService::combineBranchCogs);
                },
                businessId,
                SalesConstants.SALE_STATUS_COMPLETED,
                SalesConstants.SALE_STATUS_REFUNDED,
                from,
                to,
                catFilter,
                catFilter,
                branchFilter,
                branchFilter,
                typeFilter,
                typeFilter);

        jdbc.query(
                Q_COGS_REFUNDS_BY_BRANCH,
                rs -> {
                    String id = rs.getString("branch_id");
                    BigDecimal refund = rs.getBigDecimal("cogs_refund").setScale(2, RoundingMode.HALF_UP);
                    byBranch.merge(id, new BranchCogsAgg(null, ZERO, refund), SalesIntelligenceService::combineBranchCogs);
                },
                businessId,
                SalesConstants.REFUND_STATUS_COMPLETED,
                from,
                to,
                catFilter,
                catFilter,
                branchFilter,
                branchFilter,
                typeFilter,
                typeFilter);

        List<BranchCogsRow> out = new ArrayList<>();
        for (Map.Entry<String, BranchCogsAgg> e : byBranch.entrySet()) {
            BranchCogsAgg a = e.getValue();
            BigDecimal net = a.cogs.subtract(a.refunds).setScale(2, RoundingMode.HALF_UP);
            if (net.signum() == 0) {
                continue;
            }
            out.add(new BranchCogsRow(e.getKey(), a.name != null ? a.name : e.getKey(), net));
        }
        out.sort(Comparator.comparing(BranchCogsRow::cogs).reversed());
        return out;
    }

    @Transactional(readOnly = true)
    public CustomerTrendResponse customersByMonth(
            String businessId,
            LocalDate fromInclusive,
            LocalDate toInclusive,
            String branchId
    ) {
        ProfitWindow w = profitWindow(businessId, fromInclusive, toInclusive);
        Timestamp from = utcBound(w.startInclusive());
        Timestamp to = utcBound(w.endExclusive());
        String branchFilter = blankToNull(branchId);

        List<MonthlyCustomerRow> months = new ArrayList<>();
        YearMonth firstMonth = YearMonth.from(w.from());
        YearMonth lastMonth = YearMonth.from(w.to());
        for (YearMonth ym = firstMonth; !ym.isAfter(lastMonth); ym = ym.plusMonths(1)) {
            Instant monthStart = ym.atDay(1).atStartOfDay(businessZone(businessId)).toInstant();
            Instant monthEnd = ym.plusMonths(1).atDay(1).atStartOfDay(businessZone(businessId)).toInstant();
            Timestamp mFrom = utcBound(monthStart.isBefore(w.startInclusive()) ? w.startInclusive() : monthStart);
            Timestamp mTo = utcBound(monthEnd.isAfter(w.endExclusive()) ? w.endExclusive() : monthEnd);
            Long count = jdbc.queryForObject(
                    Q_CUSTOMERS_DISTINCT, Long.class,
                    businessId, SalesConstants.SALE_STATUS_COMPLETED, SalesConstants.SALE_STATUS_REFUNDED,
                    mFrom, mTo, branchFilter, branchFilter);
            months.add(new MonthlyCustomerRow(ym.getYear(), ym.getMonthValue(), count == null ? 0L : count));
        }

        Long total = jdbc.queryForObject(
                Q_CUSTOMERS_DISTINCT, Long.class,
                businessId, SalesConstants.SALE_STATUS_COMPLETED, SalesConstants.SALE_STATUS_REFUNDED,
                from, to, branchFilter, branchFilter);
        return new CustomerTrendResponse(total == null ? 0L : total, months);
    }

    @Transactional(readOnly = true)
    public CustomerSpendResponse customerSpend(
            String businessId,
            LocalDate fromInclusive,
            LocalDate toInclusive,
            String branchId,
            Integer limit
    ) {
        ProfitWindow w = profitWindow(businessId, fromInclusive, toInclusive);
        Timestamp from = utcBound(w.startInclusive());
        Timestamp to = utcBound(w.endExclusive());
        ZoneId zone = businessZone(businessId);
        LocalDate asOf = w.to();
        String branchFilter = blankToNull(branchId);
        int rowLimit = limit == null
                ? DEFAULT_CUSTOMER_SPEND_LIMIT
                : Math.max(1, Math.min(limit, MAX_CUSTOMER_SPEND_LIMIT));

        record Agg(
                String customerId,
                Long customerNo,
                String name,
                String firstName,
                String lastName,
                String origin,
                long saleCount,
                BigDecimal spend,
                LocalDate firstVisit,
                LocalDate lastVisit,
                String maskedMsisdn,
                Boolean phoneVerified,
                boolean wholesalePinned
        ) {
        }

        List<Agg> aggs = new ArrayList<>();
        jdbc.query(
                Q_CUSTOMER_SPEND,
                rs -> {
                    long customerNo = rs.getLong("customer_no");
                    Long customerNoOrNull = rs.wasNull() ? null : customerNo;
                    LocalDate firstVisit = businessDate(rs.getTimestamp("first_visit_at"), zone);
                    LocalDate lastVisit = businessDate(rs.getTimestamp("last_visit_at"), zone);
                    Boolean phoneVerified = rs.getObject("phone_verified") == null
                            ? null
                            : rs.getBoolean("phone_verified");
                    BigDecimal spend = rs.getBigDecimal("spend");
                    aggs.add(new Agg(
                            rs.getString("customer_id"),
                            customerNoOrNull,
                            rs.getString("name"),
                            rs.getString("first_name"),
                            rs.getString("last_name"),
                            rs.getString("origin"),
                            rs.getLong("sale_count"),
                            spend == null ? ZERO : spend.setScale(2, RoundingMode.HALF_UP),
                            firstVisit,
                            lastVisit,
                            rs.getString("masked_msisdn"),
                            phoneVerified,
                            rs.getBoolean("wholesale_pinned")));
                },
                businessId,
                SalesConstants.SALE_STATUS_COMPLETED,
                SalesConstants.SALE_STATUS_REFUNDED,
                from,
                to,
                branchFilter,
                branchFilter);

        Map<String, Set<LocalDate>> visitsByCustomer = new HashMap<>();
        jdbc.query(
                Q_CUSTOMER_VISIT_DAYS,
                rs -> {
                    LocalDate d = businessDate(rs.getTimestamp("sold_at"), zone);
                    visitsByCustomer
                            .computeIfAbsent(rs.getString("customer_id"), k -> new LinkedHashSet<>())
                            .add(d);
                },
                businessId,
                SalesConstants.SALE_STATUS_COMPLETED,
                SalesConstants.SALE_STATUS_REFUNDED,
                from,
                to,
                branchFilter,
                branchFilter);

        long walkInCount = 0L;
        BigDecimal walkInSpend = ZERO;
        List<Map<String, Object>> walkIn = jdbc.queryForList(
                Q_WALK_IN_SPEND,
                businessId,
                SalesConstants.SALE_STATUS_COMPLETED,
                SalesConstants.SALE_STATUS_REFUNDED,
                from,
                to,
                branchFilter,
                branchFilter);
        if (!walkIn.isEmpty()) {
            Object count = walkIn.get(0).get("sale_count");
            Object spend = walkIn.get(0).get("spend");
            walkInCount = count instanceof Number n ? n.longValue() : 0L;
            walkInSpend = spend instanceof BigDecimal bd
                    ? bd.setScale(2, RoundingMode.HALF_UP)
                    : (spend instanceof Number n
                            ? BigDecimal.valueOf(n.doubleValue()).setScale(2, RoundingMode.HALF_UP)
                            : ZERO);
        }

        BigDecimal identifiedSpend = ZERO;
        long identifiedSaleCount = 0L;
        List<CustomerSpendMath.SpendRank> ranks = new ArrayList<>();
        for (Agg agg : aggs) {
            identifiedSpend = identifiedSpend.add(agg.spend());
            identifiedSaleCount += agg.saleCount();
            ranks.add(new CustomerSpendMath.SpendRank(
                    agg.customerId(), agg.spend(), agg.saleCount(), agg.lastVisit()));
        }
        Set<String> champions = CustomerSpendMath.championIds(ranks, asOf);

        List<CustomerSpendRow> built = new ArrayList<>();
        for (Agg agg : aggs) {
            CustomerSpendMath.Rhythm rhythm = CustomerSpendMath.rhythm(
                    new ArrayList<>(visitsByCustomer.getOrDefault(agg.customerId(), Set.of())), asOf);
            Integer daysSince = agg.lastVisit() == null
                    ? null
                    : (int) ChronoUnit.DAYS.between(agg.lastVisit(), asOf);
            BigDecimal avgBasket = agg.saleCount() <= 0
                    ? ZERO
                    : agg.spend().divide(BigDecimal.valueOf(agg.saleCount()), 2, RoundingMode.HALF_UP);
            String cohort = champions.contains(agg.customerId())
                    ? "champion"
                    : CustomerSpendMath.cohort(agg.saleCount(), agg.firstVisit(), agg.lastVisit(), asOf);
            String masked = agg.maskedMsisdn();
            built.add(new CustomerSpendRow(
                    0,
                    agg.customerId(),
                    agg.customerNo(),
                    CustomerSpendMath.displayName(agg.firstName(), agg.lastName(), agg.name()),
                    agg.origin() == null ? "" : agg.origin(),
                    masked != null ? MaskedMsisdn.displayMasked(masked) : null,
                    agg.phoneVerified(),
                    agg.saleCount(),
                    rhythm.visitDays(),
                    agg.spend(),
                    avgBasket,
                    CustomerSpendMath.sharePct(agg.spend(), identifiedSpend),
                    agg.firstVisit(),
                    agg.lastVisit(),
                    daysSince,
                    rhythm.weekStreak(),
                    rhythm.longestWeekStreak(),
                    rhythm.cadence(),
                    rhythm.favoriteWeekday(),
                    cohort,
                    agg.wholesalePinned()));
        }

        built.sort(Comparator
                .comparing(CustomerSpendRow::spend, Comparator.nullsLast(Comparator.reverseOrder()))
                .thenComparing(CustomerSpendRow::saleCount, Comparator.reverseOrder())
                .thenComparing(CustomerSpendRow::name, Comparator.nullsLast(String::compareToIgnoreCase)));

        boolean truncated = built.size() > rowLimit;
        if (truncated) {
            built = new ArrayList<>(built.subList(0, rowLimit));
        }
        List<CustomerSpendRow> ranked = new ArrayList<>(built.size());
        for (int i = 0; i < built.size(); i++) {
            CustomerSpendRow row = built.get(i);
            ranked.add(new CustomerSpendRow(
                    i + 1,
                    row.customerId(),
                    row.customerNo(),
                    row.name(),
                    row.origin(),
                    row.maskedHint(),
                    row.phoneVerified(),
                    row.saleCount(),
                    row.visitDays(),
                    row.spend(),
                    row.avgBasket(),
                    row.sharePct(),
                    row.firstVisit(),
                    row.lastVisit(),
                    row.daysSinceLastVisit(),
                    row.weekStreak(),
                    row.longestWeekStreak(),
                    row.cadence(),
                    row.favoriteWeekday(),
                    row.cohort(),
                    row.wholesalePinned()));
        }

        return new CustomerSpendResponse(
                asOf,
                aggs.size(),
                identifiedSaleCount,
                identifiedSpend,
                walkInCount,
                walkInSpend,
                truncated,
                ranked);
    }

    /** Capture health (scope §8.5): % of completed sales carrying a customer, by tender. */
    @Transactional(readOnly = true)
    public CaptureHealthResponse captureHealth(
            String businessId,
            LocalDate fromInclusive,
            LocalDate toInclusive,
            String branchId
    ) {
        ProfitWindow w = profitWindow(businessId, fromInclusive, toInclusive);
        Timestamp from = utcBound(w.startInclusive());
        Timestamp to = utcBound(w.endExclusive());
        String branchFilter = blankToNull(branchId);

        long[] totals = {0L, 0L};
        jdbc.query(
                Q_CAPTURE_TOTAL,
                rs -> {
                    totals[0] = rs.getLong("total_sales");
                    totals[1] = rs.getLong("identified_sales");
                },
                businessId,
                SalesConstants.SALE_STATUS_COMPLETED,
                SalesConstants.SALE_STATUS_REFUNDED,
                from,
                to,
                branchFilter,
                branchFilter);

        // Tender buckets: cash / mpesa / tab, everything else lumped together.
        // A split-tender sale counts in every bucket it used.
        Map<String, long[]> byTender = new LinkedHashMap<>();
        jdbc.query(
                Q_CAPTURE_BY_TENDER,
                rs -> {
                    String bucket = tenderBucket(rs.getString("method"));
                    long[] agg = byTender.computeIfAbsent(bucket, k -> new long[2]);
                    agg[0] += rs.getLong("total_sales");
                    agg[1] += rs.getLong("identified_sales");
                },
                businessId,
                SalesConstants.SALE_STATUS_COMPLETED,
                SalesConstants.SALE_STATUS_REFUNDED,
                from,
                to,
                branchFilter,
                branchFilter);

        List<CaptureHealthResponse.TenderSplit> tenders = new ArrayList<>();
        for (String bucket : List.of("cash", "mpesa", "tab", "other")) {
            long[] agg = byTender.get(bucket);
            if (agg == null || agg[0] <= 0) {
                continue;
            }
            tenders.add(new CaptureHealthResponse.TenderSplit(
                    bucket,
                    agg[0],
                    agg[1],
                    linkedPct(agg[1], agg[0])));
        }

        return new CaptureHealthResponse(
                w.from(),
                w.to(),
                totals[0],
                totals[1],
                linkedPct(totals[1], totals[0]),
                List.copyOf(tenders));
    }

    private static BigDecimal linkedPct(long identified, long total) {
        if (total <= 0) {
            return BigDecimal.ZERO.setScale(1, RoundingMode.HALF_UP);
        }
        return BigDecimal.valueOf(identified)
                .multiply(BigDecimal.valueOf(100))
                .divide(BigDecimal.valueOf(total), 1, RoundingMode.HALF_UP);
    }

    private static String tenderBucket(String method) {
        String m = method == null ? "" : method.trim().toLowerCase();
        if (m.equals(SalesConstants.PAYMENT_METHOD_CASH)) {
            return "cash";
        }
        if (m.contains("mpesa")) {
            return "mpesa";
        }
        if (m.equals(SalesConstants.PAYMENT_METHOD_CUSTOMER_CREDIT)) {
            return "tab";
        }
        return "other";
    }

    private static final String Q_CUSTOMERS_BY_PRODUCT = """
            SELECT c.id AS customer_id,
                   c.customer_no,
                   c.name,
                   (SELECT p.phone
                      FROM customer_phones p
                     WHERE p.customer_id = c.id
                       AND p.business_id = c.business_id
                       AND p.phone IS NOT NULL
                       AND p.phone <> ''
                     ORDER BY p.is_primary DESC, p.created_at ASC
                     LIMIT 1) AS primary_phone,
                   COUNT(DISTINCT s.id) AS purchase_count,
                   COALESCE(SUM(sil.line_total), 0) AS spend_on_item,
                   MAX(s.sold_at) AS last_purchase_at
              FROM sales s
              JOIN sale_items sil ON sil.sale_id = s.id
              JOIN customers c ON c.id = s.customer_id AND c.business_id = s.business_id
             WHERE s.business_id = ?
               AND sil.item_id = ?
               AND s.status IN (?, ?)
               AND s.sold_at >= ? AND s.sold_at < ?
               AND s.customer_id IS NOT NULL
               AND c.deleted_at IS NULL
               AND c.anonymised_at IS NULL
               AND (? IS NULL OR s.branch_id = ?)
             GROUP BY c.id, c.customer_no, c.name
             ORDER BY last_purchase_at DESC
             LIMIT ?
            """;

    public static final String MEDICINE_BUYERS_REFUSED =
            "This product is a medicine. Kiosk does not list the customers who bought a medicine.";

    @Transactional(readOnly = true)
    public List<CustomerProductSegmentRow> customersByProduct(
            String businessId,
            String itemId,
            LocalDate fromInclusive,
            LocalDate toInclusive,
            String branchId,
            Integer limit
    ) {
        if (itemId == null || itemId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "itemId is required");
        }
        var product = itemRepository.findByIdAndBusinessIdAndDeletedAtIsNull(itemId.trim(), businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Product not found"));
        // Who bought a medicine is health data: it is never listed, exported or used as an audience.
        if (!medicineRegistry.medicineItemIds(businessId, List.of(product)).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, MEDICINE_BUYERS_REFUSED);
        }
        ProfitWindow w = profitWindow(businessId, fromInclusive, toInclusive);
        Timestamp from = utcBound(w.startInclusive());
        Timestamp to = utcBound(w.endExclusive());
        String branchFilter = blankToNull(branchId);
        int rowLimit = limit == null ? 200 : Math.max(1, Math.min(limit, 500));

        List<CustomerProductSegmentRow> out = new ArrayList<>();
        jdbc.query(
                Q_CUSTOMERS_BY_PRODUCT,
                rs -> {
                    long customerNo = rs.getLong("customer_no");
                    Long customerNoOrNull = rs.wasNull() ? null : customerNo;
                    BigDecimal spend = rs.getBigDecimal("spend_on_item");
                    out.add(new CustomerProductSegmentRow(
                            rs.getString("customer_id"),
                            customerNoOrNull,
                            rs.getString("name"),
                            rs.getString("primary_phone"),
                            rs.getLong("purchase_count"),
                            spend == null ? ZERO : spend.setScale(2, RoundingMode.HALF_UP),
                            rs.getTimestamp("last_purchase_at").toInstant()));
                },
                businessId,
                itemId.trim(),
                SalesConstants.SALE_STATUS_COMPLETED,
                SalesConstants.SALE_STATUS_REFUNDED,
                from,
                to,
                branchFilter,
                branchFilter,
                rowLimit);
        return out;
    }

    private static BranchCogsAgg combineBranchCogs(BranchCogsAgg a, BranchCogsAgg b) {
        return new BranchCogsAgg(
                a.name != null ? a.name : b.name,
                a.cogs.add(b.cogs),
                a.refunds.add(b.refunds));
    }

    private static final class BranchCogsAgg {
        final String name;
        final BigDecimal cogs;
        final BigDecimal refunds;

        BranchCogsAgg(String name, BigDecimal cogs, BigDecimal refunds) {
            this.name = name;
            this.cogs = cogs;
            this.refunds = refunds;
        }
    }

    private static String blankToNull(String value) {
        return value != null && !value.isBlank() ? value.trim() : null;
    }

    /**
     * Sales history title: prefer the title frozen on the sale line at checkout, then fall
     * back to the live canonical composition for rows written before the snapshot existed.
     */
    private static String recentSaleItemName(java.sql.ResultSet rs) throws java.sql.SQLException {
        String snapshot = blankToNull(rs.getString("display_name"));
        if (snapshot != null) {
            return snapshot;
        }
        return composedItemName(rs);
    }

    /**
     * Same shelf title as POS receipts ({@link ProductDisplayName#forVariant}): parent + option
     * (variant name / size / stored composed name), never a bare family or bare option alone.
     */
    private static String composedItemName(java.sql.ResultSet rs) throws java.sql.SQLException {
        Item item = new Item();
        item.setName(rs.getString("item_name"));
        item.setVariantName(rs.getString("variant_name"));
        item.setSize(rs.getString("item_size"));
        item.setSku(rs.getString("item_sku"));
        String parentName = blankToNull(rs.getString("parent_name"));
        if (parentName != null) {
            item.setVariantOfItemId("parent");
        }
        String composed = ProductDisplayName.forVariant(item, parentName);
        if (!composed.isBlank()) {
            return composed;
        }
        return firstNonBlank(item.getName(), item.getVariantName());
    }

    private String composedItemName(Item item) {
        if (item == null) {
            return "";
        }
        String parentName = null;
        String parentId = item.getVariantOfItemId();
        if (parentId != null && !parentId.isBlank() && item.getBusinessId() != null) {
            parentName = itemRepository.findByIdAndBusinessIdAndDeletedAtIsNull(parentId, item.getBusinessId())
                    .map(Item::getName)
                    .orElse(null);
        }
        String composed = ProductDisplayName.forVariant(item, parentName);
        return composed.isBlank() ? (item.getName() != null ? item.getName() : "") : composed;
    }

    private static String firstNonBlank(String preferred, String fallback) {
        if (preferred != null && !preferred.isBlank()) {
            return preferred.trim();
        }
        if (fallback != null && !fallback.isBlank()) {
            return fallback.trim();
        }
        return "";
    }

    /**
     * Completed checkouts in the business-local day window, one row per sale, bucketed
     * into clock hours. A department filter counts a sale when it has a line in that
     * department and uses that department's line total, not the whole basket.
     */
    @Transactional(readOnly = true)
    public SalesByHourResponse salesByHour(
            String businessId,
            LocalDate fromInclusive,
            LocalDate toInclusive,
            String branchId,
            String itemTypeId
    ) {
        ProfitWindow w = profitWindow(businessId, fromInclusive, toInclusive);
        Timestamp from = utcBound(w.startInclusive());
        Timestamp to = utcBound(w.endExclusive());
        String branchFilter = blankToNull(branchId);
        String typeFilter = blankToNull(itemTypeId);
        ZoneId zone = businessZone(businessId);

        List<Stamp> stamps = new ArrayList<>();
        if (typeFilter == null) {
            jdbc.query(
                    """
                    SELECT s.id AS sale_id,
                           s.receipt_no,
                           s.sold_at,
                           s.grand_total AS amount,
                           COALESCE(NULLIF(TRIM(u.name), ''), u.email, '') AS cashier_name,
                           (SELECT CASE
                                WHEN COUNT(DISTINCT sp.method) > 1 THEN 'split'
                                ELSE COALESCE(MAX(sp.method), 'unknown')
                            END
                              FROM sale_payments sp
                             WHERE sp.sale_id = s.id) AS payment_method
                      FROM sales s
                 LEFT JOIN users u ON u.id = s.sold_by
                                   AND u.business_id = s.business_id
                                   AND u.deleted_at IS NULL
                     WHERE s.business_id = ?
                       AND s.status = ?
                       AND s.sold_at >= ? AND s.sold_at < ?
                       AND (? IS NULL OR s.branch_id = ?)
                  ORDER BY s.sold_at ASC
                    """,
                    rs -> {
                        long receiptNo = rs.getLong("receipt_no");
                        Long receiptNoOrNull = rs.wasNull() ? null : receiptNo;
                        stamps.add(new Stamp(
                                rs.getString("sale_id"),
                                receiptNoOrNull,
                                rs.getTimestamp("sold_at").toInstant(),
                                rs.getString("cashier_name"),
                                rs.getString("payment_method"),
                                rs.getBigDecimal("amount")
                        ));
                    },
                    businessId,
                    SalesConstants.SALE_STATUS_COMPLETED,
                    from,
                    to,
                    branchFilter,
                    branchFilter
            );
        } else {
            jdbc.query(
                    """
                    SELECT s.id AS sale_id,
                           s.receipt_no,
                           s.sold_at,
                           COALESCE(SUM(sil.line_total), 0) AS amount,
                           COALESCE(NULLIF(TRIM(u.name), ''), u.email, '') AS cashier_name,
                           (SELECT CASE
                                WHEN COUNT(DISTINCT sp.method) > 1 THEN 'split'
                                ELSE COALESCE(MAX(sp.method), 'unknown')
                            END
                              FROM sale_payments sp
                             WHERE sp.sale_id = s.id) AS payment_method
                      FROM sales s
                      JOIN sale_items sil ON sil.sale_id = s.id
                      JOIN items i ON i.id = sil.item_id
                                   AND i.business_id = s.business_id
                                   AND i.deleted_at IS NULL
                 LEFT JOIN users u ON u.id = s.sold_by
                                   AND u.business_id = s.business_id
                                   AND u.deleted_at IS NULL
                     WHERE s.business_id = ?
                       AND s.status = ?
                       AND s.sold_at >= ? AND s.sold_at < ?
                       AND (? IS NULL OR s.branch_id = ?)
                       AND i.item_type_id = ?
                  GROUP BY s.id, s.receipt_no, s.sold_at, u.name, u.email
                  ORDER BY s.sold_at ASC
                    """,
                    rs -> {
                        long receiptNo = rs.getLong("receipt_no");
                        Long receiptNoOrNull = rs.wasNull() ? null : receiptNo;
                        stamps.add(new Stamp(
                                rs.getString("sale_id"),
                                receiptNoOrNull,
                                rs.getTimestamp("sold_at").toInstant(),
                                rs.getString("cashier_name"),
                                rs.getString("payment_method"),
                                rs.getBigDecimal("amount")
                        ));
                    },
                    businessId,
                    SalesConstants.SALE_STATUS_COMPLETED,
                    from,
                    to,
                    branchFilter,
                    branchFilter,
                    typeFilter
            );
        }
        return HourlySalesBuckets.build(stamps, zone);
    }

    private static LocalDate[] resolveWindow(LocalDate fromInclusive, LocalDate toInclusive) {
        LocalDate toEx = toInclusive != null ? toInclusive : LocalDate.now(ZoneOffset.UTC);
        LocalDate fromEx = fromInclusive != null ? fromInclusive : toEx.minusDays(90);
        if (fromEx.isAfter(toEx)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid date range");
        }
        return new LocalDate[] {fromEx, toEx};
    }

    /**
     * Business-zone day window as half-open instants. Profit queries must use this so they slice
     * sales the same way the Hub pulse / P&amp;L do — {@code CAST(sold_at AS DATE)} reads UTC and
     * drifts the +/-3 h around local midnight.
     */
    private record ProfitWindow(LocalDate from, LocalDate to, Instant startInclusive, Instant endExclusive) {
    }

    private ProfitWindow profitWindow(String businessId, LocalDate fromInclusive, LocalDate toInclusive) {
        ZoneId zone = businessZone(businessId);
        LocalDate to = toInclusive != null ? toInclusive : LocalDate.now(zone);
        LocalDate from = fromInclusive != null ? fromInclusive : to.minusDays(90);
        if (from.isAfter(to)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid date range");
        }
        return new ProfitWindow(
                from,
                to,
                from.atStartOfDay(zone).toInstant(),
                to.plusDays(1).atStartOfDay(zone).toInstant());
    }

    private ZoneId businessZone(String businessId) {
        return BusinessTimeZones.of(businessRepository.findById(businessId).orElse(null));
    }

    /** Business-local date for a stored timestamp, whatever zone the JDBC session reads in. */
    private static LocalDate businessDate(Timestamp ts, ZoneId zone) {
        return ts == null ? null : ts.toInstant().atZone(zone).toLocalDate();
    }

    /** UTC-anchored binding for a TIMESTAMP column (same pattern as {@code qtySoldSince}). */
    private static Timestamp utcBound(Instant instant) {
        return Timestamp.from(instant);
    }

    private static Agg combineAgg(Agg a, Agg b) {
        return new Agg(
                a.name != null ? a.name : b.name,
                a.gross.add(b.gross),
                a.refunds.add(b.refunds),
                a.profitGross.add(b.profitGross),
                a.profitRefunds.add(b.profitRefunds));
    }

    private static DailyAgg combineDaily(DailyAgg a, DailyAgg b) {
        return new DailyAgg(
                a.gross.add(b.gross),
                a.refunds.add(b.refunds),
                a.profitGross.add(b.profitGross),
                a.profitRefunds.add(b.profitRefunds));
    }

    private static ItemAgg combineItem(ItemAgg a, ItemAgg b) {
        return new ItemAgg(
                a.name != null ? a.name : b.name,
                a.sku != null ? a.sku : b.sku,
                a.qty.add(b.qty),
                a.gross.add(b.gross),
                a.refunds.add(b.refunds),
                a.profitGross.add(b.profitGross),
                a.profitRefunds.add(b.profitRefunds));
    }

    private static final class Agg {
        final String name;
        final BigDecimal gross;
        final BigDecimal refunds;
        final BigDecimal profitGross;
        final BigDecimal profitRefunds;

        Agg(String name, BigDecimal gross, BigDecimal refunds, BigDecimal profitGross, BigDecimal profitRefunds) {
            this.name = name;
            this.gross = gross;
            this.refunds = refunds;
            this.profitGross = profitGross;
            this.profitRefunds = profitRefunds;
        }
    }

    private static final class DailyAgg {
        final BigDecimal gross;
        final BigDecimal refunds;
        final BigDecimal profitGross;
        final BigDecimal profitRefunds;

        DailyAgg(BigDecimal gross, BigDecimal refunds, BigDecimal profitGross, BigDecimal profitRefunds) {
            this.gross = gross;
            this.refunds = refunds;
            this.profitGross = profitGross;
            this.profitRefunds = profitRefunds;
        }
    }

    private static final class ItemAgg {
        final String name;
        final String sku;
        final BigDecimal qty;
        final BigDecimal gross;
        final BigDecimal refunds;
        final BigDecimal profitGross;
        final BigDecimal profitRefunds;

        ItemAgg(String name, String sku, BigDecimal qty, BigDecimal gross, BigDecimal refunds,
                BigDecimal profitGross, BigDecimal profitRefunds) {
            this.name = name;
            this.sku = sku;
            this.qty = qty;
            this.gross = gross;
            this.refunds = refunds;
            this.profitGross = profitGross;
            this.profitRefunds = profitRefunds;
        }
    }
}
