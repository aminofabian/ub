package zelisline.ub.tenancy.application;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import zelisline.ub.tenancy.api.dto.BrandingPatchRequest;
import zelisline.ub.tenancy.api.dto.CashierDrawoutAccessPatch;
import zelisline.ub.tenancy.api.dto.CashierDrawoutAccessResponse;
import zelisline.ub.tenancy.api.dto.DeliveryAreaDefaults;
import zelisline.ub.tenancy.api.dto.DeliveryAreaDto;
import zelisline.ub.tenancy.api.dto.FeatureFlagsPatchRequest;
import zelisline.ub.tenancy.api.dto.HubAlertsFeatureFlagsPatch;
import zelisline.ub.tenancy.api.dto.LandingContentDto;
import zelisline.ub.tenancy.api.dto.LandingHighlightDto;
import zelisline.ub.tenancy.api.dto.PosDraftsFeatureFlagsPatch;
import zelisline.ub.tenancy.api.dto.PosTillListenFeatureFlagsPatch;
import zelisline.ub.tenancy.api.dto.StorefrontPatchRequest;
import zelisline.ub.tenancy.api.dto.StorefrontSettingsResponse;
import zelisline.ub.tenancy.api.dto.StorefrontTemplateIds;
import zelisline.ub.tenancy.api.dto.TenantAuthConfigDto;
import zelisline.ub.tenancy.api.dto.TenantBrandingDto;
import zelisline.ub.tenancy.api.dto.TenantConfigBundle;
import zelisline.ub.tenancy.api.dto.TenantPasswordPolicyDto;
import zelisline.ub.tenancy.api.dto.WhatsAppCheckoutSettings;
import zelisline.ub.tenancy.domain.Branch;
import zelisline.ub.tenancy.repository.BranchRepository;

@Service
@RequiredArgsConstructor
public class StorefrontSettingsService {

    private static final String KEY_STOREFRONT = "storefront";
    private static final String KEY_BRANDING = "branding";
    private static final String KEY_AUTH = "authConfig";
    private static final String KEY_FEATURES = "featureFlags";
    private static final String KEY_CASHIER_DRAWOUT = "cashierDrawout";

    private static final List<String> SUPPORTED_AUTH_METHODS = List.of(
        "password",
        "google",
        "microsoft",
        "saml"
    );

    private final ObjectMapper objectMapper;
    private final BranchRepository branchRepository;

    public StorefrontSettingsResponse readFromSettingsJson(
        String settingsJson
    ) {
        if (settingsJson == null || settingsJson.isBlank()) {
            return StorefrontSettingsResponse.defaults();
        }
        try {
            JsonNode root = parseSettingsDocument(settingsJson);
            if (!root.isObject()) {
                return StorefrontSettingsResponse.defaults();
            }
            JsonNode sf = root.path(KEY_STOREFRONT);
            if (sf.isMissingNode() || !sf.isObject()) {
                return StorefrontSettingsResponse.defaults();
            }
            LandingContentDto landing = readLandingContent(sf.get("landingContent"));
            return new StorefrontSettingsResponse(
                readEnabled(sf),
                textOrNull(sf.get("catalogBranchId")),
                textOrNull(sf.get("label")),
                textOrNull(sf.get("announcement")),
                readFeaturedIds(sf.get("featuredItemIds")),
                readDeliveryAreas(sf.get("deliveryAreas")),
                StorefrontTemplateIds.normalizeStoreThemeId(
                    textOrNull(sf.get("storeThemeId"))
                ),
                StorefrontTemplateIds.normalizeLandingTemplateId(
                    textOrNull(sf.get("landingTemplateId"))
                ),
                landing,
                readWhatsAppCheckout(
                    sf.get("whatsappCheckout"),
                    landing != null ? landing.whatsapp() : null
                ),
                textOrNull(sf.get("designJson"))
            );
        } catch (Exception e) {
            return StorefrontSettingsResponse.defaults();
        }
    }

    /**
     * Active delivery area names for allowlist checks (case-insensitive compare in callers).
     * Uses seed defaults when the tenant has never configured areas.
     */
    public List<String> activeDeliveryAreaNames(String settingsJson) {
        return readFromSettingsJson(settingsJson)
                .deliveryAreas()
                .stream()
                .filter(DeliveryAreaDto::active)
                .map(DeliveryAreaDto::name)
                .filter(n -> n != null && !n.isBlank())
                .map(String::trim)
                .toList();
    }

    /** Active areas for public storefront payloads. */
    public List<DeliveryAreaDto> activeDeliveryAreas(String settingsJson) {
        return readFromSettingsJson(settingsJson)
                .deliveryAreas()
                .stream()
                .filter(DeliveryAreaDto::active)
                .toList();
    }

    public TenantConfigBundle readTenantConfig(
        String settingsJson,
        String fallbackDisplayName
    ) {
        if (settingsJson == null || settingsJson.isBlank()) {
            return TenantConfigBundle.defaults(fallbackDisplayName);
        }
        try {
            JsonNode root = parseSettingsDocument(settingsJson);
            if (!root.isObject()) {
                return TenantConfigBundle.defaults(fallbackDisplayName);
            }
            return new TenantConfigBundle(
                readBranding(root.path(KEY_BRANDING), fallbackDisplayName),
                readAuthConfig(root.path(KEY_AUTH)),
                readFeatureFlags(root.path(KEY_FEATURES))
            );
        } catch (Exception e) {
            return TenantConfigBundle.defaults(fallbackDisplayName);
        }
    }

    /**
     * Who among till cashiers may record drawouts. Missing settings default to
     * all cashiers (when the {@code pos.cashier_drawout} flag is also on).
     */
    public CashierDrawoutAccessResponse readCashierDrawoutAccess(String settingsJson) {
        if (settingsJson == null || settingsJson.isBlank()) {
            return CashierDrawoutAccessResponse.allCashiers();
        }
        try {
            JsonNode root = parseSettingsDocument(settingsJson);
            if (!root.isObject()) {
                return CashierDrawoutAccessResponse.allCashiers();
            }
            JsonNode node = root.path(KEY_CASHIER_DRAWOUT);
            if (node.isMissingNode() || !node.isObject()) {
                return CashierDrawoutAccessResponse.allCashiers();
            }
            String rawScope = textOrNull(node.get("scope"));
            boolean selected = rawScope != null
                    && CashierDrawoutAccessResponse.SCOPE_SELECTED.equalsIgnoreCase(rawScope.trim());
            return new CashierDrawoutAccessResponse(
                    selected
                            ? CashierDrawoutAccessResponse.SCOPE_SELECTED
                            : CashierDrawoutAccessResponse.SCOPE_ALL,
                    readStringList(node.get("userIds"))
            );
        } catch (Exception e) {
            return CashierDrawoutAccessResponse.allCashiers();
        }
    }

    private static TenantBrandingDto readBranding(
        JsonNode node,
        String fallbackDisplayName
    ) {
        if (node.isMissingNode() || !node.isObject()) {
            return TenantBrandingDto.defaults(fallbackDisplayName);
        }
        String display = textOrNull(node.get("displayName"));
        return new TenantBrandingDto(
            display != null ? display : fallbackDisplayName,
            textOrNull(node.get("logoUrl")),
            textOrNull(node.get("logoDarkUrl")),
            textOrNull(node.get("faviconUrl")),
            textOrNull(node.get("appIconUrl")),
            textOrNull(node.get("primaryColor")),
            textOrNull(node.get("accentColor")),
            textOrNull(node.get("metaTitle")),
            textOrNull(node.get("metaDescription")),
            textOrNull(node.get("ogImage")),
            textOrNull(node.get("metaKeywords")),
            readBannerUrls(node.get("heroBanners")),
            clampLogoScale(doubleOrNull(node.get("logoScale")))
        );
    }

    private static TenantAuthConfigDto readAuthConfig(JsonNode node) {
        if (node.isMissingNode() || !node.isObject()) {
            return TenantAuthConfigDto.defaults();
        }
        List<String> methods = readAuthMethods(node.get("methods"));
        List<String> sso = readStringList(node.get("ssoProviders"));
        TenantPasswordPolicyDto policy = readPasswordPolicy(
            node.get("passwordPolicy")
        );
        return new TenantAuthConfigDto(methods, sso, policy);
    }

    private static List<String> readAuthMethods(JsonNode arrayNode) {
        List<String> raw = readStringList(arrayNode);
        if (raw.isEmpty()) {
            return TenantAuthConfigDto.defaults().methods();
        }
        List<String> filtered = new ArrayList<>();
        for (String m : raw) {
            String lc = m.toLowerCase();
            if (SUPPORTED_AUTH_METHODS.contains(lc) && !filtered.contains(lc)) {
                filtered.add(lc);
            }
        }
        return filtered.isEmpty()
            ? TenantAuthConfigDto.defaults().methods()
            : List.copyOf(filtered);
    }

    private static TenantPasswordPolicyDto readPasswordPolicy(JsonNode node) {
        if (node == null || node.isMissingNode() || !node.isObject()) {
            return TenantPasswordPolicyDto.defaults();
        }
        TenantPasswordPolicyDto def = TenantPasswordPolicyDto.defaults();
        int minLength = node.path("minLength").asInt(def.minLength());
        boolean requireNumber = node
            .path("requireNumber")
            .asBoolean(def.requireNumber());
        boolean requireSymbol = node
            .path("requireSymbol")
            .asBoolean(def.requireSymbol());
        return new TenantPasswordPolicyDto(
            Math.max(minLength, 1),
            requireNumber,
            requireSymbol
        );
    }

    private static Map<String, Boolean> readFeatureFlags(JsonNode node) {
        if (node.isMissingNode() || !node.isObject()) {
            return Map.of();
        }
        Map<String, Boolean> out = new LinkedHashMap<>();
        node
            .fields()
            .forEachRemaining(entry -> {
                JsonNode value = entry.getValue();
                if (value.isBoolean()) {
                    out.put(entry.getKey(), value.booleanValue());
                }
            });
        return Map.copyOf(out);
    }

    private static List<String> readStringList(JsonNode arrayNode) {
        if (arrayNode == null || !arrayNode.isArray()) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (JsonNode n : arrayNode) {
            if (n.isTextual()) {
                String s = n.asText().trim();
                if (!s.isEmpty()) {
                    out.add(s);
                }
            }
        }
        return List.copyOf(out);
    }

    /**
     * Reads the {@code heroBanners} array (objects with url/publicId fields)
     * and returns just the URLs as a list.
     */
    private static List<String> readBannerUrls(JsonNode arrayNode) {
        if (arrayNode == null || !arrayNode.isArray()) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (JsonNode n : arrayNode) {
            if (n.isObject()) {
                String url = textOrNull(n.get("url"));
                if (url != null) {
                    out.add(url);
                }
            }
        }
        return List.copyOf(out);
    }

    public String mergeBranding(
        String currentSettings,
        BrandingPatchRequest patch
    ) {
        ObjectNode root = parseRoot(currentSettings);
        ObjectNode branding = copyNamespace(root, KEY_BRANDING);
        applyBrandingPatch(branding, patch);
        root.set(KEY_BRANDING, branding);
        return writeRoot(root);
    }

    /**
     * Replaces the {@code branding.logoUrl}/{@code logoPublicId} fields after a
     * Cloudinary upload. Returns the merged settings JSON.
     */
    public String mergeBrandingLogo(
        String currentSettings,
        String secureUrl,
        String publicId
    ) {
        ObjectNode root = parseRoot(currentSettings);
        ObjectNode branding = copyNamespace(root, KEY_BRANDING);
        if (secureUrl == null || secureUrl.isBlank()) {
            branding.remove("logoUrl");
            branding.remove("logoPublicId");
        } else {
            branding.put("logoUrl", secureUrl);
            if (publicId != null && !publicId.isBlank()) {
                branding.put("logoPublicId", publicId.trim());
            } else {
                branding.remove("logoPublicId");
            }
        }
        root.set(KEY_BRANDING, branding);
        return writeRoot(root);
    }

    public String readBrandingLogoPublicId(String currentSettings) {
        if (currentSettings == null || currentSettings.isBlank()) {
            return null;
        }
        try {
            JsonNode root = parseSettingsDocument(currentSettings);
            JsonNode branding = root.path(KEY_BRANDING);
            if (!branding.isObject()) {
                return null;
            }
            return textOrNull(branding.get("logoPublicId"));
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Appends a banner object ({@code {"url": "...", "publicId": "..."}})
     * to the {@code branding.heroBanners} array. Creates the array if it does
     * not exist yet. Returns the merged settings JSON.
     */
    public String mergeBrandingBannerAdd(
        String currentSettings,
        String secureUrl,
        String publicId
    ) {
        ObjectNode root = parseRoot(currentSettings);
        ObjectNode branding = copyNamespace(root, KEY_BRANDING);
        ArrayNode banners;
        JsonNode existing = branding.get("heroBanners");
        if (existing != null && existing.isArray()) {
            banners = (ArrayNode) existing;
        } else {
            banners = objectMapper.createArrayNode();
        }
        ObjectNode entry = objectMapper.createObjectNode();
        entry.put("url", secureUrl);
        entry.put("publicId", publicId != null ? publicId.trim() : "");
        banners.add(entry);
        branding.set("heroBanners", banners);
        root.set(KEY_BRANDING, branding);
        return writeRoot(root);
    }

    /**
     * Removes the banner at the given index from the {@code branding.heroBanners}
     * array. Returns the merged settings JSON.
     */
    public String mergeBrandingBannerRemove(String currentSettings, int index) {
        ObjectNode root = parseRoot(currentSettings);
        ObjectNode branding = copyNamespace(root, KEY_BRANDING);
        JsonNode existing = branding.get("heroBanners");
        if (existing != null && existing.isArray()) {
            ArrayNode banners = (ArrayNode) existing;
            if (index >= 0 && index < banners.size()) {
                banners.remove(index);
            }
            branding.set("heroBanners", banners);
        }
        root.set(KEY_BRANDING, branding);
        return writeRoot(root);
    }

    /**
     * Replaces the {@code branding.heroBanners} array based on the ordered list
     * of URLs. Preserves {@code publicId} for URLs that still exist; drops any
     * banners whose URLs are not in the ordered list.
     */
    public String mergeBrandingBannersReorder(
        String currentSettings,
        List<String> orderedUrls
    ) {
        ObjectNode root = parseRoot(currentSettings);
        ObjectNode branding = copyNamespace(root, KEY_BRANDING);
        // Build a lookup from url → publicId from the existing banners
        Map<String, String> urlToPublicId = new LinkedHashMap<>();
        JsonNode existing = branding.get("heroBanners");
        if (existing != null && existing.isArray()) {
            for (JsonNode n : existing) {
                String url = textOrNull(n.get("url"));
                String pid = textOrNull(n.get("publicId"));
                if (url != null) {
                    urlToPublicId.put(url, pid != null ? pid : "");
                }
            }
        }
        ArrayNode newBanners = objectMapper.createArrayNode();
        for (String url : orderedUrls) {
            if (url == null || url.isBlank()) {
                continue;
            }
            ObjectNode entry = objectMapper.createObjectNode();
            entry.put("url", url.trim());
            entry.put("publicId", urlToPublicId.getOrDefault(url.trim(), ""));
            newBanners.add(entry);
        }
        branding.set("heroBanners", newBanners);
        root.set(KEY_BRANDING, branding);
        return writeRoot(root);
    }

    /**
     * Reads all {@code publicId} values from the {@code branding.heroBanners}
     * array. Returns an empty list if there are no banners.
     */
    public List<String> readBrandingBannerPublicIds(String currentSettings) {
        if (currentSettings == null || currentSettings.isBlank()) {
            return List.of();
        }
        try {
            JsonNode root = parseSettingsDocument(currentSettings);
            JsonNode branding = root.path(KEY_BRANDING);
            if (!branding.isObject()) {
                return List.of();
            }
            JsonNode banners = branding.get("heroBanners");
            if (banners == null || !banners.isArray()) {
                return List.of();
            }
            List<String> ids = new ArrayList<>();
            for (JsonNode n : banners) {
                String pid = textOrNull(n.get("publicId"));
                if (pid != null) {
                    ids.add(pid);
                }
            }
            return List.copyOf(ids);
        } catch (Exception e) {
            return List.of();
        }
    }

    public String mergeBrandingFavicon(
        String currentSettings,
        String secureUrl,
        String publicId
    ) {
        ObjectNode root = parseRoot(currentSettings);
        ObjectNode branding = copyNamespace(root, KEY_BRANDING);
        if (secureUrl == null || secureUrl.isBlank()) {
            branding.remove("faviconUrl");
            branding.remove("faviconPublicId");
        } else {
            branding.put("faviconUrl", secureUrl);
            if (publicId != null && !publicId.isBlank()) {
                branding.put("faviconPublicId", publicId.trim());
            } else {
                branding.remove("faviconPublicId");
            }
        }
        root.set(KEY_BRANDING, branding);
        return writeRoot(root);
    }

    public String readBrandingFaviconPublicId(String currentSettings) {
        if (currentSettings == null || currentSettings.isBlank()) {
            return null;
        }
        try {
            JsonNode root = parseSettingsDocument(currentSettings);
            JsonNode branding = root.path(KEY_BRANDING);
            if (!branding.isObject()) {
                return null;
            }
            return textOrNull(branding.get("faviconPublicId"));
        } catch (Exception e) {
            return null;
        }
    }

    public String readBrandingLogoUrl(String currentSettings) {
        if (currentSettings == null || currentSettings.isBlank()) {
            return null;
        }
        try {
            JsonNode root = parseSettingsDocument(currentSettings);
            JsonNode branding = root.path(KEY_BRANDING);
            if (!branding.isObject()) {
                return null;
            }
            String logo = textOrNull(branding.get("logoUrl"));
            if (logo != null) {
                return logo;
            }
            return textOrNull(branding.get("logoDarkUrl"));
        } catch (Exception e) {
            return null;
        }
    }

    public String mergeBrandingAppIcon(
        String currentSettings,
        String secureUrl,
        String publicId
    ) {
        ObjectNode root = parseRoot(currentSettings);
        ObjectNode branding = copyNamespace(root, KEY_BRANDING);
        if (secureUrl == null || secureUrl.isBlank()) {
            branding.remove("appIconUrl");
            branding.remove("appIconPublicId");
        } else {
            branding.put("appIconUrl", secureUrl);
            if (publicId != null && !publicId.isBlank()) {
                branding.put("appIconPublicId", publicId.trim());
            } else {
                branding.remove("appIconPublicId");
            }
        }
        root.set(KEY_BRANDING, branding);
        return writeRoot(root);
    }

    public String readBrandingAppIconPublicId(String currentSettings) {
        if (currentSettings == null || currentSettings.isBlank()) {
            return null;
        }
        try {
            JsonNode root = parseSettingsDocument(currentSettings);
            JsonNode branding = root.path(KEY_BRANDING);
            if (!branding.isObject()) {
                return null;
            }
            return textOrNull(branding.get("appIconPublicId"));
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Replaces {@code branding.ogImage}/{@code ogImagePublicId} after a
     * Cloudinary upload. Returns the merged settings JSON.
     */
    public String mergeBrandingOgImage(
        String currentSettings,
        String secureUrl,
        String publicId
    ) {
        ObjectNode root = parseRoot(currentSettings);
        ObjectNode branding = copyNamespace(root, KEY_BRANDING);
        if (secureUrl == null || secureUrl.isBlank()) {
            branding.remove("ogImage");
            branding.remove("ogImagePublicId");
        } else {
            branding.put("ogImage", secureUrl);
            if (publicId != null && !publicId.isBlank()) {
                branding.put("ogImagePublicId", publicId.trim());
            } else {
                branding.remove("ogImagePublicId");
            }
        }
        root.set(KEY_BRANDING, branding);
        return writeRoot(root);
    }

    public String readBrandingOgImagePublicId(String currentSettings) {
        if (currentSettings == null || currentSettings.isBlank()) {
            return null;
        }
        try {
            JsonNode root = parseSettingsDocument(currentSettings);
            JsonNode branding = root.path(KEY_BRANDING);
            if (!branding.isObject()) {
                return null;
            }
            return textOrNull(branding.get("ogImagePublicId"));
        } catch (Exception e) {
            return null;
        }
    }

    private void applyBrandingPatch(
        ObjectNode branding,
        BrandingPatchRequest patch
    ) {
        putOrRemoveString(branding, "displayName", patch.displayName());
        putOrRemoveString(branding, "logoUrl", patch.logoUrl());
        putOrRemoveString(branding, "logoPublicId", patch.logoPublicId());
        putOrRemoveString(branding, "logoDarkUrl", patch.logoDarkUrl());
        putOrRemoveString(branding, "logoDarkPublicId", patch.logoDarkPublicId());
        putOrRemoveString(branding, "faviconUrl", patch.faviconUrl());
        if (patch.faviconUrl() != null && patch.faviconUrl().trim().isEmpty()) {
            branding.remove("faviconPublicId");
        }
        putOrRemoveString(branding, "appIconUrl", patch.appIconUrl());
        putOrRemoveString(branding, "appIconPublicId", patch.appIconPublicId());
        if (patch.appIconUrl() != null && patch.appIconUrl().trim().isEmpty()) {
            branding.remove("appIconPublicId");
        }
        putOrRemoveString(branding, "primaryColor", patch.primaryColor());
        putOrRemoveString(branding, "accentColor", patch.accentColor());

        // SEO / social preview fields
        putOrRemoveString(branding, "metaTitle", patch.metaTitle());
        putOrRemoveString(branding, "metaDescription", patch.metaDescription());
        putOrRemoveString(branding, "ogImage", patch.ogImage());
        putOrRemoveString(branding, "ogImagePublicId", patch.ogImagePublicId());
        if (patch.ogImage() != null && patch.ogImage().trim().isEmpty()) {
            branding.remove("ogImagePublicId");
        }
        putOrRemoveString(branding, "metaKeywords", patch.metaKeywords());

        if (patch.logoScale() != null) {
            Double clamped = clampLogoScale(patch.logoScale());
            if (clamped == null) {
                branding.remove("logoScale");
            } else {
                branding.put("logoScale", clamped);
            }
        }

        // Hero banner URLs – reorder via full list (preserves existing publicIds)
        if (patch.heroBannerUrls() != null) {
            if (patch.heroBannerUrls().isEmpty()) {
                branding.remove("heroBanners");
                branding.remove("heroBannerUrls");
            } else {
                // Read existing heroBanners to preserve publicId for matching URLs
                java.util.Map<String, String> urlToPid = new java.util.LinkedHashMap<>();
                JsonNode existingBanners = branding.get("heroBanners");
                if (existingBanners != null && existingBanners.isArray()) {
                    for (JsonNode n : existingBanners) {
                        String eu = textOrNull(n.get("url"));
                        String ep = textOrNull(n.get("publicId"));
                        if (eu != null) {
                            urlToPid.put(eu, ep != null ? ep : "");
                        }
                    }
                }
                ArrayNode arr = objectMapper.createArrayNode();
                for (String url : patch.heroBannerUrls()) {
                    if (url != null && !url.isBlank()) {
                        ObjectNode entry = objectMapper.createObjectNode();
                        entry.put("url", url.trim());
                        entry.put("publicId", urlToPid.getOrDefault(url.trim(), ""));
                        arr.add(entry);
                    }
                }
                branding.set("heroBanners", arr);
                branding.remove("heroBannerUrls");
            }
        }
    }

    /**
     * "{@code null} ignores the field, empty string clears it" semantics that
     * the rest of the patch surface relies on. Trimming is intentional so users
     * can't accidentally smuggle whitespace into branding values.
     */
    private static void putOrRemoveString(
        ObjectNode node,
        String key,
        String value
    ) {
        if (value == null) {
            return;
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            node.remove(key);
        } else {
            node.put(key, trimmed);
        }
    }

    private ObjectNode copyNamespace(ObjectNode root, String key) {
        if (root.has(key) && root.get(key).isObject()) {
            return (ObjectNode) root.get(key).deepCopy();
        }
        return objectMapper.createObjectNode();
    }

    private String writeRoot(ObjectNode root) {
        try {
            return objectMapper.writeValueAsString(root);
        } catch (Exception e) {
            throw new ResponseStatusException(
                HttpStatus.INTERNAL_SERVER_ERROR,
                "Could not save settings"
            );
        }
    }

    public String mergeAndValidate(
        String businessId,
        String currentSettings,
        StorefrontPatchRequest patch
    ) {
        ObjectNode root = parseRoot(currentSettings);
        ObjectNode storefront = copyStorefront(root);
        applyPatch(storefront, patch);
        validateStorefrontForBusiness(businessId, storefront);
        root.set(KEY_STOREFRONT, storefront);
        try {
            return objectMapper.writeValueAsString(root);
        } catch (Exception e) {
            throw new ResponseStatusException(
                HttpStatus.INTERNAL_SERVER_ERROR,
                "Could not save storefront settings"
            );
        }
    }

    public String mergeFeatureFlags(
        String currentSettings,
        FeatureFlagsPatchRequest patch
    ) {
        return mergeFeatureFlags(currentSettings, patch, true);
    }

    /**
     * @param openingCustomizationAllowed when false, a patch cannot hide the
     *        opening screen or put the shop's name on it. A stored choice is
     *        left in place for the day the shop pays.
     */
    public String mergeFeatureFlags(
        String currentSettings,
        FeatureFlagsPatchRequest patch,
        boolean openingCustomizationAllowed
    ) {
        Boolean openingLoader = patch == null ? null : patch.uiOpeningLoader();
        Boolean openingNamed = patch == null ? null : patch.uiOpeningLoaderNamed();
        if (!openingCustomizationAllowed) {
            openingLoader = null;
            openingNamed = null;
        }
        if (patch == null
                || (patch.posDrafts() == null
                        && patch.butcherPosEnabled() == null
                        && patch.posCashierPriceEdit() == null
                        && patch.posCashierCreateProduct() == null
                        && patch.posCashierWeighedToggle() == null
                        && patch.posCashierAddPhoto() == null
                        && patch.posCashierOrderPad() == null
                        && patch.posCashierOrderConfirm() == null
                        && patch.posCashierDrawout() == null
                        && patch.posCashierClearSale() == null
                        && patch.posCashierClearAllSales() == null
                        && patch.posCashierMpesaCode() == null
                        && patch.posCatalogHybrid() == null
                        && patch.shiftsPrefillOpeningFromLastClose() == null
                        && patch.tillListen() == null
                        && patch.hubAlerts() == null
                        && patch.posCashierDrawoutAccess() == null
                        && openingLoader == null
                        && openingNamed == null
                        && patch.shiftsDisabled() == null
                        && patch.shiftsEmailCloseReports() == null
                        && patch.supplierCounterOrders() == null
                        && patch.tillRequireTrusted() == null)) {
            return currentSettings;
        }
        ObjectNode root = parseRoot(currentSettings);
        ObjectNode flags = copyFeatureFlags(root);
        if (patch.posDrafts() != null) {
            applyPosDraftsFlags(flags, patch.posDrafts());
        }
        putFlagIfPresent(flags, FeatureFlagService.FLAG_BUTCHER_POS_ENABLED, patch.butcherPosEnabled());
        putFlagIfPresent(
                flags,
                FeatureFlagService.FLAG_POS_CASHIER_PRICE_EDIT,
                patch.posCashierPriceEdit()
        );
        putFlagIfPresent(
                flags,
                FeatureFlagService.FLAG_POS_CASHIER_CREATE_PRODUCT,
                patch.posCashierCreateProduct()
        );
        putFlagIfPresent(
                flags,
                FeatureFlagService.FLAG_POS_CASHIER_WEIGHED_TOGGLE,
                patch.posCashierWeighedToggle()
        );
        putFlagIfPresent(
                flags,
                FeatureFlagService.FLAG_POS_CASHIER_ADD_PHOTO,
                patch.posCashierAddPhoto()
        );
        putFlagIfPresent(
                flags,
                FeatureFlagService.FLAG_POS_CASHIER_ORDER_PAD,
                patch.posCashierOrderPad()
        );
        putFlagIfPresent(
                flags,
                FeatureFlagService.FLAG_POS_CASHIER_ORDER_CONFIRM,
                patch.posCashierOrderConfirm()
        );
        putFlagIfPresent(
                flags,
                FeatureFlagService.FLAG_POS_CASHIER_DRAWOUT,
                patch.posCashierDrawout()
        );
        putFlagIfPresent(
                flags,
                FeatureFlagService.FLAG_POS_CASHIER_CLEAR_SALE,
                patch.posCashierClearSale()
        );
        putFlagIfPresent(
                flags,
                FeatureFlagService.FLAG_POS_CASHIER_CLEAR_ALL_SALES,
                patch.posCashierClearAllSales()
        );
        putFlagIfPresent(
                flags,
                FeatureFlagService.FLAG_POS_CASHIER_MPESA_CODE,
                patch.posCashierMpesaCode()
        );
        putFlagIfPresent(
                flags,
                FeatureFlagService.FLAG_POS_CATALOG_HYBRID,
                patch.posCatalogHybrid()
        );
        putFlagIfPresent(
                flags,
                FeatureFlagService.FLAG_SHIFTS_PREFILL_OPENING_FROM_LAST_CLOSE,
                patch.shiftsPrefillOpeningFromLastClose()
        );
        putFlagIfPresent(
                flags,
                FeatureFlagService.FLAG_UI_OPENING_LOADER,
                openingLoader
        );
        putFlagIfPresent(
                flags,
                FeatureFlagService.FLAG_UI_OPENING_LOADER_NAMED,
                openingNamed
        );
        putFlagIfPresent(
                flags,
                FeatureFlagService.FLAG_SHIFTS_DISABLED,
                patch.shiftsDisabled()
        );
        putFlagIfPresent(
                flags,
                FeatureFlagService.FLAG_SHIFTS_EMAIL_CLOSE_REPORTS,
                patch.shiftsEmailCloseReports()
        );
        putFlagIfPresent(
                flags,
                FeatureFlagService.FLAG_SUPPLIER_COUNTER_ORDERS,
                patch.supplierCounterOrders()
        );
        putFlagIfPresent(
                flags,
                FeatureFlagService.FLAG_TILL_REQUIRE_TRUSTED,
                patch.tillRequireTrusted()
        );
        if (patch.tillListen() != null) {
            applyTillListenFlags(flags, patch.tillListen());
        }
        if (patch.hubAlerts() != null) {
            applyHubAlertsFlags(flags, patch.hubAlerts());
        }
        root.set(KEY_FEATURES, flags);
        applyCashierDrawoutAccess(root, patch.posCashierDrawoutAccess());
        return writeRoot(root);
    }

    private void applyTillListenFlags(
            ObjectNode flags,
            PosTillListenFeatureFlagsPatch patch
    ) {
        putFlagIfPresent(flags, FeatureFlagService.FLAG_POS_TILL_LISTEN_CHECKOUT, patch.checkout());
        putFlagIfPresent(flags, FeatureFlagService.FLAG_POS_TILL_LISTEN_OPEN_CART, patch.openCart());
        putFlagIfPresent(flags, FeatureFlagService.FLAG_POS_TILL_LISTEN_MPESA, patch.mpesaSelected());
        putFlagIfPresent(flags, FeatureFlagService.FLAG_STOREFRONT_TILL_LISTEN, patch.storefront());
    }

    private void applyHubAlertsFlags(
            ObjectNode flags,
            HubAlertsFeatureFlagsPatch patch
    ) {
        putFlagIfPresent(flags, FeatureFlagService.FLAG_HUB_ALERTS_BEEP_ON_SALE, patch.beepOnSale());
        putFlagIfPresent(flags, FeatureFlagService.FLAG_HUB_ALERTS_BEEP_ON_SUPPLY, patch.beepOnSupply());
    }

    private void applyCashierDrawoutAccess(ObjectNode root, CashierDrawoutAccessPatch patch) {
        if (patch == null || (patch.scope() == null && patch.userIds() == null)) {
            return;
        }
        ObjectNode node;
        if (root.has(KEY_CASHIER_DRAWOUT) && root.get(KEY_CASHIER_DRAWOUT).isObject()) {
            node = (ObjectNode) root.get(KEY_CASHIER_DRAWOUT).deepCopy();
        } else {
            node = objectMapper.createObjectNode();
            node.put("scope", CashierDrawoutAccessResponse.SCOPE_ALL);
            node.set("userIds", objectMapper.createArrayNode());
        }
        if (patch.scope() != null) {
            String scope = patch.scope().trim().toLowerCase();
            node.put(
                    "scope",
                    CashierDrawoutAccessResponse.SCOPE_SELECTED.equals(scope)
                            ? CashierDrawoutAccessResponse.SCOPE_SELECTED
                            : CashierDrawoutAccessResponse.SCOPE_ALL
            );
        }
        if (patch.userIds() != null) {
            ArrayNode arr = objectMapper.createArrayNode();
            LinkedHashSet<String> seen = new LinkedHashSet<>();
            for (String raw : patch.userIds()) {
                if (raw == null) {
                    continue;
                }
                String id = raw.trim();
                if (id.isEmpty() || !seen.add(id)) {
                    continue;
                }
                try {
                    UUID.fromString(id);
                } catch (IllegalArgumentException ex) {
                    continue;
                }
                arr.add(id);
            }
            node.set("userIds", arr);
        }
        root.set(KEY_CASHIER_DRAWOUT, node);
    }

    private ObjectNode copyFeatureFlags(ObjectNode root) {
        if (root.has(KEY_FEATURES) && root.get(KEY_FEATURES).isObject()) {
            return (ObjectNode) root.get(KEY_FEATURES).deepCopy();
        }
        return objectMapper.createObjectNode();
    }

    private void applyPosDraftsFlags(
        ObjectNode flags,
        PosDraftsFeatureFlagsPatch patch
    ) {
        putFlagIfPresent(flags, FeatureFlagService.FLAG_POS_DRAFTS_ENABLED, patch.enabled());
        putFlagIfPresent(flags, FeatureFlagService.FLAG_POS_DRAFTS_UI_VISIBLE, patch.uiVisible());
        putFlagIfPresent(
            flags,
            FeatureFlagService.FLAG_POS_DRAFTS_SHADOW_WRITES,
            patch.shadowWrites()
        );
        putFlagIfPresent(
            flags,
            FeatureFlagService.FLAG_POS_DRAFTS_OFFLINE_MIRROR,
            patch.offlineMirror()
        );
        putFlagIfPresent(
            flags,
            FeatureFlagService.FLAG_POS_SCAN_TO_CART,
            patch.scanToCart()
        );
    }

    private static void putFlagIfPresent(ObjectNode flags, String key, Boolean value) {
        if (value != null) {
            flags.put(key, value);
        }
    }

    private ObjectNode parseRoot(String currentSettings) {
        if (currentSettings == null || currentSettings.isBlank()) {
            return objectMapper.createObjectNode();
        }
        try {
            JsonNode root = parseSettingsDocument(currentSettings);
            return root.isObject()
                ? (ObjectNode) root
                : objectMapper.createObjectNode();
        } catch (Exception e) {
            return objectMapper.createObjectNode();
        }
    }

    /**
     * Some JDBC JSON mappings return a JSON string document; unwrap to the embedded object.
     */
    private JsonNode parseSettingsDocument(String raw)
        throws JsonProcessingException {
        JsonNode n = objectMapper.readTree(raw);
        if (n.isTextual()) {
            return objectMapper.readTree(n.asText());
        }
        return n;
    }

    private ObjectNode copyStorefront(ObjectNode root) {
        if (root.has(KEY_STOREFRONT) && root.get(KEY_STOREFRONT).isObject()) {
            return (ObjectNode) root.get(KEY_STOREFRONT).deepCopy();
        }
        return objectMapper.createObjectNode();
    }

    private void applyPatch(
        ObjectNode storefront,
        StorefrontPatchRequest patch
    ) {
        if (patch.enabled() != null) {
            storefront.put("enabled", patch.enabled());
        }
        if (patch.catalogBranchId() != null) {
            String id = patch.catalogBranchId().trim();
            if (id.isEmpty()) {
                storefront.remove("catalogBranchId");
            } else {
                storefront.put("catalogBranchId", id);
            }
        }
        if (patch.label() != null) {
            String label = patch.label().trim();
            if (label.isEmpty()) {
                storefront.remove("label");
            } else {
                storefront.put("label", label);
            }
        }
        if (patch.announcement() != null) {
            String ann = patch.announcement().trim();
            if (ann.isEmpty()) {
                storefront.remove("announcement");
            } else {
                storefront.put("announcement", ann);
            }
        }
        if (patch.featuredItemIds() != null) {
            if (patch.featuredItemIds().isEmpty()) {
                storefront.remove("featuredItemIds");
            } else {
                ArrayNode arr = objectMapper.createArrayNode();
                for (String raw : patch.featuredItemIds()) {
                    if (raw != null && !raw.isBlank()) {
                        arr.add(raw.trim());
                    }
                }
                storefront.set("featuredItemIds", arr);
            }
        }
        if (patch.deliveryAreas() != null) {
            ArrayNode arr = objectMapper.createArrayNode();
            for (DeliveryAreaDto area : patch.deliveryAreas()) {
                if (area == null) {
                    continue;
                }
                String name = area.name() == null ? "" : area.name().trim();
                if (name.isEmpty()) {
                    continue;
                }
                String id = area.id() == null ? "" : area.id().trim();
                if (id.isEmpty()) {
                    id = UUID.randomUUID().toString();
                }
                ObjectNode node = objectMapper.createObjectNode();
                node.put("id", id);
                node.put("name", name);
                node.put("active", area.active());
                arr.add(node);
            }
            // Explicit empty list = no served areas (does not fall back to seed).
            storefront.set("deliveryAreas", arr);
        }
        if (patch.storeThemeId() != null) {
            String themeId = patch.storeThemeId().trim();
            if (themeId.isEmpty()) {
                storefront.remove("storeThemeId");
            } else {
                storefront.put("storeThemeId", themeId);
            }
        }
        if (patch.landingTemplateId() != null) {
            String landingId = patch.landingTemplateId().trim();
            if (landingId.isEmpty()) {
                storefront.remove("landingTemplateId");
            } else {
                storefront.put("landingTemplateId", landingId);
            }
        }
        if (patch.landingContent() != null) {
            LandingContentDto content = patch.landingContent();
            boolean allEmpty = landingContentEmpty(content);
            if (allEmpty) {
                storefront.remove("landingContent");
            } else {
                ObjectNode node = objectMapper.createObjectNode();
                putTextIfPresent(node, "headline", content.headline());
                putTextIfPresent(node, "subheadline", content.subheadline());
                putTextIfPresent(node, "phone", content.phone());
                putTextIfPresent(node, "whatsapp", content.whatsapp());
                putTextIfPresent(node, "hours", content.hours());
                putTextIfPresent(node, "address", content.address());
                putTextIfPresent(node, "ctaLabel", content.ctaLabel());
                putTextIfPresent(node, "vitrineImageUrl", content.vitrineImageUrl());
                putTextIfPresent(node, "storyImageUrl", content.storyImageUrl());
                putTextIfPresent(node, "visitImageUrl", content.visitImageUrl());
                putTextIfPresent(node, "storyTitle", content.storyTitle());
                putTextIfPresent(node, "storyBody", content.storyBody());
                putTextIfPresent(node, "storyQuote", content.storyQuote());
                putTextIfPresent(node, "carryTitle", content.carryTitle());
                putTextIfPresent(node, "carryLead", content.carryLead());
                putTextIfPresent(node, "visitTitle", content.visitTitle());
                putTextIfPresent(node, "holdAtCounterNote", content.holdAtCounterNote());
                putTextIfPresent(node, "contactTitle", content.contactTitle());
                putTextIfPresent(node, "contactBody", content.contactBody());
                putTextIfPresent(node, "secondaryCtaLabel", content.secondaryCtaLabel());
                putTextIfPresent(node, "navStoryLabel", content.navStoryLabel());
                putTextIfPresent(node, "navCarryLabel", content.navCarryLabel());
                putTextIfPresent(node, "navVisitLabel", content.navVisitLabel());
                putTextIfPresent(node, "navContactLabel", content.navContactLabel());
                putLandingHighlightsIfPresent(node, content.highlights());
                putTextIfPresent(node, "posterTagline", content.posterTagline());
                putTextIfPresent(node, "posterEditionText", content.posterEditionText());
                putTextIfPresent(node, "posterSpineText", content.posterSpineText());
                putTextIfPresent(node, "posterBadgeLabel", content.posterBadgeLabel());
                putTextIfPresent(node, "posterContactLead", content.posterContactLead());
                putTextIfPresent(node, "posterSecondaryImageUrl", content.posterSecondaryImageUrl());
                putTextIfPresent(node, "posterTone", content.posterTone());
                storefront.set("landingContent", node);
            }
        }
        if (patch.designJson() != null) {
            String raw = patch.designJson().trim();
            if (raw.isEmpty()) {
                storefront.remove("designJson");
            } else {
                try {
                    JsonNode parsed = parseSettingsDocument(raw);
                    if (!parsed.isObject()) {
                        throw new ResponseStatusException(
                            HttpStatus.BAD_REQUEST,
                            "designJson must be a JSON object"
                        );
                    }
                    storefront.put("designJson", raw);
                } catch (JsonProcessingException e) {
                    throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "designJson must be valid JSON"
                    );
                }
            }
        }
        if (patch.whatsappCheckout() != null) {
            WhatsAppCheckoutSettings wa = patch.whatsappCheckout();
            boolean allEmpty = isBlank(wa.number())
                && isBlank(wa.mode())
                && isBlank(wa.greeting())
                && wa.expiryMins() == null;
            if (allEmpty) {
                storefront.remove("whatsappCheckout");
            } else {
                ObjectNode node = objectMapper.createObjectNode();
                putTextIfPresent(node, "number", wa.number());
                putTextIfPresent(node, "mode", wa.mode());
                putTextIfPresent(node, "greeting", wa.greeting());
                if (wa.expiryMins() != null) {
                    node.put("expiryMins", wa.expiryMins());
                }
                storefront.set("whatsappCheckout", node);
            }
        }
    }

    private void validateStorefrontForBusiness(
        String businessId,
        ObjectNode storefront
    ) {
        if (readEnabled(storefront)) {
            String branchId = textOrNull(storefront.get("catalogBranchId"));
            if (branchId == null) {
                throw badRequest(
                    "Catalog branch is required when the online storefront is enabled"
                );
            }
            Branch branch = branchRepository
                .findByIdAndBusinessIdAndDeletedAtIsNull(branchId, businessId)
                .orElseThrow(() ->
                    badRequest("Catalog branch not found for this business")
                );
            if (!branch.isActive()) {
                throw badRequest("Catalog branch must be active");
            }
        }
        String storeThemeId = textOrNull(storefront.get("storeThemeId"));
        if (storeThemeId != null && !StorefrontTemplateIds.isValidStoreThemeId(storeThemeId)) {
            throw badRequest("Unknown storeThemeId: " + storeThemeId);
        }
        String landingTemplateId = textOrNull(storefront.get("landingTemplateId"));
        if (
            landingTemplateId != null
                && !StorefrontTemplateIds.isValidLandingTemplateId(landingTemplateId)
        ) {
            throw badRequest("Unknown landingTemplateId: " + landingTemplateId);
        }

        JsonNode wa = storefront.get("whatsappCheckout");
        if (wa != null && !wa.isNull()) {
            if (!wa.isObject()) {
                throw badRequest("whatsappCheckout must be an object");
            }
            String mode = textOrNull(wa.get("mode"));
            if (mode != null && !WhatsAppCheckoutSettings.isValidMode(mode)) {
                throw badRequest("whatsappCheckout.mode must be off, fallback, or always");
            }
            JsonNode expiry = wa.get("expiryMins");
            if (expiry != null && !expiry.isNull()) {
                if (!expiry.canConvertToInt()) {
                    throw badRequest("whatsappCheckout.expiryMins must be a whole number");
                }
                int mins = expiry.asInt();
                if (mins < 15 || mins > 10080) {
                    throw badRequest("whatsappCheckout.expiryMins must be between 15 and 10080");
                }
            }
        }

        JsonNode featured = storefront.get("featuredItemIds");
        if (featured != null && !featured.isNull()) {
            if (!featured.isArray()) {
                throw badRequest("featuredItemIds must be an array");
            }
            if (featured.size() > 12) {
                throw badRequest("At most 12 featured item ids are allowed");
            }
            List<String> parsed = new ArrayList<>();
            for (JsonNode n : featured) {
                if (!n.isTextual()) {
                    throw badRequest("Each featured item id must be a string UUID");
                }
                String v = n.asText().trim();
                try {
                    UUID.fromString(v);
                } catch (IllegalArgumentException e) {
                    throw badRequest("Invalid featured item id: " + v);
                }
                parsed.add(v);
            }
            ArrayNode normalized = objectMapper.createArrayNode();
            for (String id : parsed) {
                normalized.add(id);
            }
            storefront.set("featuredItemIds", normalized);
        }

        JsonNode areas = storefront.get("deliveryAreas");
        if (areas == null || areas.isNull()) {
            return;
        }
        if (!areas.isArray()) {
            throw badRequest("deliveryAreas must be an array");
        }
        if (areas.size() > 100) {
            throw badRequest("At most 100 delivery areas are allowed");
        }
        ArrayNode normalizedAreas = objectMapper.createArrayNode();
        for (JsonNode n : areas) {
            if (!n.isObject()) {
                throw badRequest("Each delivery area must be an object");
            }
            String id = textOrNull(n.get("id"));
            String name = textOrNull(n.get("name"));
            if (name == null) {
                throw badRequest("Each delivery area requires a name");
            }
            if (name.length() > 80) {
                throw badRequest("Delivery area name must be at most 80 characters");
            }
            if (id == null) {
                id = UUID.randomUUID().toString();
            } else {
                try {
                    UUID.fromString(id);
                } catch (IllegalArgumentException e) {
                    throw badRequest("Invalid delivery area id: " + id);
                }
            }
            boolean active = true;
            JsonNode activeNode = n.get("active");
            if (activeNode != null && !activeNode.isNull()) {
                if (activeNode.isBoolean()) {
                    active = activeNode.booleanValue();
                } else if (activeNode.isTextual()) {
                    active = Boolean.parseBoolean(activeNode.asText().trim());
                }
            }
            ObjectNode node = objectMapper.createObjectNode();
            node.put("id", id);
            node.put("name", name);
            node.put("active", active);
            normalizedAreas.add(node);
        }
        storefront.set("deliveryAreas", normalizedAreas);
    }

    private static ResponseStatusException badRequest(String msg) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, msg);
    }

    private static boolean readEnabled(JsonNode storefront) {
        JsonNode n = storefront.get("enabled");
        if (n == null || n.isNull()) {
            return false;
        }
        if (n.isBoolean()) {
            return n.booleanValue();
        }
        if (n.isTextual()) {
            return Boolean.parseBoolean(n.asText().trim());
        }
        if (n.isNumber()) {
            return n.intValue() != 0;
        }
        return false;
    }

    private static String textOrNull(JsonNode node) {
        if (node == null || node.isNull() || !node.isTextual()) {
            return null;
        }
        String s = node.asText().trim();
        return s.isEmpty() ? null : s;
    }

    private static Double doubleOrNull(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return null;
        }
        if (node.isNumber()) {
            return node.asDouble();
        }
        if (node.isTextual()) {
            try {
                return Double.parseDouble(node.asText().trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    /** Header logo scale: 0.5–2.5, two decimals. {@code null} means theme default (1). */
    private static Double clampLogoScale(Double raw) {
        if (raw == null || !Double.isFinite(raw)) {
            return null;
        }
        double stepped = Math.round(raw / 0.05) * 0.05;
        double clamped = Math.min(2.5, Math.max(0.5, stepped));
        return Math.round(clamped * 100.0) / 100.0;
    }

    /**
     * "Orders on WhatsApp" settings; {@code landingWhatsapp} is the read-time
     * fallback for merchants who configured a Milk Run number before the
     * first-class setting existed (scope §7 migration).
     */
    private static WhatsAppCheckoutSettings readWhatsAppCheckout(
        JsonNode node,
        String landingWhatsapp
    ) {
        String number = null;
        String mode = null;
        String greeting = null;
        Integer expiryMins = null;
        if (node != null && !node.isNull() && node.isObject()) {
            number = textOrNull(node.get("number"));
            mode = textOrNull(node.get("mode"));
            greeting = textOrNull(node.get("greeting"));
            JsonNode expiry = node.get("expiryMins");
            if (expiry != null && expiry.canConvertToInt()) {
                expiryMins = expiry.asInt();
            }
        }
        if (number == null) {
            number = landingWhatsapp;
        }
        if (number == null) {
            return null;
        }
        if (mode == null) {
            mode = WhatsAppCheckoutSettings.MODE_FALLBACK;
        }
        if (expiryMins == null) {
            expiryMins = WhatsAppCheckoutSettings.DEFAULT_EXPIRY_MINS;
        }
        return new WhatsAppCheckoutSettings(number, mode, greeting, expiryMins);
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static void putTextIfPresent(ObjectNode node, String key, String value) {
        if (value != null && !value.isBlank()) {
            node.put(key, value.trim());
        }
    }

    private static LandingContentDto readLandingContent(JsonNode node) {
        if (node == null || node.isNull() || !node.isObject()) {
            return null;
        }
        String headline = textOrNull(node.get("headline"));
        String subheadline = textOrNull(node.get("subheadline"));
        String phone = textOrNull(node.get("phone"));
        String whatsapp = textOrNull(node.get("whatsapp"));
        String hours = textOrNull(node.get("hours"));
        String address = textOrNull(node.get("address"));
        String ctaLabel = textOrNull(node.get("ctaLabel"));
        String vitrineImageUrl = textOrNull(node.get("vitrineImageUrl"));
        String storyImageUrl = textOrNull(node.get("storyImageUrl"));
        String visitImageUrl = textOrNull(node.get("visitImageUrl"));
        String storyTitle = textOrNull(node.get("storyTitle"));
        String storyBody = textOrNull(node.get("storyBody"));
        String storyQuote = textOrNull(node.get("storyQuote"));
        String carryTitle = textOrNull(node.get("carryTitle"));
        String carryLead = textOrNull(node.get("carryLead"));
        String visitTitle = textOrNull(node.get("visitTitle"));
        String holdAtCounterNote = textOrNull(node.get("holdAtCounterNote"));
        String contactTitle = textOrNull(node.get("contactTitle"));
        String contactBody = textOrNull(node.get("contactBody"));
        String secondaryCtaLabel = textOrNull(node.get("secondaryCtaLabel"));
        String navStoryLabel = textOrNull(node.get("navStoryLabel"));
        String navCarryLabel = textOrNull(node.get("navCarryLabel"));
        String navVisitLabel = textOrNull(node.get("navVisitLabel"));
        String navContactLabel = textOrNull(node.get("navContactLabel"));
        List<LandingHighlightDto> highlights = readLandingHighlights(node.get("highlights"));
        String posterTagline = textOrNull(node.get("posterTagline"));
        String posterEditionText = textOrNull(node.get("posterEditionText"));
        String posterSpineText = textOrNull(node.get("posterSpineText"));
        String posterBadgeLabel = textOrNull(node.get("posterBadgeLabel"));
        String posterContactLead = textOrNull(node.get("posterContactLead"));
        String posterSecondaryImageUrl = textOrNull(node.get("posterSecondaryImageUrl"));
        String posterTone = textOrNull(node.get("posterTone"));
        LandingContentDto dto =
            new LandingContentDto(
                headline,
                subheadline,
                phone,
                whatsapp,
                hours,
                address,
                ctaLabel,
                vitrineImageUrl,
                storyImageUrl,
                visitImageUrl,
                storyTitle,
                storyBody,
                storyQuote,
                carryTitle,
                carryLead,
                visitTitle,
                holdAtCounterNote,
                contactTitle,
                contactBody,
                secondaryCtaLabel,
                navStoryLabel,
                navCarryLabel,
                navVisitLabel,
                navContactLabel,
                highlights.isEmpty() ? null : highlights,
                posterTagline,
                posterEditionText,
                posterSpineText,
                posterBadgeLabel,
                posterContactLead,
                posterSecondaryImageUrl,
                posterTone
            );
        return landingContentEmpty(dto) ? null : dto;
    }

    private static boolean landingContentEmpty(LandingContentDto content) {
        if (content == null) {
            return true;
        }
        return isBlank(content.headline())
            && isBlank(content.subheadline())
            && isBlank(content.phone())
            && isBlank(content.whatsapp())
            && isBlank(content.hours())
            && isBlank(content.address())
            && isBlank(content.ctaLabel())
            && isBlank(content.vitrineImageUrl())
            && isBlank(content.storyImageUrl())
            && isBlank(content.visitImageUrl())
            && isBlank(content.storyTitle())
            && isBlank(content.storyBody())
            && isBlank(content.storyQuote())
            && isBlank(content.carryTitle())
            && isBlank(content.carryLead())
            && isBlank(content.visitTitle())
            && isBlank(content.holdAtCounterNote())
            && isBlank(content.contactTitle())
            && isBlank(content.contactBody())
            && isBlank(content.secondaryCtaLabel())
            && isBlank(content.navStoryLabel())
            && isBlank(content.navCarryLabel())
            && isBlank(content.navVisitLabel())
            && isBlank(content.navContactLabel())
            && (content.highlights() == null || content.highlights().isEmpty())
            && isBlank(content.posterTagline())
            && isBlank(content.posterEditionText())
            && isBlank(content.posterSpineText())
            && isBlank(content.posterBadgeLabel())
            && isBlank(content.posterContactLead())
            && isBlank(content.posterSecondaryImageUrl())
            && isBlank(content.posterTone());
    }

    private static List<LandingHighlightDto> readLandingHighlights(JsonNode arrayNode) {
        if (arrayNode == null || !arrayNode.isArray()) {
            return List.of();
        }
        List<LandingHighlightDto> out = new ArrayList<>();
        for (JsonNode n : arrayNode) {
            if (n == null || !n.isObject()) {
                continue;
            }
            String title = textOrNull(n.get("title"));
            if (title == null) {
                continue;
            }
            out.add(
                new LandingHighlightDto(
                    title,
                    textOrNull(n.get("note")),
                    textOrNull(n.get("imageUrl"))
                )
            );
        }
        return out;
    }

    private static void putLandingHighlightsIfPresent(
        ObjectNode node,
        List<LandingHighlightDto> highlights
    ) {
        if (highlights == null || highlights.isEmpty()) {
            return;
        }
        ArrayNode array = node.putArray("highlights");
        for (LandingHighlightDto highlight : highlights) {
            if (highlight == null || isBlank(highlight.title())) {
                continue;
            }
            ObjectNode item = array.addObject();
            putTextIfPresent(item, "title", highlight.title());
            putTextIfPresent(item, "note", highlight.note());
            putTextIfPresent(item, "imageUrl", highlight.imageUrl());
        }
        if (array.isEmpty()) {
            node.remove("highlights");
        }
    }

    private static List<String> readFeaturedIds(JsonNode arrayNode) {
        if (arrayNode == null || !arrayNode.isArray()) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (JsonNode n : arrayNode) {
            if (n.isTextual()) {
                String s = n.asText().trim();
                if (!s.isEmpty()) {
                    out.add(s);
                }
            }
        }
        return List.copyOf(out);
    }

    /**
     * Missing key → seed defaults. Explicit empty array → empty (admin cleared).
     */
    private static List<DeliveryAreaDto> readDeliveryAreas(JsonNode arrayNode) {
        if (arrayNode == null || arrayNode.isNull() || arrayNode.isMissingNode()) {
            return DeliveryAreaDefaults.seed();
        }
        if (!arrayNode.isArray()) {
            return DeliveryAreaDefaults.seed();
        }
        if (arrayNode.isEmpty()) {
            return List.of();
        }
        List<DeliveryAreaDto> out = new ArrayList<>();
        for (JsonNode n : arrayNode) {
            if (!n.isObject()) {
                continue;
            }
            String name = textOrNull(n.get("name"));
            if (name == null) {
                continue;
            }
            String id = textOrNull(n.get("id"));
            if (id == null) {
                id = UUID.randomUUID().toString();
            }
            boolean active = true;
            JsonNode activeNode = n.get("active");
            if (activeNode != null && activeNode.isBoolean()) {
                active = activeNode.booleanValue();
            }
            out.add(new DeliveryAreaDto(id, name, active));
        }
        return List.copyOf(out);
    }
}
