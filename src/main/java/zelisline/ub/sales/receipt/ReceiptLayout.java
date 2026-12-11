package zelisline.ub.sales.receipt;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Shared slip formatting for the thermal and PDF renderers. */
final class ReceiptLayout {

    private static final DecimalFormat GROUPED;

    private static final Map<String, String> PAYMENT_LABELS = Map.of(
            "cash", "Cash",
            "mpesa_manual", "M-Pesa",
            "mpesa_stk", "M-Pesa",
            "card", "Card",
            "customer_credit", "Customer tab",
            "customer_wallet", "Wallet",
            "loyalty_redeem", "Loyalty"
    );

    static {
        DecimalFormatSymbols symbols = DecimalFormatSymbols.getInstance(Locale.US);
        GROUPED = new DecimalFormat("#,##0.00", symbols);
        GROUPED.setRoundingMode(RoundingMode.HALF_UP);
    }

    private ReceiptLayout() {
    }

    static boolean isSlip(ReceiptSnapshot snapshot) {
        return snapshot.slip() != null;
    }

    static String grouped(String plain) {
        if (plain == null || plain.isBlank()) {
            return "";
        }
        try {
            return grouped(new BigDecimal(plain.trim().replace(",", "")));
        } catch (NumberFormatException e) {
            return plain.trim();
        }
    }

    static String grouped(BigDecimal amount) {
        if (amount == null) {
            return "";
        }
        synchronized (GROUPED) {
            return GROUPED.format(amount);
        }
    }

    static String subtotal(ReceiptSnapshot snapshot) {
        BigDecimal sum = BigDecimal.ZERO;
        if (snapshot.lines() != null) {
            for (ReceiptLineRow line : snapshot.lines()) {
                if (line.lineTotal() == null || line.lineTotal().isBlank()) {
                    continue;
                }
                try {
                    sum = sum.add(new BigDecimal(line.lineTotal().trim().replace(",", "")));
                } catch (NumberFormatException ignored) {
                    // Skip a line whose total is not a number.
                }
            }
        }
        return grouped(sum.setScale(2, RoundingMode.HALF_UP));
    }

    static String receiptNumber(ReceiptSnapshot snapshot) {
        String prefix = "";
        if (snapshot.slip() != null && snapshot.slip().receiptPrefix() != null) {
            prefix = snapshot.slip().receiptPrefix().trim();
        }
        if (snapshot.receiptNo() == null) {
            String id = snapshot.saleId() == null ? "" : snapshot.saleId().trim();
            String shortId = id.length() > 8 ? id.substring(0, 8) : id;
            return prefix + shortId.toUpperCase(Locale.ROOT);
        }
        String body = prefix.isEmpty()
                ? Long.toString(snapshot.receiptNo())
                : String.format(Locale.ROOT, "%06d", snapshot.receiptNo());
        return prefix + body;
    }

    static String qrPayload(ReceiptSnapshot snapshot) {
        if (!isSlip(snapshot)) {
            return null;
        }
        String custom = snapshot.slip().headerQr();
        if (custom != null && !custom.isBlank()) {
            return custom.trim();
        }
        // With no typed code, the slip shows the storefront logo instead of a
        // plain receipt-number QR. An explicit code above still wins.
        if (snapshot.logoUrl() != null && !snapshot.logoUrl().isBlank()) {
            return null;
        }
        return "Receipt " + receiptNumber(snapshot);
    }

    static String taxLabel(ReceiptSnapshot snapshot) {
        String rate = snapshot.slip() == null ? null : snapshot.slip().taxRateLabel();
        if (rate != null && !rate.isBlank()) {
            return "Tax " + rate.trim() + "% included";
        }
        return "VAT included";
    }

    static String paymentLabel(String method) {
        String raw = method == null ? "" : method.trim();
        String key = raw.toLowerCase(Locale.ROOT);
        return PAYMENT_LABELS.getOrDefault(key, raw.replace('_', ' '));
    }

    static int itemCount(ReceiptSnapshot snapshot) {
        List<ReceiptLineRow> lines = snapshot.lines();
        return lines == null ? 0 : lines.size();
    }

    /** Line sum already equals the total, so a second subtotal line only repeats it. */
    static boolean subtotalDiffers(ReceiptSnapshot snapshot) {
        return !subtotal(snapshot).equals(grouped(snapshot.grandTotalDisplay()));
    }

    /**
     * Cash was handed over and something came back (change, or a non-zero
     * difference). Exact cash is already on the payment line.
     */
    static boolean showTender(ReceiptSnapshot snapshot) {
        String received = snapshot.cashReceivedDisplay();
        if (received == null || received.isBlank()) {
            return false;
        }
        String change = snapshot.changeGivenDisplay();
        if (change == null || change.isBlank()) {
            return true;
        }
        try {
            return new BigDecimal(change.trim().replace(",", "")).signum() != 0;
        } catch (NumberFormatException e) {
            return true;
        }
    }
}
