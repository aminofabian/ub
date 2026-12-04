package zelisline.ub.desktop.api.dto;

import java.math.BigDecimal;
import java.util.List;

/** Cloud → till: paid total per supplier bill the cloud holds (0 when nothing is paid). */
public record SupplierInvoicePaymentsSnapshot(List<InvoicePaid> invoices) {

    public record InvoicePaid(String invoiceId, BigDecimal amountPaid) {}
}
