package zelisline.ub.desktop.api.dto;

import java.util.List;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * Till → cloud: "how much has been paid online on these supplier bills?"
 * The till sends the ids of its recent bills; the cloud answers for the ones
 * it holds. Stateless (no cursor), so a payment reversed online is picked up
 * as well as a new one. See ADR 0071.
 */
public record SupplierInvoicePaymentsRequest(
        @NotNull @Size(max = SupplierInvoicePaymentsRequest.MAX_IDS) List<@NotNull @Size(max = 36) String> invoiceIds
) {
    public static final int MAX_IDS = 1000;
}
