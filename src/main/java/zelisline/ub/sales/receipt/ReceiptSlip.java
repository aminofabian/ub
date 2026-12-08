package zelisline.ub.sales.receipt;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;

/**
 * Extra lines for the slip receipt: the layout with a QR, qty × price rows,
 * a tagline, a returns note, and paybill accounts.
 */
public record ReceiptSlip(
        String tagline,
        String returnsNote,
        String receiptPrefix,
        String headerQr,
        List<ReceiptPaybill> paybills,
        Long orderNumber,
        /** Already formatted for the slip, e.g. {@code 8 Dec 2026, 8:26 AM}. */
        String soldAtDisplay,
        /** Single rate shared by the taxed lines, e.g. {@code 16}. Null when mixed or none. */
        String taxRateLabel
) {
    /** Day first, no seconds. {@code 12/8/2026} reads as 12 August or 8 December. */
    private static final DateTimeFormatter SOLD_AT =
            DateTimeFormatter.ofPattern("d MMM yyyy, h:mm a", Locale.US);

    public ReceiptSlip {
        paybills = paybills == null ? List.of() : List.copyOf(paybills);
    }

    public static String formatSoldAt(Instant instant, ZoneId zone) {
        if (instant == null) {
            return "";
        }
        ZoneId z = zone == null ? ZoneId.of("Africa/Nairobi") : zone;
        return SOLD_AT.withZone(z).format(instant);
    }
}
