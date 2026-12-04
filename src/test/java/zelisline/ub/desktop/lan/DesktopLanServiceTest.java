package zelisline.ub.desktop.lan;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class DesktopLanServiceTest {

    @Test
    void elevatedAddScriptRunsNetshAsAdminForThePosPort() {
        String script = DesktopLanService.elevatedAddScript("Palmart Kiosk 5050", 5050);

        assertThat(script)
                .contains("$a = 'advfirewall firewall add rule name=\"Palmart Kiosk 5050\" dir=in action=allow protocol=TCP localport=5050'")
                .contains("-Verb RunAs")
                .contains("exit $p.ExitCode")
                .contains("catch { exit 1223 }");
    }

    @Test
    void elevatedAddScriptCannotBreakOutOfItsQuotes() {
        String script = DesktopLanService.elevatedAddScript("Kiosk ' \"; rm -r x", 5050);

        // Single quotes are doubled (PowerShell literal), double quotes dropped (netsh token).
        assertThat(script).contains("name=\"Kiosk '' ; rm -r x\"");
    }
}
