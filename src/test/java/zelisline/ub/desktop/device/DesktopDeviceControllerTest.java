package zelisline.ub.desktop.device;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.util.Base64;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.server.ResponseStatusException;

import zelisline.ub.platform.security.TenantPrincipal;

class DesktopDeviceControllerTest {

    private final DesktopDeviceService deviceService = mock(DesktopDeviceService.class);
    private final DesktopDeviceController controller = new DesktopDeviceController(deviceService);

    @BeforeEach
    void signIn() {
        SecurityContextHolder.getContext().setAuthentication(
            new UsernamePasswordAuthenticationToken(
                new TenantPrincipal("user-1", "biz-1", "role-1"),
                null,
                List.of()));
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void decodesBase64AndPrintsTheBytes() {
        byte[] bytes = new byte[] {0x1B, 0x40, 0x0A};
        controller.printRaw(
            new DesktopDeviceController.RawPrintRequest(
                Base64.getEncoder().encodeToString(bytes)),
            new MockHttpServletRequest());

        verify(deviceService).printRaw(any(byte[].class));
    }

    @Test
    void rejectsNothingToPrintBeforeCallingTheBridge() {
        assertThatThrownBy(() -> controller.printRaw(
            new DesktopDeviceController.RawPrintRequest(""),
            new MockHttpServletRequest()))
            .isInstanceOf(ResponseStatusException.class)
            .extracting(e -> ((ResponseStatusException) e).getStatusCode())
            .isEqualTo(HttpStatus.BAD_REQUEST);
        verify(deviceService, never()).printRaw(any(byte[].class));
    }

    @Test
    void rejectsInvalidBase64() {
        assertThatThrownBy(() -> controller.printRaw(
            new DesktopDeviceController.RawPrintRequest("not base64 ***"),
            new MockHttpServletRequest()))
            .isInstanceOf(ResponseStatusException.class)
            .extracting(e -> ((ResponseStatusException) e).getStatusCode())
            .isEqualTo(HttpStatus.BAD_REQUEST);
        verify(deviceService, never()).printRaw(any(byte[].class));
    }
}
