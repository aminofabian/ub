package zelisline.ub.payments.application;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.springframework.stereotype.Service;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import zelisline.ub.payments.domain.GatewayStkPush;
import zelisline.ub.payments.domain.StkPushContextType;

/**
 * Reads the subject of each push (the pack, plan, domain, order, or till sale)
 * for the super-admin ledger. Reads are limited to the ids already on this page.
 * A till sale is attached only when it belongs to the same business.
 */
@Service
public class StkPushPurposeLookup {

    @PersistenceContext
    private EntityManager entityManager;

    public Map<String, StkPushPurpose> resolve(List<GatewayStkPush> rows) {
        if (rows == null || rows.isEmpty()) {
            return Map.of();
        }
        return StkPushPurposeDescriber.describe(rows, load(rows));
    }

    private StkPushPurposeFacts load(List<GatewayStkPush> rows) {
        Map<StkPushContextType, Set<String>> ids = new HashMap<>();
        for (GatewayStkPush row : rows) {
            if (row.getContextType() == null || row.getContextId() == null || row.getContextId().isBlank()) {
                continue;
            }
            ids.computeIfAbsent(row.getContextType(), k -> new HashSet<>()).add(row.getContextId().trim());
        }

        Map<String, Integer> sms = ints(
                "select id, credits from sms_credit_purchases where id in (:ids)",
                ids.get(StkPushContextType.SMS_CREDIT_PURCHASE));
        Map<String, StkPushPurposeFacts.SubscriptionRenewal> subscriptions = subscriptions(
                ids.get(StkPushContextType.SUBSCRIPTION_RENEWAL));
        Map<String, String> plans = subscriptions.isEmpty() ? Map.of() : planNames();
        Map<String, String> domains = strings(
                "select id, fqdn from domain_orders where id in (:ids)",
                ids.get(StkPushContextType.DOMAIN_ORDER));
        Map<String, StkPushPurposeFacts.DomainOffer> offers = offers(
                ids.get(StkPushContextType.DOMAIN_THEME_OFFER));
        Map<String, StkPushPurposeFacts.DesktopLicence> licences = licences(
                ids.get(StkPushContextType.DESKTOP_LICENSE_PURCHASE));
        Map<String, StkPushPurposeFacts.NamedSubject> webOrders = named(
                "select id, code, customer_name from web_orders where id in (:ids)",
                ids.get(StkPushContextType.WEB_ORDER));
        Map<String, List<StkPushPurposeFacts.ItemLine>> webLines = itemLines(
                """
                select order_id, item_name, variant_name, quantity, line_index
                  from web_order_lines
                 where order_id in (:ids)
                """,
                ids.get(StkPushContextType.WEB_ORDER),
                true);
        Map<String, StkPushPurposeFacts.CustomerPayment> customerPayments = customerPayments(ids);
        Map<String, StkPushPurposeFacts.AirtimeTopUp> airtime = airtime(
                ids.get(StkPushContextType.AIRTIME_ORDER));
        Map<String, StkPushPurposeFacts.NamedSubject> groceries = groceries(
                ids.get(StkPushContextType.GROCERY_INVOICE));
        Map<String, List<StkPushPurposeFacts.ItemLine>> groceryLines = itemLines(
                """
                select invoice_id, item_name, item_name, quantity, line_index
                  from grocery_invoice_lines
                 where invoice_id in (:ids)
                """,
                ids.get(StkPushContextType.GROCERY_INVOICE),
                false);

        TillIndex till = tillSales(rows, ids.get(StkPushContextType.POS_PAYMENT));

        return new StkPushPurposeFacts(
                sms,
                subscriptions,
                plans,
                domains,
                offers,
                licences,
                webOrders,
                webLines,
                customerPayments,
                airtime,
                groceries,
                groceryLines,
                till.byId(),
                till.byCode());
    }

    private Map<String, StkPushPurposeFacts.SubscriptionRenewal> subscriptions(Set<String> ids) {
        Map<String, StkPushPurposeFacts.SubscriptionRenewal> out = new HashMap<>();
        for (Object[] row : query("select id, tier_code, period_months from subscription_renewal_orders where id in (:ids)", ids)) {
            String id = text(row, 0);
            if (id == null) {
                continue;
            }
            out.put(id, new StkPushPurposeFacts.SubscriptionRenewal(text(row, 1), integer(row, 2)));
        }
        return out;
    }

    private Map<String, String> planNames() {
        Map<String, String> out = new HashMap<>();
        @SuppressWarnings("unchecked")
        List<Object[]> rows = entityManager
                .createNativeQuery("select tier_code, display_name from platform_subscription_plans")
                .getResultList();
        for (Object[] row : rows) {
            String code = text(row, 0);
            String name = text(row, 1);
            if (code != null && name != null) {
                out.put(code.toLowerCase(Locale.ROOT), name);
            }
        }
        return out;
    }

    private Map<String, StkPushPurposeFacts.DomainOffer> offers(Set<String> ids) {
        Map<String, StkPushPurposeFacts.DomainOffer> out = new HashMap<>();
        for (Object[] row : query(
                """
                select id, requested_domain, suggested_domain, theme_key
                  from domain_offer_orders
                 where id in (:ids)
                """,
                ids)) {
            String id = text(row, 0);
            if (id == null) {
                continue;
            }
            String domain = text(row, 1);
            if (domain == null) {
                domain = text(row, 2);
            }
            out.put(id, new StkPushPurposeFacts.DomainOffer(domain, text(row, 3)));
        }
        return out;
    }

    private Map<String, StkPushPurposeFacts.DesktopLicence> licences(Set<String> ids) {
        Map<String, StkPushPurposeFacts.DesktopLicence> out = new HashMap<>();
        for (Object[] row : query(
                "select id, plan_label, duration_days from desktop_license_orders where id in (:ids)",
                ids)) {
            String id = text(row, 0);
            if (id == null) {
                continue;
            }
            Integer days = row.length > 2 && row[2] != null ? integer(row, 2) : null;
            out.put(id, new StkPushPurposeFacts.DesktopLicence(text(row, 1), days));
        }
        return out;
    }

    private Map<String, StkPushPurposeFacts.CustomerPayment> customerPayments(
            Map<StkPushContextType, Set<String>> ids) {
        Set<String> wanted = new HashSet<>();
        Set<String> tabs = ids.get(StkPushContextType.CREDIT_AR);
        Set<String> wallets = ids.get(StkPushContextType.WALLET_INTENT);
        if (tabs != null) {
            wanted.addAll(tabs);
        }
        if (wallets != null) {
            wanted.addAll(wallets);
        }
        Map<String, StkPushPurposeFacts.CustomerPayment> out = new HashMap<>();
        for (Object[] row : query(
                """
                select i.id, i.purpose, c.name
                  from mpesa_stk_intents i
                  join credit_accounts a on a.id = i.credit_account_id
                  left join customers c
                    on c.id = a.customer_id and c.business_id = a.business_id
                 where i.id in (:ids)
                """,
                wanted)) {
            String id = text(row, 0);
            if (id == null) {
                continue;
            }
            out.put(id, new StkPushPurposeFacts.CustomerPayment(text(row, 1), text(row, 2)));
        }
        return out;
    }

    private Map<String, StkPushPurposeFacts.AirtimeTopUp> airtime(Set<String> ids) {
        Map<String, StkPushPurposeFacts.AirtimeTopUp> out = new HashMap<>();
        for (Object[] row : query(
                "select id, network, phone_number from airtime_orders where id in (:ids)",
                ids)) {
            String id = text(row, 0);
            if (id == null) {
                continue;
            }
            out.put(id, new StkPushPurposeFacts.AirtimeTopUp(text(row, 1), text(row, 2)));
        }
        return out;
    }

    private Map<String, StkPushPurposeFacts.NamedSubject> groceries(Set<String> ids) {
        Map<String, StkPushPurposeFacts.NamedSubject> out = new HashMap<>();
        for (Object[] row : query(
                """
                select g.id, g.barcode_code, c.name, g.customer_phone
                  from grocery_invoices g
                  left join customers c
                    on c.id = g.customer_id and c.business_id = g.business_id
                 where g.id in (:ids)
                """,
                ids)) {
            String id = text(row, 0);
            if (id == null) {
                continue;
            }
            String who = text(row, 2);
            if (who == null) {
                who = text(row, 3);
            }
            out.put(id, new StkPushPurposeFacts.NamedSubject(text(row, 1), who));
        }
        return out;
    }

    private TillIndex tillSales(List<GatewayStkPush> rows, Set<String> posContextIds) {
        Set<String> businessIds = new HashSet<>();
        Set<String> codes = new HashSet<>();
        Set<String> saleIds = new HashSet<>();
        if (posContextIds != null) {
            saleIds.addAll(posContextIds);
        }
        for (GatewayStkPush row : rows) {
            if (row.getContextType() != StkPushContextType.POS_PAYMENT
                    && row.getContextType() != StkPushContextType.STOREFRONT_CART) {
                continue;
            }
            if (row.getBusinessId() != null && !row.getBusinessId().isBlank()) {
                businessIds.add(row.getBusinessId().trim());
            }
            addCode(codes, row.getGatewayTransactionId());
            addCode(codes, row.getMerchantReference());
        }

        Map<String, SaleSeed> seeds = new HashMap<>();
        List<CodeLink> links = new ArrayList<>();
        if (!saleIds.isEmpty()) {
            for (Object[] row : query(
                    """
                    select s.id, s.business_id, s.receipt_no, c.name
                      from sales s
                      left join customers c
                        on c.id = s.customer_id and c.business_id = s.business_id
                     where s.id in (:ids)
                    """,
                    saleIds)) {
                SaleSeed seed = seed(row);
                if (seed != null && businessIds.contains(seed.businessId())) {
                    seeds.put(seed.saleId(), seed);
                }
            }
        }
        if (!codes.isEmpty() && !businessIds.isEmpty()) {
            Instant since = rows.stream()
                    .map(GatewayStkPush::getCreatedAt)
                    .filter(Objects::nonNull)
                    .min(Comparator.naturalOrder())
                    .map(at -> at.minus(Duration.ofDays(2)))
                    .orElse(null);
            String sql = """
                    select s.id, s.business_id, s.receipt_no, c.name,
                           upper(trim(sp.gateway_txn_id)), upper(trim(sp.reference))
                      from sale_payments sp
                      join sales s on s.id = sp.sale_id
                      left join customers c
                        on c.id = s.customer_id and c.business_id = s.business_id
                     where s.business_id in (:businessIds)
                       and (
                            upper(trim(sp.gateway_txn_id)) in (:codes)
                         or upper(trim(sp.reference)) in (:codes)
                       )
                    """;
            if (since != null) {
                sql += " and s.sold_at >= :since";
            }
            var matchedQuery = entityManager.createNativeQuery(sql)
                    .setParameter("businessIds", List.copyOf(businessIds))
                    .setParameter("codes", List.copyOf(codes));
            if (since != null) {
                matchedQuery.setParameter("since", since);
            }
            @SuppressWarnings("unchecked")
            List<Object[]> matched = matchedQuery.getResultList();
            for (Object[] row : matched) {
                SaleSeed seed = seed(row);
                if (seed == null || !businessIds.contains(seed.businessId())) {
                    continue;
                }
                seeds.putIfAbsent(seed.saleId(), seed);
                link(links, codes, seed, text(row, 4));
                link(links, codes, seed, text(row, 5));
            }
        }

        Map<String, List<StkPushPurposeFacts.ItemLine>> lines = saleItemNames(seeds.keySet());

        Map<String, StkPushPurposeFacts.TillSale> byId = new HashMap<>();
        for (SaleSeed seed : seeds.values()) {
            byId.put(seed.saleId(), new StkPushPurposeFacts.TillSale(
                    seed.saleId(),
                    seed.businessId(),
                    seed.receiptNo(),
                    seed.customerName(),
                    lines.getOrDefault(seed.saleId(), List.of())));
        }
        List<CodeHit> hits = new ArrayList<>();
        for (CodeLink link : links) {
            StkPushPurposeFacts.TillSale sale = byId.get(link.saleId());
            if (sale != null) {
                hits.add(new CodeHit(link.businessId(), link.code(), sale));
            }
        }
        return new TillIndex(byId, indexByCode(hits));
    }

    /**
     * Sale lines name themselves from the snapshot taken at the till. Airtime
     * lines often have no product title, so the network and number stand in.
     */
    private Map<String, List<StkPushPurposeFacts.ItemLine>> saleItemNames(Set<String> saleIds) {
        Map<String, List<PendingLine>> pending = new HashMap<>();
        for (Object[] row : query(
                """
                select sale_id, display_name, line_label, quantity, line_index,
                       airtime_network, airtime_phone
                  from sale_items
                 where sale_id in (:ids)
                """,
                saleIds)) {
            String saleId = text(row, 0);
            if (saleId == null) {
                continue;
            }
            String name = text(row, 1);
            if (name == null) {
                name = text(row, 2);
            }
            if (name == null) {
                String network = text(row, 5);
                String phone = text(row, 6);
                if (network != null || phone != null) {
                    String titled = network == null ? null : StkPushPurposeDescriber.title(network);
                    name = (titled == null ? "Airtime" : titled + " airtime")
                            + (phone == null ? "" : " to " + phone);
                }
            }
            if (name == null) {
                name = "Item";
            }
            pending.computeIfAbsent(saleId, k -> new ArrayList<>())
                    .add(new PendingLine(integer(row, 4), new StkPushPurposeFacts.ItemLine(decimal(row, 3), name)));
        }
        return freeze(pending);
    }

    private Map<String, List<StkPushPurposeFacts.ItemLine>> itemLines(
            String sql, Set<String> ids, boolean withVariant) {
        Map<String, List<PendingLine>> pending = new HashMap<>();
        for (Object[] row : query(sql, ids)) {
            String parentId = text(row, 0);
            if (parentId == null) {
                continue;
            }
            String name = text(row, 1);
            String extra = text(row, 2);
            if (withVariant && extra != null && (name == null || !name.toLowerCase(Locale.ROOT).contains(extra.toLowerCase(Locale.ROOT)))) {
                name = name == null ? extra : name + " · " + extra;
            }
            if (name == null) {
                continue;
            }
            pending.computeIfAbsent(parentId, k -> new ArrayList<>())
                    .add(new PendingLine(integer(row, 4), new StkPushPurposeFacts.ItemLine(decimal(row, 3), name)));
        }
        return freeze(pending);
    }

    private static Map<String, List<StkPushPurposeFacts.ItemLine>> freeze(Map<String, List<PendingLine>> pending) {
        Map<String, List<StkPushPurposeFacts.ItemLine>> out = new HashMap<>();
        for (Map.Entry<String, List<PendingLine>> entry : pending.entrySet()) {
            List<StkPushPurposeFacts.ItemLine> lines = entry.getValue().stream()
                    .sorted(Comparator.comparingInt(PendingLine::index))
                    .map(PendingLine::line)
                    .toList();
            out.put(entry.getKey(), lines);
        }
        return out;
    }

    private Map<String, Integer> ints(String sql, Set<String> ids) {
        Map<String, Integer> out = new HashMap<>();
        for (Object[] row : query(sql, ids)) {
            String id = text(row, 0);
            if (id != null) {
                out.put(id, integer(row, 1));
            }
        }
        return out;
    }

    private Map<String, String> strings(String sql, Set<String> ids) {
        Map<String, String> out = new HashMap<>();
        for (Object[] row : query(sql, ids)) {
            String id = text(row, 0);
            String value = text(row, 1);
            if (id != null && value != null) {
                out.put(id, value);
            }
        }
        return out;
    }

    private Map<String, StkPushPurposeFacts.NamedSubject> named(String sql, Set<String> ids) {
        Map<String, StkPushPurposeFacts.NamedSubject> out = new HashMap<>();
        for (Object[] row : query(sql, ids)) {
            String id = text(row, 0);
            if (id != null) {
                out.put(id, new StkPushPurposeFacts.NamedSubject(text(row, 1), text(row, 2)));
            }
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private List<Object[]> query(String sql, Collection<String> ids) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        return entityManager.createNativeQuery(sql).setParameter("ids", List.copyOf(ids)).getResultList();
    }

    private static void addCode(Set<String> codes, String raw) {
        if (raw == null) {
            return;
        }
        String code = raw.trim();
        if (code.length() < 6) {
            return;
        }
        String lower = code.toLowerCase(Locale.ROOT);
        if (lower.startsWith("till-await-") || lower.startsWith("sf-till-await-")) {
            return;
        }
        codes.add(code.toUpperCase(Locale.ROOT));
    }

    private static void link(List<CodeLink> links, Set<String> wanted, SaleSeed seed, String code) {
        if (code == null) {
            return;
        }
        String normalized = code.trim().toUpperCase(Locale.ROOT);
        if (wanted.contains(normalized)) {
            links.add(new CodeLink(seed.businessId(), normalized, seed.saleId()));
        }
    }

    private static SaleSeed seed(Object[] row) {
        String saleId = text(row, 0);
        String businessId = text(row, 1);
        if (saleId == null || businessId == null) {
            return null;
        }
        Long receipt = row.length > 2 && row[2] != null ? longVal(row[2]) : null;
        return new SaleSeed(saleId, businessId, receipt, text(row, 3));
    }

    /**
     * One code must point at one sale. Two different sales sharing a receipt
     * code are left unmatched rather than guessed.
     */
    static Map<String, StkPushPurposeFacts.TillSale> indexByCode(List<CodeHit> hits) {
        Map<String, StkPushPurposeFacts.TillSale> out = new LinkedHashMap<>();
        Set<String> ambiguous = new HashSet<>();
        if (hits == null) {
            return out;
        }
        for (CodeHit hit : hits) {
            if (hit == null || hit.sale() == null || hit.code() == null) {
                continue;
            }
            String key = StkPushPurposeDescriber.codeKey(hit.businessId(), hit.code());
            if (key.isBlank() || ambiguous.contains(key)) {
                continue;
            }
            StkPushPurposeFacts.TillSale existing = out.get(key);
            if (existing != null && !existing.saleId().equals(hit.sale().saleId())) {
                out.remove(key);
                ambiguous.add(key);
                continue;
            }
            out.put(key, hit.sale());
        }
        return Map.copyOf(out);
    }

    private static String text(Object[] row, int index) {
        if (row == null || index >= row.length || row[index] == null) {
            return null;
        }
        String value = row[index].toString().trim();
        return value.isEmpty() ? null : value;
    }

    private static int integer(Object[] row, int index) {
        if (row == null || index >= row.length || row[index] == null) {
            return 0;
        }
        Object value = row[index];
        if (value instanceof Number number) {
            return number.intValue();
        }
        return Integer.parseInt(value.toString().trim());
    }

    private static Long longVal(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        String raw = value.toString().trim();
        if (raw.isEmpty()) {
            return null;
        }
        return Long.parseLong(raw);
    }

    private static BigDecimal decimal(Object[] row, int index) {
        if (row == null || index >= row.length || row[index] == null) {
            return null;
        }
        Object value = row[index];
        if (value instanceof BigDecimal decimal) {
            return decimal;
        }
        return new BigDecimal(value.toString().trim());
    }

    record CodeHit(String businessId, String code, StkPushPurposeFacts.TillSale sale) {}

    private record CodeLink(String businessId, String code, String saleId) {}

    private record SaleSeed(String saleId, String businessId, Long receiptNo, String customerName) {}

    private record PendingLine(int index, StkPushPurposeFacts.ItemLine line) {}

    private record TillIndex(
            Map<String, StkPushPurposeFacts.TillSale> byId,
            Map<String, StkPushPurposeFacts.TillSale> byCode
    ) {}
}
