package zelisline.ub.grocery.api.dto;

import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;

public record CreateGroceryInvoiceRequest(
        @NotBlank String branchId,
        @NotEmpty @Valid List<CreateGroceryInvoiceLineRequest> lines,
        String notes,
        /**
         * Delivery bill: an unpaid sale that leaves with the goods.
         * Phone is optional; when present, an M-Pesa prompt is sent.
         */
        Boolean remote,
        String customerPhone,
        String customerId
) {
    public CreateGroceryInvoiceRequest(String branchId, List<CreateGroceryInvoiceLineRequest> lines, String notes) {
        this(branchId, lines, notes, null, null, null);
    }
}
