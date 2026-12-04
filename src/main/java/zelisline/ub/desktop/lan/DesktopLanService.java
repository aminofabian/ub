package zelisline.ub.desktop.lan;

import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Enumeration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Profile;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

/**
 * Manages the "Share on LAN" toggle for the desktop SKU
 * (see {@code DESKTOP_INSTALLATION.md} §11).
 *
 * <p>When LAN mode is enabled, the server binds to {@code 0.0.0.0} instead of
 * {@code 127.0.0.1}, allowing other devices on the same Wi‑Fi network to
 * access the POS at {@code http://<lan-ip>:5050}.
 *
 * <p>The toggle writes a marker file ({@code APP_DATA/conf/lan-enabled}) that
 * the shell reads on next boot. Spring cannot rebind its server socket at
 * runtime, so a restart is required — the controller signals this to the
 * frontend via {@link LanStatus#restartRequired()}.
 */
@Service
@Profile("desktop")
public class DesktopLanService {

    private static final Logger log = LoggerFactory.getLogger(DesktopLanService.class);

    private static final String NETSH = "C:\\Windows\\System32\\netsh.exe";

    private final Path lanEnabledFile;
    /**
     * Written once the till has asked Windows (UAC) to open the firewall at start-up, so a
     * "No" on that prompt is not repeated on every launch. Turning LAN on again asks anew.
     */
    private final Path firewallAskedFile;
    private final int serverPort;
    /** Windows Firewall rule name used to open the POS port for LAN clients. */
    private final String firewallRuleName;

    public DesktopLanService(
            @Value("${APP_DATA:${user.home}/.palmart}") String appDataDir,
            @Value("${server.port:5050}") int serverPort) {
        this.lanEnabledFile = Path.of(appDataDir, "conf", "lan-enabled");
        this.firewallAskedFile = Path.of(appDataDir, "conf", "lan-firewall-asked");
        this.serverPort = serverPort;
        this.firewallRuleName = "Palmart Kiosk " + serverPort;
    }

    /** Is LAN sharing currently active? (Reads the marker file, not the live bind.) */
    public boolean isLanEnabled() {
        return Files.exists(lanEnabledFile);
    }

    /**
     * Toggle LAN sharing on or off. Writes (or deletes) the marker file.
     * The actual bind change takes effect on the next restart.
     */
    public void setLanEnabled(boolean enabled) {
        try {
            if (enabled) {
                Files.createDirectories(lanEnabledFile.getParent());
                Files.writeString(lanEnabledFile, "true", StandardCharsets.UTF_8);
                log.info("[LAN] enabled — server will bind to 0.0.0.0 on next restart");
                // Best effort: Windows Firewall would otherwise block other
                // devices from reaching this PC even though the bind is 0.0.0.0.
                // Fails silently when the app lacks admin rights — the frontend
                // then shows the manual one-liner from {@link #firewallNote()}.
                applyFirewallRule(true);
            } else {
                Files.deleteIfExists(lanEnabledFile);
                log.info("[LAN] disabled — server will bind to 127.0.0.1 on next restart");
                applyFirewallRule(false);
            }
        } catch (IOException e) {
            log.error("[LAN] failed to write lan-enabled file: {}", e.getMessage());
            throw new RuntimeException("Failed to toggle LAN mode", e);
        }
    }

    /**
     * Detects the best LAN IP address for displaying to the user.
     * Skips loopback, virtual, and Docker interfaces; prefers
     * en0/eth0 (the built‑in Ethernet/Wi‑Fi adapter).
     */
    public List<String> detectLanAddresses() {
        List<String> addresses = new ArrayList<>();
        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            while (interfaces.hasMoreElements()) {
                NetworkInterface iface = interfaces.nextElement();
                if (iface.isLoopback() || !iface.isUp() || iface.isVirtual()) {
                    continue;
                }
                // Skip Docker / bridge interfaces
                String name = iface.getDisplayName().toLowerCase();
                if (name.contains("docker") || name.contains("bridge") || name.contains("veth")) {
                    continue;
                }
                Enumeration<InetAddress> inetAddresses = iface.getInetAddresses();
                while (inetAddresses.hasMoreElements()) {
                    InetAddress addr = inetAddresses.nextElement();
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                        String ip = addr.getHostAddress();
                        if (!addresses.contains(ip)) {
                            addresses.add(ip);
                        }
                    }
                }
            }
        } catch (Exception e) {
            log.warn("[LAN] failed to enumerate network interfaces: {}", e.getMessage());
        }
        return addresses;
    }

    /** Returns the primary LAN address, or null if none found. */
    public String primaryLanAddress() {
        List<String> addrs = detectLanAddresses();
        // Prefer 192.168.x.x (most common home/office LAN)
        for (String addr : addrs) {
            if (addr.startsWith("192.168.") || addr.startsWith("10.") || addr.startsWith("172.16.")) {
                return addr;
            }
        }
        return addrs.isEmpty() ? null : addrs.get(0);
    }

    /** Returns the full connection URL for LAN clients. */
    public String lanConnectionUrl() {
        String ip = primaryLanAddress();
        if (ip == null) {
            return null;
        }
        return "http://" + ip + ":" + serverPort;
    }

    /** Returns the current status for the frontend. */
    public LanStatus getStatus() {
        boolean enabled = isLanEnabled();
        String url = lanConnectionUrl();
        List<String> addresses = detectLanAddresses();
        return new LanStatus(enabled, url, addresses, serverPort, false, enabled ? firewallNote() : null);
    }

    /**
     * Toggle and return the new status + a restart flag.
     */
    public LanStatus toggle() {
        boolean wasEnabled = isLanEnabled();
        setLanEnabled(!wasEnabled);
        boolean nowEnabled = !wasEnabled;
        String url = nowEnabled ? lanConnectionUrl() : null;
        List<String> addresses = detectLanAddresses();
        return new LanStatus(nowEnabled, url, addresses, serverPort, true, nowEnabled ? firewallNote() : null);
    }

    /**
     * Adds/removes the Windows Firewall inbound rule for the POS port.
     * Best effort: adding rules requires elevation, which the till usually
     * does not have — failures are logged and surfaced via {@link #firewallNote()}.
     */
    private void applyFirewallRule(boolean add) {
        if (!isWindows()) {
            return;
        }
        try {
            List<String> cmd = new ArrayList<>();
            cmd.add(NETSH);
            cmd.add("advfirewall");
            cmd.add("firewall");
            cmd.add(add ? "add" : "delete");
            cmd.add("rule");
            cmd.add("name=" + firewallRuleName);
            if (add) {
                cmd.add("dir=in");
                cmd.add("action=allow");
                cmd.add("protocol=TCP");
                cmd.add("localport=" + serverPort);
            }
            Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            String out = p.inputReader().lines().collect(Collectors.joining("\n"));
            if (!p.waitFor(10, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                log.warn("[LAN] firewall rule {} timed out", add ? "add" : "remove");
                return;
            }
            if (p.exitValue() == 0) {
                log.info("[LAN] firewall rule {}: {}", add ? "added" : "removed", firewallRuleName);
            } else {
                log.warn("[LAN] firewall rule {} failed (exit {}): {}",
                        add ? "add" : "remove", p.exitValue(), out.trim());
                if (add) {
                    // Usually "requires elevation": ask Windows once instead of leaving the
                    // owner a command to type. Off the request thread — the prompt waits on them.
                    startElevatedAdd("LAN turned on");
                }
            }
        } catch (Exception e) {
            log.warn("[LAN] could not {} firewall rule: {}", add ? "add" : "remove", e.getMessage());
        }
    }

    /**
     * A till that already shares on LAN but has no firewall rule (Windows asked nobody, or the
     * owner never ran the command) opens it by itself after start-up: one Windows permission
     * prompt, asked once. Without the rule every other device is silently blocked.
     */
    @EventListener(ApplicationReadyEvent.class)
    public void ensureFirewallRuleOnStart() {
        if (!isWindows() || !isLanEnabled() || Files.exists(firewallAskedFile)) {
            return;
        }
        Thread t = new Thread(() -> {
            if (firewallRuleExists() != Boolean.FALSE) {
                return;
            }
            try {
                Files.createDirectories(firewallAskedFile.getParent());
                Files.writeString(firewallAskedFile, java.time.Instant.now().toString(), StandardCharsets.UTF_8);
            } catch (IOException e) {
                log.warn("[LAN] could not record the firewall prompt: {}", e.getMessage());
            }
            addRuleElevated("start-up: LAN on, rule missing");
        }, "lan-firewall");
        t.setDaemon(true);
        t.start();
    }

    private void startElevatedAdd(String reason) {
        Thread t = new Thread(() -> addRuleElevated(reason), "lan-firewall");
        t.setDaemon(true);
        t.start();
    }

    /**
     * {@code true}/{@code false} from netsh's exit code (1 = no rule by that name, in any
     * language), {@code null} when it could not be checked.
     */
    private Boolean firewallRuleExists() {
        try {
            Process p = new ProcessBuilder(NETSH, "advfirewall", "firewall", "show", "rule",
                    "name=" + firewallRuleName).redirectErrorStream(true).start();
            p.getInputStream().readAllBytes();
            if (!p.waitFor(10, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                return null;
            }
            return p.exitValue() == 0;
        } catch (Exception e) {
            log.warn("[LAN] could not check firewall rule: {}", e.getMessage());
            return null;
        }
    }

    /** Adds the rule through UAC (Start-Process -Verb RunAs); the owner answers one prompt. */
    private void addRuleElevated(String reason) {
        try {
            String encoded = Base64.getEncoder().encodeToString(
                    elevatedAddScript(firewallRuleName, serverPort).getBytes(StandardCharsets.UTF_16LE));
            Process p = new ProcessBuilder(
                    System.getenv().getOrDefault("SystemRoot", "C:\\Windows")
                            + "\\System32\\WindowsPowerShell\\v1.0\\powershell.exe",
                    "-NoProfile", "-NonInteractive", "-WindowStyle", "Hidden", "-EncodedCommand", encoded)
                    .redirectErrorStream(true).start();
            p.getInputStream().readAllBytes();
            // The prompt waits on a person; give them a few minutes.
            if (!p.waitFor(5, TimeUnit.MINUTES)) {
                p.destroyForcibly();
                log.warn("[LAN] firewall prompt not answered ({})", reason);
                return;
            }
            int code = p.exitValue();
            if (code == 0) {
                log.info("[LAN] firewall rule added after Windows prompt ({}): {}", reason, firewallRuleName);
            } else if (code == 1223) {
                log.info("[LAN] owner declined the firewall prompt ({})", reason);
            } else {
                log.warn("[LAN] elevated firewall add failed (exit {}, {})", code, reason);
            }
        } catch (Exception e) {
            log.warn("[LAN] could not ask Windows to open the firewall: {}", e.getMessage());
        }
    }

    /**
     * PowerShell that runs netsh elevated and exits with its code; 1223 when the UAC prompt is
     * declined (Windows' ERROR_CANCELLED). Sent with -EncodedCommand, so the quotes survive
     * both command lines untouched.
     */
    static String elevatedAddScript(String ruleName, int port) {
        String args = "advfirewall firewall add rule name=\"" + ruleName.replace("'", "''").replace("\"", "")
                + "\" dir=in action=allow protocol=TCP localport=" + port;
        return "$a = '" + args + "'; "
                + "try { $p = Start-Process -FilePath (Join-Path $env:SystemRoot 'System32\\netsh.exe') "
                + "-ArgumentList $a -Verb RunAs -WindowStyle Hidden -Wait -PassThru; exit $p.ExitCode } "
                + "catch { exit 1223 }";
    }

    /**
     * Guidance for the Settings UI when LAN is on but Windows Firewall has no
     * inbound rule for the POS port (other devices will be blocked). Returns
     * {@code null} when the rule exists or cannot be verified (don't nag).
     */
    private String firewallNote() {
        if (!isWindows()) {
            return null;
        }
        try {
            Process p = new ProcessBuilder(NETSH, "advfirewall", "firewall", "show", "rule",
                    "name=" + firewallRuleName).redirectErrorStream(true).start();
            String out = p.inputReader().lines().collect(Collectors.joining("\n"));
            if (!p.waitFor(10, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                return null;
            }
            // English output says "No rules match the specified criteria." when
            // absent; localized output may differ, in which case we stay quiet
            // rather than showing a false warning.
            if (out.toLowerCase().contains("no rules match")) {
                return "Windows Firewall is blocking other devices from reaching this PC."
                        + " Run this once in PowerShell as Administrator, then try the URL from the other device again:\n"
                        + "netsh advfirewall firewall add rule name=\"" + firewallRuleName
                        + "\" dir=in action=allow protocol=TCP localport=" + serverPort;
            }
            return null;
        } catch (Exception e) {
            log.warn("[LAN] could not check firewall rule: {}", e.getMessage());
            return null;
        }
    }

    private boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase().contains("win");
    }
}
