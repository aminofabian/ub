package zelisline.ub.tenancy.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;

import zelisline.ub.tenancy.api.dto.FeatureFlagsPatchRequest;
import zelisline.ub.tenancy.repository.BranchRepository;

class StorefrontSettingsServiceFeatureFlagTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final BranchRepository branchRepository = mock(BranchRepository.class);
    private final StorefrontSettingsService service = new StorefrontSettingsService(objectMapper, branchRepository);

    private static FeatureFlagsPatchRequest flags(
            Boolean butcher,
            Boolean priceEdit,
            Boolean createProduct,
            Boolean weighed,
            Boolean addPhoto,
            Boolean orderPad,
            Boolean orderConfirm,
            Boolean drawout,
            Boolean catalogHybrid,
            Boolean shiftPrefill,
            zelisline.ub.tenancy.api.dto.PosTillListenFeatureFlagsPatch tillListen,
            zelisline.ub.tenancy.api.dto.HubAlertsFeatureFlagsPatch hubAlerts
    ) {
        return new FeatureFlagsPatchRequest(
                null,
                butcher,
                priceEdit,
                createProduct,
                weighed,
                addPhoto,
                orderPad,
                orderConfirm,
                drawout,
                null,
                null,
                null,
                catalogHybrid,
                shiftPrefill,
                tillListen,
                hubAlerts,
                null,
                null,
                null,
                null);
    }

    /** Patch that sets only the shop-name sign. */
    private static FeatureFlagsPatchRequest openingNamed(Boolean named) {
        return new FeatureFlagsPatchRequest(
                null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, named);
    }

    /** Patch that sets only {@code uiOpeningLoader}; every other component stays absent. */
    private static FeatureFlagsPatchRequest openingLoader(Boolean enabled) {
        return new FeatureFlagsPatchRequest(
                null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null,
                null,
                enabled,
                null,
                null);
    }

    /** Patch that sets only {@code shiftsDisabled}; every other component stays absent. */
    private static FeatureFlagsPatchRequest shiftsDisabled(Boolean disabled) {
        return new FeatureFlagsPatchRequest(
                null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null,
                null,
                null,
                disabled,
                null);
    }

    /** Patch that sets only {@code tillRequireTrusted}. */
    private static FeatureFlagsPatchRequest tillRequireTrusted(Boolean required) {
        return new FeatureFlagsPatchRequest(
                null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null,
                null,
                null,
                null,
                null,
                null,
                required);
    }

    @Test
    void mergeFeatureFlags_enablesButcherPos() throws Exception {
        String merged = service.mergeFeatureFlags(
                "{}",
                flags(true, null, null, null, null, null, null, null, null, null, null, null));

        assertThat(objectMapper.readTree(merged).path("featureFlags").path("butcher_pos.enabled").asBoolean())
                .isTrue();
    }

    @Test
    void mergeFeatureFlags_disablesButcherPos() throws Exception {
        String merged = service.mergeFeatureFlags(
                "{\"featureFlags\":{\"butcher_pos.enabled\":true}}",
                flags(false, null, null, null, null, null, null, null, null, null, null, null));

        assertThat(objectMapper.readTree(merged).path("featureFlags").path("butcher_pos.enabled").asBoolean())
                .isFalse();
    }

    @Test
    void mergeFeatureFlags_preservesExistingFlags() throws Exception {
        String merged = service.mergeFeatureFlags(
                "{\"featureFlags\":{\"pos_drafts.enabled\":true}}",
                flags(true, null, null, null, null, null, null, null, null, null, null, null));

        assertThat(objectMapper.readTree(merged).path("featureFlags").path("butcher_pos.enabled").asBoolean())
                .isTrue();
        assertThat(objectMapper.readTree(merged).path("featureFlags").path("pos_drafts.enabled").asBoolean())
                .isTrue();
    }

    @Test
    void mergeFeatureFlags_enablesCashierCapabilities() throws Exception {
        String merged = service.mergeFeatureFlags(
                "{}",
                flags(null, true, true, true, true, true, true, true, null, null, null, null));

        assertThat(objectMapper.readTree(merged).path("featureFlags").path("pos.cashier_price_edit").asBoolean())
                .isTrue();
        assertThat(objectMapper.readTree(merged).path("featureFlags").path("pos.cashier_create_product").asBoolean())
                .isTrue();
        assertThat(objectMapper.readTree(merged).path("featureFlags").path("pos.cashier_weighed_toggle").asBoolean())
                .isTrue();
        assertThat(objectMapper.readTree(merged).path("featureFlags").path("pos.cashier_add_photo").asBoolean())
                .isTrue();
        assertThat(objectMapper.readTree(merged).path("featureFlags").path("pos.cashier_order_pad").asBoolean())
                .isTrue();
        assertThat(objectMapper.readTree(merged).path("featureFlags").path("pos.cashier_order_confirm").asBoolean())
                .isTrue();
        assertThat(objectMapper.readTree(merged).path("featureFlags").path("pos.cashier_drawout").asBoolean())
                .isTrue();
    }

    @Test
    void mergeFeatureFlags_enablesMpesaTransactionCode() throws Exception {
        String merged = service.mergeFeatureFlags(
                "{}",
                new FeatureFlagsPatchRequest(
                        null, null, null, null, null, null, null, null,
                        null, null, null, true, null, null, null, null,
                        null, null, null, null));

        assertThat(objectMapper.readTree(merged).path("featureFlags").path("pos.cashier_mpesa_code").asBoolean())
                .isTrue();
    }

    @Test
    void mergeFeatureFlags_enablesCatalogHybrid() throws Exception {
        String merged = service.mergeFeatureFlags(
                "{}",
                flags(null, null, null, null, null, null, null, null, true, null, null, null));

        assertThat(objectMapper.readTree(merged).path("featureFlags").path("pos.catalog_hybrid").asBoolean())
                .isTrue();
    }

    @Test
    void mergeFeatureFlags_enablesShiftPrefillOpeningFromLastClose() throws Exception {
        String merged = service.mergeFeatureFlags(
                "{}",
                flags(null, null, null, null, null, null, null, null, null, true, null, null));

        assertThat(objectMapper.readTree(merged)
                        .path("featureFlags")
                        .path("shifts.prefill_opening_from_last_close")
                        .asBoolean())
                .isTrue();
    }

    @Test
    void mergeFeatureFlags_enablesHubAlerts() throws Exception {
        String merged = service.mergeFeatureFlags(
                "{}",
                flags(
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        new zelisline.ub.tenancy.api.dto.HubAlertsFeatureFlagsPatch(true, false)));

        assertThat(objectMapper.readTree(merged)
                        .path("featureFlags")
                        .path("hub.alerts.beep_on_sale")
                        .asBoolean())
                .isTrue();
        assertThat(objectMapper.readTree(merged)
                        .path("featureFlags")
                        .path("hub.alerts.beep_on_supply")
                        .asBoolean())
                .isFalse();
    }

    @Test
    void mergeFeatureFlags_nullPatch_returnsCurrentSettings() {
        String current = "{\"featureFlags\":{}}";
        assertThat(service.mergeFeatureFlags(current, null)).isEqualTo(current);
    }

    @Test
    void mergeFeatureFlags_savesCashierDrawoutAllowlist() throws Exception {
        String merged = service.mergeFeatureFlags(
                "{}",
                new FeatureFlagsPatchRequest(
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        true,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        new zelisline.ub.tenancy.api.dto.CashierDrawoutAccessPatch(
                                "selected",
                                java.util.List.of("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa")),
                        null,
                        null,
                        null));

        var tree = objectMapper.readTree(merged);
        assertThat(tree.path("featureFlags").path("pos.cashier_drawout").asBoolean()).isTrue();
        assertThat(tree.path("cashierDrawout").path("scope").asText()).isEqualTo("selected");
        assertThat(tree.path("cashierDrawout").path("userIds").get(0).asText())
                .isEqualTo("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");
        assertThat(service.readCashierDrawoutAccess(merged).allowsUser(
                "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa")).isTrue();
        assertThat(service.readCashierDrawoutAccess(merged).allowsUser(
                "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb")).isFalse();
    }

    @Test
    void mergeFeatureFlags_turnsOffOpeningLoader() throws Exception {
        String merged = service.mergeFeatureFlags("{}", openingLoader(false));

        var flags = objectMapper.readTree(merged).path("featureFlags");
        assertThat(flags.has("ui.opening_loader")).isTrue();
        assertThat(flags.path("ui.opening_loader").asBoolean(true)).isFalse();
    }

    @Test
    void mergeFeatureFlags_turnsOpeningLoaderBackOn() throws Exception {
        String merged = service.mergeFeatureFlags(
                "{\"featureFlags\":{\"ui.opening_loader\":false}}",
                openingLoader(true));

        assertThat(objectMapper.readTree(merged)
                        .path("featureFlags")
                        .path("ui.opening_loader")
                        .asBoolean())
                .isTrue();
    }

    @Test
    void mergeFeatureFlags_openingLoaderPatchKeepsOtherFlags() throws Exception {
        String merged = service.mergeFeatureFlags(
                "{\"featureFlags\":{\"pos_drafts.enabled\":true,\"butcher_pos.enabled\":true}}",
                openingLoader(false));

        var flags = objectMapper.readTree(merged).path("featureFlags");
        assertThat(flags.path("pos_drafts.enabled").asBoolean()).isTrue();
        assertThat(flags.path("butcher_pos.enabled").asBoolean()).isTrue();
        assertThat(flags.path("ui.opening_loader").asBoolean(true)).isFalse();
    }

    @Test
    void mergeFeatureFlags_turnsShiftsOff() throws Exception {
        String merged = service.mergeFeatureFlags("{}", shiftsDisabled(true));

        var flags = objectMapper.readTree(merged).path("featureFlags");
        assertThat(flags.has("shifts.disabled")).isTrue();
        assertThat(flags.path("shifts.disabled").asBoolean()).isTrue();
    }

    @Test
    void mergeFeatureFlags_turnsShiftsBackOn() throws Exception {
        String merged = service.mergeFeatureFlags(
                "{\"featureFlags\":{\"shifts.disabled\":true}}",
                shiftsDisabled(false));

        assertThat(objectMapper.readTree(merged)
                        .path("featureFlags")
                        .path("shifts.disabled")
                        .asBoolean(true))
                .isFalse();
    }

    @Test
    void mergeFeatureFlags_shiftsPatchKeepsOtherFlags() throws Exception {
        String merged = service.mergeFeatureFlags(
                "{\"featureFlags\":{\"pos_drafts.enabled\":true,"
                        + "\"shifts.prefill_opening_from_last_close\":true}}",
                shiftsDisabled(true));

        var flags = objectMapper.readTree(merged).path("featureFlags");
        assertThat(flags.path("pos_drafts.enabled").asBoolean()).isTrue();
        assertThat(flags.path("shifts.prefill_opening_from_last_close").asBoolean()).isTrue();
        assertThat(flags.path("shifts.disabled").asBoolean()).isTrue();
    }

    @Test
    void mergeFeatureFlags_otherPatchesDoNotWriteShiftsDisabled() throws Exception {
        // Shops that never touched the switch keep the default (shifts required),
        // so an unrelated save must not write the key.
        String merged = service.mergeFeatureFlags(
                "{}",
                flags(true, null, null, null, null, null, null, null, null, null, null, null));

        assertThat(objectMapper.readTree(merged).path("featureFlags").has("shifts.disabled")).isFalse();
    }

    @Test
    void mergeFeatureFlags_turnsTillRequireTrustedOn() throws Exception {
        String merged = service.mergeFeatureFlags("{}", tillRequireTrusted(true));

        var flags = objectMapper.readTree(merged).path("featureFlags");
        assertThat(flags.has("till.require_trusted")).isTrue();
        assertThat(flags.path("till.require_trusted").asBoolean()).isTrue();
    }

    @Test
    void mergeFeatureFlags_turnsTillRequireTrustedOff() throws Exception {
        String merged = service.mergeFeatureFlags(
                "{\"featureFlags\":{\"till.require_trusted\":true}}",
                tillRequireTrusted(false));

        assertThat(objectMapper.readTree(merged)
                        .path("featureFlags")
                        .path("till.require_trusted")
                        .asBoolean(true))
                .isFalse();
    }

    @Test
    void mergeFeatureFlags_otherPatchesDoNotWriteTillRequireTrusted() throws Exception {
        String merged = service.mergeFeatureFlags(
                "{}",
                flags(true, null, null, null, null, null, null, null, null, null, null, null));

        assertThat(objectMapper.readTree(merged).path("featureFlags").has("till.require_trusted"))
                .isFalse();
    }

    @Test
    void mergeFeatureFlags_putsTheShopNameOnTheOpeningScreen() throws Exception {
        String merged = service.mergeFeatureFlags("{}", openingNamed(true));

        assertThat(objectMapper.readTree(merged)
                        .path("featureFlags")
                        .path("ui.opening_loader_named")
                        .asBoolean())
                .isTrue();
    }

    @Test
    void mergeFeatureFlags_unpaidShopCannotChangeTheOpeningScreen() throws Exception {
        String current = "{\"featureFlags\":{\"ui.opening_loader\":false,\"ui.opening_loader_named\":true}}";
        String merged = service.mergeFeatureFlags(current, openingNamed(false), false);

        var flags = objectMapper.readTree(merged).path("featureFlags");
        assertThat(flags.path("ui.opening_loader").asBoolean(true)).isFalse();
        assertThat(flags.path("ui.opening_loader_named").asBoolean()).isTrue();
    }

    @Test
    void mergeFeatureFlags_otherPatchesDoNotWriteOpeningLoader() throws Exception {
        // Tenants who never touched the switch must keep the default (on), so a
        // save that doesn't mention it can't write the key.
        String merged = service.mergeFeatureFlags(
                "{}",
                flags(true, null, null, null, null, null, null, null, null, null, null, null));

        assertThat(objectMapper.readTree(merged).path("featureFlags").has("ui.opening_loader")).isFalse();
    }

    @Test
    void mergeFeatureFlags_optsOutOfShiftCloseEmail() throws Exception {
        String merged = service.mergeFeatureFlags("{}", emailCloseReports(false));

        assertThat(objectMapper.readTree(merged)
                        .path("featureFlags")
                        .path("shifts.email_close_reports")
                        .asBoolean())
                .isFalse();
    }

    private static FeatureFlagsPatchRequest emailCloseReports(Boolean enabled) {
        return new FeatureFlagsPatchRequest(
                null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null,
                null, null, null, enabled);
    }
}
