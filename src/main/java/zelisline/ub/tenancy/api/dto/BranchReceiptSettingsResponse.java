package zelisline.ub.tenancy.api.dto;

import java.util.List;

public record BranchReceiptSettingsResponse(
        String phone,
        String email,
        String website,
        String tillNumber,
        String footerNote,
        /** CUPS queue name on the till Mac (from `lpstat -v`), e.g. Caysn_CN811_UB. */
        String printerCupsName,
        /**
         * When true, cashiers can open a presentable WhatsApp receipt for the
         * customer after a sale.
         */
        boolean whatsappReceiptEnabled,
        /**
         * When true, cash / M-Pesa checkout keeps the optional customer-name
         * field visible so the name can print on the receipt.
         */
        boolean customerNameOnReceipt,
        /** {@code slip} or null. Null means the standard receipt. */
        String template,
        String tagline,
        String returnsNote,
        String receiptPrefix,
        String headerQr,
        List<ReceiptPaybillLine> paybills,
        /** Clerk counter may take cash or an M-Pesa code. Default true when unset. */
        boolean clerkSellEnabled,
        /** Clerk counter may forward the bill. Default true when unset. */
        boolean clerkForwardEnabled,
        /** A forward also prints on {@link #clerkPrintUserId}. Default false when unset. */
        boolean clerkPrintReceipt,
        /** User id of the till that prints a forwarded receipt. */
        String clerkPrintUserId
) {
    public static BranchReceiptSettingsResponse empty() {
        return new BranchReceiptSettingsResponse(
                null, null, null, null, null, null, false, false,
                null, null, null, null, null, List.of(),
                true, true, false, null);
    }

    public boolean slipTemplate() {
        return "slip".equals(template);
    }
}
