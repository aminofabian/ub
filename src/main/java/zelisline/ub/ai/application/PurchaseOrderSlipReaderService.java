package zelisline.ub.ai.application;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import lombok.RequiredArgsConstructor;

import zelisline.ub.ai.api.dto.PurchaseOrderSlipReadResponse;
import zelisline.ub.ai.api.dto.PurchaseOrderSlipReadResponse.SlipLine;
import zelisline.ub.ai.api.dto.ReadPurchaseOrderSlipRequest;
import zelisline.ub.ai.application.provider.AiChatCompletionRequest;
import zelisline.ub.ai.application.provider.AiChatCompletionResult;
import zelisline.ub.ai.application.provider.AiProviderRouter;

/**
 * Reads a photographed handwritten purchase list into editable rows.
 *
 * <p>This is deliberately only an extraction step: the model is told not to
 * choose catalogue items, calculate money, or place an order. The browser
 * matches the written names against the current supplier's catalogue, lets the
 * person confirm variants and totals, and sends the order through the normal
 * purchase-order path.</p>
 */
@Service
@RequiredArgsConstructor
public class PurchaseOrderSlipReaderService {

    static final int MAX_DECODED_BYTES = 5 * 1024 * 1024;
    private static final int MAX_LINES = 100;
    private static final int MAX_TOKEN_TEXT = 500;

    static final String SYSTEM_PROMPT =
            """
            You transcribe photographed handwritten supplier-order lists for a Kenyan shop.
            Return ONLY one JSON object. Do not use markdown fences or add commentary.
            Copy what is written. Never choose catalogue products, calculate totals, or invent missing numbers.
            Rows may be in any order, such as "Spinach 150 45 bun" = written name, line total, quantity, unit.
            The middle amount is the extended line total, not a unit price. Use a corrected or crossed-out
            number only when a final replacement is visible. Preserve local names and size codes exactly
            (for example Hoho, 3-20, Butternut, 1-65). If a digit is genuinely uncertain, use null and
            explain briefly in note instead of guessing. Ignore crossed-out rows and blank lines.

            JSON shape:
            {"lines":[{"rawText":"the whole visible row","writtenName":"product words only","quantity":number or null,
            "unit":"bun|pcs|kg|... or null","lineTotal":number or null,"confidence":0..1,
            "note":"short caveat or null"}],"handwrittenTotal":number or null}

            If a bottom total is visible, copy it to handwrittenTotal. If there are no rows, return
            {"lines":[],"handwrittenTotal":null}.
            """;

    static final String USER_PROMPT =
            "Read this slip. Transcribe every product row and the bottom total if present. Return JSON only.";

    private final SokoMindRuntimeService runtimeService;
    private final AiProviderRouter providerRouter;
    private final ObjectMapper objectMapper;

    public PurchaseOrderSlipReadResponse read(ReadPurchaseOrderSlipRequest request) {
        if (!runtimeService.isEnabled()) {
            throw new ResponseStatusException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "Photo reading is not switched on. You can type or paste the list instead.");
        }
        String mimeType = request.mimeType() == null
                ? ""
                : request.mimeType().trim().toLowerCase(Locale.ROOT);
        byte[] image = decodeAndValidateImage(request.imageBase64(), mimeType);

        AiChatCompletionRequest completion = new AiChatCompletionRequest(
                runtimeService.config().openaiVisionModel(),
                List.of(
                        new AiChatCompletionRequest.AiChatMessage("system", SYSTEM_PROMPT),
                        new AiChatCompletionRequest.AiChatMessage("user", USER_PROMPT)),
                0.1,
                2800,
                List.of(new AiChatCompletionRequest.AiImage(mimeType, Base64.getEncoder().encodeToString(image))));

        AiChatCompletionResult result;
        try {
            result = providerRouter.completeVision(completion);
        } catch (ResponseStatusException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_GATEWAY,
                    "The slip reader did not respond. Try again, or type or paste the list instead.");
        }
        return parse(result);
    }

    /**
     * Decode only a bounded, genuine JPEG/PNG/WebP. This rejects arbitrary data
     * before it reaches the model provider.
     */
    static byte[] decodeAndValidateImage(String encoded, String mimeType) {
        String normalized = encoded == null ? "" : encoded.trim();
        if (normalized.startsWith("data:")) {
            int comma = normalized.indexOf(',');
            if (comma > 0) normalized = normalized.substring(comma + 1);
        }
        normalized = normalized.replaceAll("\\s+", "");
        if (normalized.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose a photo of the slip first.");
        }
        byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(normalized);
        } catch (IllegalArgumentException ex) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "That photo could not be read. Try another photo or type the list.");
        }
        if (bytes.length == 0 || bytes.length > MAX_DECODED_BYTES) {
            throw new ResponseStatusException(
                    HttpStatus.PAYLOAD_TOO_LARGE,
                    "That photo is too large. Use a photo under 5 MB.");
        }
        boolean valid = switch (mimeType) {
            case "image/jpeg" -> startsWith(bytes, new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF});
            case "image/png" -> startsWith(bytes,
                    new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A});
            case "image/webp" -> bytes.length >= 12
                    && "RIFF".equals(new String(bytes, 0, 4, StandardCharsets.US_ASCII))
                    && "WEBP".equals(new String(bytes, 8, 4, StandardCharsets.US_ASCII));
            default -> false;
        };
        if (!valid) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Use a JPEG, PNG or WebP photo of the slip.");
        }
        return bytes;
    }

    PurchaseOrderSlipReadResponse parse(AiChatCompletionResult result) {
        String content = result.content();
        if (content == null || content.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "The slip reader returned an empty reading.");
        }
        JsonNode root;
        try {
            int start = content.indexOf('{');
            int end = content.lastIndexOf('}');
            if (start < 0 || end <= start) throw new IllegalArgumentException("no JSON object");
            root = objectMapper.readTree(content.substring(start, end + 1));
        } catch (Exception ex) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_GATEWAY,
                    "The slip reader response could not be read. Try again or paste the list.");
        }
        JsonNode rows = root.path("lines");
        if (!rows.isArray()) rows = root.path("items");
        if (!rows.isArray()) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_GATEWAY,
                    "The slip reader response could not be read. Try again or paste the list.");
        }
        if (rows.size() > MAX_LINES) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_GATEWAY,
                    "That slip has too many lines to review at once. Split it into smaller photos.");
        }
        List<SlipLine> lines = new ArrayList<>();
        for (JsonNode row : rows) {
            String rawText = readText(row, "rawText");
            String writtenName = readText(row, "writtenName");
            if (writtenName.isEmpty()) writtenName = readText(row, "name");
            if (writtenName.isEmpty() && rawText.isEmpty()) continue;
            if (writtenName.isEmpty()) writtenName = rawText;
            BigDecimal quantity = positiveDecimal(row, "quantity");
            if (quantity == null) quantity = positiveDecimal(row, "qty");
            BigDecimal lineTotal = nonNegativeDecimal(row, "lineTotal");
            if (lineTotal == null) lineTotal = nonNegativeDecimal(row, "amount");
            lines.add(new SlipLine(
                    clip(rawText, MAX_TOKEN_TEXT),
                    clip(writtenName, 200),
                    bounded(quantity),
                    nullIfBlank(clip(readText(row, "unit"), 32)),
                    bounded(lineTotal),
                    confidence(row.get("confidence")),
                    nullIfBlank(clip(readText(row, "note"), MAX_TOKEN_TEXT))
            ));
        }
        if (lines.isEmpty()) {
            throw new ResponseStatusException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    "No product rows could be read. Try a clearer, straight-on photo or paste the list.");
        }
        BigDecimal handwrittenTotal = nonNegativeDecimal(root, "handwrittenTotal");
        if (handwrittenTotal == null) handwrittenTotal = nonNegativeDecimal(root, "total");
        return new PurchaseOrderSlipReadResponse(
                List.copyOf(lines),
                bounded(handwrittenTotal),
                result.provider(),
                result.model());
    }

    private static boolean startsWith(byte[] bytes, byte[] prefix) {
        if (bytes.length < prefix.length) return false;
        for (int i = 0; i < prefix.length; i++) {
            if (bytes[i] != prefix[i]) return false;
        }
        return true;
    }

    private static String readText(JsonNode node, String field) {
        JsonNode value = node.path(field);
        if (!value.isTextual() && !value.isNumber()) return "";
        return value.asText().trim().replaceAll("\\s+", " ");
    }

    private static BigDecimal numeric(JsonNode value) {
        if (value == null || value.isMissingNode() || value.isNull()) return null;
        try {
            if (value.isNumber()) return value.decimalValue();
            if (value.isTextual()) {
                String cleaned = value.asText().trim()
                        .replace(",", "")
                        .replaceAll("(?i)^ksh\\.?\\s*", "")
                        .replaceAll("[^0-9.\\-]", "");
                if (cleaned.isEmpty()) return null;
                return new BigDecimal(cleaned);
            }
        } catch (NumberFormatException ignored) {
            return null;
        }
        return null;
    }

    private static BigDecimal positiveDecimal(JsonNode node, String field) {
        BigDecimal value = numeric(node.path(field));
        return value != null && value.signum() > 0 ? value : null;
    }

    private static BigDecimal nonNegativeDecimal(JsonNode node, String field) {
        BigDecimal value = numeric(node.path(field));
        return value != null && value.signum() >= 0 ? value : null;
    }

    private static Double confidence(JsonNode value) {
        BigDecimal number = numeric(value);
        if (number == null) return null;
        double v = number.doubleValue();
        if (v > 1 && v <= 100) v = v / 100;
        return Math.max(0, Math.min(1, v));
    }

    private static BigDecimal bounded(BigDecimal value) {
        if (value == null) return null;
        BigDecimal max = new BigDecimal("1000000000");
        if (value.abs().compareTo(max) > 0) return null;
        return value.setScale(4, RoundingMode.HALF_UP).stripTrailingZeros();
    }

    private static String clip(String value, int max) {
        if (value == null) return "";
        return value.length() <= max ? value : value.substring(0, max);
    }

    private static String nullIfBlank(String value) {
        return value == null || value.isBlank() ? null : value;
    }
}
