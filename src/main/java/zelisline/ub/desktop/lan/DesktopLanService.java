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
import java.util.Locale;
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
    /** mDNS (RFC 6762): tablets ask for {@code <shop>.local} on this UDP port. */
    private static final int MDNS_PORT = 5353;

    private final Path lanEnabledFile;
    /**
     * Written once the till has asked Windows (UAC) to open the firewall at start-up, so a
     * "No" on that prompt is not repeated on every launch. Turning LAN on again asks anew.
     */
    private final Path firewallAskedFile;
    /**
     * The LAN IP the tablets were last given (written when LAN is turned on or
     * the user confirms the devices were updated). Compared with the live
     * address to spot a DHCP change that strands every saved till.
     */
    private final Path sharedAddressFile;
    /**
     * Written by the desktop shell ({@code lan_name.rs}) with the {@code .local}
     * name it is advertising, e.g. {@code palmart.local}; absent when it isn't.
     */
    private final Path mdnsHostFile;
    private final int serverPort;
    /** Windows Firewall rule name used to open the POS port for LAN clients. */
    private final String firewallRuleName;

    public DesktopLanService(
            @Value("${APP_DATA:${user.home}/.palmart}") String appDataDir,
            @Value("${server.port:5050}") int serverPort) {
        this.lanEnabledFile = Path.of(appDataDir, "conf", "lan-enabled");
        // "-mdns": tills that were asked before the mDNS rule existed get asked once more.
        this.firewallAskedFile = Path.of(appDataDir, "conf", "lan-firewall-asked-mdns");
        this.sharedAddressFile = Path.of(appDataDir, "conf", "lan-shared-address");
        this.mdnsHostFile = Path.of(appDataDir, "conf", "lan-mdns-host");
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
        return urlFor(primaryLanAddress());
    }

    /** Returns the current status for the frontend. */
    public LanStatus getStatus() {
        boolean enabled = isLanEnabled();
        String current = primaryLanAddress();
        String url = urlFor(current);
        List<String> addresses = detectLanAddresses();
        String previousUrl = enabled ? urlFor(addressChangedFrom(current, addresses)) : null;
        return new LanStatus(enabled, url, addresses, serverPort, false,
                enabled ? firewallNote() : null, previousUrl, enabled ? advertisedHostUrl() : null);
    }

    /**
     * Toggle and return the new status + a restart flag.
     */
    public LanStatus toggle() {
        boolean wasEnabled = isLanEnabled();
        setLanEnabled(!wasEnabled);
        boolean nowEnabled = !wasEnabled;
        String current = primaryLanAddress();
        if (nowEnabled) {
            // The address shown right now is the one the tablets will save.
            rememberSharedAddress(current);
        }
        String url = nowEnabled ? urlFor(current) : null;
        List<String> addresses = detectLanAddresses();
        // No name yet after turning on: the shell advertises it after the restart.
        return new LanStatus(nowEnabled, url, addresses, serverPort, true,
                nowEnabled ? firewallNote() : null, null, null);
    }

    /** The user re-pointed the devices at the current address: stop flagging the change. */
    public LanStatus acknowledgeAddress() {
        rememberSharedAddress(primaryLanAddress());
        return getStatus();
    }

    /**
     * The address the tablets were given, when this PC no longer has it;
     * otherwise null. Still holding it on any interface (Wi‑Fi and Ethernet both
     * up) means saved devices still work, so that is not a change. With no
     * record yet (LAN was turned on before this existed), adopts {@code current}
     * instead of guessing.
     */
    String addressChangedFrom(String current, List<String> detected) {
        if (current == null) {
            // Off the network right now: nothing useful to compare.
            return null;
        }
        String shared = readSharedAddress();
        if (shared == null) {
            rememberSharedAddress(current);
            return null;
        }
        return shared.equals(current) || detected.contains(shared) ? null : shared;
    }

    /**
     * {@code http://<name>:<port>} for the name the shell advertises, or null.
     * The file is ours, but it is still checked to be a plain {@code .local}
     * host name before it goes into a URL and a QR code.
     */
    String advertisedHostUrl() {
        try {
            if (!Files.exists(mdnsHostFile)) {
                return null;
            }
            String host = Files.readString(mdnsHostFile, StandardCharsets.UTF_8).trim().toLowerCase(Locale.ROOT);
            if (!host.matches("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.local")) {
                return null;
            }
            return "http://" + host + ":" + serverPort;
        } catch (IOException e) {
            log.warn("[LAN] could not read {}: {}", mdnsHostFile, e.getMessage());
            return null;
        }
    }

    private String urlFor(String ip) {
        return ip == null ? null : "http://" + ip + ":" + serverPort;
    }

    private String readSharedAddress() {
        try {
            if (!Files.exists(sharedAddressFile)) {
                return null;
            }
            String value = Files.readString(sharedAddressFile, StandardCharsets.UTF_8).trim();
            return value.isEmpty() ? null : value;
        } catch (IOException e) {
            log.warn("[LAN] could not read {}: {}", sharedAddressFile, e.getMessage());
            return null;
        }
    }

    private void rememberSharedAddress(String ip) {
        if (ip == null) {
            return;
        }
        try {
            Files.createDirectories(sharedAddressFile.getParent());
            Files.writeString(sharedAddressFile, ip, StandardCharsets.UTF_8);
        } catch (IOException e) {
            log.warn("[LAN] could not record shared address: {}", e.getMessage());
        }
    }

    /** One inbound allow rule the LAN till needs on Windows. */
    record FirewallRule(String name, String protocol, int port) {
        /** netsh arguments that add this rule (the name keeps its quotes for netsh). */
        String addArgs() {
            return "advfirewall firewall add rule name=\"" + name.replace("\"", "")
                    + "\" dir=in action=allow protocol=" + protocol + " localport=" + port;
        }
    }

    /**
     * Both rules a LAN till needs: TCP for the POS itself, and UDP 5353 so
     * tablets' {@code <shop>.local} lookups reach the shell's mDNS responder
     * ({@code lan_name.rs}). Windows' own "mDNS (UDP-In)" rules only cover its
     * DNS client service, not our process.
     */
    List<FirewallRule> firewallRules() {
        return List.of(
                new FirewallRule(firewallRuleName, "TCP", serverPort),
                new FirewallRule(firewallRuleName + " mDNS", "UDP", MDNS_PORT));
    }

    /**
     * Adds/removes the Windows Firewall inbound rules for LAN sharing.
     * Best effort: adding rules requires elevation, which the till usually
     * does not have — failures are logged and surfaced via {@link #firewallNote()}.
     */
    private void applyFirewallRule(boolean add) {
        if (!isWindows()) {
            return;
        }
        boolean anyAddFailed = false;
        for (FirewallRule rule : firewallRules()) {
            if (add && ruleExists(rule) == Boolean.TRUE) {
                continue; // netsh would add a duplicate
            }
            if (!runNetshRule(add, rule)) {
                anyAddFailed |= add;
            }
        }
        if (anyAddFailed) {
            // Usually "requires elevation": ask Windows once instead of leaving the
            // owner a command to type. Off the request thread — the prompt waits on them.
            startElevatedAdd("LAN turned on");
        }
    }

    /** {@code true} when netsh succeeded. */
    private boolean runNetshRule(boolean add, FirewallRule rule) {
        try {
            List<String> cmd = new ArrayList<>();
            cmd.add(NETSH);
            cmd.add("advfirewall");
            cmd.add("firewall");
            cmd.add(add ? "add" : "delete");
            cmd.add("rule");
            cmd.add("name=" + rule.name());
            if (add) {
                cmd.add("dir=in");
                cmd.add("action=allow");
                cmd.add("protocol=" + rule.protocol());
                cmd.add("localport=" + rule.port());
            }
            Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            String out = p.inputReader().lines().collect(Collectors.joining("\n"));
            if (!p.waitFor(10, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                log.warn("[LAN] firewall rule {} timed out: {}", add ? "add" : "remove", rule.name());
                return false;
            }
            if (p.exitValue() == 0) {
                log.info("[LAN] firewall rule {}: {}", add ? "added" : "removed", rule.name());
                return true;
            }
            log.warn("[LAN] firewall rule {} failed (exit {}): {}",
                    add ? "add" : "remove", p.exitValue(), out.trim());
            return false;
        } catch (Exception e) {
            log.warn("[LAN] could not {} firewall rule {}: {}", add ? "add" : "remove", rule.name(), e.getMessage());
            return false;
        }
    }

    /**
     * A till that already shares on LAN but lacks a firewall rule (Windows asked nobody, the
     * owner never ran the command, or the mDNS rule is new since they were asked) opens it by
     * itself after start-up: one Windows permission prompt, asked once. Without the rules every
     * other device is silently blocked.
     */
    @EventListener(ApplicationReadyEvent.class)
    public void ensureFirewallRuleOnStart() {
        if (!isWindows() || !isLanEnabled() || Files.exists(firewallAskedFile)) {
            return;
        }
        Thread t = new Thread(() -> {
            if (missingFirewallRules().isEmpty()) {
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

    /** Rules that are definitely absent. Unknown (netsh failed) counts as present: don't nag. */
    private List<FirewallRule> missingFirewallRules() {
        return firewallRules().stream()
                .filter(rule -> ruleExists(rule) == Boolean.FALSE)
                .toList();
    }

    /**
     * {@code true}/{@code false} from netsh's exit code (1 = no rule by that name, in any
     * language), {@code null} when it could not be checked.
     */
    private Boolean ruleExists(FirewallRule rule) {
        try {
            Process p = new ProcessBuilder(NETSH, "advfirewall", "firewall", "show", "rule",
                    "name=" + rule.name()).redirectErrorStream(true).start();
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

    /** Adds the missing rules through UAC (Start-Process -Verb RunAs); the owner answers one prompt. */
    private void addRuleElevated(String reason) {
        List<FirewallRule> missing = missingFirewallRules();
        if (missing.isEmpty()) {
            return;
        }
        try {
            String encoded = Base64.getEncoder().encodeToString(
                    elevatedAddScript(missing).getBytes(StandardCharsets.UTF_16LE));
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
                log.info("[LAN] firewall rules added after Windows prompt ({}): {}", reason,
                        missing.stream().map(FirewallRule::name).toList());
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
     * PowerShell that runs the netsh adds elevated, in one {@code cmd /s /c "a && b"} so the
     * owner answers a single UAC prompt, and exits with the result; 1223 when the prompt is
     * declined (Windows' ERROR_CANCELLED). Sent with -EncodedCommand, so the quotes survive
     * both command lines untouched. {@code /s} makes cmd strip only the outer quotes.
     */
    static String elevatedAddScript(List<FirewallRule> rules) {
        String netsh = "%SystemRoot%\\System32\\netsh.exe ";
        String chain = rules.stream()
                .map(rule -> netsh + rule.addArgs())
                .collect(Collectors.joining(" && "));
        String args = ("/s /c \"" + chain + "\"").replace("'", "''");
        return "$a = '" + args + "'; "
                + "try { $p = Start-Process -FilePath (Join-Path $env:SystemRoot 'System32\\cmd.exe') "
                + "-ArgumentList $a -Verb RunAs -WindowStyle Hidden -Wait -PassThru; exit $p.ExitCode } "
                + "catch { exit 1223 }";
    }

    /**
     * Guidance for the Settings UI when LAN is on but Windows Firewall lacks a rule (other
     * devices will be blocked, or can't find the {@code .local} name). Returns {@code null}
     * when the rules exist or cannot be verified (don't nag).
     */
    private String firewallNote() {
        if (!isWindows()) {
            return null;
        }
        List<FirewallRule> missing = missingFirewallRules();
        if (missing.isEmpty()) {
            return null;
        }
        return "Windows Firewall is blocking other devices from reaching this PC."
                + " Run this once in PowerShell as Administrator, then try again from the other device:\n"
                + missing.stream().map(rule -> "netsh " + rule.addArgs()).collect(Collectors.joining("\n"));
    }

    private boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase().contains("win");
    }
}
