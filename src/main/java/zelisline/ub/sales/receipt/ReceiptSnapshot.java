package zelisline.ub.sales.receipt;

import java.util.List;

public record ReceiptSnapshot(
        String businessName,
        String logoUrl,
        String branchName,
        String branchAddress,
        String branchPhone,
        String branchEmail,
        String branchWebsite,
        String tillNumber,
        String branchReceiptMessage,
        String servedByName,
        String currency,
        String saleId,
        /** Short sequential receipt number per business; null for pre-migration sales. */
        Long receiptNo,
        /**
         * When set, used as the document title instead of {@link #receiptLabel()} defaults
         * (e.g. web order pickup tickets).
         */
        String explicitReceiptLabel,
        String soldAtDisplay,
        String saleStatus,
        /**
         * Customer block when the sale is linked to a customer (POS capture, credit
         * tabs, wallet, or web orders); null for anonymous POS sales.
         */
        String customerName,
        String customerPhone,
        List<ReceiptLineRow> lines,
        List<ReceiptPaymentRow> payments,
        /** Tax contained in the total (prices are tax-inclusive); null when the sale had no tax. */
        String taxTotalDisplay,
        String grandTotalDisplay,
        /** Cash handed over; null when not applicable. */
        String cashReceivedDisplay,
        /** Change = cash received − cash kept. On a split that is not the whole bill. */
        String changeGivenDisplay,
        String footerNote,
        /** Tips taken with the sale for staff, shown under the total; null when there were none. */
        String tipTotalDisplay,
        /** Total plus tips — what the customer handed over; null when there were no tips. */
        String amountDueDisplay,
        /**
         * Set when the branch prints the slip template (QR, paybills, tagline).
         * Null keeps the standard layout.
         */
        ReceiptSlip slip
) {

    /** Shape used before the slip template existed. */
    public ReceiptSnapshot(
            String businessName,
            String logoUrl,
            String branchName,
            String branchAddress,
            String branchPhone,
            String branchEmail,
            String branchWebsite,
            String tillNumber,
            String branchReceiptMessage,
            String servedByName,
            String currency,
            String saleId,
            Long receiptNo,
            String explicitReceiptLabel,
            String soldAtDisplay,
            String saleStatus,
            String customerName,
            String customerPhone,
            List<ReceiptLineRow> lines,
            List<ReceiptPaymentRow> payments,
            String taxTotalDisplay,
            String grandTotalDisplay,
            String cashReceivedDisplay,
            String changeGivenDisplay,
            String footerNote,
            String tipTotalDisplay,
            String amountDueDisplay
    ) {
        this(businessName, logoUrl, branchName, branchAddress, branchPhone, branchEmail, branchWebsite, tillNumber, branchReceiptMessage, servedByName, currency, saleId, receiptNo, explicitReceiptLabel, soldAtDisplay, saleStatus, customerName, customerPhone, lines, payments, taxTotalDisplay, grandTotalDisplay, cashReceivedDisplay, changeGivenDisplay, footerNote, tipTotalDisplay, amountDueDisplay, null);
    }

    /** Shape used before tips existed. */
    public ReceiptSnapshot(
            String businessName,
            String logoUrl,
            String branchName,
            String branchAddress,
            String branchPhone,
            String branchEmail,
            String branchWebsite,
            String tillNumber,
            String branchReceiptMessage,
            String servedByName,
            String currency,
            String saleId,
            Long receiptNo,
            String explicitReceiptLabel,
            String soldAtDisplay,
            String saleStatus,
            String customerName,
            String customerPhone,
            List<ReceiptLineRow> lines,
            List<ReceiptPaymentRow> payments,
            String taxTotalDisplay,
            String grandTotalDisplay,
            String cashReceivedDisplay,
            String changeGivenDisplay,
            String footerNote
    ) {
        this(businessName, logoUrl, branchName, branchAddress, branchPhone, branchEmail, branchWebsite, tillNumber, branchReceiptMessage, servedByName, currency, saleId, receiptNo, explicitReceiptLabel, soldAtDisplay, saleStatus, customerName, customerPhone, lines, payments, taxTotalDisplay, grandTotalDisplay, cashReceivedDisplay, changeGivenDisplay, footerNote, null, null, null);
    }

    /** Same sale, printed with the slip template. */
    public ReceiptSnapshot withSlip(ReceiptSlip slip) {
        return new ReceiptSnapshot(
                businessName,
                logoUrl,
                branchName,
                branchAddress,
                branchPhone,
                branchEmail,
                branchWebsite,
                tillNumber,
                branchReceiptMessage,
                servedByName,
                currency,
                saleId,
                receiptNo,
                explicitReceiptLabel,
                soldAtDisplay,
                saleStatus,
                customerName,
                customerPhone,
                lines,
                payments,
                taxTotalDisplay,
                grandTotalDisplay,
                cashReceivedDisplay,
                changeGivenDisplay,
                footerNote,
                tipTotalDisplay,
                amountDueDisplay,
                slip
        );
    }

    /** "Receipt #12" when numbered, else short sale id for pre-migration sales. */
    public String receiptLabel() {
        if (explicitReceiptLabel != null && !explicitReceiptLabel.isBlank()) {
            return explicitReceiptLabel.trim();
        }
        if (receiptNo != null) {
            return "Receipt #" + receiptNo;
        }
        String id = saleId == null ? "" : saleId;
        return "Sale " + (id.length() > 8 ? id.substring(0, 8) : id);
    }
}
