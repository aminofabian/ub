package zelisline.ub.ai.application.provider;

import zelisline.ub.ai.application.ResolvedSokoMindConfig;

public interface AiProvider {

    String id();

    boolean supports(String primaryProvider);

    AiChatCompletionResult complete(ResolvedSokoMindConfig config, AiChatCompletionRequest request);

    /**
     * Image-aware completion. Text-only providers don't need to implement this;
     * the SokoMind router only sends vision work to a provider that supports it.
     */
    default AiChatCompletionResult completeVision(
            ResolvedSokoMindConfig config,
            AiChatCompletionRequest request) {
        throw new org.springframework.web.server.ResponseStatusException(
                org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE,
                "The configured AI provider cannot read images. Use a vision-capable OpenAI model.");
    }
}
