package zelisline.ub.sales.receipt;

import static org.assertj.core.api.Assertions.assertThat;

import java.awt.Color;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;

import org.junit.jupiter.api.Test;

class ReceiptRendererTest {

    private static ReceiptSnapshot sampleSnapshot(List<ReceiptLineRow> lines) {
        return new ReceiptSnapshot(
                "Butcher Shop",
                null,
                "Main Branch",
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                "KES",
                "sale-123",
                42L,
                null,
                "2026-07-01 12:00 UTC",
                "completed",
                null,
                null,
                lines,
                List.of(new ReceiptPaymentRow("cash", "416.40", null)),
                "57.43",
                "416.40",
                "500.00",
                "83.60",
                ""
        );
    }

    private static ReceiptSnapshot sampleSnapshotWithLogo(List<ReceiptLineRow> lines, String logoUrl) {
        return new ReceiptSnapshot(
                "Butcher Shop",
                logoUrl,
                "Main Branch",
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                "KES",
                "sale-123",
                42L,
                null,
                "2026-07-01 12:00 UTC",
                "completed",
                null,
                null,
                lines,
                List.of(new ReceiptPaymentRow("cash", "416.40", null)),
                "57.43",
                "416.40",
                "500.00",
                "83.60",
                ""
        );
    }

    @Test
    void escPos_weighedLine_showsKgUnit() {
        ReceiptSnapshot s = sampleSnapshot(List.of(
                new ReceiptLineRow("Beef Mince", "0.347", "kg", "1200.00", "416.40")
        ));

        byte[] bytes = ReceiptEscPosRenderer.render(s, 58);
        String text = new String(bytes, StandardCharsets.US_ASCII);

        assertThat(text).contains("0.347 kg x 1200.00 = 416.40");
        assertThat(text).contains("Receipt #42");
        assertThat(text).contains("Received 500.00");
        assertThat(text).contains("Change 83.60");
    }

    @Test
    void escPos_nonWeighedLine_keepsIntegerFormat() {
        ReceiptSnapshot s = sampleSnapshot(List.of(
                new ReceiptLineRow("Soda", "2", "each", "5.00", "10.00")
        ));

        byte[] bytes = ReceiptEscPosRenderer.render(s, 58);
        String text = new String(bytes, StandardCharsets.US_ASCII);

        assertThat(text).contains("2 x 5.00 = 10.00");
        assertThat(text).doesNotContain("2 each");
    }

    @Test
    void escPos_nullUnitType_keepsIntegerFormat() {
        ReceiptSnapshot s = sampleSnapshot(List.of(
                new ReceiptLineRow("Soda", "2", null, "5.00", "10.00")
        ));

        byte[] bytes = ReceiptEscPosRenderer.render(s, 58);
        String text = new String(bytes, StandardCharsets.US_ASCII);

        assertThat(text).contains("2 x 5.00 = 10.00");
    }

    @Test
    void escPos_slip_printsTheShopLinesAndSaleFacts() {
        ReceiptSnapshot s = sampleSnapshot(List.of(
                new ReceiptLineRow("NEELUX WARM 9W", "3", "each", "150.00", "450.00"),
                new ReceiptLineRow("YOMY 7Watt", "7", null, "150.00", "1050.00")
        )).withSlip(new ReceiptSlip(
                "YOU ARE POWER. OUR PROFESSIONAL TOUCH",
                "GOODS ONCE SOLD ARE NOT RETURNABLE!",
                "26-200-",
                null,
                List.of(
                        new ReceiptPaybill("522533", "7517534"),
                        new ReceiptPaybill("247247", "0766503070")
                ),
                20L,
                "1/31/2026 6:20:42 PM",
                "16"
        ));

        byte[] bytes = ReceiptEscPosRenderer.render(s, 58);
        String text = new String(bytes, StandardCharsets.US_ASCII);

        assertThat(text).contains("\n Receipt 26-200-000042\n");
        assertThat(text).contains("1/31/2026 6:20:42 PM");
        assertThat(text).contains("\n Order 20\n");
        assertThat(text).contains("3 x 150.00");
        assertThat(text).contains("450.00");
        assertThat(text).contains("1,050.00");
        assertThat(text).contains("Items");
        assertThat(text).doesNotContain("Items count");
        assertThat(text).contains("Subtotal");
        assertThat(text).contains("1,500.00");
        assertThat(text).contains("Tax 16% included");
        assertThat(text).contains("TOTAL");
        assertThat(text).doesNotContain("Paid amount");
        assertThat(text).contains("Tendered");
        assertThat(text).contains("500.00");
        assertThat(text).contains("Change");
        assertThat(text).contains("83.60");
        assertThat(text).contains("YOU ARE POWER");
        assertThat(text).contains("TOUCH");
        assertThat(text).contains("GOODS ONCE SOLD ARE NOT");
        assertThat(text).contains("RETURNABLE!");
        assertThat(text).contains("Paybill: 522533 A/C: 7517534");
        // The second account number does not fit beside its paybill on 58mm.
        assertThat(text).contains("Paybill: 247247");
        assertThat(text).contains("A/C: 0766503070");
        assertThat(new String(bytes, StandardCharsets.UTF_8)).contains("Receipt 26-200-000042");
        assertThat(bytes).startsWith(new byte[]{0x1B, 0x40});
        assertThat(bytes).endsWith(new byte[]{0x1B, 0x64, 0x08, 0x1D, 0x56, 0x01});
        assertThat(containsSubsequence(bytes, new byte[]{0x1B, 0x45, 0x01})).isTrue();
    }

    @Test
    void slipDate_isDayFirstAndDropsSeconds() {
        Instant instant = Instant.parse("2026-12-08T05:26:51Z");
        assertThat(ReceiptSlip.formatSoldAt(instant, ZoneId.of("Africa/Nairobi")))
                .isEqualTo("8 Dec 2026, 8:26 AM");
    }

    @Test
    void escPos_slip_dropsARepeatedSubtotalAndKeepsTheTender() {
        ReceiptSnapshot s = new ReceiptSnapshot(
                "Palmart Fresh Foods & Butchery",
                null,
                "Mirema",
                "Mirema",
                "+254113277767",
                "support@palmart.co.ke",
                "https://palmart.co.ke",
                "3502582",
                null,
                "Winnie Kanini",
                "KES",
                "sale-bread",
                19007L,
                null,
                "8 Dec 2026, 8:26 AM",
                "completed",
                null,
                null,
                List.of(
                        new ReceiptLineRow("Festive Bread White 800g", "1", "each", "130.00", "130.00"),
                        new ReceiptLineRow("Broadways Bread White 200g", "1", "each", "40.00", "40.00")
                ),
                List.of(new ReceiptPaymentRow("cash", "170.00", null)),
                null,
                "170.00",
                "1000.00",
                "830.00",
                ""
        ).withSlip(new ReceiptSlip(
                "Everyday Essentials, Close to You",
                "Goods Once Sold, Cannot Be Returned",
                "26-",
                null,
                List.of(),
                null,
                "8 Dec 2026, 8:26 AM",
                null
        ));

        String text = new String(ReceiptEscPosRenderer.render(s, 58), StandardCharsets.US_ASCII);

        assertThat(text).contains("Served by Winnie Kanini");
        assertThat(text).contains("8 Dec 2026, 8:26 AM");
        assertThat(text).doesNotContain("Subtotal");
        assertThat(text).doesNotContain("Paid amount");
        assertThat(text).doesNotContain("User:");
        assertThat(text).contains("TOTAL");
        assertThat(text).contains("Tendered");
        assertThat(text).contains("1,000.00");
        assertThat(text).contains("Change");
        assertThat(text).contains("830.00");
        assertThat(text).contains("M-Pesa Till 3502582");
        // Tendered and its amount share one line, so 1,000.00 is not an orphan.
        assertThat(text).containsPattern("Tendered +1,000\\.00");
        assertThat(text).containsPattern("Change +830\\.00");
    }

    @Test
    void pdf_slip_renders() {
        ReceiptSnapshot s = sampleSnapshot(List.of(
                new ReceiptLineRow("NEELUX WARM 9W", "3", "each", "150.00", "450.00")
        )).withSlip(new ReceiptSlip(
                "POWER",
                "NO RETURNS",
                null,
                null,
                List.of(new ReceiptPaybill("522533", "7517534")),
                null,
                "1/31/2026 6:20:42 PM",
                "16"
        ));

        byte[] bytes = ReceiptPdfRenderer.render(s);
        assertThat(bytes).startsWith("%PDF".getBytes(StandardCharsets.US_ASCII));
        assertThat(bytes.length).isGreaterThan(200);
    }

    @Test
    void slip_qrPrefersATypedCodeThenTheLogoOverTheReceiptNumber() {
        ReceiptLineRow line = new ReceiptLineRow("Soda", "1", "each", "10.00", "10.00");
        ReceiptSlip noCode = new ReceiptSlip(
                "POWER", null, null, null, List.of(), null, "1/31/2026 6:20:42 PM", "16");

        ReceiptSnapshot withLogo = sampleSnapshotWithLogo(List.of(line), "https://cdn.example/logo.png")
                .withSlip(noCode);
        assertThat(ReceiptLayout.qrPayload(withLogo)).isNull();

        ReceiptSnapshot withTypedCode = sampleSnapshotWithLogo(List.of(line), "https://cdn.example/logo.png")
                .withSlip(new ReceiptSlip(
                        "POWER", null, null, "https://shop.example/pay", List.of(), null, null, null));
        assertThat(ReceiptLayout.qrPayload(withTypedCode)).isEqualTo("https://shop.example/pay");

        ReceiptSnapshot noLogo = sampleSnapshot(List.of(line)).withSlip(noCode);
        assertThat(ReceiptLayout.qrPayload(noLogo)).isEqualTo("Receipt 42");
    }

    @Test
    void escPos_slip_withALogoAndNoTypedCode_printsTheLogoInsteadOfAQr() throws IOException {
        ReceiptSnapshot s = sampleSnapshotWithLogo(
                List.of(new ReceiptLineRow("Soda", "1", "each", "10.00", "10.00")),
                "https://cdn.example/logo.png")
                .withSlip(new ReceiptSlip(
                        "POWER", null, null, null, List.of(), null, "1/31/2026 6:20:42 PM", "16"));

        byte[] png = ReceiptLogoBytes.png(ReceiptLogoBytes.solid(24, Color.BLACK, false));
        byte[] bytes = ReceiptEscPosRenderer.render(s, 58, url -> png);

        assertThat(containsSubsequence(bytes, new byte[]{0x1D, 0x76, 0x30, 0x00})).isTrue();
        assertThat(containsSubsequence(
                bytes, new byte[]{0x1D, 0x28, 0x6B, 0x04, 0x00, 0x31, 0x41, 0x32, 0x00})).isFalse();
        assertThat(new String(bytes, StandardCharsets.US_ASCII)).contains("Butcher Shop");
    }

    @Test
    void escPos_slip_withAnUnreadableLogo_fallsBackToTheReceiptQr() {
        ReceiptSnapshot s = sampleSnapshotWithLogo(
                List.of(new ReceiptLineRow("Soda", "1", "each", "10.00", "10.00")),
                "https://cdn.example/logo.png")
                .withSlip(new ReceiptSlip(
                        "POWER", null, null, null, List.of(), null, "1/31/2026 6:20:42 PM", "16"));

        byte[] bytes = ReceiptEscPosRenderer.render(s, 58, url -> null);

        assertThat(containsSubsequence(
                bytes, new byte[]{0x1D, 0x28, 0x6B, 0x04, 0x00, 0x31, 0x41, 0x32, 0x00})).isTrue();
        assertThat(new String(bytes, StandardCharsets.UTF_8)).contains("Receipt 42");
    }

    @Test
    void escPos_slip_printsALightLogoAsBlack() throws IOException {
        byte[] png = ReceiptLogoBytes.png(ReceiptLogoBytes.solid(24, Color.WHITE, true));
        byte[] raster = ReceiptLogoBytes.toEscPos(png, 384);

        assertThat(raster).isNotNull();
        assertThat(containsSubsequence(raster, new byte[]{0x1D, 0x76, 0x30, 0x00})).isTrue();
    }

    @Test
    void escPos_slip_withATypedCode_stillPrintsTheQr() {
        ReceiptSnapshot s = sampleSnapshotWithLogo(
                List.of(new ReceiptLineRow("Soda", "1", "each", "10.00", "10.00")),
                "https://cdn.example/logo.png")
                .withSlip(new ReceiptSlip(
                        "POWER", null, null, "https://shop.example/pay", List.of(), null, null, null));

        byte[] bytes = ReceiptEscPosRenderer.render(s, 58);

        assertThat(containsSubsequence(
                bytes, new byte[]{0x1D, 0x28, 0x6B, 0x04, 0x00, 0x31, 0x41, 0x32, 0x00})).isTrue();
    }

    @Test
    void escPos_showsVatIncludedWhenTheSaleCarriesTax() {
        ReceiptSnapshot s = sampleSnapshot(List.of(
                new ReceiptLineRow("Beef Mince", "1", "kg", "1200.00", "416.40")
        ));

        String text = new String(ReceiptEscPosRenderer.render(s, 58), StandardCharsets.US_ASCII);

        assertThat(text).contains("VAT included 57.43");
    }

    @Test
    void escPos_endsWithFeedAndPartialCutWithoutDrawerKick() {
        ReceiptSnapshot s = sampleSnapshot(List.of(
                new ReceiptLineRow("Soda", "1", "each", "5.00", "5.00")
        ));

        byte[] bytes = ReceiptEscPosRenderer.render(s, 58);

        // Feed (ESC d 8) then partial cut (GS V 1). The drawer pulse is a
        // separate job — embedding it after the cut stalls some tills and
        // the cash receipt never comes out.
        byte[] feedAndCut = new byte[]{0x1B, 0x64, 0x08, 0x1D, 0x56, 0x01};
        byte[] drawerKick = new byte[]{
                0x1B, 0x70, 0x00, 0x19, (byte) 0xFA,
                0x1B, 0x70, 0x01, 0x19, (byte) 0xFA
        };
        assertThat(bytes).endsWith(feedAndCut);
        assertThat(containsSubsequence(bytes, drawerKick)).isFalse();
    }

    @Test
    void escPos_webOrder_showsCustomerAndLabel() {
        ReceiptSnapshot s = new ReceiptSnapshot(
                "Butcher Shop",
                null,
                "Main Branch",
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                "KES",
                "order-abcdef12",
                null,
                "Web Order order-ab",
                "2026-07-11 22:00 EAT",
                "pending_payment",
                "Jane Doe",
                "0712345678",
                List.of(new ReceiptLineRow("Soda", "1", "each", "5.00", "5.00")),
                List.of(new ReceiptPaymentRow("pending payment", "5.00", null)),
                null,
                "5.00",
                null,
                null,
                "Online order — prepare for pickup"
        );

        byte[] bytes = ReceiptEscPosRenderer.render(s, 58);
        String text = new String(bytes, StandardCharsets.US_ASCII);

        assertThat(text).contains("Web Order order-ab");
        assertThat(text).contains("Customer: Jane Doe");
        assertThat(text).contains("Phone: 0712345678");
        assertThat(text).contains("Online order");
        // Web orders are untaxed, so no VAT line is printed.
        assertThat(text).doesNotContain("VAT");
    }

    @Test
    void escPos_testSlip_hasStructureAndNoDrawerKick() {
        byte[] bytes = ReceiptEscPosRenderer.renderTestSlip(58);
        String text = new String(bytes, StandardCharsets.US_ASCII);

        // Initialize, the operator-facing copy, then feed + partial cut.
        assertThat(bytes).startsWith(new byte[]{0x1B, 0x40});
        assertThat(text).contains("Printer test");
        assertThat(text).contains("the receipt printer works.");
        assertThat(bytes).endsWith(new byte[]{0x1B, 0x64, 0x08, 0x1D, 0x56, 0x01});
        // A test print must not pop the cash drawer.
        byte[] drawerKick = new byte[]{
                0x1B, 0x70, 0x00, 0x19, (byte) 0xFA,
                0x1B, 0x70, 0x01, 0x19, (byte) 0xFA
        };
        assertThat(containsSubsequence(bytes, drawerKick)).isFalse();
    }

    /** Contiguous byte-sequence search — AssertJ's {@code doesNotContain} is element-wise. */
    private static boolean containsSubsequence(byte[] haystack, byte[] needle) {
        outer:
        for (int i = 0; i + needle.length <= haystack.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return true;
        }
        return false;
    }

    @Test
    void pdf_weighedLine_renders() {
        ReceiptSnapshot s = sampleSnapshot(List.of(
                new ReceiptLineRow("Beef Mince", "0.347", "kg", "1200.00", "416.40")
        ));

        byte[] bytes = ReceiptPdfRenderer.render(s);

        assertThat(bytes).startsWith("%PDF".getBytes(StandardCharsets.US_ASCII));
        // Slip-style page is 80mm wide (~227pt), not A6 invoice.
        assertThat(bytes.length).isGreaterThan(200);
    }

    @Test
    void pdf_matchesSlipSections_withContactAndClosing() {
        ReceiptSnapshot s = new ReceiptSnapshot(
                "Butcher Shop",
                null,
                "Main Branch",
                "12 Market St",
                "0712345678",
                "shop@example.com",
                "example.com",
                "123456",
                "Karibu tena",
                "Asha",
                "KES",
                "sale-123",
                42L,
                null,
                "2026-07-01 12:00 UTC",
                "completed",
                "Jane Doe",
                null,
                List.of(new ReceiptLineRow("Beef Mince", "0.347", "kg", "1200.00", "416.40")),
                List.of(new ReceiptPaymentRow("cash", "416.40", null)),
                "57.43",
                "416.40",
                "500.00",
                "83.60",
                ""
        );

        byte[] bytes = ReceiptPdfRenderer.render(s);

        assertThat(bytes).startsWith("%PDF".getBytes(StandardCharsets.US_ASCII));
    }

    @Test
    void pdf_voidedSale_renders() {
        ReceiptSnapshot s = new ReceiptSnapshot(
                "Butcher Shop",
                null,
                "Main Branch",
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                "KES",
                "sale-void",
                7L,
                null,
                "2026-07-01 12:00 UTC",
                "voided",
                null,
                null,
                List.of(new ReceiptLineRow("Soda", "1", "each", "5.00", "5.00")),
                List.of(new ReceiptPaymentRow("cash", "5.00", null)),
                null,
                "5.00",
                "5.00",
                "0.00",
                "*** VOIDED — not valid for returns ***"
        );

        byte[] bytes = ReceiptPdfRenderer.render(s);

        assertThat(bytes).startsWith("%PDF".getBytes(StandardCharsets.US_ASCII));
    }
}
