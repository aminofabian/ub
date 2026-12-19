package zelisline.ub.purchasing.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import zelisline.ub.purchasing.PurchasingConstants;
import zelisline.ub.purchasing.domain.SupplierInvoice;
import zelisline.ub.purchasing.domain.SupplierPayment;
import zelisline.ub.purchasing.domain.SupplierPaymentAllocation;
import zelisline.ub.tenancy.repository.DomainMappingRepository;

/**
 * {@code sumPaidByInvoiceIds} backs the desktop supplier-payments sync
 * (POST /api/v1/desktop/sync/supplier-invoice-payments): it must answer only
 * for the caller's business and report 0 for a bill with no payments.
 */
@SpringBootTest
@ActiveProfiles("test")
@TestPropertySource(properties = "spring.jpa.hibernate.ddl-auto=create-drop")
class SupplierPaymentAllocationSumPaidIT {

    private static final String BIZ_A = "aaaaaaaa-5a1d-0000-0000-00000000000a";
    private static final String BIZ_B = "bbbbbbbb-5a1d-0000-0000-00000000000b";

    @Autowired
    private SupplierInvoiceRepository supplierInvoiceRepository;
    @Autowired
    private SupplierPaymentRepository supplierPaymentRepository;
    @Autowired
    private SupplierPaymentAllocationRepository allocationRepository;

    @MockitoBean
    @SuppressWarnings("unused")
    private DomainMappingRepository domainMappingRepository;

    private String paidPartlyA;
    private String unpaidA;
    private String paidB;

    @BeforeEach
    void seed() {
        cleanUp();
        paidPartlyA = invoice(BIZ_A, "1000.00");
        unpaidA = invoice(BIZ_A, "500.00");
        paidB = invoice(BIZ_B, "800.00");

        String payA = payment(BIZ_A, "700.00");
        allocate(BIZ_A, payA, paidPartlyA, "300.00");
        allocate(BIZ_A, payA, paidPartlyA, "400.00");
        String payB = payment(BIZ_B, "800.00");
        allocate(BIZ_B, payB, paidB, "800.00");
    }

    @AfterEach
    void cleanUp() {
        allocationRepository.deleteAll(allocationRepository.findAll().stream()
            .filter(a -> Set.of(paidPartlyA, unpaidA, paidB).contains(a.getSupplierInvoiceId()))
            .toList());
        supplierPaymentRepository.deleteAll(supplierPaymentRepository.findAll().stream()
            .filter(p -> BIZ_A.equals(p.getBusinessId()) || BIZ_B.equals(p.getBusinessId()))
            .toList());
        supplierInvoiceRepository.deleteAll(supplierInvoiceRepository.findAll().stream()
            .filter(i -> BIZ_A.equals(i.getBusinessId()) || BIZ_B.equals(i.getBusinessId()))
            .toList());
    }

    @Test
    void sumsOwnBillsReportsZeroForUnpaidAndIgnoresAnotherBusinessesBill() {
        Map<String, BigDecimal> paid = asMap(allocationRepository.sumPaidByInvoiceIds(
            BIZ_A, List.of(paidPartlyA, unpaidA, paidB)));

        assertThat(paid).containsOnlyKeys(paidPartlyA, unpaidA);
        assertThat(paid.get(paidPartlyA)).isEqualByComparingTo("700.00");
        assertThat(paid.get(unpaidA)).isEqualByComparingTo("0");
    }

    @Test
    void anotherBusinessOnlyGetsItsOwnBill() {
        Map<String, BigDecimal> paid = asMap(allocationRepository.sumPaidByInvoiceIds(
            BIZ_B, List.of(paidPartlyA, unpaidA, paidB)));

        assertThat(paid).containsOnlyKeys(paidB);
        assertThat(paid.get(paidB)).isEqualByComparingTo("800.00");
    }

    private static Map<String, BigDecimal> asMap(List<Object[]> rows) {
        return rows.stream().collect(Collectors.toMap(
            r -> (String) r[0], r -> new BigDecimal(r[1].toString())));
    }

    private String invoice(String businessId, String grand) {
        SupplierInvoice inv = new SupplierInvoice();
        inv.setBusinessId(businessId);
        inv.setSupplierId(UUID.randomUUID().toString());
        inv.setInvoiceNumber("PB-" + UUID.randomUUID().toString().substring(0, 8));
        inv.setInvoiceDate(LocalDate.of(2026, 8, 20));
        inv.setSubtotal(new BigDecimal(grand));
        inv.setGrandTotal(new BigDecimal(grand));
        inv.setStatus(PurchasingConstants.INVOICE_POSTED);
        return supplierInvoiceRepository.save(inv).getId();
    }

    private String payment(String businessId, String amount) {
        SupplierPayment p = new SupplierPayment();
        p.setBusinessId(businessId);
        p.setSupplierId(UUID.randomUUID().toString());
        p.setPaidAt(Instant.parse("2026-08-21T09:00:00Z"));
        p.setPaymentMethod("cash");
        p.setAmount(new BigDecimal(amount));
        p.setStatus(PurchasingConstants.PAYMENT_POSTED);
        return supplierPaymentRepository.save(p).getId();
    }

    private void allocate(String businessId, String paymentId, String invoiceId, String amount) {
        SupplierPaymentAllocation a = new SupplierPaymentAllocation();
        a.setBusinessId(businessId);
        a.setSupplierPaymentId(paymentId);
        a.setSupplierInvoiceId(invoiceId);
        a.setAmount(new BigDecimal(amount));
        allocationRepository.save(a);
    }
}
