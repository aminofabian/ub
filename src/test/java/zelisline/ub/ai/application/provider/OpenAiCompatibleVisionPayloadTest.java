package zelisline.ub.ai.application.provider;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

class OpenAiCompatibleVisionPayloadTest {

    @Test
    void textOnlyRequestsKeepPlainStringContent() {
        AiChatCompletionRequest request = new AiChatCompletionRequest(
                "gpt-4o",
                List.of(new AiChatCompletionRequest.AiChatMessage("user", "hello")),
                0.1,
                100);

        List<Map<String, Object>> messages = OpenAiCompatibleAiProvider.buildMessagesPayload(request);

        assertThat(messages).containsExactly(Map.of("role", "user", "content", "hello"));
    }

    @Test
    void imagesAttachOnlyToTheLastUserTurnAsDataUrlParts() {
        AiChatCompletionRequest request = new AiChatCompletionRequest(
                "gpt-4o",
                List.of(
                        new AiChatCompletionRequest.AiChatMessage("system", "rules"),
                        new AiChatCompletionRequest.AiChatMessage("user", "first"),
                        new AiChatCompletionRequest.AiChatMessage("assistant", "ok"),
                        new AiChatCompletionRequest.AiChatMessage("user", "read this")),
                0.1,
                100,
                List.of(new AiChatCompletionRequest.AiImage("image/jpeg", "YWJj")));

        List<Map<String, Object>> messages = OpenAiCompatibleAiProvider.buildMessagesPayload(request);

        assertThat(messages.get(0).get("content")).isEqualTo("rules");
        assertThat(messages.get(1).get("content")).isEqualTo("first");
        assertThat(messages.get(2).get("content")).isEqualTo("ok");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> parts =
                (List<Map<String, Object>>) messages.get(3).get("content");
        assertThat(parts).containsExactly(
                Map.<String, Object>of("type", "text", "text", "read this"),
                Map.<String, Object>of(
                        "type", "image_url",
                        "image_url", Map.of("url", "data:image/jpeg;base64,YWJj")));
    }
}
