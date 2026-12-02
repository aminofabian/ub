package zelisline.ub.tenancy.api;

import java.time.Duration;
import java.util.List;
import java.util.Optional;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import zelisline.ub.tenancy.api.dto.OnboardBusinessRequest;
import zelisline.ub.tenancy.api.dto.OnboardBusinessResponse;
import zelisline.ub.tenancy.api.dto.PublicHostResolveResponse;
import zelisline.ub.tenancy.api.dto.PublicHostUnmappedResponse;
import zelisline.ub.tenancy.api.dto.PublicSignInDestinationResponse;
import zelisline.ub.tenancy.api.dto.SelfServeCountryResponse;
import zelisline.ub.tenancy.application.PublicHostResolverService;
import zelisline.ub.tenancy.application.PublicSignInDestinationService;
import zelisline.ub.tenancy.application.RegionDefaults;
import zelisline.ub.tenancy.application.SelfServeOnboardingService;

/**
 * Public tenant lookup by hostname. Used by the Next.js storefront so that any
 * mapped domain (tenant subdomain or custom domain) can drive {@code /shop}
 * without putting the slug in the URL path.
 *
 * <p>Tracks the same allow-list as other {@code /api/v1/public/**} endpoints in
 * {@code SecurityConfig}; shared rate limiting is applied by
 * {@code PublicStorefrontRateLimitFilter}.
 */
@RestController
@RequestMapping("/api/v1/public/host")
@RequiredArgsConstructor
public class PublicHostResolveController {

    private static final Duration CACHE_TTL = Duration.ofSeconds(60);

    private final PublicHostResolverService publicHostResolverService;
    private final PublicSignInDestinationService publicSignInDestinationService;
    private final RegionDefaults regionDefaults;
    private final SelfServeOnboardingService selfServeOnboardingService;

    /**
     * An unknown host is {@code 200} {@code {mapped:false}}, not a 404. The
     * storefront calls this on every render, and a miss (the platform apex,
     * an unused subdomain) is a normal answer. 404s here flooded the platform
     * log and were not cached by Next.js, so each page view probed again.
     */
    @GetMapping("/resolve")
    public ResponseEntity<Object> resolve(@RequestParam("host") String host) {
        Optional<PublicHostResolveResponse> resolved = publicHostResolverService.resolveByHost(host);
        if (resolved.isEmpty()) {
            return ResponseEntity.ok()
                    .cacheControl(CacheControl.maxAge(CACHE_TTL).cachePublic())
                    .header(HttpHeaders.VARY, "host")
                    .body(PublicHostUnmappedResponse.INSTANCE);
        }
        return ResponseEntity.ok()
                .cacheControl(CacheControl.maxAge(CACHE_TTL).cachePublic())
                .header(HttpHeaders.VARY, "host")
                .body(resolved.get());
    }

    /**
     * Email-based tenant lookup so visitors on the landing page can be
     * redirected to their correct business subdomain for login.
     */
    @GetMapping("/resolve-by-email")
    public ResponseEntity<PublicHostResolveResponse> resolveByEmail(
            @RequestParam("email") String email) {
        PublicHostResolveResponse body = publicHostResolverService.resolveByEmail(email)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "No active business found for this email"));
        return ResponseEntity.ok()
                .cacheControl(CacheControl.maxAge(CACHE_TTL).cachePublic())
                .body(body);
    }

    /**
     * Apex sign-in: every shop/portal tied to an email, or the supplier door
     * tied to a phone (phone does not list shops — those need an SMS proof).
     * Empty list when unknown.
     */
    @GetMapping("/sign-in-destinations")
    public ResponseEntity<List<PublicSignInDestinationResponse>> signInDestinations(
            @RequestParam(value = "email", required = false) String email,
            @RequestParam(value = "phone", required = false) String phone) {
        List<PublicSignInDestinationResponse> body;
        if (email != null && !email.isBlank()) {
            body = publicSignInDestinationService.byEmail(email);
        } else if (phone != null && !phone.isBlank()) {
            body = publicSignInDestinationService.byPhone(phone);
        } else {
            body = List.of();
        }
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(body);
    }

    /**
     * Shop finder for the landing page — resolve by business name, slug, or host.
     */
    @GetMapping("/resolve-by-shop")
    public ResponseEntity<PublicHostResolveResponse> resolveByShop(
            @RequestParam("q") String query) {
        PublicHostResolveResponse body = publicHostResolverService.resolveByShopQuery(query)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "No active shop found for that name"));
        return ResponseEntity.ok()
                .cacheControl(CacheControl.maxAge(CACHE_TTL).cachePublic())
                .body(body);
    }

    /**
     * Countries enabled for cloud self-serve onboarding (picker source of truth).
     */
    @GetMapping("/selfserve-countries")
    public ResponseEntity<List<SelfServeCountryResponse>> selfServeCountries() {
        List<SelfServeCountryResponse> body = regionDefaults.selfServeProfiles().stream()
                .map(regionDefaults::toSelfServeCountry)
                .toList();
        return ResponseEntity.ok()
                .cacheControl(CacheControl.maxAge(CACHE_TTL).cachePublic())
                .body(body);
    }

    /**
     * Self-service business onboarding for visitors on an unmapped domain.
     * Creates a business, maps the host, and returns tenant context so the
     * frontend can proceed directly to login or signup.
     *
     * <p>The response carries a one-time {@code ownerClaimToken}; the shop's first
     * registration must present it (ADR 0069). IP rate-limited by {@code SignupRateLimitFilter}.
     */
    @PostMapping("/onboard")
    public ResponseEntity<OnboardBusinessResponse> onboard(
            @Valid @RequestBody OnboardBusinessRequest request) {
        OnboardBusinessResponse body = selfServeOnboardingService.onboard(
                request.name(), request.host(), request.countryCode(), request.slug());
        return ResponseEntity.status(HttpStatus.CREATED).body(body);
    }
}
