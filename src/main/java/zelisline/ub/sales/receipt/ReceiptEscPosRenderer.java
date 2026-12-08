package zelisline.ub.sales.receipt;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

public final class ReceiptEscPosRenderer {

    private static final byte[] INIT = new byte[]{0x1B, 0x40};
    /** Feed n lines so content clears the cutter (print head sits above the blade). */
    private static final byte[] FEED_LINES = new byte[]{0x1B, 0x64, 0x08};
    /**
     * GS V 1 — partial cut. Proven on Caysn CN811-UB; avoid stacking multiple
     * cut dialects that some clones mishandle.
     */
    private static final byte[] CUT = new byte[]{0x1D, 0x56, 0x01};
    /** Minute-resolution stamp on the test slip — proves the paper is from this print. */
    private static final DateTimeFormatter TEST_STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private ReceiptEscPosRenderer() {
    }

    /**
     * A short, self-contained slip for Settings → Desktop → "Print test receipt".
     * The timestamp lets an operator tell a fresh print from an old slip
     * still sitting in the printer. The cash drawer is a separate command —
     * a kick inside this job makes some tills drop the receipt.
     */
    public static byte[] renderTestSlip(int widthMm) {
        int w = charWidth(widthMm);
        List<String> out = new ArrayList<>();
        out.add(center("PALMART KIOSK", w));
        out.add(center("Printer test", w));
        out.add(repeat('=', w));
        out.add(center("If you can read this,", w));
        out.add(center("the receipt printer works.", w));
        out.add(repeat('=', w));
        out.add(padLeft("Width: " + widthMm + " mm", w));
        out.add(padLeft("Printed: " + LocalDateTime.now().format(TEST_STAMP), w));
        out.add(repeat('=', w));
        out.add(center("Thank you", w));

        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            baos.write(INIT);
            for (String line : out) {
                baos.write((line + "\n").getBytes(StandardCharsets.US_ASCII));
            }
            baos.write(FEED_LINES);
            baos.write(CUT);
            return baos.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("Failed to render ESC/POS test slip", e);
        }
    }

    public static byte[] render(ReceiptSnapshot s, int widthMm) {
        if (ReceiptLayout.isSlip(s)) {
            return renderSlip(s, widthMm);
        }
        int w = charWidth(widthMm);
        List<String> out = new ArrayList<>();
        out.add(center(strip(s.businessName()), w));
        out.add(center(strip(s.branchName()), w));
        out.add(repeat('-', w));
        out.add(center(s.receiptLabel(), w));
        out.add(center(strip(s.soldAtDisplay()) + " | " + strip(s.saleStatus()), w));
        if (s.servedByName() != null && !s.servedByName().isBlank()) {
            out.add(center("Served by: " + strip(s.servedByName()), w));
        }
        if (s.customerName() != null && !s.customerName().isBlank()) {
            out.add(center("Customer: " + strip(s.customerName()), w));
        }
        if (s.customerPhone() != null && !s.customerPhone().isBlank()) {
            out.add(center("Phone: " + strip(s.customerPhone()), w));
        }
        out.add(repeat('-', w));
        for (ReceiptLineRow line : s.lines()) {
            for (String row : wrap(strip(line.description()), w)) {
                out.add(row);
            }
            String qty = strip(line.quantity());
            String unit = strip(line.unitType());
            if (!unit.isEmpty() && !"each".equalsIgnoreCase(unit)) {
                qty = qty + " " + unit;
            }
            String amt = qty + " x " + strip(line.unitPrice()) + " = " + strip(line.lineTotal());
            out.add(padLeft(amt, w));
        }
        out.add(repeat('-', w));
        for (ReceiptPaymentRow p : s.payments()) {
            String ref = p.reference() != null && !p.reference().isBlank() ? " " + strip(p.reference()) : "";
            out.add(strip(p.method()) + ref);
            out.add(padLeft(strip(p.amount()), w));
        }
        out.add(repeat('-', w));
        if (s.taxTotalDisplay() != null && !s.taxTotalDisplay().isBlank()) {
            out.add(padLeft("VAT included " + strip(s.taxTotalDisplay()), w));
        }
        out.add(padLeft("TOTAL " + strip(s.grandTotalDisplay()) + " " + strip(s.currency()), w));
        if (s.tipTotalDisplay() != null && !s.tipTotalDisplay().isBlank()) {
            // Tips are for the staff and are not part of the sale total.
            out.add(padLeft("Tip " + strip(s.tipTotalDisplay()), w));
            out.add(padLeft("TO PAY " + strip(s.amountDueDisplay()) + " " + strip(s.currency()), w));
        }
        if (s.cashReceivedDisplay() != null && !s.cashReceivedDisplay().isBlank()) {
            out.add(padLeft("Received " + strip(s.cashReceivedDisplay()), w));
            out.add(padLeft(
                    "Change " + strip(s.changeGivenDisplay() != null ? s.changeGivenDisplay() : "0.00"),
                    w));
        }
        if (s.footerNote() != null && !s.footerNote().isBlank()) {
            out.add(center(strip(s.footerNote()), w));
        }
        out.add(repeat('-', w));
        addCenteredIfPresent(out, s.branchAddress(), w);
        addCenteredIfPresent(out, contactLine("Tel", s.branchPhone()), w);
        addCenteredIfPresent(out, contactLine("M-Pesa Till", s.tillNumber()), w);
        addCenteredIfPresent(out, contactLine("Email", s.branchEmail()), w);
        addCenteredIfPresent(out, contactLine("Web", s.branchWebsite()), w);
        if (s.branchReceiptMessage() != null && !s.branchReceiptMessage().isBlank()) {
            for (String row : wrap(strip(s.branchReceiptMessage()), w)) {
                out.add(center(row, w));
            }
        }
        out.add(center("Thank you", w));

        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            baos.write(INIT);
            for (String line : out) {
                baos.write((line + "\n").getBytes(StandardCharsets.US_ASCII));
            }
            baos.write(FEED_LINES);
            baos.write(CUT);
            return baos.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("Failed to render ESC/POS receipt", e);
        }
    }

    private static byte[] renderSlip(ReceiptSnapshot s, int widthMm) {
        int w = charWidth(widthMm);
        List<String> out = new ArrayList<>();
        addCenteredIfPresent(out, s.businessName(), w);
        String place = s.branchAddress() != null && !s.branchAddress().isBlank()
                ? s.branchAddress()
                : s.branchName();
        addCenteredIfPresent(out, place, w);
        addCenteredIfPresent(out, s.branchPhone(), w);
        addCenteredIfPresent(out, s.branchEmail(), w);
        addCenteredIfPresent(out, s.branchWebsite(), w);
        out.add(repeat('-', w));
        out.add("Receipt No.: " + ReceiptLayout.receiptNumber(s));
        String when = s.slip().soldAtDisplay();
        if (when == null || when.isBlank()) {
            when = s.soldAtDisplay();
        }
        if (when != null && !when.isBlank()) {
            out.add(strip(when));
        }
        if (s.servedByName() != null && !s.servedByName().isBlank()) {
            out.add("User: " + strip(s.servedByName()));
        }
        if (s.slip().orderNumber() != null) {
            out.add("Order No.: " + s.slip().orderNumber());
        }
        if (s.customerName() != null && !s.customerName().isBlank()) {
            out.add("Customer: " + strip(s.customerName()));
        }
        out.add(repeat('-', w));
        for (ReceiptLineRow line : s.lines()) {
            for (String row : wrap(strip(line.description()), w)) {
                out.add(row);
            }
            String qty = strip(line.quantity());
            String unit = strip(line.unitType());
            if (!unit.isEmpty() && !"each".equalsIgnoreCase(unit)) {
                qty = qty + " " + unit;
            }
            addPair(out, qty + " x " + ReceiptLayout.grouped(line.unitPrice()), ReceiptLayout.grouped(line.lineTotal()), w);
        }
        out.add(repeat('-', w));
        addPair(out, "Items count", Integer.toString(ReceiptLayout.itemCount(s)), w);
        addPair(out, "Subtotal", ReceiptLayout.subtotal(s), w);
        if (s.taxTotalDisplay() != null && !s.taxTotalDisplay().isBlank()) {
            addPair(out, ReceiptLayout.taxLabel(s), ReceiptLayout.grouped(s.taxTotalDisplay()), w);
        }
        addPair(out, "TOTAL", ReceiptLayout.grouped(s.grandTotalDisplay()), w);
        if (s.tipTotalDisplay() != null && !s.tipTotalDisplay().isBlank()) {
            addPair(out, "Tip", ReceiptLayout.grouped(s.tipTotalDisplay()), w);
            addPair(out, "TO PAY", ReceiptLayout.grouped(s.amountDueDisplay()), w);
        }
        for (ReceiptPaymentRow p : s.payments()) {
            addPair(out, ReceiptLayout.paymentLabel(p.method()), ReceiptLayout.grouped(p.amount()), w);
            if (p.reference() != null && !p.reference().isBlank()) {
                out.add("Ref: " + strip(p.reference()));
            }
        }
        String paid = s.amountDueDisplay() != null && !s.amountDueDisplay().isBlank()
                ? s.amountDueDisplay()
                : s.grandTotalDisplay();
        addPair(out, "Paid amount", ReceiptLayout.grouped(paid), w);
        if (s.cashReceivedDisplay() != null && !s.cashReceivedDisplay().isBlank()) {
            addPair(out, "Received", ReceiptLayout.grouped(s.cashReceivedDisplay()), w);
            addPair(out, "Change", ReceiptLayout.grouped(
                    s.changeGivenDisplay() != null ? s.changeGivenDisplay() : "0.00"), w);
        }
        if (s.footerNote() != null && !s.footerNote().isBlank()) {
            out.add(repeat('-', w));
            for (String row : wrapWords(strip(s.footerNote()), w)) {
                out.add(center(row, w));
            }
        }
        String tagline = s.slip().tagline();
        String footer = s.branchReceiptMessage();
        if (tagline != null && !tagline.isBlank()) {
            out.add(repeat('-', w));
            for (String row : wrapWords(strip(tagline), w)) {
                out.add(center(row, w));
            }
        } else if (footer != null && !footer.isBlank()) {
            out.add(repeat('-', w));
            for (String row : wrapWords(strip(footer), w)) {
                out.add(center(row, w));
            }
        }
        if (tagline != null && !tagline.isBlank()
                && footer != null && !footer.isBlank()
                && !footer.trim().equals(tagline.trim())) {
            out.add(repeat('-', w));
            for (String row : wrapWords(strip(footer), w)) {
                out.add(center(row, w));
            }
        }
        if (s.slip().returnsNote() != null && !s.slip().returnsNote().isBlank()) {
            out.add(repeat('-', w));
            for (String row : wrapWords(strip(s.slip().returnsNote()), w)) {
                out.add(center(row, w));
            }
        }
        boolean printedTill = false;
        if (s.slip().paybills() != null && !s.slip().paybills().isEmpty()) {
            out.add(repeat('-', w));
            for (ReceiptPaybill bill : s.slip().paybills()) {
                if (bill == null || bill.number() == null || bill.number().isBlank()) {
                    continue;
                }
                String account = bill.account() == null ? "" : bill.account().trim();
                String line = account.isEmpty()
                        ? "Paybill: " + bill.number().trim()
                        : "Paybill: " + bill.number().trim() + " A/C: " + account;
                for (String row : wrap(line, w)) {
                    out.add(row);
                }
            }
            printedTill = true;
        }
        if (s.tillNumber() != null && !s.tillNumber().isBlank()) {
            if (!printedTill) {
                out.add(repeat('-', w));
            }
            out.add("M-Pesa Till: " + strip(s.tillNumber()));
        }

        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            baos.write(INIT);
            String qr = ReceiptLayout.qrPayload(s);
            if (qr != null && !qr.isBlank()) {
                writeQr(baos, qr);
            }
            for (String line : out) {
                baos.write((line + "\n").getBytes(StandardCharsets.US_ASCII));
            }
            baos.write(FEED_LINES);
            baos.write(CUT);
            return baos.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("Failed to render ESC/POS receipt", e);
        }
    }

    private static void addPair(List<String> out, String left, String right, int w) {
        String l = strip(left);
        String r = strip(right);
        if (l.length() + r.length() + 1 <= w) {
            out.add(l + " ".repeat(w - l.length() - r.length()) + r);
            return;
        }
        for (String row : wrap(l, w)) {
            out.add(row);
        }
        out.add(padLeft(r, w));
    }

    /** Epson QR: model 2, size 6, error correction M, then print. */
    private static void writeQr(ByteArrayOutputStream baos, String data) throws IOException {
        byte[] bytes = data.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > 180) {
            byte[] cut = new byte[180];
            System.arraycopy(bytes, 0, cut, 0, 180);
            bytes = cut;
        }
        int storeLen = bytes.length + 3;
        baos.write(new byte[]{0x1B, 0x61, 0x01});
        baos.write(new byte[]{0x1D, 0x28, 0x6B, 0x04, 0x00, 0x31, 0x41, 0x32, 0x00});
        baos.write(new byte[]{0x1D, 0x28, 0x6B, 0x03, 0x00, 0x31, 0x43, 0x06});
        baos.write(new byte[]{0x1D, 0x28, 0x6B, 0x03, 0x00, 0x31, 0x45, 0x31});
        baos.write(new byte[]{
                0x1D, 0x28, 0x6B,
                (byte) (storeLen & 0xFF),
                (byte) ((storeLen >> 8) & 0xFF),
                0x31, 0x50, 0x30
        });
        baos.write(bytes);
        baos.write(new byte[]{0x1D, 0x28, 0x6B, 0x03, 0x00, 0x31, 0x51, 0x30});
        baos.write(new byte[]{0x1B, 0x61, 0x00});
        baos.write('\n');
    }

    static int charWidth(int widthMm) {
        if (widthMm <= 50) {
            return 28;
        }
        if (widthMm <= 58) {
            return 32;
        }
        return 48;
    }

    private static void addCenteredIfPresent(List<String> out, String text, int w) {
        if (text == null || text.isBlank()) {
            return;
        }
        for (String row : wrap(strip(text), w)) {
            out.add(center(row, w));
        }
    }

    private static String contactLine(String label, String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return label + ": " + value.trim();
    }

    private static String center(String text, int w) {
        if (text.length() >= w) {
            return text.substring(0, w);
        }
        int pad = (w - text.length()) / 2;
        return " ".repeat(pad) + text;
    }

    private static String padLeft(String text, int w) {
        if (text.length() >= w) {
            return text.substring(text.length() - w);
        }
        return " ".repeat(w - text.length()) + text;
    }

    private static String repeat(char c, int n) {
        return String.valueOf(c).repeat(n);
    }

    /** Wrap on spaces so a returns note does not split a word. */
    private static List<String> wrapWords(String text, int w) {
        List<String> rows = new ArrayList<>();
        StringBuilder line = new StringBuilder();
        for (String word : text.split(" ")) {
            if (word.isEmpty()) {
                continue;
            }
            if (word.length() > w) {
                if (line.length() > 0) {
                    rows.add(line.toString());
                    line.setLength(0);
                }
                rows.addAll(wrap(word, w));
                continue;
            }
            if (line.length() == 0) {
                line.append(word);
            } else if (line.length() + 1 + word.length() <= w) {
                line.append(' ').append(word);
            } else {
                rows.add(line.toString());
                line.setLength(0);
                line.append(word);
            }
        }
        if (line.length() > 0) {
            rows.add(line.toString());
        }
        if (rows.isEmpty()) {
            rows.add("");
        }
        return rows;
    }

    private static List<String> wrap(String text, int w) {
        List<String> rows = new ArrayList<>();
        if (text.isEmpty()) {
            rows.add("");
            return rows;
        }
        int i = 0;
        while (i < text.length()) {
            int end = Math.min(i + w, text.length());
            rows.add(text.substring(i, end));
            i = end;
        }
        return rows;
    }

    private static String strip(String s) {
        if (s == null) {
            return "";
        }
        StringBuilder b = new StringBuilder();
        for (char c : s.toCharArray()) {
            b.append(c >= 32 && c < 127 ? c : '?');
        }
        return b.toString();
    }
}
