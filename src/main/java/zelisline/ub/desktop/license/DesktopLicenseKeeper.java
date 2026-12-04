package zelisline.ub.desktop.license;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

import lombok.RequiredArgsConstructor;
import zelisline.ub.desktop.application.DesktopSetupService;
import zelisline.ub.tenancy.domain.Business;
import zelisline.ub.tenancy.repository.BusinessRepository;

/**
 * Keeps a paid licence through a backup restore. The key lives in the shop's settings row, so
 * restoring a backup taken before the purchase put the till back on trial (or expired) although
 * the licence was paid. Restore notes the key first and puts it back when the restored database
 * has no valid key or one that ends sooner. The key goes through {@link DesktopLicenseInstaller},
 * so it is verified (signature, shop, machine) exactly as when it was first installed.
 */
@Service
@Profile("desktop")
@RequiredArgsConstructor
public class DesktopLicenseKeeper {

    private static final Logger log = LoggerFactory.getLogger(DesktopLicenseKeeper.class);

    private final DesktopSetupService desktopSetupService;
    private final BusinessRepository businessRepository;
    private final LicenseService licenseService;
    private final DesktopLicenseInstaller installer;

    /** The licence key stored now, or {@code null}. */
    public String currentKey() {
        Business business = business();
        return business == null ? null : blankToNull(DesktopLicenseGuard.readStoredLicenseToken(business));
    }

    /** After a restore: reinstall {@code keyBefore} when it is better than what the backup brought back. */
    public void keepAfterRestore(String keyBefore) {
        if (keyBefore == null) {
            return;
        }
        try {
            Business business = business();
            if (business == null) {
                return;
            }
            String keyAfter = blankToNull(DesktopLicenseGuard.readStoredLicenseToken(business));
            if (keyBefore.equals(keyAfter)) {
                return;
            }
            LicenseStatus before = licenseService.checkStatus(keyBefore, business.getName());
            if (!"active".equals(before.state())) {
                return;
            }
            LicenseStatus after = keyAfter == null ? null : licenseService.checkStatus(keyAfter, business.getName());
            if (!shouldKeep(before, after)) {
                return;
            }
            installer.install(keyBefore);
            log.info("[License] kept the till's licence through a backup restore ({})", before.message());
        } catch (RuntimeException e) {
            // Never fail the restore itself; the owner can still paste the key.
            log.warn("[License] could not keep the licence through the restore: {}", e.getMessage());
        }
    }

    /** {@code before} is active; keep it unless the restored key is active and lasts at least as long. */
    static boolean shouldKeep(LicenseStatus before, LicenseStatus after) {
        if (after == null || !"active".equals(after.state())) {
            return true;
        }
        if (before.expiresAt() == null) {
            return after.expiresAt() != null;
        }
        return after.expiresAt() != null && after.expiresAt().isBefore(before.expiresAt());
    }

    private Business business() {
        String businessId = desktopSetupService.getDesktopBusinessId();
        if (businessId.isEmpty()) {
            return null;
        }
        return businessRepository.findByIdAndDeletedAtIsNull(businessId).orElse(null);
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
