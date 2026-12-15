package zelisline.ub.desktop.api.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * The owner/admin's clerk-counter switches from the desktop clerk screen.
 * Mirrors the four keys stored in {@code branches.receipt_settings}; the other
 * receipt fields stay untouched.
 */
public record ClerkPolicyRequest(
        @NotNull Boolean sellEnabled,
        @NotNull Boolean forwardEnabled,
        @NotNull Boolean printReceipt,
        @Size(max = 36) String printUserId
) {}
