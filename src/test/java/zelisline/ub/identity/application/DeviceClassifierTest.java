package zelisline.ub.identity.application;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import zelisline.ub.identity.application.DeviceClassifier.Device;
import zelisline.ub.identity.application.DeviceClassifier.Kind;

class DeviceClassifierTest {

    @Test
    void androidPhoneChrome() {
        Device d = DeviceClassifier.classify(
                "Mozilla/5.0 (Linux; Android 13; SM-A145F) AppleWebKit/537.36 (KHTML, like Gecko) "
                        + "Chrome/120.0.0.0 Mobile Safari/537.36");
        assertThat(d).isEqualTo(new Device(Kind.PHONE, "Android", "Chrome"));
    }

    @Test
    void androidTabletHasNoMobileToken() {
        Device d = DeviceClassifier.classify(
                "Mozilla/5.0 (Linux; Android 12; SM-X200) AppleWebKit/537.36 (KHTML, like Gecko) "
                        + "Chrome/120.0.0.0 Safari/537.36");
        assertThat(d.kind()).isEqualTo(Kind.TABLET);
    }

    @Test
    void samsungInternetIsNotReportedAsChrome() {
        Device d = DeviceClassifier.classify(
                "Mozilla/5.0 (Linux; Android 13; SM-A145F) AppleWebKit/537.36 (KHTML, like Gecko) "
                        + "SamsungBrowser/23.0 Chrome/115.0.0.0 Mobile Safari/537.36");
        assertThat(d.browser()).isEqualTo("Samsung Internet");
    }

    @Test
    void iphoneSafari() {
        Device d = DeviceClassifier.classify(
                "Mozilla/5.0 (iPhone; CPU iPhone OS 17_1 like Mac OS X) AppleWebKit/605.1.15 "
                        + "(KHTML, like Gecko) Version/17.1 Mobile/15E148 Safari/604.1");
        assertThat(d).isEqualTo(new Device(Kind.PHONE, "iOS", "Safari"));
    }

    @Test
    void ipadOnIpados15StillSaysIpad() {
        Device d = DeviceClassifier.classify(
                "Mozilla/5.0 (iPad; CPU OS 15_7 like Mac OS X) AppleWebKit/605.1.15 "
                        + "(KHTML, like Gecko) Version/15.6 Mobile/15E148 Safari/604.1");
        assertThat(d).isEqualTo(new Device(Kind.TABLET, "iPadOS", "Safari"));
    }

    @Test
    void windowsEdgeIsNotReportedAsChrome() {
        Device d = DeviceClassifier.classify(
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) "
                        + "Chrome/120.0.0.0 Safari/537.36 Edg/120.0.0.0");
        assertThat(d).isEqualTo(new Device(Kind.COMPUTER, "Windows", "Edge"));
    }

    @Test
    void macFirefox() {
        Device d = DeviceClassifier.classify(
                "Mozilla/5.0 (Macintosh; Intel Mac OS X 10.15; rv:121.0) Gecko/20100101 Firefox/121.0");
        assertThat(d).isEqualTo(new Device(Kind.COMPUTER, "macOS", "Firefox"));
    }

    @Test
    void nativeClients() {
        assertThat(DeviceClassifier.classify("Java-http-client/21.0.2").kind()).isEqualTo(Kind.DESKTOP_APP);
        assertThat(DeviceClassifier.classify("okhttp/4.12.0"))
                .isEqualTo(new Device(Kind.MOBILE_APP, "Android", null));
        assertThat(DeviceClassifier.classify("Cashier/12 CFNetwork/1490.0.4 Darwin/23.2.0"))
                .isEqualTo(new Device(Kind.MOBILE_APP, "iOS", null));
    }

    @Test
    void serverRelayedAndEmptyAgentsAreUnknown() {
        assertThat(DeviceClassifier.classify("node").kind()).isEqualTo(Kind.UNKNOWN);
        assertThat(DeviceClassifier.classify("undici").kind()).isEqualTo(Kind.UNKNOWN);
        assertThat(DeviceClassifier.classify("curl/8.4.0").kind()).isEqualTo(Kind.UNKNOWN);
        assertThat(DeviceClassifier.classify(null).kind()).isEqualTo(Kind.UNKNOWN);
        assertThat(DeviceClassifier.classify("  ").kind()).isEqualTo(Kind.UNKNOWN);
    }

    @Test
    void wireValuesAreLowercase() {
        assertThat(Kind.MOBILE_APP.wire()).isEqualTo("mobile_app");
    }
}
