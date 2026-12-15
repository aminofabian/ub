package zelisline.ub.desktop.device;

import java.math.BigDecimal;
import java.util.Base64;

import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import zelisline.ub.platform.security.CurrentTenantUser;
import zelisline.ub.tenancy.api.TenantRequestIds;

@RestController
@Profile("desktop")
@RequestMapping("/api/v1/desktop/devices")
@RequiredArgsConstructor
public class DesktopDeviceController {

    private final DesktopDeviceService deviceService;

    /** ESC/POS bytes rendered by a desktop client (see {@link #printRaw}). */
    public record RawPrintRequest(String dataBase64) {}

    @PostMapping("/print/sale/{saleId}")
    @PreAuthorize("hasPermission(null, 'sales.sell')")
    public void printSaleReceipt(
        @PathVariable String saleId,
        @RequestParam(defaultValue = "58") int widthMm,
        @RequestParam(required = false) BigDecimal cashReceived,
        HttpServletRequest request
    ) {
        CurrentTenantUser.requireHuman(request);
        deviceService.printSaleReceipt(
            TenantRequestIds.resolveBusinessId(request),
            saleId,
            widthMm,
            cashReceived
        );
    }

    @PostMapping("/print/web-order/{orderId}")
    @PreAuthorize("hasPermission(null, 'sales.sell') or hasPermission(null, 'storefront.orders.read')")
    public void printWebOrderReceipt(
        @PathVariable String orderId,
        @RequestParam(defaultValue = "80") int widthMm,
        HttpServletRequest request
    ) {
        CurrentTenantUser.requireHuman(request);
        deviceService.printWebOrderReceipt(
            TenantRequestIds.resolveBusinessId(request),
            orderId,
            widthMm
        );
    }

    /**
     * Print a client-rendered ESC/POS slip on the shop computer's printer.
     *
     * <p>A desk tablet on the LAN cannot reach the shop PC's sidecar on
     * {@code 127.0.0.1:19500}; the browser-side Print Bridge is only for the
     * web till. The clerk's own counter receipt, a forwarded invoice slip and a
     * goods receipt therefore travel through this authenticated endpoint. The
     * sidecar's configured printer is authoritative.
     */
    @PostMapping("/print/raw")
    @PreAuthorize("isAuthenticated()")
    public void printRaw(
        @RequestBody RawPrintRequest body,
        HttpServletRequest request
    ) {
        CurrentTenantUser.requireHuman(request);
        if (body == null || body.dataBase64() == null || body.dataBase64().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Nothing to print");
        }
        if (body.dataBase64().length() > 700_000) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Print data is too large");
        }
        byte[] data;
        try {
            data = Base64.getDecoder().decode(body.dataBase64());
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid print data");
        }
        if (data.length == 0 || data.length > 512 * 1024) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Print data is empty or too large");
        }
        deviceService.printRaw(data);
    }

    @PostMapping("/drawer/kick")
    @PreAuthorize("hasPermission(null, 'sales.sell')")
    public void kickDrawer(HttpServletRequest request) {
        CurrentTenantUser.requireHuman(request);
        deviceService.kickCashDrawer();
    }

    /**
     * Settings → Desktop → "Print test receipt": a short ESC/POS slip that
     * proves the printer path end to end without ringing up a sale.
     */
    @PostMapping("/print/test")
    @PreAuthorize("hasPermission(null, 'sales.sell')")
    public void printTestSlip(
        @RequestParam(defaultValue = "58") int widthMm,
        HttpServletRequest request
    ) {
        CurrentTenantUser.requireHuman(request);
        deviceService.printTestSlip(widthMm);
    }

    /**
     * Reachability of the local device sidecar (Tauri shell on :19500) — drives
     * the "device bridge" status pill in Settings. Never fails; a dead bridge is
     * reported as {@code reachable=false}.
     */
    @GetMapping("/health")
    @PreAuthorize("hasPermission(null, 'sales.sell')")
    public DeviceBridge.BridgeHealth health(HttpServletRequest request) {
        CurrentTenantUser.requireHuman(request);
        return deviceService.deviceHealth();
    }

    /**
     * Settings → Desktop → "Restart backend". The shell takes the till stack down
     * and boots it again around the saved data; the request returns as soon as
     * the sidecar accepts it (the till then disappears for a few seconds and the
     * splash page takes over). Owner/admin/manager only — a settings action.
     */
    @PostMapping("/restart")
    @PreAuthorize("hasPermission(null, 'business.manage_settings')")
    public void restartBackend(HttpServletRequest request) {
        CurrentTenantUser.requireHuman(request);
        deviceService.restartBackend();
    }

    /** Settings → Desktop → "Open data folder", via the shell's file manager. */
    @PostMapping("/open-data-folder")
    @PreAuthorize("hasPermission(null, 'business.manage_settings')")
    public void openDataFolder(HttpServletRequest request) {
        CurrentTenantUser.requireHuman(request);
        deviceService.openDataFolder();
    }
}
