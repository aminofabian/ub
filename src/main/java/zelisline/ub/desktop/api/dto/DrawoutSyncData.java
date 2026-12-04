package zelisline.ub.desktop.api.dto;

import java.math.BigDecimal;
import java.time.Instant;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * A cash drawout travelling with its shift between a till and the online
 * shop. The receiving side stores it for display only: it is saved as already
 * applied to the drawer (the shift's expected cash, which travels with the
 * shift, already includes it), and no drawer or ledger entries are written for
 * it. Approving, rejecting or voiding happens on the side that owns the shift.
 * See ADR 0072.
 */
public record DrawoutSyncData(
        @NotBlank @Size(max = 36) String id,
        @NotBlank @Size(max = 20) String category,
        @NotNull BigDecimal amount,
        @Size(max = 300) String description,
        @Size(max = 255) String recipientName,
        @Size(max = 100) String recipientContact,
        @Size(max = 255) String reference,
        @NotBlank @Size(max = 20) String status,
        int approvalTier,
        @Size(max = 36) String initiatedBy,
        @Size(max = 36) String approvedBy,
        Instant approvedAt,
        @Size(max = 500) String rejectionReason,
        @Size(max = 500) String voidReason,
        Instant voidedAt,
        Instant createdAt
) {}
