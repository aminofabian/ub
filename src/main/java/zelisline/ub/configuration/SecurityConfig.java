package zelisline.ub.configuration;

import java.util.ArrayList;
import java.util.List;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.authentication.configuration.AuthenticationConfiguration;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.access.expression.WebExpressionAuthorizationManager;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import zelisline.ub.identity.application.ApiKeyAuthService;
import zelisline.ub.identity.repository.UserRepository;
import zelisline.ub.identity.repository.SuperAdminRepository;
import zelisline.ub.platform.security.ApiKeyAuthenticationFilter;
import zelisline.ub.platform.security.ApiKeyRateLimitFilter;
import zelisline.ub.platform.web.CorrelationIdFilter;
import zelisline.ub.platform.security.ApiKeyRateLimiter;
import zelisline.ub.platform.security.InvalidApiKeyIpRateLimiter;
import zelisline.ub.platform.security.PublicContactMessageRateLimitFilter;
import zelisline.ub.platform.security.PublicContactMessageRateLimiter;
import zelisline.ub.platform.security.PublicCreditClaimRateLimitFilter;
import zelisline.ub.platform.security.PublicCreditClaimRateLimiter;
import zelisline.ub.platform.security.PublicPickupMtaaniQuoteRateLimitFilter;
import zelisline.ub.platform.security.PublicStorefrontIpRateLimiter;
import zelisline.ub.platform.security.PublicStorefrontRateLimitFilter;
import zelisline.ub.platform.security.PublicSupplierPageRateLimitFilter;
import zelisline.ub.platform.security.PublicSupplierPageRateLimiter;
import zelisline.ub.platform.security.PublicSupportRateLimitFilter;
import zelisline.ub.platform.security.PublicSupportRateLimiter;
import zelisline.ub.platform.security.JwtAuthenticationFilter;
import zelisline.ub.platform.security.JwtTokenService;
import zelisline.ub.platform.security.LoginIpRateLimiter;
import zelisline.ub.platform.security.LoginRateLimitFilter;
import zelisline.ub.platform.security.SignupRateLimitFilter;
import zelisline.ub.platform.security.SignupRateLimiter;
import zelisline.ub.platform.security.MetricsBearerTokenFilter;
import zelisline.ub.platform.security.RefreshIpRateLimiter;
import zelisline.ub.platform.security.RefreshRateLimitFilter;
import zelisline.ub.platform.security.TestAuthenticationFilter;
import zelisline.ub.tenancy.infrastructure.DomainBusinessResolverFilter;
import zelisline.ub.tenancy.repository.DomainMappingRepository;

/**
 * HTTP security wiring for the Kiosk POS modular monolith.
 *
 * <p>Aligned with {@code docs/architecture/ARCHITECTURE_REVIEW.md} and {@code docs/backend/README.md}:
 * stateless JWT auth, multi-tenant via JWT-driven RLS (set in a downstream filter),
 * and a small public surface (auth, health, OpenAPI in non-prod, payment webhooks).
 *
 * <p>Role layer mirrors the personas in the README: {@code SUPER_ADMIN} (SaaS
 * operator), {@code OWNER}/{@code ADMIN} (shop), {@code CASHIER} (POS), and
 * {@code SYNC_WORKER} (the local→cloud sync principal from §4.3 of the review).
 * Per-permission gating ("permissions as data") is delegated to {@code @PreAuthorize}
 * via {@link EnableMethodSecurity}.
 */
@Configuration
@EnableWebSecurity
@EnableMethodSecurity
public class SecurityConfig {

    private final List<String> allowedOrigins;
    private final List<String> allowedMethods;
    private final List<String> extraOriginPatterns;

    public SecurityConfig(
            @Value("${CORS_ALLOWED_ORIGINS:http://localhost:5173,http://localhost:3000}")
            List<String> allowedOrigins,
            @Value("${app.security.cors.allowed-methods:GET,POST,PUT,PATCH,DELETE,OPTIONS}")
            List<String> allowedMethods,
            @Value("${app.security.cors.extra-origin-patterns:https://*.palmart.co.ke,https://*.zelisline.com}")
            List<String> extraOriginPatterns
    ) {
        this.allowedOrigins = allowedOrigins;
        this.allowedMethods = allowedMethods;
        this.extraOriginPatterns = extraOriginPatterns.stream()
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toList();
    }

    @Bean
    public SecurityFilterChain securityFilterChain(
            HttpSecurity http,
            CorrelationIdFilter correlationIdFilter,
            DomainBusinessResolverFilter domainBusinessResolverFilter,
            PublicStorefrontRateLimitFilter publicStorefrontRateLimitFilter,
            PublicCreditClaimRateLimitFilter publicCreditClaimRateLimitFilter,
            PublicContactMessageRateLimitFilter publicContactMessageRateLimitFilter,
            PublicSupportRateLimitFilter publicSupportRateLimitFilter,
            PublicSupplierPageRateLimitFilter publicSupplierPageRateLimitFilter,
            PublicPickupMtaaniQuoteRateLimitFilter publicPickupMtaaniQuoteRateLimitFilter,
            LoginRateLimitFilter loginRateLimitFilter,
            SignupRateLimitFilter signupRateLimitFilter,
            RefreshRateLimitFilter refreshRateLimitFilter,
            JwtAuthenticationFilter jwtAuthenticationFilter,
            ApiKeyAuthenticationFilter apiKeyAuthenticationFilter,
            ApiKeyRateLimitFilter apiKeyRateLimitFilter,
            MetricsBearerTokenFilter metricsBearerTokenFilter,
            ObjectProvider<TestAuthenticationFilter> testAuthenticationFilter
    ) throws Exception {
        http
                .csrf(AbstractHttpConfigurer::disable)
                .headers(headers -> {
                    headers.frameOptions(frame -> frame.deny());
                    headers.contentTypeOptions(Customizer.withDefaults());
                    headers.referrerPolicy(referrer -> referrer.policy(
                            ReferrerPolicyHeaderWriter.ReferrerPolicy.STRICT_ORIGIN_WHEN_CROSS_ORIGIN));
                    headers.contentSecurityPolicy(csp -> csp.policyDirectives(
                            "default-src 'self'; frame-ancestors 'none'; base-uri 'self'; form-action 'self'"));
                    headers.httpStrictTransportSecurity(hsts -> hsts.disable());
                })
                .cors(cors -> cors.configurationSource(corsConfigurationSource()))
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                // Unauthenticated /api/** calls must answer 401, not the default
                // bare 403: the web client's silent token-refresh recovery only
                // triggers on 401, so a 403 leaves the user stuck on a generic
                // "Something went wrong" error (e.g. dashboard pages after the
                // access token expires).
                .exceptionHandling(exception -> exception
                        .authenticationEntryPoint(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)))
                .httpBasic(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.OPTIONS, "/**").permitAll()

                        .requestMatchers("/api/v1/auth/**").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/super-admin/auth/login").permitAll()
                        .requestMatchers("/api/v1/supplier-portal/auth/**").permitAll()

                        .requestMatchers(
                                "/actuator/health",
                                "/actuator/health/**",
                                "/actuator/info"
                        ).permitAll()

                        // Desktop shell's clean-JVM-shutdown path (the desktop profile
                        // exposes the endpoint; the shell POSTs it on exit). Loopback
                        // only — in LAN mode remote machines must not be able to kill
                        // the till. On cloud the endpoint isn't exposed at all, so this
                        // rule is unreachable there.
                        .requestMatchers(HttpMethod.POST, "/actuator/shutdown")
                            .access(new WebExpressionAuthorizationManager(
                                "hasIpAddress('127.0.0.1') or hasIpAddress('::1')"))

                        // Micrometer metrics + Prometheus scrape: super-admin JWT, or the
                        // app.actuator.prometheus-token bearer secret (MetricsBearerTokenFilter).
                        .requestMatchers("/actuator/metrics/**", "/actuator/prometheus")
                            .hasRole("SUPER_ADMIN")

                        .requestMatchers(
                                "/api/v1/openapi",
                                "/api/v1/openapi/**",
                                "/v3/api-docs",
                                "/v3/api-docs/**",
                                "/swagger-ui",
                                "/swagger-ui/**",
                                "/swagger-ui.html"
                        ).permitAll()

                        // WebSocket upgrade and ops probes: auth is via single-use ticket query param, not JWT.
                        .requestMatchers("/api/v1/realtime/**").permitAll()

                        // HMAC / verify-token checks happen inside controllers, not in Spring Security.
                        .requestMatchers(HttpMethod.GET, "/webhooks/whatsapp").permitAll()
                        .requestMatchers(HttpMethod.POST, "/webhooks/**").permitAll()

                        .requestMatchers("/api/v1/public/**").permitAll()

                        .requestMatchers(HttpMethod.GET, "/api/v1/platform/mobile-schema-version").permitAll()

                        // Desktop installs ship log bundles here when online; gated by a
                        // shared X-Desktop-Log-Ingest-Key checked inside the controller.
                        .requestMatchers(HttpMethod.POST, "/api/v1/platform/desktop-logs").permitAll()

                        // Desktop installs check in here (Machine ID + shop name) so the
                        // console can list them and issue activation keys; same shared
                        // X-Desktop-Log-Ingest-Key, checked inside the controller.
                        .requestMatchers(HttpMethod.POST, "/api/v1/platform/desktop-installs").permitAll()

                        // Desktop tills poll this when online to learn the console's
                        // current license signing key — a public key, no auth needed.
                        .requestMatchers(HttpMethod.GET, "/api/v1/platform/desktop-license-public-key").permitAll()

                        .requestMatchers("/api/v1/super-admin/auth/**").hasRole("SUPER_ADMIN")
                        .requestMatchers("/api/v1/super-admin/me/**").hasRole("SUPER_ADMIN")
                        .requestMatchers("/api/v1/super-admin/realtime/**").hasRole("SUPER_ADMIN")
                        .requestMatchers("/api/v1/super-admin/serving/**")
                            .hasAuthority("PERM_sa.serving.access")
                        .requestMatchers("/api/v1/super-admin/support/**")
                            .hasAuthority("PERM_sa.inbox.access")
                        .requestMatchers("/api/v1/super-admin/contact-messages/**")
                            .hasAuthority("PERM_sa.inbox.access")
                        .requestMatchers("/api/v1/super-admin/**")
                            .hasAuthority("PERM_sa.console.full")

                        .requestMatchers("/api/v1/supplier-portal/**").hasRole("SUPPLIER")

                        // Tenant JWT auth tokens carry no GrantedAuthority (permissions
                        // are resolved by DataPermissionEvaluator), so hasAnyRole here
                        // rejected every owner/admin with 401. Controllers in this
                        // namespace guard themselves with hasPermission(...).
                        .requestMatchers("/api/v1/admin/**")
                            .authenticated()

                        .requestMatchers("/api/v1/pos/**", "/api/v1/sales/**", "/api/v1/shifts/**")
                            .authenticated()

                        // Local→cloud outbox replay (hybrid profile). Service principal only.
                        .requestMatchers("/api/v1/sync/**").hasRole("SYNC_WORKER")

                        .requestMatchers("/api/**").authenticated()

                        .anyRequest().denyAll()
                );
        http.addFilterBefore(domainBusinessResolverFilter, UsernamePasswordAuthenticationFilter.class);
        http.addFilterBefore(correlationIdFilter, DomainBusinessResolverFilter.class);
        http.addFilterAfter(publicStorefrontRateLimitFilter, DomainBusinessResolverFilter.class);
        http.addFilterAfter(publicCreditClaimRateLimitFilter, PublicStorefrontRateLimitFilter.class);
        http.addFilterAfter(publicContactMessageRateLimitFilter, PublicCreditClaimRateLimitFilter.class);
        http.addFilterAfter(publicSupportRateLimitFilter, PublicContactMessageRateLimitFilter.class);
        http.addFilterAfter(publicPickupMtaaniQuoteRateLimitFilter, PublicSupportRateLimitFilter.class);
        http.addFilterAfter(publicSupplierPageRateLimitFilter, PublicSupportRateLimitFilter.class);
        http.addFilterAfter(loginRateLimitFilter, PublicContactMessageRateLimitFilter.class);
        http.addFilterAfter(signupRateLimitFilter, LoginRateLimitFilter.class);
        http.addFilterAfter(refreshRateLimitFilter, LoginRateLimitFilter.class);
        http.addFilterAfter(jwtAuthenticationFilter, RefreshRateLimitFilter.class);
        http.addFilterAfter(apiKeyAuthenticationFilter, JwtAuthenticationFilter.class);
        http.addFilterAfter(apiKeyRateLimitFilter, ApiKeyAuthenticationFilter.class);
        http.addFilterBefore(metricsBearerTokenFilter, JwtAuthenticationFilter.class);
        testAuthenticationFilter.ifAvailable(filter ->
                http.addFilterAfter(filter, ApiKeyRateLimitFilter.class));

        return http.build();
    }

    @Bean
    public PublicStorefrontRateLimitFilter publicStorefrontRateLimitFilter(
            PublicStorefrontIpRateLimiter publicStorefrontIpRateLimiter
    ) {
        return new PublicStorefrontRateLimitFilter(publicStorefrontIpRateLimiter);
    }

    @Bean
    public PublicCreditClaimRateLimitFilter publicCreditClaimRateLimitFilter(
            PublicCreditClaimRateLimiter publicCreditClaimRateLimiter
    ) {
        return new PublicCreditClaimRateLimitFilter(publicCreditClaimRateLimiter);
    }

    @Bean
    public PublicContactMessageRateLimitFilter publicContactMessageRateLimitFilter(
            PublicContactMessageRateLimiter publicContactMessageRateLimiter
    ) {
        return new PublicContactMessageRateLimitFilter(publicContactMessageRateLimiter);
    }

    @Bean
    public PublicSupportRateLimitFilter publicSupportRateLimitFilter(
            PublicSupportRateLimiter publicSupportRateLimiter
    ) {
        return new PublicSupportRateLimitFilter(publicSupportRateLimiter);
    }

    @Bean
    public PublicSupplierPageRateLimitFilter publicSupplierPageRateLimitFilter(
            PublicSupplierPageRateLimiter publicSupplierPageRateLimiter
    ) {
        return new PublicSupplierPageRateLimitFilter(publicSupplierPageRateLimiter);
    }

    @Bean
    public PublicPickupMtaaniQuoteRateLimitFilter publicPickupMtaaniQuoteRateLimitFilter(
            PublicStorefrontIpRateLimiter publicStorefrontIpRateLimiter
    ) {
        return new PublicPickupMtaaniQuoteRateLimitFilter(publicStorefrontIpRateLimiter);
    }

    @Bean
    public LoginRateLimitFilter loginRateLimitFilter(LoginIpRateLimiter loginIpRateLimiter) {
        return new LoginRateLimitFilter(loginIpRateLimiter);
    }

    @Bean
    public SignupRateLimitFilter signupRateLimitFilter(SignupRateLimiter signupRateLimiter) {
        return new SignupRateLimitFilter(signupRateLimiter);
    }

    @Bean
    public RefreshRateLimitFilter refreshRateLimitFilter(RefreshIpRateLimiter refreshIpRateLimiter) {
        return new RefreshRateLimitFilter(refreshIpRateLimiter);
    }

    @Bean
    public JwtAuthenticationFilter jwtAuthenticationFilter(
            JwtTokenService jwtTokenService,
            UserRepository userRepository,
            SuperAdminRepository superAdminRepository,
            zelisline.ub.marketplace.repository.SupplierUserRepository supplierUserRepository,
            zelisline.ub.marketplace.repository.SupplierUserSessionRepository supplierUserSessionRepository,
            zelisline.ub.marketplace.application.SupplierPortalSessionService supplierPortalSessionService,
            zelisline.ub.audit.application.AuditEventPublisher auditEventPublisher,
            zelisline.ub.audit.application.AuditEventBuilder auditEventBuilder,
            zelisline.ub.identity.application.UserSessionActivity userSessionActivity,
            zelisline.ub.tenancy.repository.BusinessRepository businessRepository
    ) {
        return new JwtAuthenticationFilter(
                jwtTokenService, userRepository, superAdminRepository,
                supplierUserRepository, supplierUserSessionRepository, supplierPortalSessionService,
                auditEventPublisher, auditEventBuilder, userSessionActivity, businessRepository);
    }

    @Bean
    public ApiKeyAuthenticationFilter apiKeyAuthenticationFilter(
            ApiKeyAuthService apiKeyAuthService,
            InvalidApiKeyIpRateLimiter invalidApiKeyIpRateLimiter,
            zelisline.ub.audit.application.AuditEventPublisher auditEventPublisher,
            zelisline.ub.audit.application.AuditEventBuilder auditEventBuilder,
            zelisline.ub.tenancy.repository.BusinessRepository businessRepository) {
        return new ApiKeyAuthenticationFilter(apiKeyAuthService, invalidApiKeyIpRateLimiter,
                auditEventPublisher, auditEventBuilder, businessRepository);
    }

    @Bean
    public ApiKeyRateLimitFilter apiKeyRateLimitFilter(ApiKeyRateLimiter apiKeyRateLimiter) {
        return new ApiKeyRateLimitFilter(apiKeyRateLimiter);
    }

    @Bean
    @ConditionalOnProperty(name = "app.security.test-auth.enabled", havingValue = "true")
    public TestAuthenticationFilter testAuthenticationFilter() {
        return new TestAuthenticationFilter();
    }

    @Bean
    public CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration config = new CorsConfiguration();
        config.setAllowedOrigins(allowedOrigins);
        /*
         * Exact CORS_ALLOWED_ORIGINS alone blocks tenant subdomains (e.g. http://pal.localhost:3000)
         * and becomes easy to misconfigure: a single production URL in env replaces application.properties,
         * which drops all localhost origins and makes the browser fail fetch with a generic network error.
         */
        List<String> originPatterns = new ArrayList<>(List.of(
                "http://localhost:*",
                "http://127.0.0.1:*",
                "http://*.localhost:*"));
        originPatterns.addAll(extraOriginPatterns);
        config.setAllowedOriginPatterns(originPatterns);
        config.setAllowedMethods(allowedMethods);
        config.setAllowedHeaders(List.of(
                "Authorization",
                "Content-Type",
                "Accept",
                "Idempotency-Key",
                "X-API-Key",
                "X-Request-Id",
                "X-Tenant-Id",
                "X-Tenant-Host",
                "X-Guest-Id",
                "X-Guest-Token",
                "X-Guest-Phone",
                "X-Page-Unlock",
                "X-Marketplace-Buyer",
                TestAuthenticationFilter.HEADER_USER_ID,
                TestAuthenticationFilter.HEADER_ROLE_ID
        ));
        config.setExposedHeaders(List.of(
                "X-Request-Id",
                "X-RateLimit-Limit",
                "X-RateLimit-Remaining",
                "X-RateLimit-Reset",
                "Location"
        ));
        config.setAllowCredentials(true);
        config.setMaxAge(3600L);

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", config);
        return source;
    }

    @Bean
    public DomainBusinessResolverFilter domainBusinessResolverFilter(
            DomainMappingRepository domainMappingRepository,
            zelisline.ub.tenancy.repository.BusinessRepository businessRepository,
            com.fasterxml.jackson.databind.ObjectMapper objectMapper,
            @Value("${app.tenancy.platform-hosts:}") List<String> platformHosts
    ) {
        return new DomainBusinessResolverFilter(
                domainMappingRepository, businessRepository, objectMapper, platformHosts);
    }

    @Bean
    public org.springframework.boot.web.servlet.FilterRegistrationBean<DomainBusinessResolverFilter>
            disableDomainBusinessResolverFilterAutoRegistration(
                    DomainBusinessResolverFilter filter
            ) {
        var registration = new org.springframework.boot.web.servlet.FilterRegistrationBean<>(filter);
        registration.setEnabled(false);
        return registration;
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    public AuthenticationManager authenticationManager(
            AuthenticationConfiguration authenticationConfiguration
    ) throws Exception {
        return authenticationConfiguration.getAuthenticationManager();
    }
}
