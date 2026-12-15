package zelisline.ub.desktop.device;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import org.junit.jupiter.api.Test;

import zelisline.ub.sales.receipt.SaleReceiptService;
import zelisline.ub.storefront.application.WebOrderReceiptService;

class DesktopDeviceServiceTest {

    @Test
    void printRawForwardsClientRenderedBytesToTheDeviceBridge() {
        DeviceBridge bridge = mock(DeviceBridge.class);
        DesktopDeviceService service = new DesktopDeviceService(
            mock(SaleReceiptService.class),
            mock(WebOrderReceiptService.class),
            bridge
        );
        byte[] bytes = new byte[] {0x1B, 0x40, 0x0A};

        service.printRaw(bytes);

        verify(bridge).printEscPos(bytes);
    }
}
