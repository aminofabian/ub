package zelisline.ub.desktop.backup;

import java.io.IOException;
import java.util.List;

import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import org.springframework.security.access.prepost.PreAuthorize;

import lombok.RequiredArgsConstructor;
import zelisline.ub.desktop.license.DesktopLicenseKeeper;

@RestController
@Profile("desktop")
@RequestMapping("/api/v1/desktop/backups")
@RequiredArgsConstructor
public class DesktopBackupController {

    private final DesktopBackupService backupService;
    private final DesktopLicenseKeeper licenseKeeper;

    @GetMapping
    public List<DesktopBackupService.BackupInfo> list() {
        try {
            return backupService.listBackups();
        } catch (IOException e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, e.getMessage());
        }
    }

    @PostMapping("/now")
    public DesktopBackupService.BackupInfo backupNow() {
        try {
            String filename = backupService.backupNow();
            return backupService.listBackups().stream()
                .filter(b -> b.filename().equals(filename))
                .findFirst()
                .orElseThrow();
        } catch (IOException e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, e.getMessage());
        }
    }

    /** Overwrites this PC's database with an older copy, so only owners, admins and managers. */
    @PostMapping("/restore/{filename}")
    @PreAuthorize("hasPermission(null, 'business.manage_settings')")
    public void restore(@PathVariable String filename) {
        // A backup from before the licence was bought would put the till back on trial.
        String licenseKey = licenseKeeper.currentKey();
        try {
            backupService.restore(filename);
            licenseKeeper.keepAfterRestore(licenseKey);
        } catch (IOException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }
}
