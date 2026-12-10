package zelisline.ub.desktop.application;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import zelisline.ub.catalog.application.CatalogBootstrapService;
import zelisline.ub.desktop.api.dto.DesktopSetupRequest;
import zelisline.ub.desktop.api.dto.DesktopSetupResponse;
import zelisline.ub.finance.application.LedgerBootstrapService;
import zelisline.ub.identity.application.IdentityService;
import zelisline.ub.identity.domain.Role;
import zelisline.ub.identity.domain.User;
import zelisline.ub.identity.domain.UserStatus;
import zelisline.ub.identity.repository.RoleRepository;
import zelisline.ub.identity.repository.UserRepository;
import zelisline.ub.sales.api.dto.PostOpenShiftRequest;
import zelisline.ub.sales.api.dto.ShiftResponse;
import zelisline.ub.sales.application.ShiftService;
import zelisline.ub.sales.SalesConstants;
import zelisline.ub.sales.domain.Shift;
import zelisline.ub.sales.repository.ShiftRepository;
import zelisline.ub.tenancy.application.BusinessOnboardingSettingsService;
import zelisline.ub.tenancy.application.BusinessProfileSettingsService;
import zelisline.ub.tenancy.domain.Branch;
import zelisline.ub.tenancy.domain.Business;
import zelisline.ub.tenancy.repository.BranchRepository;
import zelisline.ub.tenancy.repository.BusinessRepository;

/**
 * First-run setup for the desktop SKU (see {@code DESKTOP_INSTALLATION.md} §9).
 *
 * <p>This is the desktop analogue of the cloud {@code TenancyService.createBusiness}
 * + {@code AuthRegistrationService.register} pair, fused into one transaction
 * with three additions:
 *
 * <ul>
 *   <li>Creates a default branch ("Main Branch") for the business.</li>
 *   <li>Opens a starter shift on that branch.</li>
 *   <li>Writes {@code ${APP_DATA}/.initialized}, JVM opts, and MariaDB config
 *       via {@link DesktopInitializationService}.</li>
 * </ul>
 *
 * <p>The endpoint is idempotent: the second call returns
 * {@link HttpStatus#CONFLICT}. The frontend's root router can also call
 * {@link #isSetupRequired()} cheaply on every visit (or use the
 * {@link DesktopInitializationService#isInitialized()} shell‑side check).
 */
@Service
@Profile("desktop")
@RequiredArgsConstructor
public class DesktopSetupService {

    private static final Logger log = LoggerFactory.getLogger(
        DesktopSetupService.class
    );

    private static final ObjectMapper JSON = new ObjectMapper();

    private final BusinessRepository businessRepository;
    private final UserRepository userRepository;
    private final RoleRepository roleRepository;
    private final BranchRepository branchRepository;
    private final PasswordEncoder passwordEncoder;
    private final BusinessOnboardingSettingsService businessOnboardingSettingsService;
    private final CatalogBootstrapService catalogBootstrapService;
    private final LedgerBootstrapService ledgerBootstrapService;
    private final ShiftService shiftService;
    private final ShiftRepository shiftRepository;
    private final DesktopInitializationService initializationService;
    private final CloudSyncSession cloudSyncSession;
    private final BusinessProfileSettingsService businessProfileSettingsService;

    @Value("${app.desktop.business-id:}")
    private String desktopBusinessId;

    public String getDesktopBusinessId() {
        return desktopBusinessId == null ? "" : desktopBusinessId.trim();
    }

    /**
     * Cheap "should we route to /setup?" probe. Keyed off the live
     * {@code Business} row, not the {@code .initialized} marker: a marker with
     * no business (a first run killed between the file write and the commit)
     * must route back to {@code /setup}, and a committed business with a
     * missing marker (the file write failed, or an older build wrote it
     * last) must stay on {@code /login}.
     */
    @Transactional(readOnly = true)
    public boolean isSetupRequired() {
        String id = getDesktopBusinessId();
        if (id.isEmpty()) {
            return true;
        }
        return businessRepository.findByIdAndDeletedAtIsNull(id).isEmpty();
    }

    /**
     * Soft-delete the local shop + staff and clear the init marker so the
     * merchant can run {@code /setup} again (wrong shop, wrong owner, etc.).
     * Catalog rows for the old install stay in the DB but are unreachable
     * once the business is soft-deleted; a fresh connect reuses the same
     * local business id and overwrites identity.
     */
    @Transactional
    public void resetForSetup() {
        String id = getDesktopBusinessId();
        if (id.isEmpty()) {
            throw new ResponseStatusException(
                HttpStatus.SERVICE_UNAVAILABLE,
                "app.desktop.business-id is not configured"
            );
        }
        Instant now = Instant.now();
        int users = userRepository.softDeleteAllByBusinessId(id, now);
        branchRepository.softDeleteAllByBusinessId(id, now);
        forceCloseOpenShifts(id, now);
        businessRepository.findByIdAndDeletedAtIsNull(id).ifPresent(b -> {
            b.setDeletedAt(now);
            businessRepository.save(b);
        });
        // Also soft-delete if findById shows a live row that the null-filter missed.
        businessRepository.findById(id).ifPresent(b -> {
            if (b.getDeletedAt() == null) {
                b.setDeletedAt(now);
                businessRepository.save(b);
            }
        });
        cloudSyncSession.clear();
        try {
            initializationService.clearInitialization();
        } catch (IOException e) {
            throw new ResponseStatusException(
                HttpStatus.INTERNAL_SERVER_ERROR,
                "Could not clear the setup marker: " + e.getMessage()
            );
        }
        log.info(
            "[DesktopSetup] reset install business={} (soft-deleted {} staff) — wizard available again",
            id,
            users
        );
    }

    @Transactional
    public DesktopSetupResponse completeSetup(DesktopSetupRequest request) {
        String id = getDesktopBusinessId();
        if (id.isEmpty()) {
            throw new ResponseStatusException(
                HttpStatus.SERVICE_UNAVAILABLE,
                "app.desktop.business-id is not configured — set APP_DESKTOP_BUSINESS_ID before running setup"
            );
        }

        if (businessRepository.findByIdAndDeletedAtIsNull(id).isPresent()) {
            throw new ResponseStatusException(
                HttpStatus.CONFLICT,
                "Desktop install is already set up"
            );
        }

        Role ownerRole = roleRepository
            .findSystemRoleByKey(IdentityService.OWNER_ROLE_KEY)
            .orElseThrow(() ->
                new ResponseStatusException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "Owner role is not configured — Flyway migrations may not have run"
                )
            );

        // ── Business ───────────────────────────────────────────────────

        Business business = businessRepository.findById(id).orElseGet(Business::new);
        business.setId(id);
        business.setDeletedAt(null);
        business.setName(request.businessName().trim());
        business.setSlug(buildSlug(request));
        business.setCurrency(normalizeCode(request.currency(), "KES"));
        business.setCountryCode(normalizeCode(request.countryCode(), "KE"));
        business.setTimezone(fallback(request.timezone(), "Africa/Nairobi"));
        business.setSubscriptionTier("desktop");
        // A chemist sets this up as a chemist. The format chooses the till theme (the pharmacy
        // counter book, the dispensary labels) and the tools the shop gets; leaving it empty
        // keeps the generic retail till, as every install did before this field existed.
        business.setSettings(
            businessProfileSettingsService.mergeStoreTypes(
                buildBusinessSettings(request),
                request.storeTypes()
            )
        );
        Business saved = businessRepository.save(business);

        // Merge onboarding-settings seed the same way cloud createBusiness does.
        saved.setSettings(
            businessOnboardingSettingsService.mergeInitialPending(
                saved.getSettings()
            )
        );
        saved = businessRepository.save(saved);
        catalogBootstrapService.seedDefaultItemTypesIfMissing(saved.getId());
        ledgerBootstrapService.ensureStandardAccounts(saved.getId());

        // ── Default branch ─────────────────────────────────────────────

        Branch mainBranch = new Branch();
        mainBranch.setBusinessId(saved.getId());
        mainBranch.setName("Main Branch");
        mainBranch.setAddress(null);
        mainBranch.setActive(true);
        mainBranch = branchRepository.save(mainBranch);
        log.info(
            "[DesktopSetup] created default branch={} for business={}",
            mainBranch.getId(),
            saved.getId()
        );

        // ── Owner user ─────────────────────────────────────────────────

        String email = normaliseEmail(request.ownerEmail());
        User owner = userRepository
            .findAllByBusinessIdAndEmailIgnoreDeleted(saved.getId(), email)
            .stream()
            .findFirst()
            .orElseGet(User::new);
        if (owner.getDeletedAt() == null
                && owner.getId() != null
                && initializationService.isInitialized()) {
            // Live owner on an already-finished install — should have been blocked above.
            throw new ResponseStatusException(
                HttpStatus.CONFLICT,
                "An account with this email already exists for this business"
            );
        }
        owner.setDeletedAt(null);
        owner.setBusinessId(saved.getId());
        owner.setEmail(email);
        owner.setName(request.ownerName().trim());
        owner.setPasswordHash(passwordEncoder.encode(request.ownerPassword()));
        owner.setRoleId(ownerRole.getId());
        owner.setStatus(UserStatus.ACTIVE);

        // PIN — store as-is if provided (the identity module's own PIN flow holds the encoder).
        if (request.ownerPin() != null && !request.ownerPin().isBlank()) {
            owner.setPinHash(passwordEncoder.encode(request.ownerPin().trim()));
        }

        User savedOwner = userRepository.save(owner);

        // ── Starter shift ──────────────────────────────────────────────
        // Must run after this @Transactional method commits. openShift is
        // itself @Transactional; catching a failure here would mark the
        // outer TX rollback-only and then blow up on commit.
        final String branchIdForShift = mainBranch.getId();
        final String ownerIdForShift = savedOwner.getId();
        final String businessIdForShift = saved.getId();
        if (org.springframework.transaction.support.TransactionSynchronizationManager
                .isSynchronizationActive()) {
            org.springframework.transaction.support.TransactionSynchronizationManager
                .registerSynchronization(
                    new org.springframework.transaction.support.TransactionSynchronization() {
                        @Override
                        public void afterCommit() {
                            tryOpenStarterShift(
                                businessIdForShift,
                                branchIdForShift,
                                ownerIdForShift
                            );
                        }
                    }
                );
        } else {
            tryOpenStarterShift(businessIdForShift, branchIdForShift, ownerIdForShift);
        }

        // ── Filesystem artefacts (after commit) ────────────────────────
        //
        // Writing the .initialized marker inside this @Transactional method
        // was the wedge: if the commit then failed, the marker existed with no
        // Business row, so isSetupRequired() returned false and the router sent
        // the user to /login, where no owner could sign in. Run the file writes
        // only once the rows are durable. A post-commit IO failure is logged
        // rather than thrown: the shop is already usable and the marker is now
        // only a routing hint.
        final String businessIdForInit = saved.getId();
        final String tierForInit = request.hardwareTier();
        Runnable writeInitFiles = () -> {
            try {
                initializationService.completeInitialization(
                    businessIdForInit,
                    tierForInit,
                    Instant.now()
                );
            } catch (IOException e) {
                log.warn(
                    "[DesktopSetup] setup committed but init files could not be written: {}",
                    e.getMessage()
                );
            }
        };
        if (org.springframework.transaction.support.TransactionSynchronizationManager
                .isSynchronizationActive()) {
            org.springframework.transaction.support.TransactionSynchronizationManager
                .registerSynchronization(
                    new org.springframework.transaction.support.TransactionSynchronization() {
                        @Override
                        public void afterCommit() {
                            writeInitFiles.run();
                        }
                    }
                );
        } else {
            writeInitFiles.run();
        }

        // ── License key placeholder ────────────────────────────────────

        String licenseKey = request.licenseKey();
        if (licenseKey != null && !licenseKey.isBlank()) {
            log.info(
                "[DesktopSetup] license key provided ({} chars) — verification lands in step 10 (§10).",
                licenseKey.length()
            );
            // Stored in business.settings under `desktop.license.key`; the
            // license verifier from step 10 will read and validate it on boot.
            saved = businessRepository
                .findByIdAndDeletedAtIsNull(saved.getId())
                .orElseThrow();
            ObjectNode settings;
            try {
                settings = (ObjectNode) JSON.readTree(saved.getSettings());
            } catch (JsonProcessingException e) {
                throw new RuntimeException("Failed to parse business settings JSON", e);
            }
            ObjectNode desktopNode = settings.withObject("/desktop");
            desktopNode.put("licenseKey", licenseKey.trim());
            try {
                saved.setSettings(JSON.writeValueAsString(settings));
            } catch (JsonProcessingException e) {
                throw new RuntimeException("Failed to serialize business settings JSON", e);
            }
            businessRepository.save(saved);
        }

        log.info(
            "[DesktopSetup] seeded business={} owner={} role={} branch={} tier={}",
            saved.getId(),
            savedOwner.getId(),
            ownerRole.getId(),
            mainBranch.getId(),
            fallback(request.hardwareTier(), "B")
        );

        return new DesktopSetupResponse(
            saved.getId(),
            saved.getName(),
            savedOwner.getId(),
            savedOwner.getEmail(),
            ownerRole.getId(),
            mainBranch.getId(),
            null
        );
    }

    private void tryOpenStarterShift(String businessId, String branchId, String ownerUserId) {
        try {
            PostOpenShiftRequest shiftReq = new PostOpenShiftRequest(
                branchId,
                BigDecimal.ZERO,
                "Initial shift — opened by first-run wizard",
                Collections.emptyList()
            );
            ShiftResponse shift = shiftService.openShift(businessId, shiftReq, ownerUserId);
            log.info(
                "[DesktopSetup] opened starter shift={} on branch={}",
                shift.id(),
                branchId
            );
        } catch (Exception e) {
            log.warn("[DesktopSetup] could not open starter shift: {}", e.getMessage());
        }
    }

    /** Close leftover open shifts so a re-connect is not blocked by till conflict. */
    private void forceCloseOpenShifts(String businessId, Instant now) {
        List<Shift> open = shiftRepository.findByBusinessIdAndStatus(
            businessId,
            SalesConstants.SHIFT_STATUS_OPEN
        );
        for (Shift s : open) {
            s.setStatus(SalesConstants.SHIFT_STATUS_CLOSED);
            s.setClosedAt(now);
            s.setClosingNotes("Closed automatically when this till was reset for setup");
            shiftRepository.save(s);
        }
        if (!open.isEmpty()) {
            log.info(
                "[DesktopSetup] force-closed {} open shift(s) on business={}",
                open.size(),
                businessId
            );
        }
    }

    // ── helpers ────────────────────────────────────────────────────────────

    private String buildBusinessSettings(DesktopSetupRequest request) {
        ObjectNode settings = JSON.createObjectNode();
        ObjectNode desktop = settings.putObject("desktop");
        String tier = request.hardwareTier();
        desktop.put(
            "hardwareTier",
            tier != null && !tier.isBlank() ? tier.trim().toUpperCase() : "B"
        );

        if (request.taxRate() != null) {
            desktop.put("defaultTaxRate", request.taxRate());
        }
        if (
            request.receiptHeader() != null &&
            !request.receiptHeader().isBlank()
        ) {
            desktop.put("receiptHeader", request.receiptHeader().trim());
        }
        if (
            request.receiptFooter() != null &&
            !request.receiptFooter().isBlank()
        ) {
            desktop.put("receiptFooter", request.receiptFooter().trim());
        }

        try {
            return JSON.writeValueAsString(settings);
        } catch (JsonProcessingException e) {
            throw new RuntimeException("Failed to serialize business settings JSON", e);
        }
    }

    private static String buildSlug(DesktopSetupRequest request) {
        String fromRequest = request.slug();
        if (fromRequest != null && !fromRequest.isBlank()) {
            return normalizeSlug(fromRequest);
        }
        return normalizeSlug(request.businessName());
    }

    private static String normalizeSlug(String value) {
        String stripped = value
            .trim()
            .toLowerCase(Locale.ROOT)
            .replaceAll("[^a-z0-9]+", "-")
            .replaceAll("^-+|-+$", "");
        return stripped.isEmpty() ? "palmart-desktop" : stripped;
    }

    private static String normalizeCode(String value, String fallback) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        return value.trim().toUpperCase(Locale.ROOT);
    }

    private static String fallback(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value.trim();
    }

    private static String normaliseEmail(String value) {
        return value == null ? null : value.trim().toLowerCase(Locale.ROOT);
    }
}
