package zelisline.ub.till.api.dto;

import java.time.Instant;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * What a browser till knows about its receipt printer after a print or after
 * the cashier picks a printer. The till is the {@code X-Till-Device-Id} header;
 * the business comes from the session, never from this body.
 */
public record ReportTillPrinterStatusRequest(
        @Size(max = 36) String branchId,
        @NotBlank @Pattern(regexp = "system|network|none") String connection,
        @Size(max = 191) String printerName,
        @Size(max = 32) String bridgeVersion,
        @Size(max = 32) String bridgePlatform,
        @NotBlank @Pattern(regexp = "printed|failed|no_printer|bridge_down|configured") String outcome,
        @Size(max = 500) String failure,
        @NotNull Instant reportedAt
) {
}
