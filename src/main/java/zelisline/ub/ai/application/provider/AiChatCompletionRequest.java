package zelisline.ub.ai.application.provider;

import java.util.List;

/** Chat completion request for a single SokoMind turn (non-streaming). */
public record AiChatCompletionRequest(
        String model,
        List<AiChatMessage> messages,
        double temperature,
        Integer maxTokens,
        List<AiImage> images
) {
    /** Text-only requests keep their original four-argument shape. */
    public AiChatCompletionRequest(
            String model,
            List<AiChatMessage> messages,
            double temperature,
            Integer maxTokens) {
        this(model, messages, temperature, maxTokens, List.of());
    }

    public record AiChatMessage(String role, String content) {}

    /** A base64-encoded image attached to a user turn. */
    public record AiImage(String mimeType, String base64) {}
}
