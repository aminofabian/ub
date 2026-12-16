package zelisline.ub.tenancy.api;

import java.util.List;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import zelisline.ub.identity.api.dto.SaImpersonateRequest;
import zelisline.ub.identity.api.dto.SaImpersonateResponse;
import zelisline.ub.identity.api.dto.SaTenantDeviceResponse;
import zelisline.ub.identity.api.dto.SaTenantDeviceSummaryResponse;
import zelisline.ub.identity.application.AuthRegistrationService;
import zelisline.ub.identity.application.SaTenantDeviceService;
import zelisline.ub.identity.application.SuperAdminImpersonationService;
import zelisline.ub.onboarding.sequence.application.MerchantOnboardingSequenceService;
import zelisline.ub.tenancy.api.dto.BusinessResponse;
import zelisline.ub.tenancy.api.dto.CreateBusinessRequest;
import zelisline.ub.tenancy.api.dto.DomainResponse;
import zelisline.ub.tenancy.api.dto.SaBusinessStatsResponse;
import zelisline.ub.tenancy.api.dto.SaBusinessUserResponse;
import zelisline.ub.tenancy.api.dto.UpdateBusinessRequest;
import zelisline.ub.tenancy.api.dto.UpdateSaBusinessUserStatusRequest;
import zelisline.ub.tenancy.api.dto.AddDomainRequest;
import zelisline.ub.tenancy.application.BusinessDeletionService;
import zelisline.ub.tenancy.application.TenancyService;
import zelisline.ub.tenancy.application.TenantBlockService;
import zelisline.ub.till.api.dto.SaBusinessPrintersResponse;
import zelisline.ub.till.api.dto.SaPrinterSummaryResponse;
import zelisline.ub.till.application.SaPrinterOverviewService;
import zelisline.ub.till.application.TillPrinterStatusService;

@Validated
@RestController
@RequestMapping("/api/v1/super-admin/businesses")
@RequiredArgsConstructor
public class SuperAdminBusinessController {

    private final TenancyService tenancyService;
    private final TenantBlockService tenantBlockService;
    private final BusinessDeletionService businessDeletionService;
    private final SuperAdminImpersonationService superAdminImpersonationService;
    private final MerchantOnboardingSequenceService onboardingSequenceService;
    private final AuthRegistrationService authRegistrationService;
    private final SaTenantDeviceService tenantDeviceService;
    private final SaPrinterOverviewService printerOverviewService;

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public BusinessResponse createBusiness(@Valid @RequestBody CreateBusinessRequest request) {
        return tenancyService.createBusiness(request);
    }

    @GetMapping
    public Page<BusinessResponse> listBusinesses(Pageable pageable) {
        return tenancyService.listBusinesses(pageable);
    }

    @GetMapping("/{businessId}")
    public BusinessResponse getBusiness(@PathVariable String businessId) {
        return tenancyService.getBusiness(businessId);
    }

    @PatchMapping("/{businessId}")
    public BusinessResponse updateBusiness(
            @PathVariable String businessId,
            @Valid @RequestBody UpdateBusinessRequest request
    ) {
        return tenancyService.updateBusiness(businessId, request);
    }

    @DeleteMapping("/{businessId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteBusiness(@PathVariable String businessId) {
        businessDeletionService.deleteBusinessAndUsers(businessId);
    }

    /**
     * Permanently block this tenant and blacklist its shop name plus owner
     * emails and phones from signing up again. Repeating the call is safe.
     */
    @PostMapping("/{businessId}/block")
    public BusinessResponse blockBusiness(@PathVariable String businessId) {
        tenantBlockService.blockTenant(businessId, requireSuperAdminId());
        return tenancyService.getBusiness(businessId);
    }

    /**
     * Push welcome chat + teaching onboarding tips (chat, in-app, email) to this tenant now.
     */
    @PostMapping("/{businessId}/onboarding-sequence/send-all")
    public MerchantOnboardingSequenceService.ForceSendResult sendOnboardingSequence(
            @PathVariable String businessId
    ) {
        requireSuperAdminId();
        return onboardingSequenceService.forceSendAllToTenant(businessId);
    }

    // ── Impersonation ────────────────────────────────────────────────────

    @PostMapping("/{businessId}/impersonate")
    public SaImpersonateResponse impersonate(
            @PathVariable String businessId,
            @RequestBody(required = false) SaImpersonateRequest request,
            HttpServletRequest http
    ) {
        return superAdminImpersonationService.impersonate(
                businessId, requireSuperAdminId(), request, http);
    }

    // ── Users ────────────────────────────────────────────────────────────

    @GetMapping("/{businessId}/users")
    public List<SaBusinessUserResponse> listUsers(@PathVariable String businessId) {
        return tenancyService.getBusinessUsers(businessId);
    }

    @PatchMapping("/{businessId}/users/{userId}/status")
    public SaBusinessUserResponse updateUserStatus(
            @PathVariable String businessId,
            @PathVariable String userId,
            @Valid @RequestBody UpdateSaBusinessUserStatusRequest request
    ) {
        return tenancyService.updateBusinessUserStatus(businessId, userId, request.status());
    }

    /**
     * Re-sends the email-verification link. Does not mark the user verified.
     */
    @PostMapping("/{businessId}/users/{userId}/resend-verification")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void resendUserVerification(
            @PathVariable String businessId,
            @PathVariable String userId
    ) {
        requireSuperAdminId();
        authRegistrationService.resendVerificationAsSuperAdmin(businessId, userId);
    }

    // ── Devices ──────────────────────────────────────────────────────────

    /**
     * Kinds of device (phone, tablet, computer, mobile app, desktop app) each
     * tenant's users signed in from in the last {@code days} (default 30).
     * Tenants with no sign-in in the window are left out.
     */
    @GetMapping("/device-summary")
    public List<SaTenantDeviceSummaryResponse> deviceSummary(
            @RequestParam(required = false) Integer days
    ) {
        return tenantDeviceService.summary(SaTenantDeviceService.clampDays(days));
    }

    /** Each user's devices for one tenant in the last {@code days} (default 30), newest first. */
    @GetMapping("/{businessId}/devices")
    public List<SaTenantDeviceResponse> listDevices(
            @PathVariable String businessId,
            @RequestParam(required = false) Integer days
    ) {
        tenancyService.getBusiness(businessId);
        return tenantDeviceService.devicesFor(businessId, SaTenantDeviceService.clampDays(days));
    }

    // ── Receipt printers (ADR 0065) ──────────────────────────────────────

    /**
     * Per tenant: browser tills by their latest print outcome and Kiosk Desktop
     * installs with a printer, over the last {@code days} (default 90).
     * Tenants with nothing reported in the window are left out.
     */
    @GetMapping("/printer-summary")
    public List<SaPrinterSummaryResponse> printerSummary(
            @RequestParam(required = false) Integer days
    ) {
        return printerOverviewService.summary(TillPrinterStatusService.clampDays(days));
    }

    /** Every browser till and desktop install printer one tenant reported. */
    @GetMapping("/{businessId}/printers")
    public SaBusinessPrintersResponse listPrinters(@PathVariable String businessId) {
        tenancyService.getBusiness(businessId);
        return printerOverviewService.forBusiness(businessId);
    }

    // ── Statistics ───────────────────────────────────────────────────────

    @GetMapping("/{businessId}/stats")
    public SaBusinessStatsResponse getStats(@PathVariable String businessId) {
        return tenancyService.getBusinessStats(businessId);
    }

    // ── Domains ──────────────────────────────────────────────────────────

    @GetMapping("/{businessId}/domains")
    public List<DomainResponse> listDomains(@PathVariable String businessId) {
        return tenancyService.listDomains(businessId);
    }

    @PostMapping("/{businessId}/domains")
    @ResponseStatus(HttpStatus.CREATED)
    public DomainResponse addDomain(
            @PathVariable String businessId,
            @Valid @RequestBody AddDomainRequest request
    ) {
        return tenancyService.addDomain(businessId, request.domain());
    }

    @PostMapping("/{businessId}/domains/{domainId}/primary")
    public DomainResponse setPrimaryDomain(@PathVariable String businessId, @PathVariable String domainId) {
        return tenancyService.setPrimaryDomain(businessId, domainId);
    }

    @PostMapping("/{businessId}/domains/{domainId}/verify")
    public DomainResponse verifyDomain(@PathVariable String businessId, @PathVariable String domainId) {
        return tenancyService.verifyDomain(businessId, domainId);
    }

    @DeleteMapping("/{businessId}/domains/{domainId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteDomain(@PathVariable String businessId, @PathVariable String domainId) {
        tenancyService.deleteDomain(businessId, domainId);
    }

    private static String requireSuperAdminId() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Not authenticated");
        }
        Object principal = authentication.getPrincipal();
        if (!(principal instanceof String id) || id.isBlank()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Not authenticated");
        }
        return id;
    }
}
