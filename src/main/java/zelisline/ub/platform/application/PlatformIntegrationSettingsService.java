package zelisline.ub.platform.application;

import java.time.Instant;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import lombok.RequiredArgsConstructor;

import zelisline.ub.catalog.config.CatalogAiProperties;
import zelisline.ub.messaging.config.MessagingProperties;
import zelisline.ub.payments.infrastructure.CredentialEncryptionService;
import zelisline.ub.platform.api.dto.PlatformIntegrationsResponse;
import zelisline.ub.platform.api.dto.UpdatePlatformIntegrationsRequest;
import zelisline.ub.platform.domain.PlatformIntegrationSettings;
import zelisline.ub.platform.repository.PlatformIntegrationSettingsRepository;

@Service
@RequiredArgsConstructor
public class PlatformIntegrationSettingsService {

    private static final String DEFAULT_PHONE_FIELD = "phone";
    private static final String DEFAULT_SOZURI_URL = "https://sozuri.net/api/v1/messaging";
    private static final String DEFAULT_TEXTSMS_URL = "https://sms.textsms.co.ke/api/services/sendsms/";
    private static final String DEFAULT_PINGAFRICA_URL = "https://bulk.ping.africa/api";
    private static final String DEFAULT_GRAPH_VERSION = "v25.0";

    private final PlatformIntegrationSettingsRepository repository;
    private final CredentialEncryptionService encryptionService;
    private final CatalogAiProperties catalogAiProperties;
    private final MessagingProperties messagingProperties;

    @Transactional(readOnly = true)
    public PlatformIntegrationsResponse getForSuperAdmin() {
        PlatformIntegrationSettings row = loadSingleton();
        SecretRead secrets = readSecrets(row);
        return toResponse(row, secrets);
    }

    @Transactional
    public PlatformIntegrationsResponse update(UpdatePlatformIntegrationsRequest body) {
        PlatformIntegrationSettings row = loadSingleton();

        if (body.deepseekHost() != null) {
            row.setDeepseekHost(blankToNull(body.deepseekHost()));
        }
        if (body.deepseekUrl() != null) {
            row.setDeepseekUrl(blankToNull(body.deepseekUrl()));
        }
        if (body.deepseekModel() != null) {
            row.setDeepseekModel(blankToNull(body.deepseekModel()));
        }
        if (body.deepseekApiKey() != null) {
            row.setDeepseekApiKeyEnc(encryptOrClear(body.deepseekApiKey()));
        }
        if (body.rapidApiWhatsappKey() != null) {
            row.setRapidapiWhatsappKeyEnc(encryptOrClear(body.rapidApiWhatsappKey()));
        }
        if (body.rapidApiWhatsappHost() != null) {
            row.setRapidapiWhatsappHost(blankToNull(body.rapidApiWhatsappHost()));
        }
        if (body.rapidApiWhatsappLookupUrl() != null) {
            row.setRapidapiWhatsappLookupUrl(blankToNull(body.rapidApiWhatsappLookupUrl()));
        }
        if (body.rapidApiWhatsappPhoneField() != null) {
            row.setRapidapiWhatsappPhoneField(blankToNull(body.rapidApiWhatsappPhoneField()));
        }
        if (body.rapidApiWhatsappPhoneDigitsOnly() != null) {
            row.setRapidapiWhatsappPhoneDigitsOnly(body.rapidApiWhatsappPhoneDigitsOnly());
        }
        if (body.smsProvider() != null) {
            String provider = blankToNull(body.smsProvider());
            if (provider != null) {
                provider = provider.toLowerCase();
                if (!"none".equals(provider)
                        && !"africas_talking".equals(provider)
                        && !"sozuri".equals(provider)
                        && !"textsms".equals(provider)
                        && !"ping_africa".equals(provider)) {
                    provider = "none";
                }
            }
            row.setSmsProvider(provider);
        }
        if (body.sozuriProject() != null) {
            row.setSozuriProject(blankToNull(body.sozuriProject()));
        }
        if (body.sozuriApiKey() != null) {
            row.setSozuriApiKeyEnc(encryptOrClear(body.sozuriApiKey()));
        }
        if (body.sozuriFrom() != null) {
            row.setSozuriFrom(blankToNull(body.sozuriFrom()));
        }
        if (body.sozuriType() != null) {
            String type = blankToNull(body.sozuriType());
            if (type != null) {
                type = type.toLowerCase();
                if (!"transactional".equals(type) && !"promotional".equals(type)) {
                    type = "transactional";
                }
            }
            row.setSozuriType(type);
        }
        if (body.sozuriApiUrl() != null) {
            row.setSozuriApiUrl(blankToNull(body.sozuriApiUrl()));
        }
        if (body.textsmsPartnerId() != null) {
            row.setTextsmsPartnerId(blankToNull(body.textsmsPartnerId()));
        }
        if (body.textsmsApiKey() != null) {
            row.setTextsmsApiKeyEnc(encryptOrClear(body.textsmsApiKey()));
        }
        if (body.textsmsShortcode() != null) {
            row.setTextsmsShortcode(blankToNull(body.textsmsShortcode()));
        }
        if (body.textsmsApiUrl() != null) {
            row.setTextsmsApiUrl(blankToNull(body.textsmsApiUrl()));
        }
        if (body.pingAfricaApiKey() != null) {
            row.setPingAfricaApiKeyEnc(encryptOrClear(body.pingAfricaApiKey()));
        }
        if (body.pingAfricaBaseUrl() != null) {
            row.setPingAfricaBaseUrl(blankToNull(body.pingAfricaBaseUrl()));
        }
        if (body.pingAfricaSenderId() != null) {
            row.setPingAfricaSenderId(blankToNull(body.pingAfricaSenderId()));
        }
        if (body.whatsappMetaAccessToken() != null) {
            row.setWhatsappMetaAccessTokenEnc(encryptOrClear(body.whatsappMetaAccessToken()));
        }
        if (body.whatsappMetaPhoneNumberId() != null) {
            row.setWhatsappMetaPhoneNumberId(blankToNull(body.whatsappMetaPhoneNumberId()));
        }
        if (body.whatsappMetaGraphVersion() != null) {
            row.setWhatsappMetaGraphVersion(blankToNull(body.whatsappMetaGraphVersion()));
        }
        if (body.whatsappMetaWebhookVerifyToken() != null) {
            row.setWhatsappMetaWebhookVerifyTokenEnc(
                    encryptOrClear(body.whatsappMetaWebhookVerifyToken()));
        }
        if (body.whatsappMetaAppSecret() != null) {
            row.setWhatsappMetaAppSecretEnc(encryptOrClear(body.whatsappMetaAppSecret()));
        }
        if (body.googleOauthEnabled() != null) {
            row.setGoogleOauthEnabled(body.googleOauthEnabled());
        }
        if (body.googleOauthClientId() != null) {
            row.setGoogleOauthClientId(blankToNull(body.googleOauthClientId()));
        }
        if (body.googleOauthClientSecret() != null) {
            row.setGoogleOauthClientSecretEnc(encryptOrClear(body.googleOauthClientSecret()));
        }
        SecretRead secrets = readSecrets(row);
        validateSmsProvider(row, secrets, body.smsProvider() != null);
        row.setUpdatedAt(Instant.now());
        PlatformIntegrationSettings saved = repository.save(row);
        return toResponse(saved, readSecrets(saved));
    }

    /**
     * Compatibility write path for the SokoMind settings screen. DeepSeek has one
     * canonical record: this table. Null leaves a field unchanged; blank clears it.
     */
    @Transactional
    public void updateDeepseekConfig(String apiKey, String host, String url, String model) {
        PlatformIntegrationSettings row = loadSingleton();
        if (apiKey != null) {
            row.setDeepseekApiKeyEnc(encryptOrClear(apiKey));
        }
        if (host != null) {
            String value = blankToNull(host);
            row.setDeepseekHost(value == null ? null : value.replaceFirst("^https?://", ""));
        }
        if (url != null) {
            String value = blankToNull(url);
            row.setDeepseekUrl(value == null || value.matches("^https?://.*$")
                    ? value : "https://" + value);
        }
        if (model != null) {
            row.setDeepseekModel(blankToNull(model));
        }
        row.setUpdatedAt(Instant.now());
        repository.save(row);
    }

    /**
     * Enforce the selected provider's required credentials. Only runs when the request
     * chooses a provider — a follow-up save that just clears a stale secret (e.g. the
     * "remove key" action sends only the secret field) must not be blocked by it.
     */
    private void validateSmsProvider(
            PlatformIntegrationSettings row,
            SecretRead secrets,
            boolean providerSelected
    ) {
        if (!providerSelected) {
            return;
        }
        String provider = trimToNull(row.getSmsProvider());
        if ("ping_africa".equalsIgnoreCase(provider)) {
            ResolvedPingAfricaSmsConfig pingAfrica = resolvePingAfricaFromRow(row, secrets);
            if (pingAfrica.pingAfricaReady() || messagingProperties.sms().pingAfricaConfigured()) {
                return;
            }
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.BAD_REQUEST,
                    "Ping Africa API token is required when Ping Africa is the platform SMS provider");
        }
        if (!"textsms".equalsIgnoreCase(provider)) {
            return;
        }
        ResolvedTextSmsConfig textsms = resolveTextSmsFromRow(row, secrets);
        if (textsms.ready()) {
            return;
        }
        var env = messagingProperties.sms();
        if (env.textsmsConfigured()) {
            return;
        }
        throw new org.springframework.web.server.ResponseStatusException(
                org.springframework.http.HttpStatus.BAD_REQUEST,
                "TextSMS partner ID, API key, and shortcode are required when TextSMS is the platform"
                        + " SMS provider");
    }

    @Transactional(readOnly = true)
    public ResolvedCatalogAiConfig resolveCatalogAi() {
        PlatformIntegrationSettings row = loadSingleton();
        SecretRead secrets = readSecrets(row);
        var env = catalogAiProperties;
        String apiKey =
                secrets.readable
                        ? firstNonBlank(secrets.deepseekApiKey, env.apiKey())
                        : env.apiKey();
        String host = firstNonBlank(trimToNull(row.getDeepseekHost()), env.host());
        String url = firstNonBlank(trimToNull(row.getDeepseekUrl()), env.url());
        String model = firstNonBlank(trimToNull(row.getDeepseekModel()), env.model());
        return new ResolvedCatalogAiConfig(apiKey, host, url, model);
    }

    @Transactional(readOnly = true)
    public String resolveRapidApiWhatsappKey() {
        return resolveRapidApiWhatsapp().apiKey();
    }

    @Transactional(readOnly = true)
    public ResolvedRapidApiWhatsappConfig resolveRapidApiWhatsapp() {
        PlatformIntegrationSettings row = loadSingleton();
        SecretRead secrets = readSecrets(row);
        var env = messagingProperties.rapidApiWhatsApp();
        return resolveWhatsappFromRow(row, secrets, env);
    }

    @Transactional(readOnly = true)
    public ResolvedSozuriSmsConfig resolveSozuriSms() {
        PlatformIntegrationSettings row = loadSingleton();
        SecretRead secrets = readSecrets(row);
        return resolveSozuriFromRow(row, secrets);
    }

    @Transactional(readOnly = true)
    public ResolvedTextSmsConfig resolveTextSms() {
        PlatformIntegrationSettings row = loadSingleton();
        SecretRead secrets = readSecrets(row);
        return resolveTextSmsFromRow(row, secrets);
    }

    @Transactional(readOnly = true)
    public ResolvedPingAfricaSmsConfig resolvePingAfricaSms() {
        PlatformIntegrationSettings row = loadSingleton();
        SecretRead secrets = readSecrets(row);
        return resolvePingAfricaFromRow(row, secrets);
    }

    @Transactional(readOnly = true)
    public ResolvedMetaWhatsAppConfig resolveMetaWhatsApp() {
        PlatformIntegrationSettings row = loadSingleton();
        SecretRead secrets = readSecrets(row);
        return resolveMetaWhatsAppFromRow(row, secrets);
    }

    /**
     * Console-owned on/off overrides for the WhatsApp channel. {@code null} on either field means
     * "not set" — callers fall back to the deployment flag. See
     * {@code WhatsAppChannelSettingsService}.
     */
    public record ResolvedWhatsAppChannelConfig(Boolean inboundEnabled, Boolean outboundEnabled) {
    }

    @Transactional(readOnly = true)
    public ResolvedWhatsAppChannelConfig resolveWhatsAppChannel() {
        PlatformIntegrationSettings row = loadSingleton();
        return new ResolvedWhatsAppChannelConfig(
                row.getWhatsappChannelEnabled(), row.getWhatsappOutboxEnabled());
    }

    @Transactional
    public ResolvedWhatsAppChannelConfig updateWhatsAppChannel(Boolean inboundEnabled, Boolean outboundEnabled) {
        PlatformIntegrationSettings row = loadSingleton();
        row.setWhatsappChannelEnabled(inboundEnabled);
        row.setWhatsappOutboxEnabled(outboundEnabled);
        row.setUpdatedAt(Instant.now());
        PlatformIntegrationSettings saved = repository.save(row);
        return new ResolvedWhatsAppChannelConfig(
                saved.getWhatsappChannelEnabled(), saved.getWhatsappOutboxEnabled());
    }

    @Transactional(readOnly = true)
    public ResolvedGoogleOauthConfig resolveGoogleOauth() {
        PlatformIntegrationSettings row = loadSingleton();
        SecretRead secrets = readSecrets(row);
        String clientId = trimToNull(row.getGoogleOauthClientId());
        String clientSecret =
                secrets.readable ? blankToNull(secrets.googleOauthClientSecret) : null;
        boolean ready = row.isGoogleOauthEnabled()
                && clientId != null
                && clientSecret != null
                && secrets.hasGoogleOauthClientSecret;
        return new ResolvedGoogleOauthConfig(
                ready, row.isGoogleOauthEnabled(), clientId, clientSecret);
    }

    public record ResolvedGoogleOauthConfig(
            boolean ready,
            boolean enabled,
            String clientId,
            String clientSecret
    ) {}

    private PlatformIntegrationsResponse toResponse(
            PlatformIntegrationSettings row,
            SecretRead secrets
    ) {
        var catalogEnv = catalogAiProperties;
        var msgEnv = messagingProperties.rapidApiWhatsApp();
        ResolvedRapidApiWhatsappConfig wa = resolveWhatsappFromRow(row, secrets, msgEnv);
        ResolvedSozuriSmsConfig sozuri = resolveSozuriFromRow(row, secrets);
        ResolvedTextSmsConfig textsms = resolveTextSmsFromRow(row, secrets);
        ResolvedPingAfricaSmsConfig pingAfrica = resolvePingAfricaFromRow(row, secrets);
        ResolvedMetaWhatsAppConfig meta = resolveMetaWhatsAppFromRow(row, secrets);
        String googleClientId = trimToNull(row.getGoogleOauthClientId());
        return new PlatformIntegrationsResponse(
                secrets.hasDeepseekApiKey,
                firstNonBlank(trimToNull(row.getDeepseekHost()), catalogEnv.host()),
                firstNonBlank(trimToNull(row.getDeepseekUrl()), catalogEnv.url()),
                firstNonBlank(trimToNull(row.getDeepseekModel()), catalogEnv.model()),
                secrets.hasRapidapiWhatsappKey,
                wa.host(),
                wa.lookupUrl(),
                wa.phoneField(),
                wa.phoneDigitsOnly(),
                sozuri.provider(),
                sozuri.project(),
                sozuri.from(),
                sozuri.type(),
                sozuri.apiUrl(),
                secrets.hasSozuriApiKey,
                textsms.partnerId(),
                textsms.shortcode(),
                textsms.apiUrl(),
                secrets.hasTextsmsApiKey,
                pingAfrica.baseUrl(),
                pingAfrica.senderId(),
                secrets.hasPingAfricaApiKey,
                secrets.hasWhatsappMetaAccessToken,
                meta.phoneNumberId(),
                meta.graphVersion(),
                secrets.hasWhatsappMetaWebhookVerifyToken,
                secrets.hasWhatsappMetaAppSecret,
                row.isGoogleOauthEnabled(),
                googleClientId == null ? "" : googleClientId,
                secrets.hasGoogleOauthClientSecret,
                "https://kiosk.ke/api/v1/auth/oauth/google/callback",
                envHasDeepseekKey(catalogEnv),
                envHasRapidApiWhatsappKey(msgEnv),
                envHasSozuriKey(messagingProperties.sms()),
                envHasTextsmsKey(messagingProperties.sms()),
                envHasPingAfricaKey(messagingProperties.sms()),
                messagingProperties.metaWhatsApp().configured(),
                secrets.readable,
                secrets.errorMessage,
                encryptionService.usesEphemeralKey());
    }

    private ResolvedRapidApiWhatsappConfig resolveWhatsappFromRow(
            PlatformIntegrationSettings row,
            SecretRead secrets,
            MessagingProperties.RapidApiWhatsApp env
    ) {
        String apiKey =
                secrets.readable
                        ? firstNonBlank(secrets.rapidapiWhatsappKey, env.apiKey())
                        : blankToNull(env.apiKey());
        String host = firstNonBlank(trimToNull(row.getRapidapiWhatsappHost()), env.host());
        String lookupUrl =
                firstNonBlank(trimToNull(row.getRapidapiWhatsappLookupUrl()), env.lookupUrl());
        String phoneField =
                firstNonBlank(trimToNull(row.getRapidapiWhatsappPhoneField()), DEFAULT_PHONE_FIELD);
        boolean digitsOnly =
                row.getRapidapiWhatsappPhoneDigitsOnly() != null
                        && row.getRapidapiWhatsappPhoneDigitsOnly();
        return new ResolvedRapidApiWhatsappConfig(apiKey, host, lookupUrl, phoneField, digitsOnly);
    }

    private ResolvedSozuriSmsConfig resolveSozuriFromRow(
            PlatformIntegrationSettings row,
            SecretRead secrets
    ) {
        var env = messagingProperties.sms();
        String provider = firstNonBlank(trimToNull(row.getSmsProvider()), env.provider(), "none");
        String project = firstNonBlank(trimToNull(row.getSozuriProject()), env.sozuriProject());
        String apiKey =
                secrets.readable
                        ? firstNonBlank(secrets.sozuriApiKey, env.sozuriApiKey())
                        : blankToNull(env.sozuriApiKey());
        String from = firstNonBlank(trimToNull(row.getSozuriFrom()), env.sozuriFrom(), "Sozuri");
        String type =
                firstNonBlank(trimToNull(row.getSozuriType()), env.sozuriType(), "transactional");
        String apiUrl =
                firstNonBlank(trimToNull(row.getSozuriApiUrl()), env.sozuriApiUrl(), DEFAULT_SOZURI_URL);
        return new ResolvedSozuriSmsConfig(provider, project, apiKey, from, type, apiUrl);
    }

    private ResolvedTextSmsConfig resolveTextSmsFromRow(
            PlatformIntegrationSettings row,
            SecretRead secrets
    ) {
        var env = messagingProperties.sms();
        String partnerId =
                firstNonBlank(trimToNull(row.getTextsmsPartnerId()), env.textsmsPartnerId());
        String apiKey =
                secrets.readable
                        ? firstNonBlank(secrets.textsmsApiKey, env.textsmsApiKey())
                        : blankToNull(env.textsmsApiKey());
        String shortcode =
                firstNonBlank(trimToNull(row.getTextsmsShortcode()), env.textsmsShortcode());
        String apiUrl =
                firstNonBlank(trimToNull(row.getTextsmsApiUrl()), env.textsmsApiUrl(), DEFAULT_TEXTSMS_URL);
        return new ResolvedTextSmsConfig(partnerId, apiKey, shortcode, apiUrl);
    }

    private ResolvedPingAfricaSmsConfig resolvePingAfricaFromRow(
            PlatformIntegrationSettings row,
            SecretRead secrets
    ) {
        var env = messagingProperties.sms();
        String provider = firstNonBlank(trimToNull(row.getSmsProvider()), env.provider(), "none");
        String apiKey =
                secrets.readable
                        ? firstNonBlank(secrets.pingAfricaApiKey, env.pingAfricaApiKey())
                        : blankToNull(env.pingAfricaApiKey());
        String baseUrl =
                firstNonBlank(
                        trimToNull(row.getPingAfricaBaseUrl()),
                        env.pingAfricaBaseUrl(),
                        DEFAULT_PINGAFRICA_URL);
        String senderId =
                firstNonBlank(trimToNull(row.getPingAfricaSenderId()), env.pingAfricaSenderId());
        return new ResolvedPingAfricaSmsConfig(provider, apiKey, baseUrl, senderId);
    }

    private ResolvedMetaWhatsAppConfig resolveMetaWhatsAppFromRow(
            PlatformIntegrationSettings row,
            SecretRead secrets
    ) {
        var env = messagingProperties.metaWhatsApp();
        String accessToken;
        String accessTokenSource;
        boolean platformCipherPresent = hasEncrypted(row.getWhatsappMetaAccessTokenEnc());
        if (platformCipherPresent) {
            // Prefer the saved platform token. Never silently fall back to env when a DB
            // ciphertext exists — that caused 401s from a stale WHATSAPP_META_ACCESS_TOKEN
            // while the UI reported "stored: yes".
            String decrypted = secrets.whatsappMetaAccessToken;
            if (decrypted != null && !decrypted.isBlank()) {
                accessToken = decrypted.trim();
                accessTokenSource = "platform";
            } else {
                accessToken = null;
                accessTokenSource = "platform_unreadable";
            }
        } else if (env.accessToken() != null && !env.accessToken().isBlank()) {
            accessToken = env.accessToken().trim();
            accessTokenSource = "env";
        } else {
            accessToken = null;
            accessTokenSource = "none";
        }
        String phoneNumberId =
                firstNonBlank(trimToNull(row.getWhatsappMetaPhoneNumberId()), env.phoneNumberId());
        String graphVersion =
                firstNonBlank(
                        trimToNull(row.getWhatsappMetaGraphVersion()),
                        env.graphVersion(),
                        DEFAULT_GRAPH_VERSION);
        String webhookVerifyToken;
        if (hasEncrypted(row.getWhatsappMetaWebhookVerifyTokenEnc())) {
            webhookVerifyToken = blankToNull(secrets.whatsappMetaWebhookVerifyToken);
        } else {
            webhookVerifyToken = blankToNull(env.webhookVerifyToken());
        }
        String appSecret;
        if (hasEncrypted(row.getWhatsappMetaAppSecretEnc())) {
            appSecret = blankToNull(secrets.whatsappMetaAppSecret);
        } else {
            appSecret = blankToNull(env.appSecret());
        }
        return new ResolvedMetaWhatsAppConfig(
                accessToken,
                phoneNumberId,
                graphVersion,
                webhookVerifyToken,
                appSecret,
                accessTokenSource);
    }

    private PlatformIntegrationSettings loadSingleton() {
        return repository
                .findById(PlatformIntegrationSettings.SINGLETON_ID)
                .orElseGet(this::createSingleton);
    }

    private PlatformIntegrationSettings createSingleton() {
        PlatformIntegrationSettings row = new PlatformIntegrationSettings();
        row.setId(PlatformIntegrationSettings.SINGLETON_ID);
        row.setUpdatedAt(Instant.now());
        return repository.save(row);
    }

    private SecretRead readSecrets(PlatformIntegrationSettings row) {
        String persistenceHint = null;
        if (encryptionService.usesEphemeralKey()) {
            persistenceHint =
                    "APP_PAYMENTS_ENCRYPTION_KEY is not set; stored secrets work until the next "
                            + "restart, then must be re-saved. Set the key in production.";
        }
        try {
            return new SecretRead(
                    true,
                    hasEncrypted(row.getDeepseekApiKeyEnc()),
                    hasEncrypted(row.getRapidapiWhatsappKeyEnc()),
                    hasEncrypted(row.getSozuriApiKeyEnc()),
                    hasEncrypted(row.getTextsmsApiKeyEnc()),
                    hasEncrypted(row.getPingAfricaApiKeyEnc()),
                    hasEncrypted(row.getWhatsappMetaAccessTokenEnc()),
                    hasEncrypted(row.getWhatsappMetaWebhookVerifyTokenEnc()),
                    hasEncrypted(row.getWhatsappMetaAppSecretEnc()),
                    hasEncrypted(row.getGoogleOauthClientSecretEnc()),
                    decryptOrNull(row.getDeepseekApiKeyEnc()),
                    decryptOrNull(row.getRapidapiWhatsappKeyEnc()),
                    decryptOrNull(row.getSozuriApiKeyEnc()),
                    decryptOrNull(row.getTextsmsApiKeyEnc()),
                    decryptOrNull(row.getPingAfricaApiKeyEnc()),
                    decryptOrNull(row.getWhatsappMetaAccessTokenEnc()),
                    decryptOrNull(row.getWhatsappMetaWebhookVerifyTokenEnc()),
                    decryptOrNull(row.getWhatsappMetaAppSecretEnc()),
                    decryptOrNull(row.getGoogleOauthClientSecretEnc()),
                    persistenceHint);
        } catch (RuntimeException ex) {
            return new SecretRead(
                    false,
                    hasEncrypted(row.getDeepseekApiKeyEnc()),
                    hasEncrypted(row.getRapidapiWhatsappKeyEnc()),
                    hasEncrypted(row.getSozuriApiKeyEnc()),
                    hasEncrypted(row.getTextsmsApiKeyEnc()),
                    hasEncrypted(row.getPingAfricaApiKeyEnc()),
                    hasEncrypted(row.getWhatsappMetaAccessTokenEnc()),
                    hasEncrypted(row.getWhatsappMetaWebhookVerifyTokenEnc()),
                    hasEncrypted(row.getWhatsappMetaAppSecretEnc()),
                    hasEncrypted(row.getGoogleOauthClientSecretEnc()),
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    firstNonBlank(ex.getMessage(), persistenceHint));
        }
    }

    private String encryptOrClear(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        return encryptionService.encryptSecret(trimmed);
    }

    /**
     * Decrypt a single field without failing the whole secrets read when one blob is stale
     * (e.g. encrypted under a previous ephemeral key).
     */
    private String decryptOrNull(String enc) {
        if (enc == null || enc.isBlank()) {
            return null;
        }
        try {
            return encryptionService.decrypt(enc);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static boolean hasEncrypted(String enc) {
        return enc != null && !enc.isBlank();
    }

    private static boolean envHasDeepseekKey(CatalogAiProperties env) {
        return env.apiKey() != null && !env.apiKey().isBlank();
    }

    private static boolean envHasRapidApiWhatsappKey(
            MessagingProperties.RapidApiWhatsApp env
    ) {
        return env.apiKey() != null && !env.apiKey().isBlank();
    }

    private static boolean envHasSozuriKey(MessagingProperties.Sms env) {
        return env.sozuriApiKey() != null && !env.sozuriApiKey().isBlank();
    }

    private static boolean envHasTextsmsKey(MessagingProperties.Sms env) {
        return env.textsmsApiKey() != null && !env.textsmsApiKey().isBlank();
    }

    private static boolean envHasPingAfricaKey(MessagingProperties.Sms env) {
        return env.pingAfricaApiKey() != null && !env.pingAfricaApiKey().isBlank();
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String t = value.trim();
        return t.isEmpty() ? null : t;
    }

    private static String blankToNull(String value) {
        return trimToNull(value);
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v.trim();
            }
        }
        return null;
    }

    private record SecretRead(
            boolean readable,
            boolean hasDeepseekApiKey,
            boolean hasRapidapiWhatsappKey,
            boolean hasSozuriApiKey,
            boolean hasTextsmsApiKey,
            boolean hasPingAfricaApiKey,
            boolean hasWhatsappMetaAccessToken,
            boolean hasWhatsappMetaWebhookVerifyToken,
            boolean hasWhatsappMetaAppSecret,
            boolean hasGoogleOauthClientSecret,
            String deepseekApiKey,
            String rapidapiWhatsappKey,
            String sozuriApiKey,
            String textsmsApiKey,
            String pingAfricaApiKey,
            String whatsappMetaAccessToken,
            String whatsappMetaWebhookVerifyToken,
            String whatsappMetaAppSecret,
            String googleOauthClientSecret,
            String errorMessage
    ) {}
}
