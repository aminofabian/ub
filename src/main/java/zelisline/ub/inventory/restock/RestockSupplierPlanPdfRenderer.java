package zelisline.ub.inventory.restock;

import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import com.lowagie.text.Document;
import com.lowagie.text.PageSize;
import com.lowagie.text.pdf.BaseFont;
import com.lowagie.text.pdf.PdfContentByte;
import com.lowagie.text.pdf.PdfPageEventHelper;
import com.lowagie.text.pdf.PdfWriter;

/**
 * Daily restock brief: one page of supplier totals, then one itemised sheet
 * per supplier. The shape answers "how much do I need for whom?" before it
 * answers "for which products?".
 *
 * <p>Like the existing digest sheet it draws directly with OpenPDF so the
 * server does not need a browser. Built-in WinAnsi fonts keep it working on
 * old devices; grocery names are sanitised through the digest renderer.
 */
public final class RestockSupplierPlanPdfRenderer {

    private static final float PAGE_W = 595f;
    private static final float PAGE_H = 842f;
    private static final float MARGIN = 36f;
    private static final float BODY_SAFE = 52f;
    private static final float SUMMARY_ROW_H = 35f;
    private static final float COL_AMOUNT_RIGHT = PAGE_W - MARGIN;
    private static final float COL_UNIT_RIGHT = 474f;
    private static final float COL_QTY_RIGHT = 416f;
    private static final float NAME_MAX = COL_QTY_RIGHT - 18f - MARGIN;

    private static final Color INK = rgb(0x121A16);
    private static final Color INK_SOFT = rgb(0x4C5B51);
    private static final Color PAPER = rgb(0xF4F1EA);
    private static final Color PAPER_LIGHT = rgb(0xF8F4EC);
    private static final Color PAPER_PANEL = rgb(0xEFEBE2);
    private static final Color LINE = rgb(0xD7D1C4);
    private static final Color FOREST = rgb(0x1D4B3B);
    private static final Color FOREST_DEEP = rgb(0x14362B);
    private static final Color LIME = rgb(0xDDF46B);
    private static final Color HERO_MUTED = rgb(0xC6D5C8);
    private static final Color TERRA = rgb(0x9B4932);

    private static final BaseFont HELVETICA;
    private static final BaseFont HELVETICA_BOLD;
    private static final BaseFont COURIER_BOLD;
    private static final BaseFont TIMES_BOLD;

    static {
        try {
            HELVETICA = BaseFont.createFont(BaseFont.HELVETICA, BaseFont.WINANSI, BaseFont.NOT_EMBEDDED);
            HELVETICA_BOLD = BaseFont.createFont(BaseFont.HELVETICA_BOLD, BaseFont.WINANSI, BaseFont.NOT_EMBEDDED);
            COURIER_BOLD = BaseFont.createFont(BaseFont.COURIER_BOLD, BaseFont.WINANSI, BaseFont.NOT_EMBEDDED);
            TIMES_BOLD = BaseFont.createFont(BaseFont.TIMES_BOLD, BaseFont.WINANSI, BaseFont.NOT_EMBEDDED);
        } catch (Exception e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private RestockSupplierPlanPdfRenderer() {
    }

    public static byte[] render(RestockSupplierPlanPdfSnapshot snapshot) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            Document document = new Document(PageSize.A4, 0, 0, 0, 0);
            PdfWriter writer = PdfWriter.getInstance(document, out);
            writer.setCompressionLevel(0);
            writer.setPageEvent(new PageChrome());
            document.open();
            PdfContentByte cb = writer.getDirectContent();

            float cursor = drawCover(cb, snapshot);
            cursor = drawSummary(cb, document, cursor, snapshot);

            SupplierLayout layout = layoutSuppliers(snapshot);
            List<RestockSupplierPlanPdfSnapshot.Supplier> suppliers = layout.suppliers;
            if (!suppliers.isEmpty()) {
                document.newPage();
            }
            for (int i = 0; i < suppliers.size(); i++) {
                RestockSupplierPlanPdfSnapshot.Supplier supplier = suppliers.get(i);
                cursor = drawSupplierHeader(cb, snapshot, supplier, i, suppliers.size(), layout.total);
                cursor = drawSupplierMeta(cb, cursor, snapshot, supplier, layout.total);
                cursor = drawColumnHeads(cb, cursor);

                for (RestockDigestPdfLine line : supplier.lines()) {
                    float rowHeight = rowHeight(line);
                    if (cursor - rowHeight < BODY_SAFE + 68f) {
                        document.newPage();
                        cursor = drawSupplierContinuation(cb, snapshot, supplier);
                        cursor = drawColumnHeads(cb, cursor);
                    }
                    cursor = drawLine(cb, cursor, line, snapshot.currency());
                }

                if (cursor < BODY_SAFE + 60f) {
                    document.newPage();
                    cursor = drawSupplierContinuation(cb, snapshot, supplier);
                    cursor = drawColumnHeads(cb, cursor);
                }
                drawSupplierSubtotal(cb, cursor, supplier, snapshot.currency());
                if (i < suppliers.size() - 1) {
                    document.newPage();
                }
            }

            document.close();
            return out.toByteArray();
        } catch (Exception e) {
            throw new IllegalStateException("Failed to render the supplier restock PDF", e);
        }
    }

    private static float drawCover(PdfContentByte cb, RestockSupplierPlanPdfSnapshot s) {
        float bandTop = PAGE_H;
        float bandBottom = PAGE_H - 88f;
        cb.setColorFill(FOREST_DEEP);
        cb.rectangle(0, bandBottom, PAGE_W, 88f);
        cb.fill();
        cb.setColorFill(LIME);
        cb.rectangle(0, bandBottom, PAGE_W, 3f);
        cb.fill();

        String business = oneLine(nvl(s.businessName()), HELVETICA_BOLD, 7.5f, 320f).toUpperCase(Locale.ENGLISH);
        text(cb, MARGIN, bandTop - 21f, business, HELVETICA_BOLD, 7.5f, LIME);
        textRight(cb, PAGE_W - MARGIN, bandTop - 21f, "DAILY RESTOCK", HELVETICA_BOLD, 7f, HERO_MUTED);
        text(cb, MARGIN, bandTop - 51f, "Restock list", TIMES_BOLD, 27f, PAPER_LIGHT);
        text(cb, MARGIN, bandTop - 69f, metaLine(s), HELVETICA, 8.2f, HERO_MUTED);

        float cursor = bandBottom - 34f;
        text(cb, MARGIN, cursor, "AMOUNT NEEDED", HELVETICA_BOLD, 7.2f, INK_SOFT);
        cursor -= 34f;
        if (s.total() == null || s.total().signum() == 0 && s.missingCostCount() > 0) {
            text(cb, MARGIN, cursor, "Ask", TIMES_BOLD, 33f, TERRA);
        } else {
            text(cb, MARGIN, cursor, money(s.total(), s.currency()), TIMES_BOLD, 33f, INK);
        }
        cursor -= 19f;
        text(cb, MARGIN, cursor, "Estimated at the last recorded unit cost.", HELVETICA, 8.5f, INK_SOFT);
        cursor -= 15f;
        long namedSuppliers = s.suppliers().stream().filter(p -> !p.needsSupplier()).count();
        String counts = plural(s.lineCount(), "line") + "  ·  " + formatQty(s.units()) + " units  ·  "
                + plural((int) namedSuppliers, "supplier") + "  ·  " + "one sheet each";
        text(cb, MARGIN, cursor, counts, HELVETICA, 8.2f, INK_SOFT);
        cursor -= 12f;
        if (s.missingCostCount() > 0) {
            String note = plural(s.missingCostCount(), "line")
                    + (s.missingCostCount() == 1 ? " has" : " have")
                    + " no recorded cost - shown as \"Ask\" on its sheet.";
            text(cb, MARGIN, cursor, note, HELVETICA_BOLD, 7.8f, TERRA);
            cursor -= 12f;
        }
        cursor -= 11f;
        stroke(cb, MARGIN, cursor, PAGE_W - MARGIN, cursor, FOREST, 0.8f);
        return cursor - 28f;
    }

    private static float drawSummary(
            PdfContentByte cb,
            Document document,
            float cursor,
            RestockSupplierPlanPdfSnapshot snapshot
    ) {
        cursor = drawSummaryHeading(cb, cursor, snapshot);
        SupplierLayout layout = layoutSuppliers(snapshot);
        List<RestockSupplierPlanPdfSnapshot.Supplier> suppliers = layout.suppliers;

        for (int i = 0; i < suppliers.size(); i++) {
            if (cursor - SUMMARY_ROW_H < BODY_SAFE + 24f) {
                document.newPage();
                cursor = PAGE_H - 30f;
                text(cb, MARGIN, cursor, "Who gets what", TIMES_BOLD, 17f, INK);
                textRight(cb, PAGE_W - MARGIN, cursor, "continued", HELVETICA, 8f, INK_SOFT);
                cursor -= 20f;
                stroke(cb, MARGIN, cursor, PAGE_W - MARGIN, cursor, LINE, 0.5f);
                cursor -= 10f;
            }
            cursor = drawSummaryRow(cb, cursor, i, suppliers.get(i), layout.total, snapshot.currency());
        }

        if (cursor < BODY_SAFE + 64f) {
            document.newPage();
            cursor = PAGE_H - 30f;
            text(cb, MARGIN, cursor, "Who gets what - total", TIMES_BOLD, 17f, INK);
            cursor -= 22f;
        } else {
            cursor -= 8f;
        }
        drawSummaryTotal(cb, cursor, layout.total, snapshot);
        cursor -= 42f;
        if (cursor > BODY_SAFE + 36f) {
            text(
                    cb,
                    MARGIN,
                    cursor,
                    "One page per supplier follows. Hand each sheet over as it is.",
                    HELVETICA,
                    8.2f,
                    INK_SOFT);
        }
        return cursor;
    }

    private static float drawSummaryHeading(
            PdfContentByte cb,
            float cursor,
            RestockSupplierPlanPdfSnapshot snapshot
    ) {
        text(cb, MARGIN, cursor, "Who gets what", TIMES_BOLD, 17f, INK);
        textRight(cb, PAGE_W - MARGIN, cursor, "AMOUNT BY SUPPLIER", HELVETICA_BOLD, 7f, INK_SOFT);
        cursor -= 19f;
        text(
                cb,
                MARGIN,
                cursor,
                "Largest first. Each supplier gets its own costed sheet after this page.",
                HELVETICA,
                8.2f,
                INK_SOFT);
        cursor -= 17f;
        stroke(cb, MARGIN, cursor, PAGE_W - MARGIN, cursor, LINE, 0.5f);
        return cursor - 11f;
    }

    private static float drawSummaryRow(
            PdfContentByte cb,
            float cursor,
            int index,
            RestockSupplierPlanPdfSnapshot.Supplier supplier,
            BigDecimal total,
            String currency
    ) {
        float top = cursor;
        text(cb, MARGIN, top - 13f, String.format(Locale.ENGLISH, "%02d", index + 1),
                HELVETICA_BOLD, 7f, INK_SOFT);
        String name = oneLine(nvl(supplier.name()), HELVETICA_BOLD, 10f, 360f);
        text(cb, MARGIN + 24f, top - 13f, name, HELVETICA_BOLD, 10f, INK);
        String sub = supplier.lines().size() + (supplier.lines().size() == 1 ? " line" : " lines")
                + "  ·  " + formatQty(supplier.units()) + " units"
                + "  ·  " + shareLabel(supplier, total);
        text(cb, MARGIN + 24f, top - 26f, sub, HELVETICA, 7.5f, INK_SOFT);
        String amount = supplierAmount(supplier, currency);
        textRight(cb, PAGE_W - MARGIN, top - 15f, amount, COURIER_BOLD, 11.5f,
                supplier.needsSupplier() ? TERRA : FOREST);
        stroke(cb, MARGIN, top - SUMMARY_ROW_H + 1f, PAGE_W - MARGIN, top - SUMMARY_ROW_H + 1f, LINE, 0.35f);
        return top - SUMMARY_ROW_H;
    }

    private static void drawSummaryTotal(
            PdfContentByte cb,
            float cursor,
            BigDecimal total,
            RestockSupplierPlanPdfSnapshot snapshot
    ) {
        stroke(cb, MARGIN, cursor - 2f, PAGE_W - MARGIN, cursor - 2f, FOREST, 0.8f);
        text(cb, MARGIN, cursor - 21f, "Total", HELVETICA_BOLD, 11f, INK);
        text(cb, MARGIN + 48f, cursor - 21f, "to set aside", HELVETICA, 8.2f, INK_SOFT);
        String amount = total == null || total.signum() == 0 && snapshot.missingCostCount() > 0
                ? "Ask"
                : money(total, snapshot.currency());
        textRight(cb, PAGE_W - MARGIN, cursor - 22f, amount, COURIER_BOLD, 13f, INK);
    }

    private static float drawSupplierHeader(
            PdfContentByte cb,
            RestockSupplierPlanPdfSnapshot snapshot,
            RestockSupplierPlanPdfSnapshot.Supplier supplier,
            int index,
            int count,
            BigDecimal total
    ) {
        List<String> names = wrapText(
                nvl(supplier.name()), TIMES_BOLD, 20f, PAGE_W - MARGIN * 2 - 165f, 2);
        float lastBaseline = PAGE_H - 39f - (names.size() - 1) * 22f;
        float noteY = lastBaseline - 23f;
        float bottom = supplier.missingCostCount() > 0 ? noteY - 14f : lastBaseline - 14f;
        float bandH = PAGE_H - bottom;
        cb.setColorFill(FOREST_DEEP);
        cb.rectangle(0, bottom, PAGE_W, bandH);
        cb.fill();
        cb.setColorFill(LIME);
        cb.rectangle(0, bottom, PAGE_W, 3f);
        cb.fill();

        text(cb, MARGIN, PAGE_H - 18f,
                String.format(Locale.ENGLISH, "RESTOCK SHEET %02d / %02d", index + 1, count),
                HELVETICA_BOLD, 7f, LIME);
        textRight(cb, PAGE_W - MARGIN, PAGE_H - 18f, "SUPPLIER SUBTOTAL", HELVETICA_BOLD, 6.5f, HERO_MUTED);

        float nameY = PAGE_H - 39f;
        for (String nameLine : names) {
            text(cb, MARGIN, nameY, nameLine, TIMES_BOLD, 20f, PAPER_LIGHT);
            nameY -= 22f;
        }
        String amount = supplierAmount(supplier, snapshot.currency());
        textRight(cb, PAGE_W - MARGIN, PAGE_H - 42f, amount, COURIER_BOLD, 14.5f, PAPER_LIGHT);
        if (supplier.missingCostCount() > 0) {
            String note = plural(supplier.missingCostCount(), "line") + " needs a price";
            textRight(cb, PAGE_W - MARGIN, noteY, note, HELVETICA, 7.5f, LIME);
        }
        return bottom - 17f;
    }

    private static float drawSupplierMeta(
            PdfContentByte cb,
            float cursor,
            RestockSupplierPlanPdfSnapshot snapshot,
            RestockSupplierPlanPdfSnapshot.Supplier supplier,
            BigDecimal total
    ) {
        String meta = plural(supplier.lines().size(), "line") + "  ·  "
                + formatQty(supplier.units()) + " units  ·  "
                + sharePhrase(supplier, total);
        text(cb, MARGIN, cursor, meta, HELVETICA, 8.2f, INK_SOFT);
        cursor -= 14f;
        if (supplier.needsSupplier()) {
            text(cb, MARGIN, cursor,
                    "No supplier is linked yet. Assign these lines before ordering.",
                    HELVETICA_BOLD, 8f, TERRA);
            cursor -= 13f;
        }
        if (supplier.missingCostCount() > 0 && !supplier.needsSupplier()) {
            text(cb, MARGIN, cursor,
                    plural(supplier.missingCostCount(), "line") + " has no recorded cost - shown as \"Ask\".",
                    HELVETICA, 8f, TERRA);
            cursor -= 13f;
        }
        return cursor - 4f;
    }

    private static float drawSupplierContinuation(
            PdfContentByte cb,
            RestockSupplierPlanPdfSnapshot snapshot,
            RestockSupplierPlanPdfSnapshot.Supplier supplier
    ) {
        String name = oneLine(nvl(supplier.name()), HELVETICA_BOLD, 11f, 360f);
        text(cb, MARGIN, PAGE_H - 30f, name + " · continued", HELVETICA_BOLD, 11f, INK);
        textRight(cb, PAGE_W - MARGIN, PAGE_H - 30f,
                snapshot.branchName() == null ? "" : nvl(snapshot.branchName()),
                HELVETICA, 7.8f, INK_SOFT);
        stroke(cb, MARGIN, PAGE_H - 38f, PAGE_W - MARGIN, PAGE_H - 38f, LINE, 0.5f);
        return PAGE_H - 60f;
    }

    private static float drawColumnHeads(PdfContentByte cb, float cursor) {
        text(cb, MARGIN, cursor, "PRODUCT", HELVETICA_BOLD, 6.8f, INK_SOFT);
        textRight(cb, COL_QTY_RIGHT, cursor, "QTY", HELVETICA_BOLD, 6.8f, INK_SOFT);
        textRight(cb, COL_UNIT_RIGHT, cursor, "UNIT COST", HELVETICA_BOLD, 6.8f, INK_SOFT);
        textRight(cb, COL_AMOUNT_RIGHT, cursor, "AMOUNT", HELVETICA_BOLD, 6.8f, INK_SOFT);
        stroke(cb, MARGIN, cursor - 7f, PAGE_W - MARGIN, cursor - 7f, FOREST, 0.7f);
        return cursor - 20f;
    }

    private static float drawLine(
            PdfContentByte cb,
            float cursor,
            RestockDigestPdfLine line,
            String currency
    ) {
        float h = rowHeight(line);
        List<String> names = wrapText(nvl(line.itemName()), HELVETICA, 9.7f, NAME_MAX, 2);
        String meta = lineMeta(line);

        float baseline = cursor - 14f;
        for (String nameLine : names) {
            text(cb, MARGIN, baseline, nameLine, HELVETICA, 9.7f, INK);
            baseline -= 12.5f;
        }
        if (!meta.isEmpty()) {
            text(cb, MARGIN, baseline + 1.8f, truncate(meta, HELVETICA, 7.4f, NAME_MAX),
                    HELVETICA, 7.4f, INK_SOFT);
        }

        textRight(cb, COL_QTY_RIGHT, cursor - 14f, formatQty(line.quantity()), HELVETICA_BOLD, 10f, INK);
        if (line.unitCost() == null) {
            textRight(cb, COL_UNIT_RIGHT, cursor - 14f, "Ask", HELVETICA_BOLD, 8.8f, TERRA);
            textRight(cb, COL_AMOUNT_RIGHT, cursor - 14f, "Ask", COURIER_BOLD, 9.5f, TERRA);
        } else {
            textRight(cb, COL_UNIT_RIGHT, cursor - 14f,
                    money(line.unitCost(), currency), HELVETICA, 8.8f, INK_SOFT);
            textRight(cb, COL_AMOUNT_RIGHT, cursor - 14f,
                    money(line.lineTotal(), currency), COURIER_BOLD, 9.5f, INK);
        }
        float bottom = cursor - h;
        stroke(cb, MARGIN, bottom, PAGE_W - MARGIN, bottom, LINE, 0.35f);
        return bottom;
    }

    private static float rowHeight(RestockDigestPdfLine line) {
        List<String> names = wrapText(nvl(line.itemName()), HELVETICA, 9.7f, NAME_MAX, 2);
        boolean meta = !lineMeta(line).isEmpty();
        float h = 14f + Math.max(1, names.size()) * 12.5f + (meta ? 10.5f : 0f) + 6f;
        return Math.max(h, 29f);
    }

    private static String lineMeta(RestockDigestPdfLine line) {
        String sku = line.itemSku() == null ? "" : line.itemSku().trim();
        if (sku.matches("(?i)(IMP-.*|[0-9a-f]{8}-[0-9a-f-]{27,})")) {
            sku = "";
        }
        String evidence = line.evidence() == null ? "" : line.evidence().trim();
        if (sku.isEmpty()) {
            return evidence;
        }
        if (evidence.isEmpty()) {
            return sku;
        }
        return sku + " · " + evidence;
    }

    private static void drawSupplierSubtotal(
            PdfContentByte cb,
            float cursor,
            RestockSupplierPlanPdfSnapshot.Supplier supplier,
            String currency
    ) {
        stroke(cb, MARGIN, cursor - 2f, PAGE_W - MARGIN, cursor - 2f, FOREST, 0.8f);
        text(cb, MARGIN, cursor - 23f, "Supplier subtotal", HELVETICA_BOLD, 10.5f, INK);
        String note = supplier.missingCostCount() > 0
                ? "Priced lines only"
                : plural(supplier.lines().size(), "line");
        text(cb, MARGIN, cursor - 36f, note, HELVETICA, 7.5f, INK_SOFT);
        String amount = supplierAmount(supplier, currency);
        textRight(cb, PAGE_W - MARGIN, cursor - 24f, amount, COURIER_BOLD, 14.5f, INK);
    }

    private static SupplierLayout layoutSuppliers(RestockSupplierPlanPdfSnapshot snapshot) {
        List<RestockSupplierPlanPdfSnapshot.Supplier> suppliers =
                snapshot.suppliers() == null ? List.of() : snapshot.suppliers();
        BigDecimal total = snapshot.total() == null ? BigDecimal.ZERO : snapshot.total();
        return new SupplierLayout(suppliers, total);
    }

    private static String metaLine(RestockSupplierPlanPdfSnapshot s) {
        List<String> parts = new ArrayList<>();
        if (s.branchName() != null && !s.branchName().isBlank()) {
            parts.add(pdfSafe(s.branchName().trim()));
        }
        if (s.runDateDisplay() != null && !s.runDateDisplay().isBlank()) {
            parts.add(pdfSafe(s.runDateDisplay().trim()));
        }
        return String.join("  ·  ", parts);
    }

    private static String share(BigDecimal amount, BigDecimal total) {
        if (amount == null || total == null || total.signum() <= 0) {
            return "n/a";
        }
        BigDecimal pct = amount.multiply(BigDecimal.valueOf(100))
                .divide(total, 0, RoundingMode.HALF_UP);
        return pct.toPlainString() + "%";
    }

    private static String shareLabel(
            RestockSupplierPlanPdfSnapshot.Supplier supplier,
            BigDecimal total
    ) {
        if (supplier.subtotal() == null || supplier.subtotal().signum() <= 0) {
            return supplier.missingCostCount() > 0 ? "not priced" : share(BigDecimal.ZERO, total);
        }
        String label = share(supplier.subtotal(), total);
        return supplier.missingCostCount() > 0 ? "≥" + label : label;
    }

    private static String sharePhrase(
            RestockSupplierPlanPdfSnapshot.Supplier supplier,
            BigDecimal total
    ) {
        String label = shareLabel(supplier, total);
        return "not priced".equals(label) ? "not priced yet" : label + " of today's list";
    }

    private static String supplierAmount(
            RestockSupplierPlanPdfSnapshot.Supplier supplier,
            String currency
    ) {
        if (supplier.subtotal() == null) {
            return "Ask";
        }
        if (supplier.subtotal().signum() == 0
                && supplier.missingCostCount() == supplier.lines().size()) {
            return "Ask";
        }
        return money(supplier.subtotal(), currency);
    }

    private static String plural(int count, String noun) {
        return count + " " + noun + (count == 1 ? "" : "s");
    }

    private static String formatQty(BigDecimal qty) {
        if (qty == null) {
            return "n/a";
        }
        return qty.stripTrailingZeros().toPlainString();
    }

    private static String money(BigDecimal amount, String currency) {
        BigDecimal value = amount == null ? BigDecimal.ZERO : amount;
        return kshLabel(currency) + " " + moneyFormat().format(value.setScale(2, RoundingMode.HALF_UP));
    }

    private static String kshLabel(String currency) {
        if (currency == null || currency.isBlank() || "KES".equalsIgnoreCase(currency.trim())) {
            return "Ksh";
        }
        return pdfSafe(currency.trim());
    }

    private static DecimalFormat moneyFormat() {
        DecimalFormat format = new DecimalFormat("#,##0.00", DecimalFormatSymbols.getInstance(Locale.US));
        format.setRoundingMode(RoundingMode.HALF_UP);
        return format;
    }

    private static String nvl(String value) {
        return value == null ? "" : value;
    }

    private static String pdfSafe(String value) {
        return RestockDigestPdfRenderer.pdfSafe(value);
    }

    private static void text(
            PdfContentByte cb,
            float x,
            float y,
            String value,
            BaseFont font,
            float size,
            Color color
    ) {
        String safe = pdfSafe(value);
        if (safe.isEmpty()) {
            return;
        }
        cb.beginText();
        cb.setFontAndSize(font, size);
        cb.setColorFill(color);
        cb.setTextMatrix(x, y);
        cb.showText(safe);
        cb.endText();
    }

    private static void textRight(
            PdfContentByte cb,
            float xRight,
            float y,
            String value,
            BaseFont font,
            float size,
            Color color
    ) {
        String safe = pdfSafe(value);
        text(cb, xRight - width(font, safe, size), y, safe, font, size, color);
    }

    private static void stroke(
            PdfContentByte cb,
            float x1,
            float y1,
            float x2,
            float y2,
            Color color,
            float lineWidth
    ) {
        cb.setLineWidth(lineWidth);
        cb.setColorStroke(color);
        cb.moveTo(x1, y1);
        cb.lineTo(x2, y2);
        cb.stroke();
    }

    private static float width(BaseFont font, String text, float size) {
        return font.getWidthPoint(pdfSafe(text), size);
    }

    private static String oneLine(String text, BaseFont font, float size, float maxWidth) {
        return truncate(pdfSafe(text).replaceAll("\\s+", " ").trim(), font, size, maxWidth);
    }

    private static String truncate(String text, BaseFont font, float size, float maxWidth) {
        String clean = pdfSafe(text).replaceAll("\\s+", " ").trim();
        if (width(font, clean, size) <= maxWidth) {
            return clean;
        }
        String s = clean;
        while (s.length() > 1 && width(font, s + "...", size) > maxWidth) {
            s = s.substring(0, s.length() - 1);
        }
        return s + "...";
    }

    private static List<String> wrapText(
            String text,
            BaseFont font,
            float size,
            float maxWidth,
            int maxLines
    ) {
        String[] words = pdfSafe(text).replaceAll("\\s+", " ").trim().split(" ");
        List<String> lines = new ArrayList<>();
        String current = "";
        for (String word : words) {
            if (word.isEmpty()) {
                continue;
            }
            String candidate = current.isEmpty() ? word : current + " " + word;
            if (!current.isEmpty() && width(font, candidate, size) > maxWidth) {
                lines.add(truncate(current, font, size, maxWidth));
                current = word;
                if (lines.size() >= maxLines) {
                    current = "";
                    break;
                }
            } else {
                current = candidate;
            }
        }
        if (!current.isEmpty() && lines.size() < maxLines) {
            lines.add(truncate(current, font, size, maxWidth));
        }
        if (lines.isEmpty()) {
            lines.add("");
        }
        return lines;
    }

    private static Color rgb(int hex) {
        return new Color((hex >> 16) & 0xFF, (hex >> 8) & 0xFF, hex & 0xFF);
    }

    private static final class PageChrome extends PdfPageEventHelper {
        @Override
        public void onStartPage(PdfWriter writer, Document document) {
            PdfContentByte cb = writer.getDirectContent();
            cb.setColorFill(PAPER);
            cb.rectangle(0, 0, PAGE_W, PAGE_H);
            cb.fill();
        }

        @Override
        public void onEndPage(PdfWriter writer, Document document) {
            PdfContentByte cb = writer.getDirectContent();
            stroke(cb, MARGIN, 30f, PAGE_W - MARGIN, 30f, LINE, 0.4f);
            text(cb, MARGIN, 18f,
                    "Kiosk.ke  ·  Restock list  ·  Prices are estimates. Confirm before ordering.",
                    HELVETICA, 7.5f, INK_SOFT);
            textRight(cb, PAGE_W - MARGIN, 18f, "Page " + writer.getPageNumber(),
                    HELVETICA, 7.5f, INK_SOFT);
        }
    }

    private record SupplierLayout(
            List<RestockSupplierPlanPdfSnapshot.Supplier> suppliers,
            BigDecimal total
    ) {}
}
