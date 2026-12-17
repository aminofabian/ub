package zelisline.ub.inventory.restock;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;

import org.junit.jupiter.api.Test;

class RestockSupplierPlanPdfRendererTest {

    @Test
    void render_showsSupplierTotalsAndOneItemisedSheetPerSupplier() {
        byte[] bytes = RestockSupplierPlanPdfRenderer.render(snapshot());

        assertThat(bytes).startsWith("%PDF".getBytes(StandardCharsets.US_ASCII));
        String text = new String(bytes, StandardCharsets.ISO_8859_1);
        assertThat(text).contains("AMOUNT NEEDED");
        assertThat(text).contains("AMOUNT BY SUPPLIER");
        assertThat(text).contains("Rift Valley Millers");
        assertThat(text).contains("Gikomba Growers");
        assertThat(text).contains("Supplier subtotal");
        assertThat(text).contains("RESTOCK SHEET 01 / 02");
        assertThat(text).contains("RESTOCK SHEET 02 / 02");
        assertThat(text).contains("Ask");
        assertThat(text).contains("not priced");
        assertThat(text).contains("Page 1");
    }

    @Test
    void render_survivesNamesOutsideWinAnsi() {
        RestockDigestPdfLine line = new RestockDigestPdfLine(
                "Mũkimo ½kg “special”",
                "SKU-1",
                "Fresh produce",
                "Gikomba Growers",
                BigDecimal.ZERO,
                new BigDecimal("10"),
                new BigDecimal("2"),
                new BigDecimal("30"),
                new BigDecimal("60"),
                "Sold 2/day · below min 10");
        RestockSupplierPlanPdfSnapshot snapshot = new RestockSupplierPlanPdfSnapshot(
                "Palmart",
                "Westlands",
                "Thu 17 Dec 2026",
                "KES",
                List.of(new RestockSupplierPlanPdfSnapshot.Supplier(
                        "Gikomba Growers", List.of(line), new BigDecimal("2"),
                        new BigDecimal("60"), 0, false)),
                new BigDecimal("60"),
                new BigDecimal("2"),
                1,
                0);

        byte[] bytes = RestockSupplierPlanPdfRenderer.render(snapshot);

        assertThat(bytes).startsWith("%PDF".getBytes(StandardCharsets.US_ASCII));
    }

    private static RestockSupplierPlanPdfSnapshot snapshot() {
        RestockDigestPdfLine milk = new RestockDigestPdfLine(
                "Fresh Milk 500ml",
                "MILK-500",
                "Dairy",
                "Rift Valley Millers",
                BigDecimal.ZERO,
                new BigDecimal("24"),
                new BigDecimal("36"),
                new BigDecimal("52"),
                new BigDecimal("1872"),
                "Sold 4/day · below min 12");
        RestockDigestPdfLine bread = new RestockDigestPdfLine(
                "Festive Bread 400g",
                "BREAD-400",
                "Bakery",
                "Gikomba Growers",
                new BigDecimal("2"),
                new BigDecimal("12"),
                new BigDecimal("10"),
                null,
                null,
                "Sold 2/day · below min 8");
        return new RestockSupplierPlanPdfSnapshot(
                "Palmart",
                "Westlands",
                "Thu 17 Dec 2026",
                "KES",
                List.of(
                        new RestockSupplierPlanPdfSnapshot.Supplier(
                                "Rift Valley Millers",
                                List.of(milk),
                                new BigDecimal("36"),
                                new BigDecimal("1872.00"),
                                0,
                                false),
                        new RestockSupplierPlanPdfSnapshot.Supplier(
                                "Gikomba Growers",
                                List.of(bread),
                                new BigDecimal("10"),
                                BigDecimal.ZERO.setScale(2),
                                1,
                                false)),
                new BigDecimal("1872.00"),
                new BigDecimal("46"),
                2,
                1);
    }
}
