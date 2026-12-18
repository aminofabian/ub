package zelisline.ub.ai.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;

import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import com.fasterxml.jackson.databind.ObjectMapper;

import zelisline.ub.ai.api.dto.PurchaseOrderSlipReadResponse;
import zelisline.ub.ai.api.dto.ReadPurchaseOrderSlipRequest;
import zelisline.ub.ai.application.provider.AiChatCompletionRequest;
import zelisline.ub.ai.application.provider.AiChatCompletionResult;
import zelisline.ub.ai.application.provider.AiProviderRouter;

class PurchaseOrderSlipReaderServiceTest {

    private static final byte[] TINY_JPEG = new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0};
    private final SokoMindRuntimeService runtime = mock(SokoMindRuntimeService.class);
    private final AiProviderRouter router = mock(AiProviderRouter.class);
    private final PurchaseOrderSlipReaderService service =
            new PurchaseOrderSlipReaderService(runtime, router, new ObjectMapper());

    PurchaseOrderSlipReaderServiceTest() {
        when(runtime.isEnabled()).thenReturn(true);
        ResolvedSokoMindConfig config = config();
        when(runtime.config()).thenReturn(config);
    }

    private static ResolvedSokoMindConfig config() {
        return new ResolvedSokoMindConfig(
                true, true, false, false, "deepseek", "en-KE",
                "sk-openai", "", "gpt-4o-mini", "gpt-4.1", "gpt-4o",
                "", "", "claude-haiku", "claude-sonnet",
                "sk-deepseek", "https://api.deepseek.com/chat/completions",
                "deepseek-v31.p.rapidapi.com", "DeepSeek-V3-0324", "",
                "", "https://openrouter.ai/api/v1", "", "", "",
                false, 8, null, 8, null);
    }

    private static ReadPurchaseOrderSlipRequest request(byte[] bytes, String mime) {
        return new ReadPurchaseOrderSlipRequest(Base64.getEncoder().encodeToString(bytes), mime);
    }

    private static AiChatCompletionResult answer(String content) {
        return new AiChatCompletionResult(content, "openai_compatible", "gpt-4o", 10, 20);
    }

    @Test
    void readsRowsAsWrittenWithoutChoosingCatalogueItems() {
        when(router.completeVision(any())).thenReturn(answer("""
                ```json
                {"lines":[
                  {"rawText":"Spinach 150 45 bun","writtenName":"Spinach","quantity":45,"unit":"bun","lineTotal":150,"confidence":0.99,"note":null},
                  {"name":"3-20","qty":"12","lineTotal":"80","confidence":92,"note":"two readings possible"}
                ],"handwrittenTotal":2465}
                ```
                """));

        PurchaseOrderSlipReadResponse result = service.read(request(TINY_JPEG, "image/jpeg"));

        assertThat(result.handwrittenTotal()).isEqualByComparingTo("2465");
        assertThat(result.lines()).hasSize(2);
        assertThat(result.lines().get(0).writtenName()).isEqualTo("Spinach");
        assertThat(result.lines().get(0).quantity()).isEqualByComparingTo("45");
        assertThat(result.lines().get(1).writtenName()).isEqualTo("3-20");
        assertThat(result.lines().get(1).unit()).isNull();
        assertThat(result.lines().get(1).confidence()).isEqualTo(0.92);
        assertThat(result.lines().get(1).lineTotal()).isEqualByComparingTo("80");

        ArgumentCaptor<AiChatCompletionRequest> sent = ArgumentCaptor.forClass(AiChatCompletionRequest.class);
        verify(router).completeVision(sent.capture());
        assertThat(sent.getValue().model()).isEqualTo("gpt-4o");
        assertThat(sent.getValue().images()).singleElement().satisfies(image -> {
            assertThat(image.mimeType()).isEqualTo("image/jpeg");
            assertThat(Base64.getDecoder().decode(image.base64())).isEqualTo(TINY_JPEG);
        });
        assertThat(sent.getValue().messages()).extracting(AiChatCompletionRequest.AiChatMessage::role)
                .containsExactly("system", "user");
    }

    @Test
    void aMisleadingNumberFieldIsNotGuessed() {
        when(router.completeVision(any())).thenReturn(answer("""
                {"lines":[
                  {"rawText":"Hoho 10- 100 10 pcs","writtenName":"Hoho","quantity":null,"lineTotal":null,"confidence":0.4,"note":"digits unclear"}
                ],"handwrittenTotal":null}
                """));

        PurchaseOrderSlipReadResponse result = service.read(request(TINY_JPEG, "image/jpeg"));

        assertThat(result.lines().get(0).quantity()).isNull();
        assertThat(result.lines().get(0).lineTotal()).isNull();
        assertThat(result.lines().get(0).note()).isEqualTo("digits unclear");
    }

    @Test
    void disabledPhotoReadingDoesNotCallTheProvider() {
        when(runtime.isEnabled()).thenReturn(false);

        assertStatus(() -> service.read(request(TINY_JPEG, "image/jpeg")), HttpStatus.SERVICE_UNAVAILABLE);
        verify(router, never()).completeVision(any());
    }

    @Test
    void rejectsInvalidBase64AndMismatchedFileType() {
        assertStatus(() -> service.read(new ReadPurchaseOrderSlipRequest("not base64!!!", "image/jpeg")), HttpStatus.BAD_REQUEST);
        byte[] png = new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A};
        assertStatus(() -> service.read(request(png, "image/jpeg")), HttpStatus.BAD_REQUEST);
        verify(router, never()).completeVision(any());
    }

    @Test
    void rejectsOversizedImage() {
        byte[] huge = new byte[PurchaseOrderSlipReaderService.MAX_DECODED_BYTES + 1];
        huge[0] = (byte) 0xFF;
        huge[1] = (byte) 0xD8;
        huge[2] = (byte) 0xFF;
        assertStatus(() -> service.read(request(huge, "image/jpeg")), HttpStatus.PAYLOAD_TOO_LARGE);
    }

    @Test
    void malformedOrEmptyModelOutputIsABadGateway() {
        when(router.completeVision(any())).thenReturn(answer("This is not JSON"));
        assertStatus(() -> service.read(request(TINY_JPEG, "image/jpeg")), HttpStatus.BAD_GATEWAY);

        when(router.completeVision(any())).thenReturn(answer("{\"lines\":[],\"handwrittenTotal\":null}"));
        assertStatus(() -> service.read(request(TINY_JPEG, "image/jpeg")), HttpStatus.UNPROCESSABLE_ENTITY);
    }

    @Test
    void providerFailureIsReportedAsBadGateway() {
        when(router.completeVision(any())).thenThrow(new IllegalStateException("socket closed"));
        assertThatThrownBy(() -> service.read(request(TINY_JPEG, "image/jpeg")))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("did not respond");
    }

    @Test
    void acceptsDataUrlAndReencodedBase64() {
        String b64 = Base64.getEncoder().encodeToString(TINY_JPEG);
        byte[] decoded = PurchaseOrderSlipReaderService.decodeAndValidateImage(
                "data:image/jpeg;base64," + b64, "image/jpeg");
        assertThat(decoded).isEqualTo(TINY_JPEG);
    }

    @Test
    void ignoresNonObjectRowsButKeepsARawTextFallback() {
        when(router.completeVision(any())).thenReturn(answer("""
                {"lines":[null,42,{"rawText":"Mangoes 80 12 pcs"},{"rawText":"   "}],"handwrittenTotal":0}
                """));
        PurchaseOrderSlipReadResponse result = service.read(request(TINY_JPEG, "image/jpeg"));
        assertThat(result.lines()).singleElement().satisfies(line -> {
            assertThat(line.writtenName()).isEqualTo("Mangoes 80 12 pcs");
            assertThat(line.quantity()).isNull();
        });
        assertThat(result.handwrittenTotal()).isEqualByComparingTo(BigDecimal.ZERO);
    }

    private static void assertStatus(ThrowingCallable action, HttpStatus expected) {
        assertThatThrownBy(action)
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(error -> assertThat(((ResponseStatusException) error).getStatusCode()).isEqualTo(expected));
    }
}
