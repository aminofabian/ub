package zelisline.ub.tenancy.application;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import zelisline.ub.catalog.application.CatalogBootstrapService;
import zelisline.ub.catalog.repository.ItemRepository;
import zelisline.ub.finance.application.LedgerBootstrapService;
import zelisline.ub.globalcatalog.application.GlobalCatalogResolver;
import zelisline.ub.identity.domain.Role;
import zelisline.ub.identity.domain.User;
import zelisline.ub.identity.domain.UserStatus;
import zelisline.ub.identity.repository.RoleRepository;
import zelisline.ub.identity.repository.UserRepository;
import zelisline.ub.identity.repository.UserSessionRepository;
import zelisline.ub.platform.media.CloudinaryUploadResult;
import zelisline.ub.platform.media.MediaStore;
import zelisline.ub.sales.application.ShiftService;
import zelisline.ub.sales.repository.SaleRepository;
import zelisline.ub.sales.repository.ShiftRepository;
import zelisline.ub.tenancy.api.dto.BranchReceiptSettingsPatch;
import zelisline.ub.tenancy.api.dto.BranchResponse;
import zelisline.ub.tenancy.api.dto.BrandingPatchRequest;
import zelisline.ub.tenancy.api.dto.BusinessResponse;
import zelisline.ub.tenancy.api.dto.CreateBranchRequest;
import zelisline.ub.tenancy.api.dto.CreateBusinessRequest;
import zelisline.ub.tenancy.api.dto.DomainResponse;
import zelisline.ub.tenancy.api.dto.InventorySettingsResponse;
import zelisline.ub.tenancy.api.dto.MetaCapiSettingsResponse;
import zelisline.ub.tenancy.api.dto.OnboardingAnswersDto;
import zelisline.ub.tenancy.api.dto.OnboardingPatchRequest;
import zelisline.ub.tenancy.api.dto.OnboardingSettingsResponse;
import zelisline.ub.tenancy.api.dto.PatchBranchRequest;
import zelisline.ub.tenancy.api.dto.ProfileSettingsResponse;
import zelisline.ub.tenancy.api.dto.SaBusinessStatsResponse;
import zelisline.ub.tenancy.api.dto.SaBusinessUserResponse;
import zelisline.ub.tenancy.api.dto.StorefrontSettingsResponse;
import zelisline.ub.tenancy.api.dto.UpdateBusinessRequest;
import zelisline.ub.tenancy.domain.Branch;
import zelisline.ub.tenancy.domain.Business;
import zelisline.ub.tenancy.domain.DomainMapping;
import zelisline.ub.tenancy.domain.DomainSource;
import zelisline.ub.tenancy.domain.DomainStatus;
import zelisline.ub.tenancy.domain.DomainZoneSource;
import zelisline.ub.tenancy.integrations.storefront.StorefrontDomainProvider;
import zelisline.ub.tenancy.repository.BranchRepository;
import zelisline.ub.tenancy.repository.BusinessRepository;
import zelisline.ub.tenancy.repository.DomainMappingRepository;

@Service
@RequiredArgsConstructor
public class TenancyService {

    @Value("${app.tenancy.slug-domain-suffix:}")
    private String slugDomainSuffix;

    private final BusinessRepository businessRepository;
    private final DomainMappingRepository domainMappingRepository;
    private final BranchRepository branchRepository;
    private final CatalogBootstrapService catalogBootstrapService;
    private final LedgerBootstrapService ledgerBootstrapService;
    private final StorefrontSettingsService storefrontSettingsService;
    private final BusinessInventorySettingsService businessInventorySettingsService;
    private final BusinessHubAlertsSettingsService businessHubAlertsSettingsService;
    private final MetaCapiSettingsService metaCapiSettingsService;
    private final BusinessProfileSettingsService businessProfileSettingsService;
    private final BusinessOnboardingSettingsService businessOnboardingSettingsService;
    private final BusinessMobileSettingsService businessMobileSettingsService;
    private final SignupBlacklistService signupBlacklistService;
    private final BranchReceiptSettingsService branchReceiptSettingsService;
    private final MediaStore cloudinaryImageService;
    private final UserRepository userRepository;
    private final UserSessionRepository userSessionRepository;
    private final RoleRepository roleRepository;
    private final ItemRepository itemRepository;
    private final ShiftRepository shiftRepository;
    private final SaleRepository saleRepository;
    private final zelisline.ub.storefront.repository.WebOrderRepository webOrderRepository;
    private final zelisline.ub.payments.repository.PaymentGatewayConfigRepository paymentGatewayConfigRepository;
    private final zelisline.ub.payments.repository.KioskPayAccountRepository kioskPayAccountRepository;
    private final GlobalCatalogResolver globalCatalogResolver;
    private final RegionDefaults regionDefaults;
    private final RegionCatalogAuditService regionCatalogAuditService;
    private final ReservedHostnameGuard reservedHostnameGuard;
    private final StorefrontDomainProvider storefrontDomainProvider;
    private final ObjectMapper objectMapper;
    private final ObjectProvider<zelisline.ub.onboarding.progress.application.SetupProgressInvalidatePublisher>
            setupProgressInvalidate;
    private final ObjectProvider<zelisline.ub.billing.application.SubscriptionPlanLimitGuard>
            planLimitGuard;
    private final PosReceiptSequenceSettingsService posReceiptSequenceSettingsService;
    private final CashierCapabilityAuditService cashierCapabilityAuditService;
    /** Lazy: the sales module depends on tenancy, so resolve it on use, not at construction. */
    private final ObjectProvider<ShiftService> shiftService;

    /** Absent in unit tests that construct the service by hand. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private zelisline.ub.billing.application.OpeningLoaderEntitlement openingLoaderEntitlement;

    /** True when the settings JSON has the "shifts are off" flag set. */
    private boolean shiftsTurnedOff(String settingsJson) {
        if (settingsJson == null || settingsJson.isBlank()) {
            return false;
        }
        return Boolean.TRUE.equals(
            storefrontSettingsService
                .readTenantConfig(settingsJson, "")
                .featureFlags()
                .get(FeatureFlagService.FLAG_SHIFTS_DISABLED)
        );
    }

    @Transactional
    public BusinessResponse createBusiness(CreateBusinessRequest request) {
        String normalizedSlug = normalizeSlug(request.slug());
        if (businessRepository.existsBySlugAndDeletedAtIsNull(normalizedSlug)) {
            throw new ResponseStatusException(
                HttpStatus.CONFLICT,
                "Business slug already exists"
            );
        }

        Business business = new Business();
        business.setName(request.name().trim());
        business.setSlug(normalizedSlug);
        business.setCurrency(normalizeCode(request.currency(), "KES"));
        business.setCountryCode(normalizeCode(request.countryCode(), "KE"));
        business.setTimezone(fallback(request.timezone(), "Africa/Nairobi"));
        business.setSubscriptionTier(
            fallback(request.subscriptionTier(), "starter").toLowerCase(
                Locale.ROOT
            )
        );
        Instant now = Instant.now();
        business.setCurrentPeriodEnd(
                zelisline.ub.billing.application.SubscriptionBillingService.initialPeriodEndForTier(
                        business.getSubscriptionTier(), now));
        business.setSettings("{}");
        Business saved = businessRepository.save(business);
        saved.setSettings(
                businessOnboardingSettingsService.mergeInitialPending(saved.getSettings())
        );
        saved.setSettings(
                businessMobileSettingsService.mergeInitialProvision(
                        saved.getSettings(),
                        normalizedSlug,
                        saved.getName()
                )
        );
        saved = businessRepository.save(saved);
        catalogBootstrapService.seedDefaultItemTypesIfMissing(saved.getId());
        ledgerBootstrapService.ensureStandardAccounts(saved.getId());

        String hostname = resolvePrimaryHostname(
            request.primaryDomain(),
            normalizedSlug
        );
        if (hostname != null) {
            DomainMapping domain = newPlatformSubdomain(saved.getId(), hostname);
            domainMappingRepository.save(domain);
        }

        return toResponse(saved);
    }

    @Transactional(readOnly = true)
    public Page<BusinessResponse> listBusinesses(Pageable pageable) {
        Page<Business> page = businessRepository.findByDeletedAtIsNull(pageable);
        Map<String, OwnerContact> owners = ownersByBusinessId(
                page.getContent().stream().map(Business::getId).toList()
        );
        return page.map(business ->
                toResponse(business, owners.get(business.getId())));
    }

    @Transactional
    public BusinessResponse updateBusiness(
        String businessId,
        UpdateBusinessRequest request
    ) {
        return updateBusinessInternal(businessId, request, false);
    }

    @Transactional(readOnly = true)
    public OnboardingSettingsResponse getOnboardingForTenant(String tenantBusinessId) {
        Business business = requireTenantBusiness(tenantBusinessId);
        return businessOnboardingSettingsService.readFromSettingsJson(
                business.getSettings()
        );
    }

    @Transactional
    public OnboardingSettingsResponse updateOnboardingForTenant(
            String tenantBusinessId,
            OnboardingPatchRequest patch
    ) {
        Business business = requireTenantBusiness(tenantBusinessId);
        if (patch.answers() != null) {
            signupBlacklistService.assertPhoneAllowed(patch.answers().ownerPhone());
        }
        String settings = businessOnboardingSettingsService.merge(
                business.getSettings(),
                patch
        );
        if (patch.answers() != null) {
            if (patch.answers().storeTypes() != null && !patch.answers().storeTypes().isEmpty()) {
                settings = businessProfileSettingsService.mergeStoreTypes(
                        settings,
                        patch.answers().storeTypes()
                );
                regionCatalogAuditService.verticalSelected(
                        tenantBusinessId,
                        patch.answers().storeTypes()
                );
            } else if (patch.answers().storeType() != null) {
                settings = businessProfileSettingsService.mergeStoreType(
                        settings,
                        patch.answers().storeType()
                );
                regionCatalogAuditService.verticalSelected(
                        tenantBusinessId,
                        List.of(patch.answers().storeType())
                );
            }
        }
        business.setSettings(settings);
        Business saved = businessRepository.save(business);
        return businessOnboardingSettingsService.readFromSettingsJson(saved.getSettings());
    }

    /** The business's current shop formats, profile first then onboarding answers (never null). */
    @Transactional(readOnly = true)
    public List<String> currentStoreTypesForTenant(String tenantBusinessId) {
        Business business = requireTenantBusiness(tenantBusinessId);
        List<String> fromProfile = businessProfileSettingsService
                .readFromSettingsJson(business.getSettings())
                .storeTypes();
        if (fromProfile != null && !fromProfile.isEmpty()) {
            return fromProfile;
        }
        OnboardingAnswersDto answers = businessOnboardingSettingsService
                .readFromSettingsJson(business.getSettings())
                .answers();
        List<String> fromAnswers = answers == null ? null : answers.storeTypes();
        return fromAnswers == null ? List.of() : fromAnswers;
    }

    /**
     * Replace the business's shop formats with {@code desired} (the full new set — this is a replace,
     * not an add). Writes both the profile (what tenant surfaces read) and the onboarding answers, and
     * records the vertical-selection audit, exactly as {@link #updateOnboardingForTenant} does. The
     * caller ({@code BusinessFormatsService}) owns validation and the remove-guard.
     */
    @Transactional
    public List<String> changeStoreTypesForTenant(String tenantBusinessId, List<String> desired) {
        Business business = requireTenantBusiness(tenantBusinessId);
        OnboardingPatchRequest patch = new OnboardingPatchRequest(
                null, null, new OnboardingAnswersDto(
                        null, null, null, List.copyOf(desired), null, null, null, null, null, null,
                        null, null, null, null, null, null, null));
        String settings = businessOnboardingSettingsService.merge(business.getSettings(), patch);
        settings = businessProfileSettingsService.mergeStoreTypes(settings, desired);
        regionCatalogAuditService.verticalSelected(tenantBusinessId, desired);
        business.setSettings(settings);
        businessRepository.save(business);
        return currentStoreTypesForTenant(tenantBusinessId);
    }

    @Transactional
    public BusinessResponse updateBrandingForTenant(
        String tenantBusinessId,
        BrandingPatchRequest patch
    ) {
        Business business = requireTenantBusiness(tenantBusinessId);
        business.setSettings(
            storefrontSettingsService.mergeBranding(
                business.getSettings(),
                patch
            )
        );
        return toResponse(businessRepository.save(business));
    }

    @Transactional(readOnly = true)
    public List<DomainResponse> listDomains(String businessId) {
        if (
            businessRepository.findByIdAndDeletedAtIsNull(businessId).isEmpty()
        ) {
            throw new ResponseStatusException(
                HttpStatus.NOT_FOUND,
                "Business not found"
            );
        }
        return domainMappingRepository
            .findByBusinessIdAndDeletedAtIsNull(businessId)
            .stream()
            .map(this::toResponse)
            .toList();
    }

    @Transactional
    public DomainResponse addDomain(String businessId, String domainName) {
        if (
            businessRepository.findByIdAndDeletedAtIsNull(businessId).isEmpty()
        ) {
            throw new ResponseStatusException(
                HttpStatus.NOT_FOUND,
                "Business not found"
            );
        }
        String normalized = normalizeHostname(domainName);
        reservedHostnameGuard.assertClaimable(normalized);
        if (
            domainMappingRepository
                .findByDomainAndDeletedAtIsNull(normalized)
                .isPresent()
        ) {
            throw new ResponseStatusException(
                HttpStatus.CONFLICT,
                "Domain is already in use"
            );
        }

        DomainMapping domain = new DomainMapping();
        domain.setBusinessId(businessId);
        domain.setDomain(normalized);
        // Pending until provider verify (or ops activation). Host resolve ignores inactive.
        domain.setActive(false);
        domain.setStatus(DomainStatus.PENDING);
        domain.setSource(DomainSource.MANUAL_CONNECT);
        domain.setZoneSource(DomainZoneSource.EXTERNAL);

        boolean hasExistingDomain = !domainMappingRepository
            .findByBusinessIdAndDeletedAtIsNull(businessId)
            .isEmpty();
        // Keep platform subdomain as default primary when present.
        domain.setPrimary(!hasExistingDomain);

        applyStorefrontAttach(domain);
        DomainMapping saved = domainMappingRepository.save(domain);
        return toResponse(saved);
    }

    @Transactional
    public DomainResponse verifyDomain(String businessId, String domainId) {
        DomainMapping domain = requireOwnedDomain(businessId, domainId);
        if (domain.getSource() == DomainSource.PLATFORM_SUBDOMAIN) {
            return toResponse(domain);
        }
        AdvanceResult advanced = advanceStorefrontDomain(domain);
        DomainMapping saved = domainMappingRepository.save(domain);
        if (advanced == AdvanceResult.PROVIDER_UNAVAILABLE) {
            throw new ResponseStatusException(
                HttpStatus.SERVICE_UNAVAILABLE,
                "Domain verification requires " + storefrontDomainProvider.id() + " configuration"
            );
        }
        if (advanced == AdvanceResult.PROVIDER_FAILED) {
            throw new ResponseStatusException(
                HttpStatus.BAD_GATEWAY,
                "Domain verification failed: " + domain.getLastError()
            );
        }
        return toResponse(saved);
    }

    /**
     * DNS check → Coolify/Vercel attach for a pending/failed custom domain.
     * Used by Check connection and by {@link DomainDnsAttachScheduler}.
     */
    @Transactional
    public AdvanceResult advanceStorefrontDomain(DomainMapping domain) {
        if (domain.getSource() == DomainSource.PLATFORM_SUBDOMAIN) {
            return AdvanceResult.SKIPPED;
        }
        domain.setLastError(null);
        writeDnsInstructions(
                domain,
                storefrontDomainProvider.recommendedDnsInstructions(domain.getDomain()));

        if (!storefrontDomainProvider.configured()) {
            domain.setStatus(DomainStatus.PENDING);
            domain.setActive(false);
            domain.setLastError(storefrontDomainProvider.id() + "_not_configured");
            return AdvanceResult.PROVIDER_UNAVAILABLE;
        }

        var result = storefrontDomainProvider.check(domain.getDomain());
        if (result.skipped()) {
            domain.setStatus(DomainStatus.PENDING);
            domain.setActive(false);
            domain.setLastError(result.error());
            return AdvanceResult.PROVIDER_UNAVAILABLE;
        }
        if (result.outcome() == StorefrontDomainProvider.Outcome.FAILED || !result.ok()) {
            domain.setStatus(DomainStatus.FAILED);
            domain.setActive(false);
            domain.setLastError(result.error());
            writeDnsInstructions(domain, result.dnsInstructions());
            return AdvanceResult.PROVIDER_FAILED;
        }

        writeDnsInstructions(domain, result.dnsInstructions());
        if (result.outcome() == StorefrontDomainProvider.Outcome.VERIFIED || result.verified()) {
            activateVerified(domain);
            return AdvanceResult.ACTIVATED;
        }
        if (result.outcome() == StorefrontDomainProvider.Outcome.AWAITING_CERTIFICATE) {
            domain.setStatus(DomainStatus.VERIFYING);
            domain.setActive(false);
            domain.setLastError(null);
            return AdvanceResult.VERIFYING;
        }
        // NOT_READY — DNS not pointing here yet (or Coolify API not ready).
        domain.setStatus(DomainStatus.PENDING);
        domain.setActive(false);
        if (result.error() != null && !result.error().isBlank()) {
            domain.setLastError(result.error());
        }
        return AdvanceResult.WAITING_DNS;
    }

    public enum AdvanceResult {
        SKIPPED,
        WAITING_DNS,
        VERIFYING,
        ACTIVATED,
        PROVIDER_UNAVAILABLE,
        PROVIDER_FAILED
    }

    @Transactional
    public void deleteDomain(String businessId, String domainId) {
        DomainMapping domain = requireOwnedDomain(businessId, domainId);
        if (domain.isPrimary()) {
            throw new ResponseStatusException(
                HttpStatus.CONFLICT,
                "Cannot delete the primary domain. Promote another domain first."
            );
        }
        if (domain.getSource() != DomainSource.PLATFORM_SUBDOMAIN
                && storefrontDomainProvider.configured()) {
            storefrontDomainProvider.detach(domain.getDomain());
        }
        // Vacate UNIQUE(domain) so the hostname can be reclaimed.
        domain.setDomain(vacateHostname(domain.getDomain(), domain.getId()));
        domain.setActive(false);
        domain.setStatus(DomainStatus.FAILED);
        domain.setDeletedAt(Instant.now());
        domainMappingRepository.save(domain);
    }

    @Transactional
    public DomainResponse setPrimaryDomain(String businessId, String domainId) {
        DomainMapping toPromote = requireOwnedDomain(businessId, domainId);
        if (!toPromote.isActive() || toPromote.getStatus() != DomainStatus.ACTIVE) {
            throw new ResponseStatusException(
                HttpStatus.CONFLICT,
                "Only verified active domains can be primary"
            );
        }

        Instant now = Instant.now();
        domainMappingRepository.markDemotedPlatformPrimaryAsRedirect(
            businessId,
            toPromote.getId(),
            now
        );
        domainMappingRepository.clearPrimaryForBusinessExcept(
            businessId,
            toPromote.getId(),
            now
        );
        if (!toPromote.isPrimary() || toPromote.isRedirectToPrimary()) {
            toPromote.setPrimary(true);
            toPromote.setRedirectToPrimary(false);
            toPromote = domainMappingRepository.save(toPromote);
        }
        return toResponse(toPromote);
    }

    /**
     * Turns a live, non-primary address into a redirect to the main one, or
     * leaves it serving the shop on its own host.
     */
    @Transactional
    public DomainResponse setRedirectToPrimary(String businessId, String domainId, boolean enabled) {
        DomainMapping domain = requireOwnedDomain(businessId, domainId);
        if (domain.getDeletedAt() != null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Domain not found");
        }
        if (domain.isPrimary()) {
            throw new ResponseStatusException(
                HttpStatus.CONFLICT,
                "The main address is where visitors arrive. Turn this on for an older address."
            );
        }
        if (!domain.isActive() || domain.getStatus() != DomainStatus.ACTIVE) {
            throw new ResponseStatusException(
                HttpStatus.CONFLICT,
                "That address is not live yet."
            );
        }
        domain.setRedirectToPrimary(enabled);
        return toResponse(domainMappingRepository.save(domain));
    }

    @Transactional(readOnly = true)
    public BusinessResponse getBusinessForTenant(String tenantBusinessId) {
        Business business = businessRepository
            .findByIdAndDeletedAtIsNull(tenantBusinessId)
            .orElseThrow(() ->
                new ResponseStatusException(
                    HttpStatus.NOT_FOUND,
                    "Business not found"
                )
            );
        return toResponse(business);
    }

    @Transactional
    public BusinessResponse updateBusinessForTenant(
        String tenantBusinessId,
        UpdateBusinessRequest request
    ) {
        return updateBusinessInternal(tenantBusinessId, request, true, null);
    }

    /** Tenant self-serve update that records who flipped cashier capabilities. */
    @Transactional
    public BusinessResponse updateBusinessForTenant(
        String tenantBusinessId,
        UpdateBusinessRequest request,
        String actorUserId
    ) {
        return updateBusinessInternal(tenantBusinessId, request, true, actorUserId);
    }

    private BusinessResponse updateBusinessInternal(
        String businessId,
        UpdateBusinessRequest request,
        boolean tenantSelfServe
    ) {
        return updateBusinessInternal(businessId, request, tenantSelfServe, null);
    }

    private BusinessResponse updateBusinessInternal(
        String businessId,
        UpdateBusinessRequest request,
        boolean tenantSelfServe,
        String actorUserId
    ) {
        Business business = businessRepository
            .findByIdAndDeletedAtIsNull(businessId)
            .orElseThrow(() ->
                new ResponseStatusException(
                    HttpStatus.NOT_FOUND,
                    "Business not found"
                )
            );

        if (tenantSelfServe && hasRegionFields(request)) {
            assertTenantRegionEditable(business);
        }

        if (request.name() != null && !request.name().isBlank()) {
            business.setName(request.name().trim());
        }
        if (
            request.subscriptionTier() != null &&
            !request.subscriptionTier().isBlank()
        ) {
            business.setSubscriptionTier(
                request.subscriptionTier().trim().toLowerCase(Locale.ROOT)
            );
        }
        if (request.active() != null && !tenantSelfServe) {
            if (request.active() && business.getBlockedAt() != null) {
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT,
                        "This tenant is permanently blocked and cannot be reactivated");
            }
            boolean nextActive = request.active();
            boolean deactivated = business.isActive() && !nextActive;
            business.setActive(nextActive);
            business.syncAccessGate();
            if (deactivated) {
                userSessionRepository.revokeAllActiveForBusiness(
                        business.getId(),
                        Instant.now()
                );
            }
        }
        if (request.storefront() != null) {
            String merged = storefrontSettingsService.mergeAndValidate(
                business.getId(),
                business.getSettings(),
                request.storefront()
            );
            business.setSettings(merged);
            if (request.storefront().enabled() != null) {
                var progress = setupProgressInvalidate.getIfAvailable();
                if (progress != null) {
                    progress.invalidate(businessId);
                }
            }
        }
        if (request.inventory() != null) {
            business.setSettings(
                businessInventorySettingsService.merge(
                    business.getSettings(),
                    request.inventory()
                )
            );
        }
        if (request.profile() != null) {
            business.setSettings(
                businessProfileSettingsService.merge(
                    business.getSettings(),
                    request.profile()
                )
            );
        }
        if (request.featureFlags() != null) {
            String beforeFlags = business.getSettings();
            boolean openingSignAllowed = openingLoaderEntitlement == null
                    || openingLoaderEntitlement.allowed(business);
            business.setSettings(
                storefrontSettingsService.mergeFeatureFlags(
                    beforeFlags,
                    request.featureFlags(),
                    openingSignAllowed
                )
            );
            cashierCapabilityAuditService.publishChanges(
                business.getId(),
                actorUserId,
                beforeFlags,
                business.getSettings()
            );
            // Shifts switched back on: the hidden shifts the system ran while they were off
            // are closed so cashiers meet a clean "open a shift" prompt.
            if (shiftsTurnedOff(beforeFlags) && !shiftsTurnedOff(business.getSettings())) {
                ShiftService shifts = shiftService.getIfAvailable();
                if (shifts != null) {
                    shifts.closeAutoManagedShifts(business.getId(), actorUserId);
                }
            }
        }
        if (request.hubAlerts() != null) {
            business.setSettings(
                businessHubAlertsSettingsService.merge(
                    business.getSettings(),
                    request.hubAlerts()
                )
            );
        }
        if (request.metaCapi() != null) {
            business.setSettings(
                metaCapiSettingsService.merge(
                    business.getSettings(),
                    request.metaCapi()
                )
            );
        }
        if (request.globalCatalogCode() != null) {
            business.setSettings(
                globalCatalogResolver.mergeOverrideCode(
                    business.getSettings(),
                    request.globalCatalogCode()
                )
            );
        }
        if (request.nextReceiptNo() != null) {
            long minAllowed = saleRepository
                .findLatestReceiptNo(business.getId())
                .map(n -> n + 1)
                .orElse(1L);
            if (request.nextReceiptNo() < minAllowed) {
                throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Next receipt number must be at least " + minAllowed
                );
            }
            business.setSettings(
                posReceiptSequenceSettingsService.merge(
                    business.getSettings(),
                    request.nextReceiptNo()
                )
            );
        }
        applyRegionPatch(business, request, tenantSelfServe);

        return toResponse(businessRepository.save(business));
    }

    @Transactional
    public BusinessResponse uploadBrandingLogo(
        String tenantBusinessId,
        byte[] fileBytes,
        String originalFilename
    ) {
        Business business = requireTenantBusiness(tenantBusinessId);
        String previousPublicId =
            storefrontSettingsService.readBrandingLogoPublicId(
                business.getSettings()
            );
        String folder = "ub/" + tenantBusinessId + "/branding/logo";
        CloudinaryUploadResult uploaded =
            cloudinaryImageService.uploadImageToFolder(
                fileBytes,
                originalFilename,
                folder,
                true
            );
        business.setSettings(
            storefrontSettingsService.mergeBrandingLogo(
                business.getSettings(),
                uploaded.secureUrl(),
                uploaded.publicId()
            )
        );
        BusinessResponse out = toResponse(businessRepository.save(business));
        if (
            previousPublicId != null &&
            !previousPublicId.equals(uploaded.publicId())
        ) {
            cloudinaryImageService.destroyImage(previousPublicId);
        }
        return out;
    }

    @Transactional
    public BusinessResponse clearBrandingLogo(String tenantBusinessId) {
        Business business = requireTenantBusiness(tenantBusinessId);
        String previousPublicId =
            storefrontSettingsService.readBrandingLogoPublicId(
                business.getSettings()
            );
        business.setSettings(
            storefrontSettingsService.mergeBrandingLogo(
                business.getSettings(),
                null,
                null
            )
        );
        BusinessResponse out = toResponse(businessRepository.save(business));
        if (previousPublicId != null) {
            cloudinaryImageService.destroyImage(previousPublicId);
        }
        return out;
    }

    @Transactional
    public BusinessResponse uploadBrandingFavicon(
        String tenantBusinessId,
        byte[] fileBytes,
        String originalFilename
    ) {
        Business business = requireTenantBusiness(tenantBusinessId);
        String previousPublicId =
            storefrontSettingsService.readBrandingFaviconPublicId(
                business.getSettings()
            );
        String folder = "ub/" + tenantBusinessId + "/branding/favicon";
        CloudinaryUploadResult uploaded =
            cloudinaryImageService.uploadImageToFolder(
                fileBytes,
                originalFilename,
                folder,
                false
            );
        business.setSettings(
            storefrontSettingsService.mergeBrandingFavicon(
                business.getSettings(),
                uploaded.secureUrl(),
                uploaded.publicId()
            )
        );
        BusinessResponse out = toResponse(businessRepository.save(business));
        if (
            previousPublicId != null &&
            !previousPublicId.equals(uploaded.publicId())
        ) {
            cloudinaryImageService.destroyImage(previousPublicId);
        }
        return out;
    }

    @Transactional
    public BusinessResponse clearBrandingFavicon(String tenantBusinessId) {
        Business business = requireTenantBusiness(tenantBusinessId);
        String previousPublicId =
            storefrontSettingsService.readBrandingFaviconPublicId(
                business.getSettings()
            );
        business.setSettings(
            storefrontSettingsService.mergeBrandingFavicon(
                business.getSettings(),
                null,
                null
            )
        );
        BusinessResponse out = toResponse(businessRepository.save(business));
        if (previousPublicId != null) {
            cloudinaryImageService.destroyImage(previousPublicId);
        }
        return out;
    }

    @Transactional
    public BusinessResponse uploadBrandingAppIcon(
        String tenantBusinessId,
        byte[] fileBytes,
        String originalFilename
    ) {
        Business business = requireTenantBusiness(tenantBusinessId);
        String previousPublicId =
            storefrontSettingsService.readBrandingAppIconPublicId(
                business.getSettings()
            );
        String folder = "ub/" + tenantBusinessId + "/branding/app-icon";
        CloudinaryUploadResult uploaded =
            cloudinaryImageService.uploadImageToFolder(
                fileBytes,
                originalFilename,
                folder,
                false
            );
        business.setSettings(
            storefrontSettingsService.mergeBrandingAppIcon(
                business.getSettings(),
                uploaded.secureUrl(),
                uploaded.publicId()
            )
        );
        BusinessResponse out = toResponse(businessRepository.save(business));
        if (
            previousPublicId != null &&
            !previousPublicId.equals(uploaded.publicId())
        ) {
            cloudinaryImageService.destroyImage(previousPublicId);
        }
        return out;
    }

    @Transactional
    public BusinessResponse clearBrandingAppIcon(String tenantBusinessId) {
        Business business = requireTenantBusiness(tenantBusinessId);
        String previousPublicId =
            storefrontSettingsService.readBrandingAppIconPublicId(
                business.getSettings()
            );
        business.setSettings(
            storefrontSettingsService.mergeBrandingAppIcon(
                business.getSettings(),
                null,
                null
            )
        );
        BusinessResponse out = toResponse(businessRepository.save(business));
        if (previousPublicId != null) {
            cloudinaryImageService.destroyImage(previousPublicId);
        }
        return out;
    }

    @Transactional
    public BusinessResponse uploadBrandingOgImage(
        String tenantBusinessId,
        byte[] fileBytes,
        String originalFilename
    ) {
        Business business = requireTenantBusiness(tenantBusinessId);
        String previousPublicId =
            storefrontSettingsService.readBrandingOgImagePublicId(
                business.getSettings()
            );
        String folder = "ub/" + tenantBusinessId + "/branding/og-image";
        CloudinaryUploadResult uploaded =
            cloudinaryImageService.uploadImageToFolder(
                fileBytes,
                originalFilename,
                folder,
                false
            );
        business.setSettings(
            storefrontSettingsService.mergeBrandingOgImage(
                business.getSettings(),
                uploaded.secureUrl(),
                uploaded.publicId()
            )
        );
        BusinessResponse out = toResponse(businessRepository.save(business));
        if (
            previousPublicId != null &&
            !previousPublicId.equals(uploaded.publicId())
        ) {
            cloudinaryImageService.destroyImage(previousPublicId);
        }
        return out;
    }

    @Transactional
    public BusinessResponse clearBrandingOgImage(String tenantBusinessId) {
        Business business = requireTenantBusiness(tenantBusinessId);
        String previousPublicId =
            storefrontSettingsService.readBrandingOgImagePublicId(
                business.getSettings()
            );
        business.setSettings(
            storefrontSettingsService.mergeBrandingOgImage(
                business.getSettings(),
                null,
                null
            )
        );
        BusinessResponse out = toResponse(businessRepository.save(business));
        if (previousPublicId != null) {
            cloudinaryImageService.destroyImage(previousPublicId);
        }
        return out;
    }

    @Transactional
    public BusinessResponse addBrandingBanner(
        String tenantBusinessId,
        String url,
        String publicId
    ) {
        Business business = requireTenantBusiness(tenantBusinessId);
        business.setSettings(
            storefrontSettingsService.mergeBrandingBannerAdd(
                business.getSettings(),
                url,
                publicId
            )
        );
        return toResponse(businessRepository.save(business));
    }

    @Transactional
    public BusinessResponse deleteBrandingBanner(
        String tenantBusinessId,
        int index
    ) {
        Business business = requireTenantBusiness(tenantBusinessId);
        List<String> publicIds =
            storefrontSettingsService.readBrandingBannerPublicIds(
                business.getSettings()
            );
        if (index >= 0 && index < publicIds.size()) {
            String publicId = publicIds.get(index);
            if (publicId != null && !publicId.isBlank()) {
                cloudinaryImageService.destroyImage(publicId);
            }
        }
        business.setSettings(
            storefrontSettingsService.mergeBrandingBannerRemove(
                business.getSettings(),
                index
            )
        );
        return toResponse(businessRepository.save(business));
    }

    @Transactional
    public BusinessResponse reorderBrandingBanners(
        String tenantBusinessId,
        List<String> orderedUrls
    ) {
        Business business = requireTenantBusiness(tenantBusinessId);
        business.setSettings(
            storefrontSettingsService.mergeBrandingBannersReorder(
                business.getSettings(),
                orderedUrls
            )
        );
        return toResponse(businessRepository.save(business));
    }

    private Business requireTenantBusiness(String tenantBusinessId) {
        return businessRepository
            .findByIdAndDeletedAtIsNull(tenantBusinessId)
            .orElseThrow(() ->
                new ResponseStatusException(
                    HttpStatus.NOT_FOUND,
                    "Business not found"
                )
            );
    }

    @Transactional(readOnly = true)
    public Page<BranchResponse> listBranches(
        String businessId,
        Pageable pageable
    ) {
        requireBusiness(businessId);
        return branchRepository
            .findByBusinessIdAndDeletedAtIsNull(businessId, pageable)
            .map(this::toBranchResponse);
    }

    @Transactional
    public BranchResponse createBranch(
        String businessId,
        CreateBranchRequest request,
        String actorRoleId
    ) {
        requireBusiness(businessId);
        String name = request.name().trim();
        if (
            branchRepository.existsByBusinessIdAndNameAndDeletedAtIsNull(
                businessId,
                name
            )
        ) {
            throw new ResponseStatusException(
                HttpStatus.CONFLICT,
                "Branch name already exists for this business"
            );
        }
        Branch branch = new Branch();
        branch.setBusinessId(businessId);
        branch.setName(name);
        branch.setAddress(blankToNull(request.address()));
        if (request.receipt() != null) {
            guardClerkCounter(actorRoleId, request.receipt());
            branch.setReceiptSettings(mergeClerkReceipt(null, request.receipt()));
        }
        branch.setActive(true);
        return toBranchResponse(branchRepository.save(branch));
    }

    @Transactional
    public BranchResponse patchBranch(
        String businessId,
        String branchId,
        PatchBranchRequest request,
        String actorRoleId
    ) {
        Branch branch = branchRepository
            .findByIdAndBusinessIdAndDeletedAtIsNull(branchId, businessId)
            .orElseThrow(() ->
                new ResponseStatusException(
                    HttpStatus.NOT_FOUND,
                    "Branch not found"
                )
            );
        if (request.name() != null && !request.name().isBlank()) {
            String nextName = request.name().trim();
            if (
                !nextName.equals(branch.getName()) &&
                branchRepository.existsByBusinessIdAndNameAndDeletedAtIsNull(
                    businessId,
                    nextName
                )
            ) {
                throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Branch name already exists for this business"
                );
            }
            branch.setName(nextName);
        }
        if (request.address() != null) {
            branch.setAddress(blankToNull(request.address()));
        }
        if (request.active() != null) {
            branch.setActive(request.active());
        }
        if (request.receipt() != null) {
            guardClerkCounter(actorRoleId, request.receipt());
            branch.setReceiptSettings(
                    mergeClerkReceipt(branch.getReceiptSettings(), request.receipt())
            );
        }
        return toBranchResponse(branchRepository.save(branch));
    }

    /** Selling, forwarding, the till, and the print switch are owner and admin only. */
    public void assertMayChangeClerkCounter(String actorRoleId) {
        String key = "";
        if (actorRoleId != null && !actorRoleId.isBlank()) {
            Role role = roleRepository.findByIdAndDeletedAtIsNull(actorRoleId).orElse(null);
            if (role != null && role.getRoleKey() != null) {
                key = role.getRoleKey().trim();
            }
        }
        if (!"owner".equalsIgnoreCase(key) && !"admin".equalsIgnoreCase(key)) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "Only an owner or an admin can change how the clerk counter sells, forwards, and prints."
            );
        }
    }

    private void guardClerkCounter(String actorRoleId, BranchReceiptSettingsPatch receipt) {
        if (receipt == null || !receipt.touchesClerkCounter()) {
            return;
        }
        assertMayChangeClerkCounter(actorRoleId);
    }

    private String mergeClerkReceipt(String current, BranchReceiptSettingsPatch patch) {
        String merged = branchReceiptSettingsService.merge(current, patch);
        var read = branchReceiptSettingsService.read(merged);
        if (!read.clerkSellEnabled() && !read.clerkForwardEnabled()) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "The clerk counter needs selling or forwarding."
            );
        }
        return merged;
    }

    private void requireBusiness(String businessId) {
        if (
            businessRepository.findByIdAndDeletedAtIsNull(businessId).isEmpty()
        ) {
            throw new ResponseStatusException(
                HttpStatus.NOT_FOUND,
                "Business not found"
            );
        }
    }

    /** Super-admin / platform lookup by id (includes slug + primary domain). */
    @Transactional(readOnly = true)
    public BusinessResponse getBusiness(String businessId) {
        return businessRepository
            .findByIdAndDeletedAtIsNull(businessId)
            .map(this::toResponse)
            .orElseThrow(() ->
                new ResponseStatusException(HttpStatus.NOT_FOUND, "Business not found")
            );
    }

    private static String blankToNull(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.trim();
    }

    private BranchResponse toBranchResponse(Branch branch) {
        return new BranchResponse(
            branch.getId(),
            branch.getBusinessId(),
            branch.getName(),
            branch.getAddress(),
            branchReceiptSettingsService.read(branch.getReceiptSettings()),
            branch.isActive(),
            branch.getCreatedAt(),
            branch.getUpdatedAt()
        );
    }

    private BusinessResponse toResponse(Business business) {
        return toResponse(business, null);
    }

    private BusinessResponse toResponse(Business business, OwnerContact ownerHint) {
        StorefrontSettingsResponse storefront =
            storefrontSettingsService.readFromSettingsJson(
                business.getSettings()
            );
        InventorySettingsResponse inventory =
            businessInventorySettingsService.readFromSettingsJson(
                business.getSettings()
            );
        var hubAlerts =
            businessHubAlertsSettingsService.readFromSettingsJson(
                business.getSettings()
            );
        MetaCapiSettingsResponse metaCapi =
            metaCapiSettingsService.readFromSettingsJson(
                business.getSettings()
            );
        ProfileSettingsResponse profile =
            businessProfileSettingsService.readFromSettingsJson(
                business.getSettings()
            );
        OnboardingSettingsResponse onboarding =
            businessOnboardingSettingsService.readFromSettingsJson(
                business.getSettings()
            );
        var bundle = storefrontSettingsService.readTenantConfig(
            business.getSettings(),
            business.getName()
        );
        String primaryDomain = domainMappingRepository
            .findByBusinessIdAndDeletedAtIsNull(business.getId())
            .stream()
            .filter(d -> d.isPrimary() && d.isActive())
            .map(DomainMapping::getDomain)
            .findFirst()
            .orElse(null);
        OwnerContact owner = ownerHint != null
            ? ownerHint
            : ownersByBusinessId(List.of(business.getId())).get(business.getId());
        return new BusinessResponse(
            business.getId(),
            business.getName(),
            business.getSlug(),
            business.getCurrency(),
            business.getCountryCode(),
            business.getTimezone(),
            business.isActive(),
            business.getSubscriptionTier(),
            business.getCreatedAt(),
            business.getUpdatedAt(),
            storefront,
            inventory,
            profile,
            onboarding,
            bundle.branding(),
            openingLoaderEntitlement == null
                    ? bundle.featureFlags()
                    : openingLoaderEntitlement.visibleFlags(business, bundle.featureFlags()),
            storefrontSettingsService.readCashierDrawoutAccess(business.getSettings()),
            hubAlerts,
            metaCapi,
            primaryDomain,
            globalCatalogResolver.readOverrideCode(business.getSettings()),
            saleRepository.findLatestReceiptNo(business.getId()).orElse(null),
            posReceiptSequenceSettingsService.readNextReceiptNo(business.getSettings()),
            resolveOwnerPhone(owner, onboarding),
            owner == null ? null : blankToNull(owner.name()),
            owner == null ? null : blankToNull(owner.email()),
            business.getTenantStatus() == null ? "ACTIVE" : business.getTenantStatus().name(),
            business.getSubscriptionBillingStatus() == null
                ? "ACTIVE"
                : business.getSubscriptionBillingStatus().name(),
            business.getBlockedAt()
        );
    }

    /**
     * Prefer the linked owner account phone; fall back to the onboarding answer
     * when the user row has not been updated yet.
     */
    private String resolveOwnerPhone(
            OwnerContact owner,
            OnboardingSettingsResponse onboarding
    ) {
        if (owner != null) {
            String fromUser = blankToNull(owner.phone());
            if (fromUser != null) {
                return fromUser;
            }
        }
        if (onboarding != null && onboarding.answers() != null) {
            return blankToNull(onboarding.answers().ownerPhone());
        }
        return null;
    }

    /** Oldest owner per business (name / email / phone). */
    private Map<String, OwnerContact> ownersByBusinessId(List<String> businessIds) {
        Map<String, OwnerContact> out = new HashMap<>();
        if (businessIds == null || businessIds.isEmpty()) {
            return out;
        }
        for (User owner : userRepository.findOwnersByBusinessIdIn(businessIds)) {
            out.putIfAbsent(
                    owner.getBusinessId(),
                    new OwnerContact(owner.getName(), owner.getEmail(), owner.getPhone())
            );
        }
        return out;
    }

    private record OwnerContact(String name, String email, String phone) {}

    private DomainResponse toResponse(DomainMapping domain) {
        return new DomainResponse(
            domain.getId(),
            domain.getBusinessId(),
            domain.getDomain(),
            domain.isPrimary(),
            domain.isRedirectToPrimary(),
            domain.isActive(),
            domain.getStatus() == null ? null : domain.getStatus().name().toLowerCase(Locale.ROOT),
            domain.getSource() == null ? null : domain.getSource().name().toLowerCase(Locale.ROOT),
            domain.getZoneSource() == null ? null : domain.getZoneSource().name().toLowerCase(Locale.ROOT),
            domain.getVerifiedAt(),
            readDnsInstructions(domain),
            domain.getLastError()
        );
    }

    private DomainMapping newPlatformSubdomain(String businessId, String hostname) {
        DomainMapping domain = new DomainMapping();
        domain.setBusinessId(businessId);
        domain.setDomain(hostname);
        domain.setPrimary(true);
        domain.setActive(true);
        domain.setStatus(DomainStatus.ACTIVE);
        domain.setSource(DomainSource.PLATFORM_SUBDOMAIN);
        domain.setZoneSource(null);
        domain.setVerifiedAt(Instant.now());
        return domain;
    }

    private DomainMapping requireOwnedDomain(String businessId, String domainId) {
        DomainMapping domain = domainMappingRepository
            .findById(domainId)
            .orElseThrow(() ->
                new ResponseStatusException(
                    HttpStatus.NOT_FOUND,
                    "Domain not found"
                )
            );
        if (
            !domain.getBusinessId().equals(businessId) ||
            domain.getDeletedAt() != null
        ) {
            throw new ResponseStatusException(
                HttpStatus.NOT_FOUND,
                "Domain not found"
            );
        }
        return domain;
    }

    private void applyStorefrontAttach(DomainMapping domain) {
        Map<String, Object> fallback = storefrontDomainProvider.recommendedDnsInstructions(domain.getDomain());
        if (!storefrontDomainProvider.configured()) {
            writeDnsInstructions(domain, fallback);
            return;
        }
        var result = storefrontDomainProvider.connect(domain.getDomain());
        if (result.skipped()) {
            writeDnsInstructions(domain, fallback);
            return;
        }
        if (result.outcome() == StorefrontDomainProvider.Outcome.FAILED || !result.ok()) {
            domain.setStatus(DomainStatus.FAILED);
            domain.setLastError(result.error());
            writeDnsInstructions(
                    domain,
                    result.dnsInstructions() == null || result.dnsInstructions().isEmpty()
                            ? fallback
                            : result.dnsInstructions());
            return;
        }
        writeDnsInstructions(
            domain,
            result.dnsInstructions() == null || result.dnsInstructions().isEmpty()
                ? fallback
                : result.dnsInstructions()
        );
        if (result.outcome() == StorefrontDomainProvider.Outcome.VERIFIED || result.verified()) {
            activateVerified(domain);
        } else if (result.outcome() == StorefrontDomainProvider.Outcome.AWAITING_CERTIFICATE) {
            domain.setStatus(DomainStatus.VERIFYING);
            domain.setActive(false);
        }
    }

    private void activateVerified(DomainMapping domain) {
        domain.setActive(true);
        domain.setStatus(DomainStatus.ACTIVE);
        domain.setVerifiedAt(Instant.now());
        domain.setLastError(null);
    }

    private void writeDnsInstructions(DomainMapping domain, Map<String, Object> instructions) {
        if (instructions == null || instructions.isEmpty()) {
            domain.setDnsInstructionJson(null);
            return;
        }
        try {
            domain.setDnsInstructionJson(objectMapper.writeValueAsString(instructions));
        } catch (Exception ex) {
            domain.setDnsInstructionJson(null);
        }
    }

    private Map<String, Object> readDnsInstructions(DomainMapping domain) {
        String raw = domain.getDnsInstructionJson();
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(raw, new TypeReference<Map<String, Object>>() {});
        } catch (Exception ex) {
            return null;
        }
    }

    /** Soft-delete vacate so UNIQUE(domain) can be reclaimed (mirrors archived business slugs). */
    static String vacateHostname(String hostname, String id) {
        String base = hostname == null ? "domain" : hostname.trim().toLowerCase(Locale.ROOT);
        String suffix = "-" + id;
        int max = 255;
        if (base.length() + suffix.length() <= max) {
            return base + suffix;
        }
        int keep = Math.max(1, max - suffix.length());
        return base.substring(0, keep) + suffix;
    }

    // ── Super-admin: business users ────────────────────────────────────

    @Transactional(readOnly = true)
    public List<SaBusinessUserResponse> getBusinessUsers(String businessId) {
        requireBusiness(businessId);

        // Load all users for the business
        Page<User> userPage = userRepository.pageByBusiness(businessId, Pageable.unpaged());
        List<User> users = userPage.getContent();

        Map<String, Role> roleById = rolesById(businessId);
        Map<String, String> branchNameById = branchNameById(businessId);
        return users.stream()
                .map(u -> toSaBusinessUser(u, roleById, branchNameById))
                .toList();
    }

    /**
     * Super-admin override for a tenant user's lifecycle status
     * (active → suspended → locked, and back).
     *
     * <p>{@code invited → active} is refused: email verification is not a
     * console toggle. Use {@code POST .../users/{id}/resend-verification}.
     *
     * <p>Moving an active user out of {@code active} revokes their sessions and
     * refuses to deactivate the last active owner, mirroring the tenant-side
     * deactivation guards in {@code IdentityService}.
     */
    @Transactional
    public SaBusinessUserResponse updateBusinessUserStatus(
            String businessId, String userId, String statusWire) {
        requireBusiness(businessId);
        User user = userRepository.findByIdAndBusinessIdAndDeletedAtIsNull(userId, businessId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "User not found"));

        UserStatus current = user.statusAsEnum();
        UserStatus next = parseUserStatus(statusWire, current);
        if (next != current) {
            if (current == UserStatus.INVITED && next == UserStatus.ACTIVE) {
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT,
                        "Email verification can't be skipped. Resend the inbox link — they have to tap it.");
            }
            if (occupiesStaffSeat(next) && !occupiesStaffSeat(current)) {
                assertStaffSeatAvailable(businessId, user.getRoleId());
            }
            if (next != UserStatus.ACTIVE && current == UserStatus.ACTIVE) {
                if (hasOwnerRole(user.getRoleId())) {
                    guardLastActiveOwner(businessId);
                }
                userSessionRepository.revokeAllActiveForUser(user.getId(), Instant.now());
            }
            user.setStatus(next);
            user = userRepository.save(user);
        }

        return toSaBusinessUser(user, rolesById(businessId), branchNameById(businessId));
    }

    private SaBusinessUserResponse toSaBusinessUser(
            User user, Map<String, Role> roleById, Map<String, String> branchNameById) {
        Role role = roleById.get(user.getRoleId());
        return new SaBusinessUserResponse(
                user.getId(),
                user.getEmail(),
                user.getName(),
                user.getPhone(),
                user.getStatus(),
                role != null ? role.getRoleKey() : "unknown",
                role != null ? role.getName() : "Unknown",
                user.getBranchId() != null
                        ? branchNameById.getOrDefault(user.getBranchId(), "—")
                        : "—",
                user.getLastLoginAt(),
                user.getCreatedAt()
        );
    }

    private Map<String, Role> rolesById(String businessId) {
        return roleRepository.findVisibleForTenant(businessId).stream()
                .collect(Collectors.toMap(Role::getId, r -> r));
    }

    private Map<String, String> branchNameById(String businessId) {
        return branchRepository.findByBusinessIdAndDeletedAtIsNull(businessId, Pageable.unpaged())
                .getContent().stream()
                .collect(Collectors.toMap(Branch::getId, Branch::getName));
    }

    private UserStatus parseUserStatus(String wire, UserStatus fallback) {
        if (wire == null || wire.isBlank()) {
            return fallback;
        }
        try {
            return UserStatus.fromWire(wire);
        } catch (IllegalArgumentException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown user status: " + wire);
        }
    }

    private boolean hasOwnerRole(String roleId) {
        return roleRepository.findById(roleId)
                .map(r -> "owner".equals(r.getRoleKey()))
                .orElse(false);
    }

    private static boolean occupiesStaffSeat(UserStatus status) {
        return status == UserStatus.ACTIVE || status == UserStatus.INVITED;
    }

    private void assertStaffSeatAvailable(String businessId, String roleId) {
        Role role = roleRepository.findById(roleId).orElse(null);
        if (role != null
                && zelisline.ub.billing.application.SubscriptionPlanFit.BUYER_ROLE_KEY
                        .equalsIgnoreCase(role.getRoleKey())) {
            return;
        }
        var guard = planLimitGuard != null ? planLimitGuard.getIfAvailable() : null;
        if (guard != null) {
            guard.assertCanAddUser(businessId);
        }
    }

    private void guardLastActiveOwner(String businessId) {
        long owners = userRepository.countActiveByRoleKey(businessId, "owner");
        if (owners <= 1) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Cannot deactivate the last active owner of this tenant");
        }
    }

    // ── Super-admin: business stats ─────────────────────────────────────

    @Transactional(readOnly = true)
    public SaBusinessStatsResponse getBusinessStats(String businessId) {
        requireBusiness(businessId);

        long totalUsers = userRepository.countByBusinessIdAndDeletedAtIsNull(businessId);
        long activeUsers = userRepository.pageByBusinessFiltered(
                businessId, "active", null, null, Pageable.unpaged()
        ).getTotalElements();

        long totalProducts = itemRepository.countByBusinessIdAndDeletedAtIsNullAndActiveTrue(businessId);
        long webPublished = itemRepository.countByBusinessIdAndDeletedAtIsNullAndActiveTrueAndWebPublishedTrue(businessId);

        long totalBranches = branchRepository.findByBusinessIdAndDeletedAtIsNull(businessId, Pageable.unpaged())
                .getTotalElements();

        long openShifts = shiftRepository.findByBusinessIdFiltered(
                businessId, null, "open", Pageable.unpaged()
        ).getTotalElements();

        Instant now = Instant.now();
        Instant startOfToday = java.time.LocalDate.now(java.time.ZoneOffset.UTC)
                .atStartOfDay().toInstant(java.time.ZoneOffset.UTC);
        Instant since7d = now.minusSeconds(7L * 24 * 3600);
        Instant since30d = now.minusSeconds(30L * 24 * 3600);

        Object[] today = firstAgg(saleRepository.aggregateSalesBetween(businessId, startOfToday, now));
        Object[] week = firstAgg(saleRepository.aggregateSalesBetween(businessId, since7d, now));
        Object[] month = firstAgg(saleRepository.aggregateSalesBetween(businessId, since30d, now));
        Object[] all = firstAgg(saleRepository.aggregateSalesAllTime(businessId));

        BigDecimal unitsToday = nz(saleRepository.unitsSoldBetween(businessId, startOfToday, now));
        BigDecimal units30 = nz(saleRepository.unitsSoldBetween(businessId, since30d, now));
        BigDecimal unitsAll = nz(saleRepository.unitsSoldAllTime(businessId));

        Instant lastSaleAt = saleRepository.findLastSaleAt(businessId);
        Instant lastLoginAt = userRepository.findMaxLastLoginAt(businessId);

        Object[] sf30 = firstAgg(webOrderRepository.aggregatePaidBetween(businessId, since30d, now));
        Object[] sfAll = firstAgg(webOrderRepository.aggregatePaidAllTime(businessId));

        List<SaBusinessStatsResponse.PaymentMethodRow> methods = paymentGatewayConfigRepository
                .findByBusinessId(businessId)
                .stream()
                .map(cfg -> new SaBusinessStatsResponse.PaymentMethodRow(
                        cfg.getGatewayType() == null ? "" : cfg.getGatewayType().name(),
                        cfg.getLabel(),
                        cfg.getStatus() == null ? "" : cfg.getStatus().name(),
                        cfg.isDefault()
                ))
                .toList();

        var kiosk = kioskPayAccountRepository.findByBusinessId(businessId).orElse(null);
        boolean kioskActive = kiosk != null && kiosk.isActive();
        String kioskStatus = kiosk == null ? "OFF" : kiosk.getStatus();

        String onboarding = businessOnboardingSettingsService
                .readFromSettingsJson(businessRepository.findSettingsJsonById(businessId).orElse(null))
                .status();

        return new SaBusinessStatsResponse(
                totalUsers,
                activeUsers,
                totalProducts,
                webPublished,
                totalBranches,
                openShifts,
                new SaBusinessStatsResponse.SalesPulse(
                        toLong(today[0]),
                        toBd(today[1]),
                        unitsToday,
                        toLong(week[0]),
                        toBd(week[1]),
                        toLong(month[0]),
                        toBd(month[1]),
                        units30,
                        toLong(all[0]),
                        toBd(all[1]),
                        unitsAll
                ),
                new SaBusinessStatsResponse.StorefrontPulse(
                        toLong(sf30[0]),
                        toBd(sf30[1]),
                        toLong(sfAll[0]),
                        toBd(sfAll[1])
                ),
                methods,
                kioskActive,
                kioskStatus,
                onboarding,
                lastLoginAt == null ? null : lastLoginAt.toString(),
                lastSaleAt == null ? null : lastSaleAt.toString()
        );
    }

    private static Object[] firstAgg(List<Object[]> rows) {
        if (rows == null || rows.isEmpty() || rows.get(0) == null) {
            return new Object[] {0L, BigDecimal.ZERO};
        }
        Object first = rows.get(0);
        if (first instanceof Object[] arr) {
            return arr.length >= 2 ? arr : new Object[] {arr.length > 0 ? arr[0] : 0L, BigDecimal.ZERO};
        }
        return new Object[] {first, rows.size() > 1 ? rows.get(1) : BigDecimal.ZERO};
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }

    private static BigDecimal toBd(Object raw) {
        if (raw == null) {
            return BigDecimal.ZERO;
        }
        if (raw instanceof BigDecimal bd) {
            return bd;
        }
        if (raw instanceof Number n) {
            return BigDecimal.valueOf(n.doubleValue());
        }
        try {
            return new BigDecimal(raw.toString());
        } catch (NumberFormatException ex) {
            return BigDecimal.ZERO;
        }
    }

    private static long toLong(Object raw) {
        if (raw == null) {
            return 0L;
        }
        if (raw instanceof Number n) {
            return n.longValue();
        }
        try {
            return Long.parseLong(raw.toString());
        } catch (NumberFormatException ex) {
            return 0L;
        }
    }

    private String resolvePrimaryHostname(
        String explicitPrimary,
        String normalizedSlug
    ) {
        String trimmed = blankToNull(explicitPrimary);
        if (trimmed != null) {
            return trimmed;
        }
        String parent = blankToNull(slugDomainSuffix);
        if (parent == null) {
            return null;
        }
        parent = parent.trim().toLowerCase(Locale.ROOT);
        if (parent.isBlank()) {
            return null;
        }
        return normalizedSlug + "." + parent;
    }

    private String normalizeHostname(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "Domain is required"
            );
        }
        return raw.trim().toLowerCase(Locale.ROOT);
    }

    private String normalizeSlug(String slug) {
        if (slug == null || slug.isBlank()) {
            throw new ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "Slug is required"
            );
        }
        return slug.trim().toLowerCase(Locale.ROOT);
    }

    private String normalizeCode(String value, String fallback) {
        String source = fallback(value, fallback);
        return source.toUpperCase(Locale.ROOT);
    }

    private String fallback(String value, String fallback) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        return value.trim();
    }

    private static boolean hasRegionFields(UpdateBusinessRequest request) {
        return request.currency() != null
                || request.countryCode() != null
                || request.timezone() != null;
    }

    private void assertTenantRegionEditable(Business business) {
        String status = businessOnboardingSettingsService
                .readFromSettingsJson(business.getSettings())
                .status();
        if ("completed".equals(status) || "dismissed".equals(status)) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "Country, currency, and timezone are locked after onboarding is finished"
            );
        }
    }

    /**
     * @param tenantSelfServe when true, currency must match the country map (no free-pick).
     *                        When false (SA), free-pick is allowed; country still must be known
     *                        if provided, and changing country alone re-derives currency/tz
     *                        unless those fields are also supplied.
     */
    private void applyRegionPatch(
            Business business,
            UpdateBusinessRequest request,
            boolean tenantSelfServe
    ) {
        if (!hasRegionFields(request)) {
            return;
        }

        String previousCountry = business.getCountryCode();
        String previousCurrency = business.getCurrency();
        String previousTimezone = business.getTimezone();

        String nextCountry = request.countryCode() != null
                ? RegionDefaults.normalizeCountry(request.countryCode())
                : business.getCountryCode();
        if (request.countryCode() != null) {
            RegionProfile profile = regionDefaults.require(nextCountry);
            business.setCountryCode(profile.countryCode());
            if (request.currency() == null) {
                business.setCurrency(profile.currency());
            }
            if (request.timezone() == null) {
                business.setTimezone(profile.timezone());
            }
        }

        if (request.currency() != null) {
            String currency = request.currency().trim().toUpperCase(Locale.ROOT);
            if (tenantSelfServe && !regionDefaults.currencyMatchesCountry(nextCountry, currency)) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "Currency must match the country default for self-serve tenants"
                );
            }
            business.setCurrency(currency);
        }

        if (request.timezone() != null) {
            String timezone = request.timezone().trim();
            if (timezone.isBlank()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Timezone is required");
            }
            business.setTimezone(timezone);
        }

        boolean countryChanged = !java.util.Objects.equals(
                normalizeNullable(previousCountry),
                normalizeNullable(business.getCountryCode())
        );
        boolean currencyChanged = !java.util.Objects.equals(
                normalizeNullable(previousCurrency),
                normalizeNullable(business.getCurrency())
        );

        if (tenantSelfServe && countryChanged) {
            regionCatalogAuditService.countrySelected(
                    business.getId(),
                    business.getCountryCode(),
                    RegionCatalogAuditService.SOURCE_QUESTIONNAIRE
            );
        }

        if (!tenantSelfServe && (countryChanged || currencyChanged)) {
            boolean hasRisk = itemRepository.existsByBusinessIdAndDeletedAtIsNull(business.getId())
                    || saleRepository.existsByBusinessId(business.getId());
            if (hasRisk && !Boolean.TRUE.equals(request.acknowledgeRegionRisk())) {
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT,
                        "Changing country/currency re-labels existing amounts without converting. "
                                + "This business has products and/or sales. "
                                + "Confirm with acknowledgeRegionRisk=true."
                );
            }
            regionCatalogAuditService.regionChangedBySuperAdmin(
                    business.getId(),
                    currentActorId(),
                    Map.of(
                            "countryCode", nullToEmpty(previousCountry),
                            "currency", nullToEmpty(previousCurrency),
                            "timezone", nullToEmpty(previousTimezone)
                    ),
                    Map.of(
                            "countryCode", nullToEmpty(business.getCountryCode()),
                            "currency", nullToEmpty(business.getCurrency()),
                            "timezone", nullToEmpty(business.getTimezone())
                    ),
                    hasRisk
            );
        }
    }

    private static String normalizeNullable(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.trim().toUpperCase(Locale.ROOT);
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private static String currentActorId() {
        var authentication = org.springframework.security.core.context.SecurityContextHolder
                .getContext()
                .getAuthentication();
        if (authentication == null || !(authentication.getPrincipal() instanceof String id) || id.isBlank()) {
            return null;
        }
        return id;
    }
}
