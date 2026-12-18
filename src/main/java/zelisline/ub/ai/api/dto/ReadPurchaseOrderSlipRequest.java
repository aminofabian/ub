package zelisline.ub.ai.api.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * A photo of a handwritten purchase list, compressed in the browser and sent
 * as base64. Only row transcription is returned; no stock or order is written.
 */
public record ReadPurchaseOrderSlipRequest(
        @NotBlank @Size(max = 7_000_000) String imageBase64,
        @NotBlank
        @Pattern(
                regexp = "image/(jpeg|png|webp)",
                message = "Use a JPEG, PNG or WebP image"
        )
        String mimeType
) {}
