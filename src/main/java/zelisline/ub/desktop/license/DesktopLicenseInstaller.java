package zelisline.ub.desktop.license;

import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import lombok.RequiredArgsConstructor;
import zelisline.ub.desktop.application.DesktopSetupService;
import zelisline.ub.tenancy.domain.Business;
import zelisline.ub.tenancy.repository.BusinessRepository;

/**
 * Installs a licence key on this till: verify it (signature, business, this
 * machine, expiry) and only then store it. Used by "paste a key" and by the
 * self-serve purchase, which installs the paid key itself (ADR 0073).
 */
@Service
@Profile("desktop")
@RequiredArgsConstructor
public class DesktopLicenseInstaller {

    private final LicenseService licenseService;
    private final BusinessRepository businessRepository;
    private final DesktopSetupService desktopSetupService;
    private final DesktopLicenseKeySyncer licenseKeySyncer;

    /** @return the till's licence status after installing */
    public LicenseStatus install(String rawToken) {
        String token = rawToken == null ? "" : rawToken.trim();
        String businessId = desktopSetupService.getDesktopBusinessId();
        if (businessId.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Business not configured");
        }
        Business business = businessRepository.findByIdAndDeletedAtIsNull(businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Business not found"));

        LicensePayload payload = licenseService.decodeAndVerify(token);
        if (payload == null) {
            // The till may not have synced the console's signing key yet (e.g.
            // the issuer key was just rotated). Pull it once — short timeouts,
            // never raises — and re-verify before giving up.
            licenseKeySyncer.syncNow();
            payload = licenseService.decodeAndVerify(token);
        }
        if (payload == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Invalid license key — signature verification failed. "
                            + "Make sure you pasted the entire token.");
        }

        // Verify the full license (business name, machine binding, expiry)
        // BEFORE persisting — a token for another machine must never be
        // stored, or the till would flip read-only with a confusing message.
        LicenseStatus status = licenseService.checkStatus(token, business.getName());
        if ("invalid".equals(status.state())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, status.message());
        }

        try {
            com.fasterxml.jackson.databind.ObjectMapper json =
                    new com.fasterxml.jackson.databind.ObjectMapper();
            com.fasterxml.jackson.databind.node.ObjectNode root =
                    (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(business.getSettings());
            com.fasterxml.jackson.databind.node.ObjectNode desktopNode = root.withObject("/desktop");
            desktopNode.put("licenseKey", token);
            business.setSettings(json.writeValueAsString(root));
            businessRepository.save(business);
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,
                    "Failed to store license key: " + e.getMessage(), e);
        }
        return licenseService.checkStatus(token, business.getName());
    }
}
