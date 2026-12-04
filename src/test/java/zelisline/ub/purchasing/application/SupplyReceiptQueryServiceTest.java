package zelisline.ub.purchasing.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import zelisline.ub.purchasing.PurchasingConstants;
import zelisline.ub.purchasing.api.dto.PathBSupplyListRow;
import zelisline.ub.purchasing.domain.SupplierInvoice;
import zelisline.ub.purchasing.repository.GoodsReceiptRepository;
import zelisline.ub.purchasing.repository.RawPurchaseSessionRepository;
import zelisline.ub.purchasing.repository.SupplierInvoiceLineRepository;
import zelisline.ub.purchasing.repository.SupplierInvoiceRepository;
import zelisline.ub.purchasing.repository.SupplierPaymentAllocationRepository;
import zelisline.ub.purchasing.repository.SupplierPaymentRepository;
import zelisline.ub.suppliers.repository.SupplierRepository;

/**
 * Desktop till: a bill paid in the online shop carries the online paid total
 * in {@code cloud_amount_paid} (no payment rows on the till); the supplies list
 * must count it, alone or on top of payments recorded at the till.
 */
class SupplyReceiptQueryServiceTest {

    private static final String BIZ = "local-biz";

    private final SupplierInvoiceRepository invoiceRepository = mock(SupplierInvoiceRepository.class);
    private final SupplierPaymentAllocationRepository allocationRepository =
        mock(SupplierPaymentAllocationRepository.class);
    private final PathBAssociatedCostService associatedCostService = mock(PathBAssociatedCostService.class);

    private final SupplyReceiptQueryService service = new SupplyReceiptQueryService(
        invoiceRepository,
        mock(SupplierInvoiceLineRepository.class),
        allocationRepository,
        mock(SupplierPaymentRepository.class),
        mock(SupplierRepository.class),
        mock(RawPurchaseSessionRepository.class),
        mock(GoodsReceiptRepository.class),
        associatedCostService);

    private static SupplierInvoice bill(String id, String grand, String cloudPaid) {
        SupplierInvoice inv = new SupplierInvoice();
        inv.setId(id);
        inv.setBusinessId(BIZ);
        inv.setSupplierId("supplier-1");
        inv.setRawPurchaseSessionId("session-" + id);
        inv.setInvoiceNumber("PB-" + id);
        inv.setInvoiceDate(LocalDate.of(2026, 8, 20));
        inv.setSubtotal(new BigDecimal(grand));
        inv.setGrandTotal(new BigDecimal(grand));
        inv.setStatus(PurchasingConstants.INVOICE_POSTED);
        inv.setCreatedAt(Instant.parse("2026-08-20T07:30:00Z"));
        inv.setCloudAmountPaid(cloudPaid == null ? null : new BigDecimal(cloudPaid));
        return inv;
    }

    private PathBSupplyListRow row(List<PathBSupplyListRow> rows, String id) {
        return rows.stream().filter(r -> id.equals(r.supplierInvoiceId())).findFirst().orElseThrow();
    }

    @Test
    void onlinePaidTotalDrivesPaidAndPartialStatus() {
        when(invoiceRepository.findByBusinessIdAndStatusOrderByCreatedAtDescIdDesc(
                BIZ, PurchasingConstants.INVOICE_POSTED))
            .thenReturn(List.of(
                bill("full", "1500.00", "1500.00"),
                bill("part", "1500.00", "500.00"),
                bill("mixed", "1500.00", "1000.00"),
                bill("none", "1500.00", null)));
        when(associatedCostService.sumBySessionIds(anyString(), any())).thenReturn(Map.of());
        when(allocationRepository.sumAmountBySupplierInvoiceId(anyString())).thenReturn(BigDecimal.ZERO);
        // 500 paid at the till + 1000 paid online = fully paid.
        when(allocationRepository.sumAmountBySupplierInvoiceId("mixed")).thenReturn(new BigDecimal("500.00"));

        List<PathBSupplyListRow> rows = service.listPathBSupplies(BIZ);

        assertEquals("PAID", row(rows, "full").paymentStatus());
        assertEquals(0, BigDecimal.ZERO.compareTo(row(rows, "full").balanceOpen()));
        assertEquals("PARTIAL", row(rows, "part").paymentStatus());
        assertEquals(0, new BigDecimal("1000.00").compareTo(row(rows, "part").balanceOpen()));
        assertEquals("PAID", row(rows, "mixed").paymentStatus());
        assertEquals(0, new BigDecimal("1500.00").compareTo(row(rows, "mixed").amountPaid()));
        assertEquals("UNPAID", row(rows, "none").paymentStatus());
    }
}
