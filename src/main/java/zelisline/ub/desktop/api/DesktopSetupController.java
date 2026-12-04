package zelisline.ub.desktop.api;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.springframework.http.ResponseEntity;
import java.util.Locale;

import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import zelisline.ub.desktop.api.dto.DesktopResetRequest;
import zelisline.ub.desktop.api.dto.DesktopSetupRequest;
import zelisline.ub.desktop.api.dto.DesktopSetupResponse;
import zelisline.ub.desktop.api.dto.DesktopSetupStatusResponse;
import zelisline.ub.desktop.application.CloudSyncSession;
import zelisline.ub.desktop.application.DesktopResetAuthorizer;
import zelisline.ub.desktop.application.DesktopSetupService;
import zelisline.ub.tenancy.domain.Business;
import zelisline.ub.tenancy.repository.BusinessRepository;

/**
 * First-run setup endpoints — desktop SKU only (see {@code DESKTOP_INSTALLATION.md} §9).
 *
 * <p>Endpoints are intentionally <em>unauthenticated</em>: the install may have
 * no users yet (or the merchant is resetting from the login screen). The
 * {@code DesktopWebConfig} security chain whitelists
 * {@code /api/v1/desktop/setup/**}.
 */
@RestController
@Profile("desktop")
@RequestMapping("/api/v1/desktop/setup")
@RequiredArgsConstructor
public class DesktopSetupController {

    private static final String PLATFORM_DOMAIN = "kiosk.ke";

    private static final org.slf4j.Logger log =
        org.slf4j.LoggerFactory.getLogger(DesktopSetupController.class);

    private final DesktopSetupService desktopSetupService;
    private final BusinessRepository businessRepository;
    private final CloudSyncSession cloudSyncSession;
    private final zelisline.ub.desktop.backup.DesktopBackupService backupService;
    private final zelisline.ub.desktop.device.DesktopDeviceService deviceService;
    private final DesktopResetAuthorizer resetAuthorizer;

    @org.springframework.beans.factory.annotation.Value("${APP_DATA:${user.home}/.palmart}")
    private String appData;

    /**
     * Cheap probe for the frontend router. When setup is done, also returns
     * the local shop name / host and cloud origin so login can show which
     * account this till belongs to.
     */
    @GetMapping("/status")
    public DesktopSetupStatusResponse status() {
        String businessId = desktopSetupService.getDesktopBusinessId();
        boolean setupRequired = desktopSetupService.isSetupRequired();
        String shopName = null;
        String shopHost = null;
        String customDomain = null;
        String cloudOrigin = null;
        if (!setupRequired && businessId != null && !businessId.isBlank()) {
            Business business = businessRepository
                .findByIdAndDeletedAtIsNull(businessId)
                .orElse(null);
            if (business != null) {
                shopName = business.getName() == null ? null : business.getName().trim();
                if (shopName != null && shopName.isEmpty()) {
                    shopName = null;
                }
                String slug = business.getSlug() == null
                    ? null
                    : business.getSlug().trim().toLowerCase(Locale.ROOT);
                String primary = zelisline.ub.desktop.application.DesktopSyncPullService
                    .readCloudPrimaryDomain(business.getSettings());
                if (primary != null) {
                    shopHost = primary;
                    customDomain = isPlatformHost(primary) ? null : primary;
                } else if (slug != null && !slug.isEmpty() && !"desktop".equals(slug)) {
                    shopHost = slug + "." + PLATFORM_DOMAIN;
                }
            }
            cloudOrigin = cloudSyncSession
                .load()
                .map(CloudSyncSession.Session::origin)
                .map(String::trim)
                .filter(o -> !o.isEmpty())
                .orElse(null);
        }
        return new DesktopSetupStatusResponse(
            setupRequired,
            businessId,
            shopName,
            shopHost,
            cloudOrigin,
            customDomain
        );
    }

    /** {@code kiosk.ke} or any {@code *.kiosk.ke} host: not a custom domain. */
    static boolean isPlatformHost(String host) {
        String h = host.trim().toLowerCase(Locale.ROOT);
        return h.equals(PLATFORM_DOMAIN) || h.endsWith("." + PLATFORM_DOMAIN);
    }

    @PostMapping
    public DesktopSetupResponse setup(@Valid @RequestBody DesktopSetupRequest request) {
        return desktopSetupService.completeSetup(request);
    }

    /** Shell reads this at the next start and drops the local database before the app boots. */
    static final String WIPE_MARKER = "wipe-on-boot";
    /** Tells the UI the app is about to restart, so it must not start a new connect yet. */
    static final String RESTARTING_HEADER = "X-Kiosk-Restarting";

    /**
     * Reset this PC so a different shop can be set up.
     *
     * <ol>
     *   <li>Check the shop owner's email and password: reset wipes this PC.</li>
     *   <li>Back up the local database. If that fails, nothing is reset.</li>
     *   <li>Unlink the shop (soft delete + clear the cloud session and the
     *       init marker) so the wizard is available again.</li>
     *   <li>Leave a marker and ask the shell to restart: on the way up it
     *       drops the local database, so the next shop starts from an empty
     *       till — no products, customers or unsynced sales of the previous
     *       shop can surface or be uploaded to the new one.</li>
     * </ol>
     *
     * Without the shell (development) step 3 is skipped and the reset stays
     * a soft delete, as before.
     */
    @PostMapping("/reset")
    public ResponseEntity<DesktopSetupStatusResponse> reset(
        @Valid @RequestBody DesktopResetRequest request
    ) {
        if (desktopSetupService.isSetupRequired()) {
            throw new ResponseStatusException(
                HttpStatus.CONFLICT,
                "This till is not set up yet — open Setup to connect a shop"
            );
        }
        // Reset drops the local database: only the shop owner may do it.
        resetAuthorizer.assertOwner(
            desktopSetupService.getDesktopBusinessId(),
            request.email(),
            request.password()
        );
        String backupFile;
        try {
            backupFile = backupService.backupBeforeReset();
        } catch (Exception e) {
            log.error("[DesktopSetup] reset refused — backup failed: {}", e.getMessage());
            throw new ResponseStatusException(
                HttpStatus.INTERNAL_SERVER_ERROR,
                "Could not back up this PC first, so nothing was reset. " + e.getMessage()
            );
        }
        log.info("[DesktopSetup] reset: backup written ({})", backupFile);

        desktopSetupService.resetForSetup();

        boolean restarting = false;
        Path marker = Path.of(appData).resolve("conf").resolve(WIPE_MARKER);
        try {
            Files.createDirectories(marker.getParent());
            Files.writeString(marker, "backup=" + backupFile + "\n", StandardCharsets.UTF_8);
            deviceService.restartBackend();
            restarting = true;
            log.info("[DesktopSetup] reset: local database will be wiped on restart");
        } catch (Exception e) {
            // No shell to restart us (dev), or the marker could not be written:
            // never leave a marker behind that would wipe a later, unrelated boot.
            try {
                Files.deleteIfExists(marker);
            } catch (Exception ignored) {
                // best effort
            }
            log.warn("[DesktopSetup] reset: wipe skipped, soft reset only ({})", e.getMessage());
        }
        return ResponseEntity.ok()
            .header(RESTARTING_HEADER, String.valueOf(restarting))
            .body(status());
    }
}
