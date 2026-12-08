package zelisline.ub.payments.application;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/**
 * Already-loaded subjects for a page of STK pushes. Maps are keyed by the
 * context id (or {@code businessId|CODE} for till sales matched on a receipt).
 */
record StkPushPurposeFacts(
        Map<String, Integer> smsCredits,
        Map<String, SubscriptionRenewal> subscriptions,
        Map<String, String> planNames,
        Map<String, String> domains,
        Map<String, DomainOffer> offers,
        Map<String, DesktopLicence> licences,
        Map<String, NamedSubject> webOrders,
        Map<String, List<ItemLine>> webLines,
        Map<String, CustomerPayment> customerPayments,
        Map<String, AirtimeTopUp> airtime,
        Map<String, NamedSubject> groceries,
        Map<String, List<ItemLine>> groceryLines,
        Map<String, TillSale> salesById,
        Map<String, TillSale> salesByCode
) {
    StkPushPurposeFacts {
        smsCredits = smsCredits == null ? Map.of() : smsCredits;
        subscriptions = subscriptions == null ? Map.of() : subscriptions;
        planNames = planNames == null ? Map.of() : planNames;
        domains = domains == null ? Map.of() : domains;
        offers = offers == null ? Map.of() : offers;
        licences = licences == null ? Map.of() : licences;
        webOrders = webOrders == null ? Map.of() : webOrders;
        webLines = webLines == null ? Map.of() : webLines;
        customerPayments = customerPayments == null ? Map.of() : customerPayments;
        airtime = airtime == null ? Map.of() : airtime;
        groceries = groceries == null ? Map.of() : groceries;
        groceryLines = groceryLines == null ? Map.of() : groceryLines;
        salesById = salesById == null ? Map.of() : salesById;
        salesByCode = salesByCode == null ? Map.of() : salesByCode;
    }

    static StkPushPurposeFacts empty() {
        return new StkPushPurposeFacts(
                null, null, null, null, null, null, null, null, null, null, null, null, null, null);
    }

    record SubscriptionRenewal(String tierCode, int months) {}

    record DomainOffer(String domain, String themeKey) {}

    record DesktopLicence(String planLabel, Integer durationDays) {}

    /** A code, bill, or domain, plus the person it belongs to when we know them. */
    record NamedSubject(String title, String customerName) {}

    record ItemLine(BigDecimal quantity, String name) {}

    /** {@code kind} is {@code ar} (tab) or {@code wallet}. */
    record CustomerPayment(String kind, String customerName) {}

    record AirtimeTopUp(String network, String phone) {}

    record TillSale(
            String saleId,
            String businessId,
            Long receiptNo,
            String customerName,
            List<ItemLine> lines
    ) {}
}
