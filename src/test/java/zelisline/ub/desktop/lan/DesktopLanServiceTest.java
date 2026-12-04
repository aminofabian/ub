package zelisline.ub.desktop.lan;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DesktopLanServiceTest {

    @Test
    void elevatedAddScriptRunsNetshAsAdminForThePosPort() {
        String script = DesktopLanService.elevatedAddScript(List.of(
                new DesktopLanService.FirewallRule("Palmart Kiosk 5050", "TCP", 5050)));

        assertThat(script)
                .contains("$a = '/s /c \"%SystemRoot%\\System32\\netsh.exe advfirewall firewall add rule "
                        + "name=\"Palmart Kiosk 5050\" dir=in action=allow protocol=TCP localport=5050\"'")
                .contains("System32\\cmd.exe")
                .contains("-Verb RunAs")
                .contains("exit $p.ExitCode")
                .contains("catch { exit 1223 }");
    }

    @Test
    void elevatedAddScriptAddsBothRulesBehindOnePrompt() {
        DesktopLanService service = new DesktopLanService(appData.toString(), 5050);
        String script = DesktopLanService.elevatedAddScript(service.firewallRules());

        assertThat(script)
                .contains("protocol=TCP localport=5050 && %SystemRoot%")
                .contains("name=\"Palmart Kiosk 5050 mDNS\" dir=in action=allow protocol=UDP localport=5353")
                .containsOnlyOnce("Start-Process");
    }

    @Test
    void elevatedAddScriptCannotBreakOutOfItsQuotes() {
        String script = DesktopLanService.elevatedAddScript(List.of(
                new DesktopLanService.FirewallRule("Kiosk ' \"; rm -r x", "TCP", 5050)));

        // Single quotes are doubled (PowerShell literal), double quotes dropped (netsh token).
        assertThat(script).contains("name=\"Kiosk '' ; rm -r x\"");
    }

    @TempDir
    Path appData;

    private Path sharedFile() {
        return appData.resolve("conf").resolve("lan-shared-address");
    }

    @Test
    void firstLookAdoptsTheCurrentAddressInsteadOfFlaggingAChange() throws Exception {
        DesktopLanService service = new DesktopLanService(appData.toString(), 5050);

        assertThat(service.addressChangedFrom("192.168.1.5", List.of("192.168.1.5"))).isNull();
        assertThat(Files.readString(sharedFile(), StandardCharsets.UTF_8)).isEqualTo("192.168.1.5");
    }

    @Test
    void reportsTheOldAddressWhenThePcNoLongerHasIt() throws Exception {
        DesktopLanService service = new DesktopLanService(appData.toString(), 5050);
        Files.createDirectories(sharedFile().getParent());
        Files.writeString(sharedFile(), "192.168.1.5");

        assertThat(service.addressChangedFrom("192.168.1.9", List.of("192.168.1.9")))
                .isEqualTo("192.168.1.5");
    }

    @Test
    void anAddressStillHeldOnAnotherInterfaceIsNotAChange() throws Exception {
        DesktopLanService service = new DesktopLanService(appData.toString(), 5050);
        Files.createDirectories(sharedFile().getParent());
        Files.writeString(sharedFile(), "192.168.1.5");

        assertThat(service.addressChangedFrom("10.0.0.7", List.of("10.0.0.7", "192.168.1.5"))).isNull();
    }

    @Test
    void offTheNetworkSaysNothingAndKeepsTheRecord() throws Exception {
        DesktopLanService service = new DesktopLanService(appData.toString(), 5050);
        Files.createDirectories(sharedFile().getParent());
        Files.writeString(sharedFile(), "192.168.1.5");

        assertThat(service.addressChangedFrom(null, List.of())).isNull();
        assertThat(Files.readString(sharedFile(), StandardCharsets.UTF_8)).isEqualTo("192.168.1.5");
    }

    @Test
    void reportsTheNameTheShellAdvertises() throws Exception {
        DesktopLanService service = new DesktopLanService(appData.toString(), 5050);
        Path hostFile = appData.resolve("conf").resolve("lan-mdns-host");
        assertThat(service.advertisedHostUrl()).isNull();

        Files.createDirectories(hostFile.getParent());
        Files.writeString(hostFile, "palmart-2.local\n");
        assertThat(service.advertisedHostUrl()).isEqualTo("http://palmart-2.local:5050");
    }

    @Test
    void ignoresAnythingThatIsNotAPlainLocalName() throws Exception {
        DesktopLanService service = new DesktopLanService(appData.toString(), 5050);
        Path hostFile = appData.resolve("conf").resolve("lan-mdns-host");
        Files.createDirectories(hostFile.getParent());

        for (String bad : new String[] {"evil.example.com", "a b.local", "-x.local", "x.local/../", ""}) {
            Files.writeString(hostFile, bad);
            assertThat(service.advertisedHostUrl()).as(bad).isNull();
        }
    }
}
