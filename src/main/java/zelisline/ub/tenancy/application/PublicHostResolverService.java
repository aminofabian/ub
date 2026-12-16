package zelisline.ub.tenancy.application;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Limit;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import zelisline.ub.billing.application.SubscriptionAccessPolicy;
import zelisline.ub.tenancy.api.dto.OnboardingSettingsResponse;
import zelisline.ub.tenancy.api.dto.MetaPixelPublicConfig;
import zelisline.ub.tenancy.api.dto.PublicHostResolveResponse;
import zelisline.ub.tenancy.api.dto.StorefrontSettingsResponse;
import zelisline.ub.tenancy.api.dto.TenantConfigBundle;
import zelisline.ub.tenancy.domain.Branch;
import zelisline.ub.tenancy.domain.Business;
import zelisline.ub.tenancy.domain.DomainMapping;
import zelisline.ub.tenancy.domain.DomainStatus;
import zelisline.ub.tenancy.domain.TenantStatus;
import zelisline.ub.tenancy.infrastructure.TenantHostParsing;
import zelisline.ub.tenancy.repository.BranchRepository;
import zelisline.ub.tenancy.repository.BusinessRepository;
import zelisline.ub.tenancy.repository.DomainMappingRepository;
import zelisline.ub.catalog.application.CatalogBootstrapService;
import zelisline.ub.finance.application.LedgerBootstrapService;
import zelisline.ub.identity.repository.UserRepository;

/**
 * Maps a browser hostname to its tenant configuration using the same active
 * domain mapping that {@code DomainBusinessResolverFilter} consults for
 * authenticated traffic. Exposed over an unauthenticated endpoint so the
 * Next.js frontend can drive UI, auth flows, branding, and feature gates
 * from a single resolve call per (host x cache-window).
 */
@Service
public class PublicHostResolverService {

    private static final Limit FIRST_MATCH = Limit.of(1);

    @Value("${app.tenancy.slug-domain-suffix:}")
    private String slugDomainSuffix;

    /** Field-injected so the long-standing constructor (and what builds it) stays as it is. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ReservedHostnameGuard reservedHostnameGuard;

    private final DomainMappingRepository domainMappingRepository;
    private final BusinessRepository businessRepository;
    private final BranchRepository branchRepository;
    private final StorefrontSettingsService storefrontSettingsService;
    private final MetaCapiSettingsService metaCapiSettingsService;
    private final CatalogBootstrapService catalogBootstrapService;
    private final LedgerBootstrapService ledgerBootstrapService;
    private final BusinessOnboardingSettingsService businessOnboardingSettingsService;
    private final BusinessMobileSettingsService businessMobileSettingsService;
    private final UserRepository userRepository;
    private final RegionDefaults regionDefaults;
    private final RegionCatalogAuditService regionCatalogAuditService;
    private final SubscriptionAccessPolicy subscriptionAccessPolicy;
    private final SignupBlacklistService signupBlacklistService;

    /** Absent in unit tests that construct the service by hand. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private zelisline.ub.billing.application.OpeningLoaderEntitlement openingLoaderEntitlement;

    public PublicHostResolverService(
            DomainMappingRepository domainMappingRepository,
            BusinessRepository businessRepository,
            BranchRepository branchRepository,
            StorefrontSettingsService storefrontSettingsService,
            MetaCapiSettingsService metaCapiSettingsService,
            CatalogBootstrapService catalogBootstrapService,
            LedgerBootstrapService ledgerBootstrapService,
            BusinessOnboardingSettingsService businessOnboardingSettingsService,
            BusinessMobileSettingsService businessMobileSettingsService,
            UserRepository userRepository,
            RegionDefaults regionDefaults,
            RegionCatalogAuditService regionCatalogAuditService,
            SubscriptionAccessPolicy subscriptionAccessPolicy,
            SignupBlacklistService signupBlacklistService) {
        this.domainMappingRepository = domainMappingRepository;
        this.businessRepository = businessRepository;
        this.branchRepository = branchRepository;
        this.storefrontSettingsService = storefrontSettingsService;
        this.metaCapiSettingsService = metaCapiSettingsService;
        this.catalogBootstrapService = catalogBootstrapService;
        this.ledgerBootstrapService = ledgerBootstrapService;
        this.businessOnboardingSettingsService = businessOnboardingSettingsService;
        this.businessMobileSettingsService = businessMobileSettingsService;
        this.userRepository = userRepository;
        this.regionDefaults = regionDefaults;
        this.regionCatalogAuditService = regionCatalogAuditService;
        this.subscriptionAccessPolicy = subscriptionAccessPolicy;
        this.signupBlacklistService = signupBlacklistService;
    }

    /**
     * Looks up a user's business by email so the frontend can redirect
     * visitors from the landing page to their correct tenant subdomain.
     */
    @Transactional(readOnly = true)
    public Optional<PublicHostResolveResponse> resolveByEmail(String email) {
        if (email == null || email.isBlank()) {
            return Optional.empty();
        }
        String normalized = email.trim().toLowerCase(Locale.ROOT);
        return userRepository.findSignInEligibleByEmail(normalized, FIRST_MATCH).stream()
                .findFirst()
                .flatMap(user -> businessRepository.findByIdAndDeletedAtIsNull(user.getBusinessId()))
                .map(this::toResponse);
    }

    @Transactional(readOnly = true)
    public Optional<PublicHostResolveResponse> resolveByHost(String rawHost) {
        String lookup = TenantHostParsing.hostnameOnly(rawHost);
        if (lookup == null) {
            return Optional.empty();
        }
        return domainMappingRepository.findByDomainAndActiveTrue(lookup)
                .flatMap(mapping -> businessRepository.findByIdAndDeletedAtIsNull(mapping.getBusinessId())
                        .map(business -> toResponse(business, redirectTarget(mapping))));
    }

    /**
     * Landing-page shop finder: visitors type a business name, slug, or shop
     * host and we resolve the tenant so they can open the till on their subdomain.
     */
    @Transactional(readOnly = true)
    public Optional<PublicHostResolveResponse> resolveByShopQuery(String rawQuery) {
        if (rawQuery == null || rawQuery.isBlank()) {
            return Optional.empty();
        }
        String trimmed = rawQuery.trim();

        String asHost = TenantHostParsing.hostnameOnly(trimmed);
        if (asHost != null && asHost.contains(".")) {
            Optional<PublicHostResolveResponse> byHost = resolveByHost(asHost);
            if (byHost.isPresent()) {
                return byHost;
            }
            String left = asHost.split("\\.", 2)[0];
            if (!left.isBlank()) {
                Optional<Business> byLeftSlug =
                        businessRepository.findBySlugAndDeletedAtIsNull(left.toLowerCase(Locale.ROOT));
                if (byLeftSlug.isPresent()) {
                    return byLeftSlug.map(this::toResponse);
                }
            }
        }

        Optional<Business> byExactName =
                businessRepository.findFirstByNameIgnoreCaseAndDeletedAtIsNull(trimmed);
        if (byExactName.isPresent()) {
            return byExactName.map(this::toResponse);
        }

        String slug = nameToSlug(trimmed);
        if (slug.isBlank()) {
            return Optional.empty();
        }

        Optional<Business> bySlug = businessRepository.findBySlugAndDeletedAtIsNull(slug);
        if (bySlug.isPresent()) {
            return bySlug.map(this::toResponse);
        }

        List<Business> prefixed =
                businessRepository.findBySlugStartingWithAndDeletedAtIsNull(slug + "-");
        if (prefixed.size() == 1) {
            return Optional.of(toResponse(prefixed.get(0)));
        }

        return Optional.empty();
    }

    /**
     * Self-service onboarding: creates a business and a {@code {slug}.{suffix}}
     * subdomain mapping. The apex host (e.g. kiosk.ke) is NEVER mapped —
     * it stays as the landing page where visitors can only create shops.
     *
     * @param name        display name for the new business
     * @param rawHost     the host the visitor is currently on (used only for
     *                    logging/idempotency, not for domain mapping)
     * @param countryCode optional ISO country; omit/blank → Kenya; must be self-serve enabled
     * @param requestedSlug optional shop handle; omit/blank → derived from name
     * @return full resolve response for the newly created tenant
     */
    @Transactional
    public PublicHostResolveResponse onboardBusiness(
            String name, String rawHost, String countryCode, String requestedSlug) {
        signupBlacklistService.assertBusinessNameAllowed(name);
        String lookup = TenantHostParsing.hostnameOnly(rawHost);
        if (lookup == null) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "A valid host is required");
        }

        RegionProfile region = regionDefaults.requireSelfServe(countryCode);

        boolean slugChosen = requestedSlug != null && !requestedSlug.isBlank();
        // A chosen handle keeps a hyphen the owner typed. The default from the
        // business name never inserts one.
        String slug = slugChosen ? nameToSlug(requestedSlug) : compactShopHandle(name);
        if (slug.isBlank()) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "Could not generate a valid slug from the provided name");
        }

        // "marketplace", "supplier", "shop" and the like name platform surfaces (ADR 0038). Sign-up
        // used to skip this check, so such an address could be taken here.
        boolean reserved = reservedHostnameGuard != null && reservedHostnameGuard.isReservedLabel(slug);
        if (reserved && slugChosen) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "That shop address is not available. Try a different one.");
        }

        if (reserved || businessRepository.existsBySlugAndDeletedAtIsNull(slug)) {
            if (slugChosen) {
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT,
                        "That shop address is already taken. Try a different one.");
            }
            String suffix = java.util.UUID.randomUUID().toString().substring(0, 6);
            int room = 191 - suffix.length();
            if (slug.length() > room) {
                slug = slug.substring(0, Math.max(room, 0));
            }
            slug = slug + suffix;
        }

        // Ensure the subdomain isn't already taken
        String suffix = (slugDomainSuffix != null) ? slugDomainSuffix.trim().toLowerCase(Locale.ROOT) : "";
        if (!suffix.isEmpty() && !suffix.isBlank()) {
            String subdomain = slug + "." + suffix;
            if (domainMappingRepository.findByDomainAndActiveTrue(subdomain).isPresent()) {
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT,
                        "A business is already registered for " + subdomain);
            }
        }

        Business business = new Business();
        business.setName(name.trim());
        business.setSlug(slug);
        business.setCurrency(region.currency());
        business.setCountryCode(region.countryCode());
        business.setTimezone(region.timezone());
        business.setSubscriptionTier("starter");
        business.setSettings("{}");
        Business saved = businessRepository.save(business);
        saved.setSettings(
                businessOnboardingSettingsService.mergeInitialPending(saved.getSettings())
        );
        saved.setSettings(
                businessMobileSettingsService.mergeInitialProvision(
                        saved.getSettings(),
                        slug,
                        saved.getName()
                )
        );
        saved = businessRepository.save(saved);
        catalogBootstrapService.seedDefaultItemTypesIfMissing(saved.getId());
        ledgerBootstrapService.ensureStandardAccounts(saved.getId());

        regionCatalogAuditService.countrySelected(
                saved.getId(),
                region.countryCode(),
                RegionCatalogAuditService.SOURCE_LANDING
        );

        // ONLY create the {slug}.{suffix} subdomain mapping —
        // the apex (kiosk.ke) stays as a landing page forever.
        if (!suffix.isEmpty() && !suffix.isBlank()) {
            String subdomain = slug + "." + suffix;
            DomainMapping mapping = new DomainMapping();
            mapping.setBusinessId(saved.getId());
            mapping.setDomain(subdomain);
            mapping.setPrimary(true);
            mapping.setActive(true);
            mapping.setStatus(zelisline.ub.tenancy.domain.DomainStatus.ACTIVE);
            mapping.setSource(zelisline.ub.tenancy.domain.DomainSource.PLATFORM_SUBDOMAIN);
            mapping.setVerifiedAt(java.time.Instant.now());
            domainMappingRepository.save(mapping);
        }

        return toResponse(saved);
    }

    /**
     * Lookup slug: lowercase, whitespace→hyphen, strip non-alphanumeric
     * (except hyphens). Also used when the owner typed their own handle,
     * so a hyphen they chose is kept.
     */
    private String nameToSlug(String name) {
        if (name == null || name.isBlank()) {
            return "";
        }
        return name.trim()
                .toLowerCase(Locale.ROOT)
                .replaceAll("\\s+", "-")
                .replaceAll("[^a-z0-9-]", "")
                .replaceAll("-{2,}", "-")
                .replaceAll("^-+|-+$", "");
    }

    /**
     * Default shop address from a display name. Letters and numbers only —
     * no hyphen unless the owner typed one into the requested handle.
     */
    private String compactShopHandle(String name) {
        if (name == null || name.isBlank()) {
            return "";
        }
        String compact = name.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
        return compact.length() <= 180 ? compact : compact.substring(0, 180);
    }

    private PublicHostResolveResponse toResponse(Business business) {
        StorefrontSettingsResponse storefront =
                storefrontSettingsService.readFromSettingsJson(business.getSettings());
        TenantConfigBundle config =
                storefrontSettingsService.readTenantConfig(business.getSettings(), business.getName());
        TenantStatus status = business.getTenantStatus() != null
                ? business.getTenantStatus()
                : TenantStatus.ACTIVE;
        // Super Admin can switch automatic subscription blocking off. Keep the
        // public storefront online when the only reason for SUSPENDED is billing.
        if (status == TenantStatus.SUSPENDED
                && !subscriptionAccessPolicy.isAccessBlockingEnabled()) {
            status = TenantStatus.ACTIVE;
        }
        OnboardingSettingsResponse onboarding =
                businessOnboardingSettingsService.readFromSettingsJson(business.getSettings());
        List<Branch> branches =
                branchRepository.findByBusinessIdAndDeletedAtIsNullOrderByNameAsc(business.getId());
        List<String> localities =
                BranchLocalityLabels.fromOnboardingAndBranches(onboarding, branches);
        String countryCode = business.getCountryCode() != null && !business.getCountryCode().isBlank()
                ? business.getCountryCode().trim().toUpperCase(Locale.ROOT)
                : null;
        MetaPixelPublicConfig metaPixel =
                metaCapiSettingsService.readPublicPixelConfig(business.getSettings());
        java.util.Map<String, Boolean> featureFlags = config.featureFlags();
        if (openingLoaderEntitlement != null) {
            featureFlags = openingLoaderEntitlement.visibleFlags(business, featureFlags);
        }
        return new PublicHostResolveResponse(
                business.getId(),
                business.getName(),
                business.getSlug(),
                status.name(),
                config.branding(),
                config.authConfig(),
                featureFlags,
                storefront.enabled(),
                storefront.storeThemeId(),
                storefront.landingTemplateId(),
                storefront.landingContent(),
                storefront.designJson(),
                Instant.now(),
                countryCode,
                localities.isEmpty() ? List.of() : localities,
                metaPixel,
                catalogReady(storefront.catalogBranchId(), branches),
                null
        );
    }

    private PublicHostResolveResponse toResponse(Business business, String canonicalHost) {
        PublicHostResolveResponse base = toResponse(business);
        if (canonicalHost == null || canonicalHost.isBlank()) {
            return base;
        }
        return new PublicHostResolveResponse(
                base.tenantId(),
                base.tenantName(),
                base.slug(),
                base.status(),
                base.branding(),
                base.authConfig(),
                base.featureFlags(),
                base.storefrontEnabled(),
                base.storeThemeId(),
                base.landingTemplateId(),
                base.landingContent(),
                base.designJson(),
                base.resolvedAt(),
                base.countryCode(),
                base.branchLocalities(),
                base.metaPixel(),
                base.publicCatalogReady(),
                canonicalHost
        );
    }

    /**
     * Host visitors should be sent to, or null when this host should keep serving.
     * Only a non-primary row that the owner left as a redirect qualifies, and only
     * when the main address is a different live host.
     */
    private String redirectTarget(DomainMapping requested) {
        if (requested == null || !requested.isRedirectToPrimary() || requested.isPrimary()) {
            return null;
        }
        String self = requested.getDomain();
        return domainMappingRepository.findByBusinessIdAndDeletedAtIsNull(requested.getBusinessId()).stream()
                .filter(d -> d.isPrimary() && d.isActive() && d.getDeletedAt() == null)
                .filter(d -> d.getStatus() == null || d.getStatus() == DomainStatus.ACTIVE)
                .map(DomainMapping::getDomain)
                .filter(host -> host != null && !host.isBlank())
                .map(host -> host.toLowerCase(Locale.ROOT))
                .filter(host -> self == null || !self.equalsIgnoreCase(host))
                .findFirst()
                .orElse(null);
    }

    /** Matches {@code PublicStorefrontContextService} catalog gate: branch set and active. */
    private static boolean catalogReady(String catalogBranchId, List<Branch> branches) {
        if (catalogBranchId == null || catalogBranchId.isBlank() || branches == null) {
            return false;
        }
        String id = catalogBranchId.trim();
        for (Branch branch : branches) {
            if (branch != null && id.equals(branch.getId()) && branch.isActive()) {
                return true;
            }
        }
        return false;
    }
}
