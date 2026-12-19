package zelisline.ub.desktop.application;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import org.springframework.http.ResponseEntity;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;
import zelisline.ub.catalog.domain.Category;
import zelisline.ub.catalog.domain.Item;
import zelisline.ub.catalog.domain.ItemType;
import zelisline.ub.catalog.repository.CategoryRepository;
import zelisline.ub.catalog.repository.ItemRepository;
import zelisline.ub.catalog.repository.ItemTypeRepository;
import zelisline.ub.catalog.application.CatalogBootstrapService;
import zelisline.ub.desktop.api.dto.DesktopConnectRequest;
import zelisline.ub.desktop.api.dto.DesktopConnectResponse;
import zelisline.ub.desktop.api.dto.MasterDataSnapshot;
import zelisline.ub.finance.application.LedgerBootstrapService;
import zelisline.ub.identity.api.dto.LoginRequest;
import zelisline.ub.identity.api.dto.LoginResponse;
import zelisline.ub.identity.application.IdentityService;
import zelisline.ub.identity.application.SessionClientHeaders;
import zelisline.ub.identity.domain.Role;
import zelisline.ub.identity.domain.User;
import zelisline.ub.identity.domain.UserStatus;
import zelisline.ub.identity.repository.RoleRepository;
import zelisline.ub.identity.repository.UserRepository;
import zelisline.ub.pricing.domain.TaxRate;
import zelisline.ub.pricing.repository.TaxRateRepository;
import zelisline.ub.sales.api.dto.PostOpenShiftRequest;
import zelisline.ub.suppliers.application.SupplierPayoutPhoneVerificationService;
import zelisline.ub.suppliers.domain.Supplier;
import zelisline.ub.suppliers.domain.SupplierContact;
import zelisline.ub.suppliers.repository.SupplierContactRepository;
import zelisline.ub.suppliers.repository.SupplierRepository;
import zelisline.ub.tenancy.api.dto.PublicHostResolveResponse;
import zelisline.ub.sales.api.dto.ShiftResponse;
import zelisline.ub.sales.application.ShiftService;
import zelisline.ub.tenancy.domain.Branch;
import zelisline.ub.tenancy.domain.Business;
import zelisline.ub.tenancy.repository.BranchRepository;
import zelisline.ub.tenancy.repository.BusinessRepository;

/**
 * "Sign in with my online shop" — seeds a fresh desktop install from an
 * existing cloud business instead of creating a brand-new one
 * (DESKTOP_INSTALLATION.md §9b).
 *
 * <p>Flow: authenticate to the cloud with the owner's credentials, pull the
 * master-data snapshot ({@code GET /api/v1/desktop/sync/master-data}), then
 * seed the local MariaDB with the same entity IDs so future sync runs can
 * upsert idempotently. Writes the {@code .initialized} marker last, so the
 * install flips to the normal staff-login flow only after the seed completes.
 *
 * <p>Credentials are never stored: the password is used once for the cloud
 * login, and the local owner account is created with a locally-hashed copy.
 * A small {@code conf/cloud-sync.json} mapping (origin + cloud business id)
 * is written for future incremental sync runs.
 */
@Service
@Profile("desktop")
@RequiredArgsConstructor
public class DesktopConnectService {

    private static final Logger log = LoggerFactory.getLogger(DesktopConnectService.class);

    /** Default hardware tier for connect installs (single till, full). */
    private static final String DEFAULT_HARDWARE_TIER = "B";

    private final BusinessRepository businessRepository;
    private final UserRepository userRepository;
    private final RoleRepository roleRepository;
    private final BranchRepository branchRepository;
    private final CategoryRepository categoryRepository;
    private final ItemRepository itemRepository;
    private final ItemTypeRepository itemTypeRepository;
    private final TaxRateRepository taxRateRepository;
    private final PasswordEncoder passwordEncoder;
    private final CatalogBootstrapService catalogBootstrapService;
    private final LedgerBootstrapService ledgerBootstrapService;
    private final ShiftService shiftService;
    private final DesktopInitializationService initializationService;
    private final DesktopStaffSyncService staffSyncService;
    private final DesktopMediaSyncService mediaSyncService;
    private final SupplierRepository supplierRepository;
    private final SupplierContactRepository supplierContactRepository;
    private final TransactionTemplate transactionTemplate;
    private final CloudSyncSession cloudSyncSession;

    @Value("${app.desktop.business-id:}")
    private String desktopBusinessId;

    public DesktopConnectResponse connect(DesktopConnectRequest request) {
        String localId = desktopBusinessId == null ? "" : desktopBusinessId.trim();
        if (localId.isEmpty()) {
            throw new ResponseStatusException(
                HttpStatus.SERVICE_UNAVAILABLE,
                "app.desktop.business-id is not configured — set APP_DESKTOP_BUSINESS_ID before connecting"
            );
        }
        if (businessRepository.findByIdAndDeletedAtIsNull(localId).isPresent()) {
            throw new ResponseStatusException(
                HttpStatus.CONFLICT,
                "Desktop install is already set up"
            );
        }

        String origin = request.normalizedOrigin();
        log.info("[DesktopConnect] authenticating against {} for {}", origin, request.email());

        RestClient client = RestClient.builder().baseUrl(origin).build();

        // 0. Resolve the shop id from the email first. The cloud treats its
        // platform apex hosts (e.g. palmart.co.ke, kiosk.zelisline.com) as
        // tenant-less, so every call — including login — must carry the
        // X-Tenant-Id header to be routed to the right tenant.
        String resolvedBusinessId = resolveBusinessIdByEmail(client, request.email());

        // 1. Authenticate to the cloud with the existing shop credentials.
        //    - X-Tenant-Id: routes the login to the tenant (platform apex).
        //    - X-Kiosk-Client: native — keeps the access token in the JSON body
        //      (the Next.js proxy redacts it for browser clients).
        //    - The refresh token may only exist as the httpOnly `ub.refresh`
        //      cookie (cookie-mode auth), so read it from Set-Cookie.
        LoginResponse login;
        String refreshToken;
        try {
            ResponseEntity<LoginResponse> response = client
                .post()
                .uri("/api/v1/auth/login")
                .header("X-Tenant-Id", resolvedBusinessId)
                .header("X-Kiosk-Client", "native")
                .header(SessionClientHeaders.SESSION_KIND_HEADER, SessionClientHeaders.DESKTOP_TILL)
                .contentType(MediaType.APPLICATION_JSON)
                .body(new LoginRequest(request.email(), request.password()))
                .retrieve()
                .toEntity(LoginResponse.class);
            login = response.getBody();
            refreshToken = login == null ? null : login.refreshToken();
            if (refreshToken == null || refreshToken.isBlank()) {
                refreshToken = extractRefreshCookie(response.getHeaders());
            }
        } catch (Exception e) {
            log.warn("[DesktopConnect] cloud login failed: {}", e.getMessage());
            throw new ResponseStatusException(
                HttpStatus.UNAUTHORIZED,
                "Could not sign in to the online shop — check your email and password"
            );
        }
        if (login == null || login.accessToken() == null || login.accessToken().isBlank()) {
            throw new ResponseStatusException(
                HttpStatus.UNAUTHORIZED,
                "Could not sign in to the online shop — check your email and password"
            );
        }
        if (refreshToken == null || refreshToken.isBlank()) {
            throw new ResponseStatusException(
                HttpStatus.UNAUTHORIZED,
                "Signed in, but the online shop did not return a lasting session — try again"
            );
        }
        String cloudBusinessId = login.user() == null ? null : login.user().businessId();
        if (cloudBusinessId == null || cloudBusinessId.isBlank()) {
            throw new ResponseStatusException(
                HttpStatus.UNAUTHORIZED,
                "Signed in, but no shop is linked to this account"
            );
        }
        String cloudOwnerName = login.user() == null || login.user().name() == null
            ? request.email()
            : login.user().name();
        String cloudOwnerUserId = login.user() == null ? null : login.user().id();

        // 2. Pull the master-data snapshot.
        MasterDataSnapshot snapshot;
        try {
            snapshot = client
                .get()
                .uri("/api/v1/desktop/sync/master-data")
                .header("Authorization", "Bearer " + login.accessToken())
                .header("X-Tenant-Id", cloudBusinessId)
                .retrieve()
                .body(MasterDataSnapshot.class);
        } catch (org.springframework.web.client.HttpClientErrorException.Conflict e) {
            if (isMedicineShopRefusal(e)) {
                throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    zelisline.ub.pharmacy.application.DesktopTillPolicy.REFUSAL_MESSAGE
                );
            }
            throw new ResponseStatusException(
                HttpStatus.BAD_GATEWAY,
                "Connected, but could not download the shop data (" + e.getMessage() + ")"
            );
        } catch (Exception e) {
            log.warn("[DesktopConnect] snapshot pull failed: {}", e.getMessage());
            throw new ResponseStatusException(
                HttpStatus.BAD_GATEWAY,
                "Connected, but could not download the shop data (" + e.getMessage() + ")"
            );
        }
        if (snapshot == null || snapshot.business() == null) {
            throw new ResponseStatusException(
                HttpStatus.BAD_GATEWAY,
                "The online shop returned an empty snapshot"
            );
        }

        // 3. Seed the local MariaDB from the snapshot (atomic — the marker is
        // only written after every row is in place).
        SeedResult seeded;
        try {
            seeded = transactionTemplate.execute(status -> {
                try {
                    return seed(localId, snapshot, request, cloudOwnerName, cloudOwnerUserId);
                } catch (RuntimeException e) {
                    status.setRollbackOnly();
                    throw e;
                }
            });
        } catch (ResponseStatusException e) {
            throw e;
        } catch (RuntimeException e) {
            // Surface the root cause instead of the generic setup-wizard toast —
            // FK/null/check failures during seed previously looked like
            // "sign in if your account was already created".
            // Prefer the deepest useful message; skip the opaque Spring
            // "rollback-only" wrapper when a nested failure caused it.
            String detail = usefulSeedFailureDetail(e);
            log.error("[DesktopConnect] seed failed: {}", detail, e);
            throw new ResponseStatusException(
                HttpStatus.INTERNAL_SERVER_ERROR,
                "Could not copy shop data onto this PC: " + truncate(detail, 240)
            );
        }
        if (seeded == null) {
            throw new ResponseStatusException(
                HttpStatus.INTERNAL_SERVER_ERROR,
                "Seeding failed — nothing was written"
            );
        }

        // Marker + starter shift run AFTER the DB commit. Opening a shift is
        // @Transactional and used to run inside seed(); when it failed (e.g.
        // leftover open shift after a till reset) Spring marked the outer
        // transaction rollback-only, seed caught it as "non-fatal", then
        // commit threw UnexpectedRollbackException — which is what merchants
        // saw as "Transaction silently rolled back…".
        try {
            initializationService.completeInitialization(
                localId,
                DEFAULT_HARDWARE_TIER,
                Instant.now()
            );
        } catch (IOException e) {
            throw new ResponseStatusException(
                HttpStatus.INTERNAL_SERVER_ERROR,
                "Connected, but could not finalize the install: " + e.getMessage()
            );
        }

        try {
            PostOpenShiftRequest shiftReq = new PostOpenShiftRequest(
                seeded.branchId(),
                BigDecimal.ZERO,
                "Initial shift — opened by online-shop connect",
                Collections.emptyList()
            );
            ShiftResponse shift = shiftService.openShift(
                localId,
                shiftReq,
                seeded.ownerUserId()
            );
            log.info(
                "[DesktopConnect] opened starter shift={} on branch={}",
                shift.id(),
                seeded.branchId()
            );
        } catch (Exception e) {
            log.warn("[DesktopConnect] could not open starter shift: {}", e.getMessage());
        }

        // 4. Cloud mapping for future incremental sync runs. The mirrored
        // staff ids are recorded so pushed sales attribute to the real cashier.
        java.util.List<String> staffIds = snapshot.staff() == null
            ? java.util.List.of()
            : snapshot.staff().stream()
                .map(MasterDataSnapshot.StaffData::id)
                .filter(java.util.Objects::nonNull)
                .filter(id -> !id.isBlank())
                .toList();
        cloudSyncSession.replaceSession(
            new CloudSyncSession.Session(
                origin,
                cloudBusinessId,
                login.accessToken(),
                refreshToken,
                login.user() == null ? null : login.user().id(),
                staffIds,
                null,
                null,
                null,
                null,
                null
            )
        );

        // 5. Product photos are downloaded in the background after the session
        // is persisted, so connect returns fast even with thousands of images.
        // Rows keep their cloud URL until each local copy lands; a failed
        // photo is non-fatal, and the next Sync now re-downloads any gaps.
        mediaSyncService.rehostAsync(localId, seeded.pendingImages(), seeded.pendingBranding());

        log.info(
            "[DesktopConnect] connected business={} from cloud business={} ({} items, {} categories)",
            localId,
            cloudBusinessId,
            snapshot.items().size(),
            snapshot.categories().size()
        );

        return new DesktopConnectResponse(
            localId,
            seeded.branchId(),
            "Connected to your online shop"
        );
    }

    /**
     * Re-authenticate an already-connected install when the stored cloud
     * session has expired. Unlike {@link #connect(DesktopConnectRequest)} this
     * does NOT re-seed the local DB — it only refreshes the cloud tokens in
     * {@code cloud-sync.json} so the next Sync now works again.
     */
    public DesktopConnectResponse reconnect(DesktopConnectRequest request) {
        String localId = desktopBusinessId == null ? "" : desktopBusinessId.trim();
        if (localId.isEmpty()) {
            throw new ResponseStatusException(
                HttpStatus.SERVICE_UNAVAILABLE,
                "app.desktop.business-id is not configured — set APP_DESKTOP_BUSINESS_ID before reconnecting"
            );
        }
        if (businessRepository.findByIdAndDeletedAtIsNull(localId).isEmpty()) {
            throw new ResponseStatusException(
                HttpStatus.CONFLICT,
                "This PC has not been set up yet — open Setup to connect first"
            );
        }

        String origin = request.normalizedOrigin();
        // Reconnect needs no sign-in, so it must not be able to move this PC
        // to another server or shop: sync, staff sign-in and the owner check
        // for reset all trust the saved session.
        CloudSyncSession.Session linked = cloudSyncSession.load().orElse(null);
        if (linked != null && !sameOrigin(linked.origin(), origin)) {
            throw new ResponseStatusException(
                HttpStatus.CONFLICT,
                "This PC is linked to a different online shop address — reconnect to " + linked.origin()
            );
        }
        RestClient client = RestClient.builder().baseUrl(origin).build();
        String resolvedBusinessId = resolveBusinessIdByEmail(client, request.email());

        LoginResponse login;
        String refreshToken;
        try {
            ResponseEntity<LoginResponse> response = client
                .post()
                .uri("/api/v1/auth/login")
                .header("X-Tenant-Id", resolvedBusinessId)
                .header("X-Kiosk-Client", "native")
                .header(SessionClientHeaders.SESSION_KIND_HEADER, SessionClientHeaders.DESKTOP_TILL)
                .contentType(MediaType.APPLICATION_JSON)
                .body(new LoginRequest(request.email(), request.password()))
                .retrieve()
                .toEntity(LoginResponse.class);
            login = response.getBody();
            refreshToken = login == null ? null : login.refreshToken();
            if (refreshToken == null || refreshToken.isBlank()) {
                refreshToken = extractRefreshCookie(response.getHeaders());
            }
        } catch (Exception e) {
            log.warn("[DesktopConnect] cloud reconnect login failed: {}", e.getMessage());
            throw new ResponseStatusException(
                HttpStatus.UNAUTHORIZED,
                "Could not sign in to the online shop — check your email and password"
            );
        }
        if (login == null || login.accessToken() == null || login.accessToken().isBlank()) {
            throw new ResponseStatusException(
                HttpStatus.UNAUTHORIZED,
                "Could not sign in to the online shop — check your email and password"
            );
        }
        String cloudBusinessId = login.user() == null ? null : login.user().businessId();
        if (cloudBusinessId == null || cloudBusinessId.isBlank()) {
            throw new ResponseStatusException(
                HttpStatus.UNAUTHORIZED,
                "Signed in, but no shop is linked to this account"
            );
        }

        if (linked != null && linked.cloudBusinessId() != null
                && !linked.cloudBusinessId().equals(cloudBusinessId)) {
            throw new ResponseStatusException(
                HttpStatus.CONFLICT,
                "That account belongs to a different shop than the one on this PC"
            );
        }

        // Keep staff-id mapping + pull cursors from the previous session so
        // reconnect does not force a full historical re-pull.
        CloudSyncSession.Session previous = linked;
        List<String> staffIds = previous == null ? List.of() : previous.staffIds();
        if (refreshToken == null || refreshToken.isBlank()) {
            throw new ResponseStatusException(
                HttpStatus.UNAUTHORIZED,
                "Signed in, but the online shop did not return a lasting session — try again"
            );
        }
        cloudSyncSession.replaceSession(
            new CloudSyncSession.Session(
                origin,
                cloudBusinessId,
                login.accessToken(),
                refreshToken,
                login.user() == null ? null : login.user().id(),
                staffIds,
                previous == null ? null : previous.lastSalesPullAt(),
                previous == null ? null : previous.lastMessagesPullAt(),
                previous == null ? null : previous.lastSuppliesPullAt(),
                previous == null ? null : previous.lastWebOrdersPullAt(),
                previous == null ? null : previous.lastCustomersPullAt()
            )
        );
        log.info("[DesktopConnect] reconnected business={} to cloud business={}", localId, cloudBusinessId);
        return new DesktopConnectResponse(localId, null, "Reconnected to your online shop");
    }

    /**
     * Refresh the stored online-shop tokens using the refresh token already on
     * this PC — no password. Returns empty when there is no session or refresh
     * fails (caller should fall back to password reconnect).
     */
    public java.util.Optional<DesktopConnectResponse> refreshStoredSession() {
        return cloudSyncSession.load().flatMap(session -> {
            if (session.origin() == null || session.origin().isBlank()) {
                return java.util.Optional.empty();
            }
            if (session.refreshToken() == null || session.refreshToken().isBlank()) {
                return java.util.Optional.empty();
            }
            String localId = desktopBusinessId == null ? "" : desktopBusinessId.trim();
            try {
                RestClient client = RestClient.builder().baseUrl(session.origin().trim()).build();
                return cloudSyncSession.refresh(client, session).map(refreshed -> {
                    log.info("[DesktopConnect] refreshed stored online-shop session for {}", localId);
                    return new DesktopConnectResponse(
                        localId,
                        null,
                        "Refreshed connection to your online shop"
                    );
                });
            } catch (Exception e) {
                log.warn("[DesktopConnect] stored-session refresh failed: {}", e.getMessage());
                return java.util.Optional.empty();
            }
        });
    }

    private SeedResult seed(
            String localId,
            MasterDataSnapshot snapshot,
            DesktopConnectRequest request,
            String cloudOwnerName,
            String cloudOwnerUserId) {
        MasterDataSnapshot.BusinessData cloud = snapshot.business();

        Role ownerRole = roleRepository
            .findSystemRoleByKey(IdentityService.OWNER_ROLE_KEY)
            .orElseThrow(() ->
                new ResponseStatusException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "Owner role is not configured — Flyway migrations may not have run"
                )
            );

        // ── Business ───────────────────────────────────────────────────
        Business business = businessRepository.findById(localId).orElseGet(Business::new);
        business.setId(localId);
        business.setDeletedAt(null);
        business.setName(cloud.name() == null ? "My Shop" : cloud.name().trim());
        business.setSlug(cloud.slug() == null ? "desktop" : cloud.slug());
        business.setCurrency(cloud.currency() == null ? "KES" : cloud.currency());
        business.setCountryCode(cloud.countryCode() == null ? "KE" : cloud.countryCode());
        business.setTimezone(cloud.timezone() == null ? "Africa/Nairobi" : cloud.timezone());
        // Keep the local subscription_tier column as "desktop" so cloud billing
        // jobs never treat this install as a SaaS tenant. The real cloud plan
        // (tier / status / period end) lives under settings.desktop.cloudPlan*.
        business.setSubscriptionTier("desktop");
        String seedSettings = cloud.settings() == null || cloud.settings().isBlank()
            ? "{}"
            : cloud.settings();
        business.setSettings(DesktopSyncPullService.storeCloudPrimaryDomain(
            DesktopSyncPullService.storeCloudPlan(
                seedSettings,
                cloud.subscriptionTier(),
                cloud.subscriptionStatus(),
                cloud.currentPeriodEnd()
            ),
            cloud.primaryDomain()
        ));
        business.setSettings(mediaSyncService.restoreLocalBrandingUrls(business.getSettings()));
        businessRepository.save(business);
        catalogBootstrapService.seedDefaultItemTypesIfMissing(localId);
        ledgerBootstrapService.ensureStandardAccounts(localId);

        // ── Branches ───────────────────────────────────────────────────
        // Re-connect after a till reset leaves catalog/branch rows behind —
        // always load-or-create so we never INSERT with a stale @Version.
        Branch firstBranch = null;
        for (MasterDataSnapshot.BranchData b : snapshot.branches()) {
            Branch branch = branchRepository
                .findById(b.id())
                .filter(row -> localId.equals(row.getBusinessId()))
                .orElseGet(() -> {
                    Branch created = new Branch();
                    created.setId(b.id());
                    created.setBusinessId(localId);
                    return created;
                });
            branch.setDeletedAt(null);
            branch.setName(b.name());
            branch.setAddress(b.address());
            branch.setReceiptSettings(b.receiptSettings());
            branch.setActive(b.active());
            branchRepository.save(branch);
            if (firstBranch == null) {
                firstBranch = branch;
            }
        }
        if (firstBranch == null) {
            firstBranch = branchRepository
                .findByBusinessIdAndDeletedAtIsNullOrderByNameAsc(localId)
                .stream()
                .findFirst()
                .orElseGet(() -> {
                    Branch created = new Branch();
                    created.setBusinessId(localId);
                    created.setName("Main Branch");
                    created.setActive(true);
                    return branchRepository.save(created);
                });
        }

        // ── Tax rates ──────────────────────────────────────────────────
        for (MasterDataSnapshot.TaxRateData t : snapshot.taxRates()) {
            TaxRate tax = taxRateRepository
                .findByIdAndBusinessId(t.id(), localId)
                .orElseGet(() -> {
                    TaxRate created = new TaxRate();
                    created.setId(t.id());
                    created.setBusinessId(localId);
                    return created;
                });
            tax.setName(t.name());
            tax.setRatePercent(t.ratePercent());
            tax.setInclusive(t.inclusive());
            tax.setActive(t.active());
            tax.setEtimsTaxCode(t.etimsTaxCode());
            taxRateRepository.save(tax);
        }

        // ── Categories (same ids — ids are stable across sync runs) ────
        // Parent links are deferred: the snapshot is ordered by `position`,
        // which does NOT guarantee a parent precedes its child, and the local
        // FK `fk_categories_parent` rejects an insert whose parent is absent.
        List<MasterDataSnapshot.CategoryData> categoryParents = new java.util.ArrayList<>();
        for (MasterDataSnapshot.CategoryData c : snapshot.categories()) {
            Category category = categoryRepository
                .findByIdAndBusinessId(c.id(), localId)
                .orElseGet(() -> {
                    Category created = new Category();
                    created.setId(c.id());
                    created.setBusinessId(localId);
                    return created;
                });
            category.setName(c.name());
            category.setSlug(c.slug() == null || c.slug().isBlank()
                ? slugify(c.name())
                : c.slug());
            category.setDescription(c.description());
            category.setParentId(null);
            category.setPosition(c.position());
            category.setDefaultTaxRateId(c.defaultTaxRateId());
            category.setDefaultMarkupPct(c.defaultMarkupPct());
            category.setActive(c.active());
            categoryRepository.save(category);
            if (c.parentId() != null && !c.parentId().isBlank()) {
                categoryParents.add(c);
            }
        }
        for (MasterDataSnapshot.CategoryData c : categoryParents) {
            categoryRepository.findByIdAndBusinessId(c.parentId(), localId)
                .ifPresent(parent -> categoryRepository
                    .findByIdAndBusinessId(c.id(), localId)
                    .ifPresent(category -> {
                        category.setParentId(parent.getId());
                        categoryRepository.save(category);
                    }));
        }

        // ── Item types (items.item_type_id is NOT NULL + FK-bound) ─────
        // Null-tolerant: a cloud that hasn't deployed the item-types field
        // sends no list; the fallback then resolves the local default.
        java.util.List<MasterDataSnapshot.ItemTypeData> itemTypes =
            snapshot.itemTypes() == null ? List.of() : snapshot.itemTypes();
        java.util.Map<String, String> itemTypeIds = new java.util.HashMap<>();
        for (MasterDataSnapshot.ItemTypeData t : itemTypes) {
            if (t.id() == null || t.id().isBlank()) {
                continue;
            }
            ItemType itemType = itemTypeRepository
                .findByIdAndBusinessId(t.id(), localId)
                .orElseGet(() -> {
                    ItemType created = new ItemType();
                    created.setId(t.id());
                    created.setBusinessId(localId);
                    return created;
                });
            itemType.setTypeKey(t.typeKey());
            itemType.setLabel(t.label());
            itemType.setIcon(t.icon());
            itemType.setColor(t.color());
            itemType.setSortOrder(t.sortOrder());
            itemType.setActive(t.active());
            itemType.setDefault(t.isDefault());
            itemType.setDefaultMarkupPct(t.defaultMarkupPct());
            itemTypeRepository.save(itemType);
            itemTypeIds.put(t.id(), t.id());
        }
        // Fallback for items whose type is missing from the snapshot: the
        // seeded local default (or the first synced type).
        String fallbackItemTypeId = itemTypeIds.isEmpty()
            ? itemTypeRepository.findByBusinessIdAndIsDefaultTrue(localId)
                .map(ItemType::getId)
                .orElseGet(() -> itemTypeRepository.findByBusinessIdOrderBySortOrderAsc(localId)
                    .stream().map(ItemType::getId).findFirst().orElse(null))
            : itemTypeIds.values().iterator().next();

        // ── Items ──────────────────────────────────────────────────────
        // Variant links are deferred: a variant may precede its parent in the
        // snapshot, and a parent soft-deleted on the cloud may be missing
        // entirely (the local FK would reject it). Phase 2 links only variants
        // whose parent actually landed locally.
        //
        // Load by primary key (including soft-deleted leftovers from a prior
        // connect) — never `new Item()` with a cloud id that already exists,
        // or Hibernate optimistic-locks on @Version.
        java.util.Set<String> seededCategoryIds = snapshot.categories() == null
            ? java.util.Set.of()
            : snapshot.categories().stream()
                .map(MasterDataSnapshot.CategoryData::id)
                .filter(java.util.Objects::nonNull)
                .collect(java.util.stream.Collectors.toSet());
        List<MasterDataSnapshot.ItemData> variantLinks = new java.util.ArrayList<>();
        for (MasterDataSnapshot.ItemData i : snapshot.items()) {
            Item item = itemRepository
                .findById(i.id())
                .filter(row -> localId.equals(row.getBusinessId()))
                .orElse(null);
            if (item == null && i.sku() != null && !i.sku().isBlank()) {
                // A local row may already own this SKU — a leftover from a prior
                // shop setup or an earlier connect whose cloud ids changed.
                // uq_items_business_sku is business-wide and ignores deleted_at,
                // so inserting a second row with the same SKU would abort the
                // whole seed ("Duplicate entry … for key 'uq_items_business_sku'").
                // Adopt the existing row instead of inserting a duplicate.
                item = itemRepository.findByBusinessIdAndSku(localId, i.sku()).orElse(null);
            }
            if (item == null) {
                item = new Item();
                item.setId(i.id());
                item.setBusinessId(localId);
            }
            item.setDeletedAt(null);
            item.setSku(i.sku());
            item.setBarcode(i.barcode());
            item.setPluCode(i.pluCode());
            item.setName(i.name());
            item.setDescription(i.description());
            // fk_items_category: a category missing from the snapshot (deleted
            // online, or from another shop) would abort the whole copy.
            item.setCategoryId(
                i.categoryId() != null && seededCategoryIds.contains(i.categoryId())
                    ? i.categoryId()
                    : null);
            item.setUnitType(i.unitType() == null ? "each" : i.unitType());
            item.setStocked(i.stocked());
            item.setCurrentStock(i.currentStock() == null ? BigDecimal.ZERO : i.currentStock());
            item.setPackagingUnitName(i.packagingUnitName());
            item.setPackagingUnitQty(i.packagingUnitQty());
            item.setBundlePrice(i.bundlePrice());
            item.setBuyingPrice(i.buyingPrice());
            item.setMinStockLevel(i.minStockLevel());
            item.setVariantOfItemId(null);
            item.setVariantName(i.variantName());
            item.setActive(i.active());
            String typeId = i.itemTypeId();
            item.setItemTypeId(typeId != null && itemTypeIds.containsKey(typeId)
                ? typeId
                : fallbackItemTypeId);
            itemRepository.save(item);
            if (i.variantOfItemId() != null && !i.variantOfItemId().isBlank()) {
                variantLinks.add(i);
            }
        }
        for (MasterDataSnapshot.ItemData i : variantLinks) {
            itemRepository.findById(i.variantOfItemId())
                .filter(parent -> localId.equals(parent.getBusinessId()) && parent.getDeletedAt() == null)
                .ifPresent(parent -> itemRepository
                    .findById(i.id())
                    .filter(item -> localId.equals(item.getBusinessId()) && item.getDeletedAt() == null)
                    .ifPresent(item -> {
                        item.setVariantOfItemId(parent.getId());
                        itemRepository.save(item);
                    }));
        }

        // ── Owner user (credentials from the connect request) ──────────
        // The local owner row reuses the cloud owner id so sale attribution
        // stays consistent and the staff mirror (below) updates this row
        // instead of colliding on the unique (business_id, email) constraint.
        String email = request.email().trim().toLowerCase(java.util.Locale.ROOT);
        User owner = null;
        if (cloudOwnerUserId != null && !cloudOwnerUserId.isBlank()) {
            owner = userRepository.findById(cloudOwnerUserId)
                .filter(u -> localId.equals(u.getBusinessId()))
                .orElse(null);
        }
        if (owner == null) {
            owner = userRepository
                .findByBusinessIdAndEmailAndDeletedAtIsNull(localId, email)
                .orElse(null);
        }
        if (owner == null) {
            owner = new User();
            if (cloudOwnerUserId != null && !cloudOwnerUserId.isBlank()) {
                owner.setId(cloudOwnerUserId);
            }
        }
        owner.setDeletedAt(null);
        owner.setBusinessId(localId);
        owner.setEmail(email);
        owner.setName(cloudOwnerName.trim());
        owner.setPasswordHash(passwordEncoder.encode(request.password()));
        owner.setRoleId(ownerRole.getId());
        owner.setStatus(UserStatus.ACTIVE);
        User savedOwner = userRepository.save(owner);

        // ── Staff mirrors (cloud ids + credential hashes preserved) ──
        // Only staff on branches present in the snapshot keep a branch id.
        java.util.Set<String> validBranchIds = snapshot.branches() == null
            ? java.util.Set.of()
            : snapshot.branches().stream()
                .map(MasterDataSnapshot.BranchData::id)
                .collect(java.util.stream.Collectors.toSet());
        java.util.Set<String> validItemTypeIds = snapshot.itemTypes() == null
            ? java.util.Set.of()
            : snapshot.itemTypes().stream()
                .map(MasterDataSnapshot.ItemTypeData::id)
                .collect(java.util.stream.Collectors.toSet());
        staffSyncService.upsertStaff(
            localId, snapshot.staff(), validBranchIds, validItemTypeIds);

        // ── Supplier directory (cloud ids preserved; stamped synced so the
        // first push doesn't bounce the whole directory back up) ─────
        if (snapshot.suppliers() != null) {
            for (MasterDataSnapshot.SupplierData d : snapshot.suppliers()) {
                if (d.id() == null || d.id().isBlank()) {
                    continue;
                }
                Supplier supplier = supplierRepository
                    .findByIdAndBusinessId(d.id(), localId)
                    .orElseGet(() -> {
                        Supplier created = new Supplier();
                        created.setId(d.id());
                        created.setBusinessId(localId);
                        return created;
                    });
                supplier.setName(d.name());
                supplier.setCode(d.code());
                supplier.setSupplierType(d.supplierType() == null ? "distributor" : d.supplierType());
                supplier.setVatPin(d.vatPin());
                supplier.setTaxExempt(d.taxExempt());
                supplier.setCreditTermsDays(d.creditTermsDays());
                supplier.setCreditLimit(d.creditLimit());
                supplier.setStatus(d.status() == null || d.status().isBlank() ? "active" : d.status());
                supplier.setNotes(d.notes());
                supplier.setPaymentMethodPreferred(d.paymentMethodPreferred());
                supplier.setPaymentDetails(d.paymentDetails());
                String prevPayoutType = supplier.getPayoutType();
                String prevPayoutPhone = supplier.getPayoutPhone();
                supplier.setPayoutType(d.payoutType() == null ? "manual" : d.payoutType());
                supplier.setPayoutPhone(d.payoutPhone());
                supplier.setPayoutTillNumber(d.payoutTillNumber());
                supplier.setPayoutPaybillNumber(d.payoutPaybillNumber());
                supplier.setPayoutPaybillAccount(d.payoutPaybillAccount());
                // Desktop seeding bypasses the portal/patch paths — a changed payout
                // destination must not keep a stale OTP-verified flag.
                SupplierPayoutPhoneVerificationService.clearIfPhoneChanged(supplier, prevPayoutPhone, prevPayoutType);
                if (d.prepaymentBalance() != null) {
                    supplier.setPrepaymentBalance(d.prepaymentBalance());
                }
                supplier.setDefaultMarkupPct(d.defaultMarkupPct());
                supplier.setCloudSyncedAt(Instant.now());
                supplierRepository.save(supplier);

                if (d.contacts() != null) {
                    supplierContactRepository.findBySupplierIdOrderByPrimaryContactDescNameAsc(supplier.getId())
                        .forEach(supplierContactRepository::delete);
                    for (MasterDataSnapshot.SupplierContactData c : d.contacts()) {
                        SupplierContact contact = new SupplierContact();
                        contact.setBusinessId(supplier.getBusinessId());
                        contact.setId(c.id());
                        contact.setSupplierId(supplier.getId());
                        contact.setName(c.name());
                        contact.setRoleLabel(c.roleLabel());
                        contact.setPhone(c.phone());
                        contact.setEmail(c.email());
                        contact.setPrimaryContact(c.primary());
                        supplierContactRepository.save(contact);
                    }
                }
            }
        }

        // ── Image metadata (files re-hosted after the transaction) ─────
        List<DesktopMediaSyncService.PendingImage> pendingImages =
            mediaSyncService.upsertMetadata(localId, snapshot.images());
        List<DesktopMediaSyncService.PendingBrandingAsset> pendingBranding =
            mediaSyncService.collectPendingBranding(business.getSettings());

        // Starter shift + .initialized marker run in connect() after this
        // transaction commits — see openShift / completeInitialization there.

        return new SeedResult(
            firstBranch.getId(),
            savedOwner.getId(),
            pendingImages,
            pendingBranding
        );
    }

    /**
     * The cloud exposes the tenant id for an email over a public endpoint, so
     * the till can attach {@code X-Tenant-Id} to its login call. Works for
     * both the Next.js proxy (palmart.co.ke) and the direct API base
     * (kiosk.zelisline.com).
     */
    private String resolveBusinessIdByEmail(RestClient client, String email) {
        try {
            var response = client
                .get()
                .uri(uri -> uri
                    .path("/api/v1/public/host/resolve-by-email")
                    .queryParam("email", email)
                    .build())
                .retrieve()
                .body(PublicHostResolveResponse.class);
            if (response == null || response.tenantId() == null || response.tenantId().isBlank()) {
                throw new ResponseStatusException(
                    HttpStatus.NOT_FOUND,
                    "No online shop is linked to this account"
                );
            }
            return response.tenantId();
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            throw new ResponseStatusException(
                HttpStatus.BAD_GATEWAY,
                "Could not reach your online shop (" + e.getMessage() + ")"
            );
        }
    }

    /** Extract the {@code ub.refresh} token from a Set-Cookie header (cookie-mode auth). */
    private static String extractRefreshCookie(org.springframework.http.HttpHeaders headers) {
        if (headers == null) {
            return null;
        }
        List<String> setCookies = headers.get(org.springframework.http.HttpHeaders.SET_COOKIE);
        if (setCookies == null) {
            return null;
        }
        String prefix = zelisline.ub.identity.application.RefreshTokenCookieSupport.COOKIE_NAME + "=";
        for (String cookie : setCookies) {
            String first = cookie.trim();
            int semi = first.indexOf(';');
            if (semi >= 0) {
                first = first.substring(0, semi);
            }
            if (first.startsWith(prefix)) {
                return first.substring(prefix.length());
            }
        }
        return null;
    }

    /**
     * Prefer a nested failure message over Spring's opaque
     * {@code UnexpectedRollbackException} text when a swallowed nested
     * {@code @Transactional} call marked the outer seed TX rollback-only.
     */
    private static String usefulSeedFailureDetail(Throwable e) {
        String rollbackOnlyHint = "rollback-only";
        Throwable best = e;
        String bestMsg = e.getMessage();
        Throwable cursor = e;
        while (cursor != null) {
            String msg = cursor.getMessage();
            if (msg != null && !msg.isBlank()
                    && !msg.toLowerCase(java.util.Locale.ROOT).contains(rollbackOnlyHint)) {
                best = cursor;
                bestMsg = msg;
            }
            cursor = cursor.getCause();
            if (cursor == best) {
                break;
            }
        }
        if (bestMsg != null && !bestMsg.isBlank()) {
            return bestMsg;
        }
        return best.getClass().getSimpleName();
    }

    private static String slugify(String name) {
        if (name == null || name.isBlank()) {
            return "category";
        }
        return name.trim()
            .toLowerCase(java.util.Locale.ROOT)
            .replaceAll("[^a-z0-9]+", "-")
            .replaceAll("(^-|-$)", "");
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return "";
        }
        String trimmed = value.trim();
        if (trimmed.length() <= max) {
            return trimmed;
        }
        return trimmed.substring(0, Math.max(0, max - 1)) + "…";
    }

    private record SeedResult(
            String branchId,
            String ownerUserId,
            List<DesktopMediaSyncService.PendingImage> pendingImages,
            List<DesktopMediaSyncService.PendingBrandingAsset> pendingBranding) {}

    /** True when the online shop refused the catalogue because it sells medicines (ADR 0033 B5). */
    static boolean isMedicineShopRefusal(org.springframework.web.client.HttpStatusCodeException e) {
        String body = e.getResponseBodyAsString();
        String code = zelisline.ub.pharmacy.application.DesktopTillPolicy.REFUSAL_CODE;
        return (body != null && body.contains(code))
            || (e.getMessage() != null && e.getMessage().contains(code));
    }

    private static boolean sameOrigin(String saved, String requested) {
        if (saved == null || saved.isBlank()) {
            return true;
        }
        String a = saved.trim();
        while (a.endsWith("/")) {
            a = a.substring(0, a.length() - 1);
        }
        return a.equalsIgnoreCase(requested);
    }
}
