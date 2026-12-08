package zelisline.ub.tenancy.api.dto;

import jakarta.validation.constraints.Size;

/** Paybill number and account printed on a slip receipt. */
public record ReceiptPaybillLine(
        @Size(max = 12) String number,
        @Size(max = 24) String account
) {
}
