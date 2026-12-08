package zelisline.ub.payments.application;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import zelisline.ub.payments.domain.GatewayStkPush;
import zelisline.ub.payments.domain.StkPushContextType;

/**
 * Turns a push plus already-loaded subjects into the sentence a super-admin sees.
 * No database access — {@link StkPushPurposeLookup} loads the facts.
 */
final class StkPushPurposeDescriber {

    private static final int MAX_LINES = 8;

    private StkPushPurposeDescriber() {}

    static Map<String, StkPushPurpose> describe(List<GatewayStkPush> rows, StkPushPurposeFacts facts) {
        Map<String, StkPushPurpose> out = new LinkedHashMap<>();
        if (rows == null) {
            return out;
        }
        StkPushPurposeFacts known = facts == null ? StkPushPurposeFacts.empty() : facts;
        for (GatewayStkPush row : rows) {
            if (row == null || row.getId() == null) {
                continue;
            }
            out.put(row.getId(), describeOne(row, known));
        }
        return out;
    }

    static StkPushPurpose describeOne(GatewayStkPush row, StkPushPurposeFacts facts) {
        StkPushContextType type = row.getContextType();
        String settles = toKiosk(type) ? StkPushPurpose.KIOSK : StkPushPurpose.SHOP;
        String id = row.getContextId();
        return switch (type) {
            case null -> purpose("Payment", null, settles, null);
            case SMS_CREDIT_PURCHASE -> sms(facts, id, settles);
            case SUBSCRIPTION_RENEWAL -> subscription(facts, id, settles);
            case DOMAIN_ORDER -> domain(facts, id, settles);
            case DOMAIN_THEME_OFFER -> offer(facts, id, settles);
            case DESKTOP_LICENSE_PURCHASE -> licence(facts, id, settles);
            case KIOSK_PAY_TOPUP -> purpose("Kiosk Pay float", "Wallet top-up", settles, null);
            case WEB_ORDER -> order("Storefront order", facts.webOrders().get(id), facts.webLines().get(id), settles);
            case GROCERY_INVOICE -> grocery(facts, id, settles);
            case AIRTIME_ORDER -> airtime(facts, id, settles);
            case CREDIT_AR -> customerPay("Tab payment", facts, id, settles);
            case WALLET_INTENT -> customerPay("Customer wallet top-up", facts, id, settles);
            case POS_PAYMENT, STOREFRONT_CART -> till(row, facts, type, settles);
            case WHATSAPP_CHAT -> purpose("WhatsApp payment", null, settles, null);
            case ROOM_BOOKING_DEPOSIT -> purpose("Room deposit", null, settles, null);
            case ONBOARDING_RECEIVE_TEST -> purpose("Till receive test", "KES 1 prompt to prove the till", settles, null);
            case PROFIT_POCKET_TEST -> purpose("Profit Pocket test", "KES 1 to the owner's number", settles, null);
            case PROFIT_POCKET -> purpose("Profit Pocket", "Day's profit sent to the owner", settles, null);
        };
    }

    private static StkPushPurpose sms(StkPushPurposeFacts facts, String id, String settles) {
        Integer credits = id == null ? null : facts.smsCredits().get(id);
        if (credits == null || credits <= 0) {
            return purpose("SMS credits", null, settles, null);
        }
        String headline = credits == 1 ? "1 SMS credit" : credits + " SMS credits";
        return purpose(headline, null, settles, null);
    }

    private static StkPushPurpose subscription(StkPushPurposeFacts facts, String id, String settles) {
        StkPushPurposeFacts.SubscriptionRenewal order = id == null ? null : facts.subscriptions().get(id);
        if (order == null) {
            return purpose("Subscription", null, settles, null);
        }
        String plan = planName(facts, order.tierCode());
        String period = order.months() <= 1 ? "1 month" : order.months() + " months";
        return purpose(plan, period, settles, null);
    }

    private static String planName(StkPushPurposeFacts facts, String tierCode) {
        if (tierCode == null || tierCode.isBlank()) {
            return "Subscription";
        }
        String named = facts.planNames().get(tierCode.trim().toLowerCase(Locale.ROOT));
        if (named != null && !named.isBlank()) {
            return named.trim();
        }
        return title(tierCode);
    }

    private static StkPushPurpose domain(StkPushPurposeFacts facts, String id, String settles) {
        String fqdn = id == null ? null : facts.domains().get(id);
        if (fqdn == null || fqdn.isBlank()) {
            return purpose("Domain", null, settles, null);
        }
        return purpose(fqdn.trim(), "Domain registration", settles, null);
    }

    private static StkPushPurpose offer(StkPushPurposeFacts facts, String id, String settles) {
        StkPushPurposeFacts.DomainOffer offer = id == null ? null : facts.offers().get(id);
        if (offer == null) {
            return purpose("Domain and theme", null, settles, null);
        }
        String domain = blankToNull(offer.domain());
        String theme = themeLabel(offer.themeKey());
        if (domain == null) {
            return purpose(theme == null ? "Domain and theme" : theme, null, settles, null);
        }
        return purpose(domain, theme, settles, null);
    }

    private static StkPushPurpose licence(StkPushPurposeFacts facts, String id, String settles) {
        StkPushPurposeFacts.DesktopLicence licence = id == null ? null : facts.licences().get(id);
        if (licence == null || licence.planLabel() == null || licence.planLabel().isBlank()) {
            return purpose("Desktop licence", null, settles, null);
        }
        return purpose(
                "Desktop licence · " + licence.planLabel().trim(),
                duration(licence.durationDays(), licence.planLabel()),
                settles,
                null);
    }

    private static StkPushPurpose grocery(StkPushPurposeFacts facts, String id, String settles) {
        StkPushPurposeFacts.NamedSubject bill = id == null ? null : facts.groceries().get(id);
        String detail = null;
        if (bill != null) {
            String billNo = blankToNull(bill.title());
            String who = blankToNull(bill.customerName());
            if (billNo != null && who != null) {
                detail = "Bill " + billNo + " · " + who;
            } else if (billNo != null) {
                detail = "Bill " + billNo;
            } else {
                detail = who;
            }
        }
        return purpose("Delivery bill", detail, settles, linesOf(id == null ? null : facts.groceryLines().get(id)));
    }

    private static StkPushPurpose airtime(StkPushPurposeFacts facts, String id, String settles) {
        StkPushPurposeFacts.AirtimeTopUp topUp = id == null ? null : facts.airtime().get(id);
        if (topUp == null) {
            return purpose("Airtime", null, settles, null);
        }
        String network = blankToNull(topUp.network());
        String headline = network == null ? "Airtime" : title(network) + " airtime";
        String phone = blankToNull(topUp.phone());
        return purpose(headline, phone == null ? null : "To " + phone, settles, null);
    }

    private static StkPushPurpose customerPay(
            String headline, StkPushPurposeFacts facts, String id, String settles) {
        StkPushPurposeFacts.CustomerPayment payment = id == null ? null : facts.customerPayments().get(id);
        String who = payment == null ? null : blankToNull(payment.customerName());
        return purpose(headline, who, settles, null);
    }

    private static StkPushPurpose order(
            String fallback,
            StkPushPurposeFacts.NamedSubject subject,
            List<StkPushPurposeFacts.ItemLine> lines,
            String settles
    ) {
        if (subject == null) {
            return purpose(fallback, null, settles, linesOf(lines));
        }
        String code = blankToNull(subject.title());
        String headline = code == null ? fallback : "Order " + code;
        return purpose(headline, blankToNull(subject.customerName()), settles, linesOf(lines));
    }

    private static StkPushPurpose till(
            GatewayStkPush row, StkPushPurposeFacts facts, StkPushContextType type, String settles) {
        StkPushPurposeFacts.TillSale sale = saleFor(row, facts);
        String waiting = type == StkPushContextType.STOREFRONT_CART
                ? "Storefront checkout"
                : "Till sale";
        if (sale == null) {
            return purpose(waiting, null, settles, null);
        }
        String headline = sale.receiptNo() != null ? "Receipt " + sale.receiptNo() : waiting;
        return purpose(headline, blankToNull(sale.customerName()), settles, linesOf(sale.lines()));
    }

    private static StkPushPurposeFacts.TillSale saleFor(GatewayStkPush row, StkPushPurposeFacts facts) {
        StkPushPurposeFacts.TillSale sale = null;
        if (row.getContextId() != null) {
            sale = facts.salesById().get(row.getContextId());
        }
        if (sale == null && row.getGatewayTransactionId() != null) {
            sale = facts.salesByCode().get(codeKey(row.getBusinessId(), row.getGatewayTransactionId()));
        }
        if (sale == null && row.getMerchantReference() != null) {
            sale = facts.salesByCode().get(codeKey(row.getBusinessId(), row.getMerchantReference()));
        }
        if (sale != null && sale.businessId() != null
                && row.getBusinessId() != null
                && !sale.businessId().equals(row.getBusinessId())) {
            return null;
        }
        return sale;
    }

    static String codeKey(String businessId, String code) {
        if (businessId == null || code == null) {
            return "";
        }
        return businessId.trim() + "|" + code.trim().toUpperCase(Locale.ROOT);
    }

    private static boolean toKiosk(StkPushContextType type) {
        return type == StkPushContextType.SMS_CREDIT_PURCHASE
                || type == StkPushContextType.SUBSCRIPTION_RENEWAL
                || type == StkPushContextType.DOMAIN_ORDER
                || type == StkPushContextType.DOMAIN_THEME_OFFER
                || type == StkPushContextType.KIOSK_PAY_TOPUP
                || type == StkPushContextType.DESKTOP_LICENSE_PURCHASE;
    }

    private static List<String> linesOf(List<StkPushPurposeFacts.ItemLine> lines) {
        if (lines == null || lines.isEmpty()) {
            return null;
        }
        List<String> out = new ArrayList<>();
        int shown = Math.min(lines.size(), MAX_LINES);
        for (int i = 0; i < shown; i++) {
            StkPushPurposeFacts.ItemLine line = lines.get(i);
            if (line == null || line.name() == null || line.name().isBlank()) {
                continue;
            }
            out.add(qtyName(line.quantity(), line.name().trim()));
        }
        int hidden = lines.size() - shown;
        if (hidden > 0) {
            out.add("and " + hidden + " more");
        }
        return out.isEmpty() ? null : List.copyOf(out);
    }

    static String qtyName(BigDecimal quantity, String name) {
        String qty = formatQty(quantity);
        if (qty == null || "1".equals(qty)) {
            return name;
        }
        return qty + " × " + name;
    }

    private static String formatQty(BigDecimal quantity) {
        if (quantity == null) {
            return null;
        }
        return quantity.stripTrailingZeros().toPlainString();
    }

    static String duration(Integer days, String planLabel) {
        if (days == null || days <= 0) {
            return null;
        }
        String label = planLabel == null ? "" : planLabel.toLowerCase(Locale.ROOT);
        if (label.contains("year") || label.contains("annual") || label.contains("month")) {
            return null;
        }
        if (days == 365 || days == 366) {
            return "1 year";
        }
        return days + " days";
    }

    static String themeLabel(String themeKey) {
        String titled = title(themeKey);
        if (titled == null) {
            return null;
        }
        if (titled.toLowerCase(Locale.ROOT).contains("theme")) {
            return titled;
        }
        return titled + " theme";
    }

    static String title(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String[] parts = raw.trim().toLowerCase(Locale.ROOT).split("[_\\-\\s]+");
        StringBuilder sb = new StringBuilder();
        for (String part : parts) {
            if (part.isBlank()) {
                continue;
            }
            if (!sb.isEmpty()) {
                sb.append(' ');
            }
            sb.append(Character.toUpperCase(part.charAt(0)));
            if (part.length() > 1) {
                sb.append(part.substring(1));
            }
        }
        return sb.isEmpty() ? null : sb.toString();
    }

    private static StkPushPurpose purpose(String headline, String detail, String settles, List<String> lines) {
        return new StkPushPurpose(headline, blankToNull(detail), settles, lines);
    }

    private static String blankToNull(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.trim();
    }
}
