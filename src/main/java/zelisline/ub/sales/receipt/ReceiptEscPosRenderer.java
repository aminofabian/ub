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
    private static final byte[] BOLD_ON = new byte[]{0x1B, 0x45, 0x01};
    private static final byte[] BOLD_OFF = new byte[]{0x1B, 0x45, 0x00};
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
        return render(s, widthMm, ReceiptLogoBytes::read);
    }

    /** {@code logos} supplies the shop mark. Tests pass bytes so a fake URL is never fetched. */
    static byte[] render(ReceiptSnapshot s, int widthMm, LogoSource logos) {
        if (ReceiptLayout.isSlip(s)) {
            return renderSlip(s, widthMm, logos);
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
            writeLogo(baos, logoRaster(s, widthMm, logos));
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

    @FunctionalInterface
    interface LogoSource {
        byte[] read(String url);
    }

    private static byte[] renderSlip(ReceiptSnapshot s, int widthMm, LogoSource logos) {
        // A 58mm head is 32 columns with no margin, so column 0 is shaved off
        // ("Receipt" prints as "eceipt"). Lay the text out two columns narrower
        // and prefix one space: the clipped column is blank, and the right
        // edge still clears the roller.
        int w = Math.max(24, charWidth(widthMm) - 2);
        List<SlipLine> out = new ArrayList<>();
        addShopName(out, s.businessName(), w);
        String place = s.branchAddress() != null && !s.branchAddress().isBlank()
                ? s.branchAddress()
                : s.branchName();
        addSlipCentered(out, place, w, false);
        addSlipCentered(out, s.branchPhone(), w, false);
        addSlipCentered(out, s.branchEmail(), w, false);
        addSlipCentered(out, s.branchWebsite(), w, false);
        out.add(SlipLine.plain(repeat('-', w)));
        out.add(SlipLine.plain("Receipt " + ReceiptLayout.receiptNumber(s)));
        String when = s.slip().soldAtDisplay();
        if (when == null || when.isBlank()) {
            when = s.soldAtDisplay();
        }
        if (when != null && !when.isBlank()) {
            out.add(SlipLine.plain(strip(when)));
        }
        if (s.servedByName() != null && !s.servedByName().isBlank()) {
            addSlipLeft(out, "Served by " + strip(s.servedByName()), w);
        }
        if (s.slip().orderNumber() != null) {
            out.add(SlipLine.plain("Order " + s.slip().orderNumber()));
        }
        if (s.customerName() != null && !s.customerName().isBlank()) {
            addSlipLeft(out, "Customer " + strip(s.customerName()), w);
        }
        out.add(SlipLine.plain(repeat('-', w)));
        for (ReceiptLineRow line : s.lines()) {
            addSlipLeft(out, strip(line.description()), w);
            String qty = strip(line.quantity());
            String unit = strip(line.unitType());
            if (!unit.isEmpty() && !"each".equalsIgnoreCase(unit)) {
                qty = qty + " " + unit;
            }
            addSlipPair(
                    out,
                    qty + " x " + ReceiptLayout.grouped(line.unitPrice()),
                    ReceiptLayout.grouped(line.lineTotal()),
                    w,
                    false);
        }
        out.add(SlipLine.plain(repeat('-', w)));
        addSlipPair(out, "Items", Integer.toString(ReceiptLayout.itemCount(s)), w, false);
        if (ReceiptLayout.subtotalDiffers(s)) {
            addSlipPair(out, "Subtotal", ReceiptLayout.subtotal(s), w, false);
        }
        if (s.taxTotalDisplay() != null && !s.taxTotalDisplay().isBlank()) {
            addSlipPair(out, ReceiptLayout.taxLabel(s), ReceiptLayout.grouped(s.taxTotalDisplay()), w, false);
        }
        addSlipPair(out, "TOTAL", ReceiptLayout.grouped(s.grandTotalDisplay()), w, true);
        if (s.tipTotalDisplay() != null && !s.tipTotalDisplay().isBlank()) {
            addSlipPair(out, "Tip", ReceiptLayout.grouped(s.tipTotalDisplay()), w, false);
            addSlipPair(out, "TO PAY", ReceiptLayout.grouped(s.amountDueDisplay()), w, true);
        }
        for (ReceiptPaymentRow p : s.payments()) {
            addSlipPair(out, ReceiptLayout.paymentLabel(p.method()), ReceiptLayout.grouped(p.amount()), w, false);
            if (p.reference() != null && !p.reference().isBlank()) {
                addSlipLeft(out, "Ref " + strip(p.reference()), w);
            }
        }
        if (ReceiptLayout.showTender(s)) {
            addSlipPair(out, "Tendered", ReceiptLayout.grouped(s.cashReceivedDisplay()), w, false);
            addSlipPair(out, "Change", ReceiptLayout.grouped(
                    s.changeGivenDisplay() != null ? s.changeGivenDisplay() : "0.00"), w, false);
        }
        addSlipFooter(out, s.footerNote(), w);
        String tagline = s.slip().tagline();
        String footer = s.branchReceiptMessage();
        if (tagline != null && !tagline.isBlank()) {
            addSlipFooter(out, tagline, w);
        } else if (footer != null && !footer.isBlank()) {
            addSlipFooter(out, footer, w);
        }
        if (tagline != null && !tagline.isBlank()
                && footer != null && !footer.isBlank()
                && !footer.trim().equals(tagline.trim())) {
            addSlipFooter(out, footer, w);
        }
        addSlipFooter(out, s.slip().returnsNote(), w);

        List<String> payLines = new ArrayList<>();
        if (s.slip().paybills() != null) {
            for (ReceiptPaybill bill : s.slip().paybills()) {
                if (bill == null || bill.number() == null || bill.number().isBlank()) {
                    continue;
                }
                String number = bill.number().trim();
                String account = bill.account() == null ? "" : bill.account().trim();
                String full = account.isEmpty()
                        ? "Paybill: " + number
                        : "Paybill: " + number + " A/C: " + account;
                if (account.isEmpty() || full.length() <= w) {
                    payLines.add(full);
                } else {
                    payLines.add("Paybill: " + number);
                    payLines.add("A/C: " + account);
                }
            }
        }
        if (s.tillNumber() != null && !s.tillNumber().isBlank()) {
            payLines.add("M-Pesa Till " + strip(s.tillNumber()));
        }
        if (!payLines.isEmpty()) {
            out.add(SlipLine.plain(repeat('-', w)));
            out.add(SlipLine.plain(""));
            for (String payLine : payLines) {
                addSlipCentered(out, payLine, w, false);
            }
        }

        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            baos.write(INIT);
            writeSlipMark(baos, s, widthMm, logos);
            writeSlipLines(baos, out);
            baos.write(FEED_LINES);
            baos.write(CUT);
            return baos.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("Failed to render ESC/POS receipt", e);
        }
    }

    /** One slip row. Empty text is a blank line and is not inset. */
    private record SlipLine(String text, boolean bold) {
        static SlipLine plain(String text) {
            return new SlipLine(text, false);
        }
    }

    private static void writeSlipLines(ByteArrayOutputStream baos, List<SlipLine> lines) throws IOException {
        boolean bold = false;
        for (SlipLine line : lines) {
            if (line.bold != bold) {
                baos.write(line.bold ? BOLD_ON : BOLD_OFF);
                bold = line.bold;
            }
            if (line.text.isEmpty()) {
                baos.write('\n');
            } else {
                baos.write((' ' + line.text + '\n').getBytes(StandardCharsets.US_ASCII));
            }
        }
        if (bold) {
            baos.write(BOLD_OFF);
        }
    }

    private static void addSlipLeft(List<SlipLine> out, String text, int w) {
        if (text == null || text.isBlank()) {
            return;
        }
        for (String row : wrapWords(strip(text), w)) {
            out.add(SlipLine.plain(row));
        }
    }

    /**
     * A long trading name that fills the roll is broken at the ampersand so
     * the masthead is two centred lines instead of one line touching both edges.
     */
    private static void addShopName(List<SlipLine> out, String name, int w) {
        String text = strip(name);
        if (text.isEmpty()) {
            return;
        }
        int split = text.indexOf(" & ");
        if (split > 0 && text.length() > w - 4) {
            addSlipCentered(out, text.substring(0, split), w, true);
            addSlipCentered(out, text.substring(split + 1).trim(), w, true);
            return;
        }
        addSlipCentered(out, text, w, true);
    }

    private static void addSlipCentered(List<SlipLine> out, String text, int w, boolean bold) {
        if (text == null || text.isBlank()) {
            return;
        }
        for (String row : wrapWords(strip(text), w)) {
            out.add(new SlipLine(center(row, w), bold));
        }
    }

    private static void addSlipFooter(List<SlipLine> out, String text, int w) {
        if (text == null || text.isBlank()) {
            return;
        }
        out.add(SlipLine.plain(repeat('-', w)));
        out.add(SlipLine.plain(""));
        // Wrap the slogan a little inside the money columns so a short last
        // word ("to You") is not left sitting on a line of its own.
        int wrapAt = Math.min(w, 24);
        for (String row : wrapWords(strip(text), wrapAt)) {
            out.add(SlipLine.plain(center(row, w)));
        }
    }

    private static void addSlipPair(List<SlipLine> out, String left, String right, int w, boolean bold) {
        String l = strip(left);
        String r = strip(right);
        if (l.length() + r.length() + 1 <= w) {
            out.add(new SlipLine(l + " ".repeat(w - l.length() - r.length()) + r, bold));
            return;
        }
        for (String row : wrapWords(l, w)) {
            out.add(new SlipLine(row, bold));
        }
        out.add(new SlipLine(padLeft(r, w), bold));
    }

    /**
     * The header mark. A typed QR code wins. With that field blank, the shop
     * logo is printed in the same spot. If the logo cannot be read, the
     * receipt number is encoded so the spot is never empty.
     */
    private static void writeSlipMark(
            ByteArrayOutputStream baos,
            ReceiptSnapshot s,
            int widthMm,
            LogoSource logos) throws IOException {
        String typed = s.slip() == null ? null : s.slip().headerQr();
        if (typed != null && !typed.isBlank()) {
            writeQr(baos, typed.trim());
            baos.write('\n');
            return;
        }
        byte[] logo = logoRaster(s, widthMm, logos);
        if (logo != null) {
            writeLogo(baos, logo);
            return;
        }
        String qr = ReceiptLayout.qrPayload(s);
        if (qr == null || qr.isBlank()) {
            qr = "Receipt " + ReceiptLayout.receiptNumber(s);
        }
        writeQr(baos, qr);
        baos.write('\n');
    }

    private static byte[] logoRaster(ReceiptSnapshot s, int widthMm, LogoSource logos) {
        String url = s.logoUrl();
        if (url == null || url.isBlank() || logos == null) {
            return null;
        }
        try {
            byte[] raw = logos.read(url.trim());
            if (raw == null || raw.length == 0) {
                return null;
            }
            return ReceiptLogoBytes.toEscPos(raw, paperDots(widthMm));
        } catch (Exception e) {
            return null;
        }
    }

    private static void writeLogo(ByteArrayOutputStream baos, byte[] raster) throws IOException {
        if (raster == null || raster.length == 0) {
            return;
        }
        baos.write(raster);
    }

    static int paperDots(int widthMm) {
        return widthMm <= 58 ? 384 : 576;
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
