package zelisline.ub.desktop.api.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * Forwarded grocery invoices exchanged between the till and the online shop.
 * Only non-remote cashier-forwarded bills travel; delivery/remote bills stay on
 * their own register. Lines are immutable after issue.
 */
public record GroceryInvoiceSyncSnapshot(
        @Size(max = 200) @Valid List<InvoiceData> invoices
) {

    public record InvoiceData(
            @NotBlank @Size(max = 36) String id,
            @NotBlank @Size(max = 36) String branchId,
            @NotBlank @Size(max = 24) String status,
            @NotBlank @Size(max = 191) String barcodeCode,
            @NotNull BigDecimal subtotal,
            @NotNull BigDecimal grandTotal,
            @NotBlank @Size(max = 36) String createdBy,
            @Size(max = 36) String cancelledBy,
            Instant cancelledAt,
            @Size(max = 500) String cancelledReason,
            @Size(max = 36) String paidBy,
            Instant paidAt,
            @Size(max = 36) String saleId,
            @Size(max = 36) String lockedBy,
            Instant lockedAt,
            Instant lockExpiresAt,
            @NotNull Instant expiresAt,
            @Size(max = 2000) String notes,
            @Size(max = 32) String customerPhone,
            @Size(max = 36) String customerId,
            @Size(max = 36) String tradeAccountId,
            Instant createdAt,
            @NotNull Instant updatedAt,
            @Size(max = 200) @Valid List<LineData> lines
    ) {}

    public record LineData(
            @NotBlank @Size(max = 36) String id,
            @NotBlank @Size(max = 36) String itemId,
            @NotBlank @Size(max = 500) String itemName,
            int lineIndex,
            @NotNull BigDecimal quantity,
            @NotBlank @Size(max = 16) String unitName,
            @NotNull BigDecimal unitPrice,
            @NotNull BigDecimal lineTotal
    ) {}
}
