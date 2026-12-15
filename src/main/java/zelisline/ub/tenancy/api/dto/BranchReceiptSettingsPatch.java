package zelisline.ub.tenancy.api.dto;

import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;

public record BranchReceiptSettingsPatch(
        @Size(max = 80) String phone,
        @Size(max = 255) String email,
        @Size(max = 500) String website,
        @Size(max = 40) String tillNumber,
        @Size(max = 500) String footerNote,
        @Size(max = 120) String printerCupsName,
        /** Null = leave unchanged; true/false persists the WhatsApp receipt toggle. */
        Boolean whatsappReceiptEnabled,
        /** Null = leave unchanged; true/false persists the customer-name-on-receipt toggle. */
        Boolean customerNameOnReceipt,
        /**
         * {@code slip} selects the slip layout. Any other value, including
         * {@code standard}, clears it. Null leaves the saved choice unchanged.
         */
        @Size(max = 20) String template,
        @Size(max = 160) String tagline,
        @Size(max = 200) String returnsNote,
        /** Printed in front of the receipt number, e.g. {@code 26-200-}. */
        @Size(max = 24) String receiptPrefix,
        /** Text or URL encoded in the QR at the top of a slip. Blank uses the receipt number. */
        @Size(max = 500) String headerQr,
        /** Null leaves paybills unchanged. An empty list clears them. */
        @Valid @Size(max = 4) List<ReceiptPaybillLine> paybills,
        /**
         * Null leaves the clerk counter's selling switch unchanged.
         * Missing on a saved branch means selling is allowed.
         */
        Boolean clerkSellEnabled,
        /** Null leaves forwarding unchanged. Missing on a saved branch means forwarding is allowed. */
        Boolean clerkForwardEnabled,
        /** Null leaves the cashier-print switch unchanged. Missing means off. */
        Boolean clerkPrintReceipt,
        /** Till that prints a forwarded receipt. Null leaves it. Blank clears it. */
        @Size(max = 36) String clerkPrintUserId
) {

    public boolean touchesClerkCounter() {
        return clerkSellEnabled != null
                || clerkForwardEnabled != null
                || clerkPrintReceipt != null
                || clerkPrintUserId != null;
    }

    /** The four clerk-counter switches; every other receipt field stays unchanged. */
    public static BranchReceiptSettingsPatch clerkPolicy(
            Boolean sellEnabled,
            Boolean forwardEnabled,
            Boolean printReceipt,
            String printUserId
    ) {
        return new BranchReceiptSettingsPatch(
                null, null, null, null, null, null, null, null, null, null,
                null, null, null, null,
                sellEnabled, forwardEnabled, printReceipt, printUserId
        );
    }

    /** Shape from before the slip template. Missing slip fields stay unchanged. */
    public BranchReceiptSettingsPatch(
            String phone,
            String email,
            String website,
            String tillNumber,
            String footerNote,
            String printerCupsName,
            Boolean whatsappReceiptEnabled,
            Boolean customerNameOnReceipt
    ) {
        this(
                phone,
                email,
                website,
                tillNumber,
                footerNote,
                printerCupsName,
                whatsappReceiptEnabled,
                customerNameOnReceipt,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null
        );
    }
}
