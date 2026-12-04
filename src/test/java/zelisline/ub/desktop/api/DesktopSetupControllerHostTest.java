package zelisline.ub.desktop.api;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class DesktopSetupControllerHostTest {

    @Test
    void kioskHostsAreNotCustomDomains() {
        assertTrue(DesktopSetupController.isPlatformHost("test.kiosk.ke"));
        assertTrue(DesktopSetupController.isPlatformHost("KIOSK.KE"));
        assertFalse(DesktopSetupController.isPlatformHost("mamashop.co.ke"));
        // Look-alikes are custom domains, not ours.
        assertFalse(DesktopSetupController.isPlatformHost("mykiosk.ke"));
        assertFalse(DesktopSetupController.isPlatformHost("kiosk.ke.example.com"));
    }
}
