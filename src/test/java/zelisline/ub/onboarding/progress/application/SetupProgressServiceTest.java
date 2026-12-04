package zelisline.ub.onboarding.progress.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;

import com.fasterxml.jackson.databind.ObjectMapper;

import zelisline.ub.catalog.repository.ItemRepository;
import zelisline.ub.messaging.application.SmsCreditService;
import zelisline.ub.onboarding.sequence.application.MerchantOnboardingGateService;
import zelisline.ub.opsalerts.application.BusinessOpsAlertSettingsService;
import zelisline.ub.opsalerts.domain.BusinessOpsAlertSettings;
import zelisline.ub.suppliers.repository.SupplierProductRepository;
import zelisline.ub.tenancy.domain.Business;
import zelisline.ub.tenancy.repository.BusinessRepository;
import zelisline.ub.wholesale.api.dto.SupplierReadinessResponse;

@ExtendWith(MockitoExtension.class)
class SetupProgressServiceTest {

    @Mock
    private MerchantOnboardingGateService gateService;
    @Mock
    private BusinessRepository businessRepository;
    @Mock
    private BusinessOpsAlertSettingsService opsAlertSettingsService;
    @Mock
    private SupplierProductRepository supplierProductRepository;
    @Mock
    private ItemRepository itemRepository;
    @Mock
    private ObjectProvider<SmsCreditService> smsCreditService;
    @Mock
    private ObjectProvider<zelisline.ub.serviceops.application.ServiceSetupFacts> serviceSetupFacts;
    @Mock
    private zelisline.ub.serviceops.application.ServiceSetupFacts serviceFacts;
    @Mock
    private ObjectProvider<zelisline.ub.restaurant.application.RestaurantSetupFacts> restaurantSetupFacts;
    @Mock
    private zelisline.ub.restaurant.application.RestaurantSetupFacts restaurantFacts;
    @Mock
    private zelisline.ub.wholesale.application.SupplierReadinessService supplierReadinessService;

    private SetupProgressService service;

    @BeforeEach
    void setUp() {
        service = new SetupProgressService(
                gateService,
                businessRepository,
                opsAlertSettingsService,
                supplierProductRepository,
                itemRepository,
                new SetupProgressSettingsService(new ObjectMapper()),
                new ObjectMapper(),
                smsCreditService,
                serviceSetupFacts,
                restaurantSetupFacts,
                supplierReadinessService);
        // Supplier steps are off unless the flags are on, which these tests never turn on.
        org.mockito.Mockito.lenient()
                .when(supplierReadinessService.readiness(org.mockito.ArgumentMatchers.anyString()))
                .thenReturn(SupplierReadinessResponse.off());
    }

    @Test
    void hiddenUntilQuestionnaireDone() {
        Business business = business("biz-1", "{}");
        when(businessRepository.findByIdAndDeletedAtIsNull("biz-1")).thenReturn(java.util.Optional.of(business));
        when(gateService.snapshot("biz-1")).thenReturn(snapshot(false, 0, 0, 0, false, false, false));
        when(opsAlertSettingsService.resolveForBusiness("biz-1")).thenReturn(new BusinessOpsAlertSettings());
        when(supplierProductRepository.countActiveLinksForBusiness("biz-1")).thenReturn(0L);
        when(itemRepository.existsActiveVariantByBusinessId("biz-1")).thenReturn(false);

        var response = service.getForBusiness("biz-1");

        assertThat(response.visible()).isFalse();
        assertThat(response.percentComplete()).isZero();
    }

    @Test
    void showsCurrentStockStepAfterQuestionnaire() {
        Business business = business("biz-1", "{}");
        when(businessRepository.findByIdAndDeletedAtIsNull("biz-1")).thenReturn(java.util.Optional.of(business));
        when(gateService.snapshot("biz-1")).thenReturn(snapshot(true, 0, 0, 0, false, false, false));
        when(opsAlertSettingsService.resolveForBusiness("biz-1")).thenReturn(new BusinessOpsAlertSettings());
        when(supplierProductRepository.countActiveLinksForBusiness("biz-1")).thenReturn(0L);
        when(itemRepository.existsActiveVariantByBusinessId("biz-1")).thenReturn(false);

        var response = service.getForBusiness("biz-1");

        assertThat(response.visible()).isTrue();
        assertThat(response.currentStepKey()).isEqualTo("stock_shelf");
        assertThat(response.steps().get(1).status()).isEqualTo("current");
        assertThat(response.steps().get(0).status()).isEqualTo("completed");
    }

    @Test
    void awardsCatalogImportPointsForStock() {
        Business business = business("biz-1", "{}");
        when(businessRepository.findByIdAndDeletedAtIsNull("biz-1")).thenReturn(java.util.Optional.of(business));
        when(gateService.snapshot("biz-1")).thenReturn(snapshot(true, 3, 2, 0, false, false, false));
        when(opsAlertSettingsService.resolveForBusiness("biz-1")).thenReturn(verifiedPhone());
        when(supplierProductRepository.countActiveLinksForBusiness("biz-1")).thenReturn(0L);
        when(itemRepository.existsActiveVariantByBusinessId("biz-1")).thenReturn(false);

        var response = service.getForBusiness("biz-1");

        assertThat(response.steps().get(1).earnedPoints()).isEqualTo(10);
        assertThat(response.currentStepKey()).isEqualTo("supplier_loop");
    }

    @Test
    void shopReadyWhenRequiredStepsComplete() {
        Business business = business("biz-1", "{\"storefront\":{\"enabled\":false}}");
        when(businessRepository.findByIdAndDeletedAtIsNull("biz-1")).thenReturn(java.util.Optional.of(business));
        when(gateService.snapshot("biz-1")).thenReturn(snapshot(true, 5, 0, 1, true, true, true));
        when(opsAlertSettingsService.resolveForBusiness("biz-1")).thenReturn(verifiedPhone());
        when(supplierProductRepository.countActiveLinksForBusiness("biz-1")).thenReturn(2L);
        when(itemRepository.existsActiveVariantByBusinessId("biz-1")).thenReturn(false);
        when(smsCreditService.getIfAvailable()).thenReturn(null);

        var response = service.getForBusiness("biz-1");

        assertThat(response.shopReady()).isTrue();
        assertThat(response.visible()).isFalse();
    }

    @Test
    void supplierStepsKeepTheBannerUpAfterTheShopIsReady() {
        // Every shop step done with full points: the optional "go_live" (online shop on) and stock from
        // a catalogue import (a quick add earns 8 of 10), so the first open step is the supplier one.
        Business business = business("biz-1", "{\"storefront\":{\"enabled\":true}}");
        when(businessRepository.findByIdAndDeletedAtIsNull("biz-1")).thenReturn(java.util.Optional.of(business));
        when(gateService.snapshot("biz-1")).thenReturn(snapshot(true, 5, 1, 1, true, true, true));
        when(opsAlertSettingsService.resolveForBusiness("biz-1")).thenReturn(verifiedPhone());
        when(supplierProductRepository.countActiveLinksForBusiness("biz-1")).thenReturn(2L);
        when(itemRepository.existsActiveVariantByBusinessId("biz-1")).thenReturn(false);
        when(smsCreditService.getIfAvailable()).thenReturn(null);
        when(supplierReadinessService.readiness("biz-1")).thenReturn(new SupplierReadinessResponse(
                true,
                java.util.List.of(new SupplierReadinessResponse.Step("claim_page", "Claim your page", false,
                        "/supplier-portal/claim")),
                java.util.List.of()));

        var response = service.getForBusiness("biz-1");

        assertThat(response.shopReady()).isTrue();
        assertThat(response.visible()).isTrue();
        assertThat(response.currentStepKey()).isEqualTo("supplier_claim_page");
        assertThat(response.percentComplete()).isEqualTo(100);
    }

    @Test
    void grantsSmsBonusOnceWhenShopBecomesReady() {
        Business business = business("biz-1", "{}");
        SmsCreditService credits = org.mockito.Mockito.mock(SmsCreditService.class);
        when(businessRepository.findByIdAndDeletedAtIsNull("biz-1")).thenReturn(java.util.Optional.of(business));
        when(gateService.snapshot("biz-1")).thenReturn(snapshot(true, 5, 0, 1, true, true, true));
        when(opsAlertSettingsService.resolveForBusiness("biz-1")).thenReturn(verifiedPhone());
        when(supplierProductRepository.countActiveLinksForBusiness("biz-1")).thenReturn(2L);
        when(itemRepository.existsActiveVariantByBusinessId("biz-1")).thenReturn(false);
        when(smsCreditService.getIfAvailable()).thenReturn(credits);
        when(credits.grant(
                org.mockito.ArgumentMatchers.eq("biz-1"),
                org.mockito.ArgumentMatchers.eq(25),
                org.mockito.ArgumentMatchers.eq("setup_complete_bonus"),
                org.mockito.ArgumentMatchers.isNull()))
                .thenReturn(25);
        when(businessRepository.save(business)).thenReturn(business);

        var response = service.getForBusiness("biz-1");

        assertThat(response.shopReady()).isTrue();
        assertThat(response.reward()).isNotNull();
        assertThat(response.reward().justGranted()).isTrue();
        assertThat(response.reward().smsCredits()).isEqualTo(25);
        assertThat(business.getSettings()).contains("rewardGrantedAt");
    }

    private static final String SALON =
            "{\"profile\":{\"storeTypes\":[\"barbershop\",\"salon\"]}}";

    @Test
    void aShopThatOnlySellsServicesIsAskedForItsMenuAndTeamNotForProducts() {
        Business business = business("biz-1", SALON);
        when(businessRepository.findByIdAndDeletedAtIsNull("biz-1")).thenReturn(java.util.Optional.of(business));
        when(gateService.snapshot("biz-1")).thenReturn(snapshot(true, 0, 0, 0, false, false, false));
        when(opsAlertSettingsService.resolveForBusiness("biz-1")).thenReturn(new BusinessOpsAlertSettings());
        when(serviceSetupFacts.getIfAvailable()).thenReturn(serviceFacts);
        when(serviceFacts.facts("biz-1"))
                .thenReturn(new zelisline.ub.serviceops.application.ServiceSetupFacts.Facts(0, 0, false));

        var response = service.getForBusiness("biz-1");

        assertThat(response.visible()).isTrue();
        assertThat(response.currentStepKey()).isEqualTo("service_menu");
        assertThat(response.steps()).extracting(s -> s.key())
                .containsExactly("shop_created", "service_menu", "service_team", "phone_verified", "first_sale", "online_booking")
                .doesNotContain("stock_shelf", "supplier_loop");
    }

    @Test
    void aServiceShopCanFinishItsSetupWithNoProductAndNoSupplier() {
        Business business = business("biz-1", SALON);
        when(businessRepository.findByIdAndDeletedAtIsNull("biz-1")).thenReturn(java.util.Optional.of(business));
        // Nothing on a shelf, no supplier: for a product shop this could never be ready.
        when(gateService.snapshot("biz-1")).thenReturn(snapshot(true, 0, 0, 0, false, true, false));
        when(opsAlertSettingsService.resolveForBusiness("biz-1")).thenReturn(verifiedPhone());
        when(serviceSetupFacts.getIfAvailable()).thenReturn(serviceFacts);
        when(serviceFacts.facts("biz-1"))
                .thenReturn(new zelisline.ub.serviceops.application.ServiceSetupFacts.Facts(3, 2, false));

        var response = service.getForBusiness("biz-1");

        assertThat(response.shopReady()).isTrue();
        assertThat(response.visible()).isFalse();
        // Online booking is a nice-to-have: leaving it off does not hold the shop back.
        assertThat(response.currentStepKey()).isEqualTo("online_booking");
        assertThat(response.percentComplete()).isLessThan(100);
    }

    @Test
    void aShopThatAlsoSellsGoodsKeepsTheProductSteps() {
        Business business = business("biz-1", "{\"profile\":{\"storeTypes\":[\"salon\",\"cosmetics\"]}}");
        when(businessRepository.findByIdAndDeletedAtIsNull("biz-1")).thenReturn(java.util.Optional.of(business));
        when(gateService.snapshot("biz-1")).thenReturn(snapshot(true, 0, 0, 0, false, false, false));
        when(opsAlertSettingsService.resolveForBusiness("biz-1")).thenReturn(new BusinessOpsAlertSettings());
        when(supplierProductRepository.countActiveLinksForBusiness("biz-1")).thenReturn(0L);
        when(itemRepository.existsActiveVariantByBusinessId("biz-1")).thenReturn(false);

        var response = service.getForBusiness("biz-1");

        assertThat(response.currentStepKey()).isEqualTo("stock_shelf");
    }

    @Test
    void aRestaurantIsAskedForItsMenuAndTablesNotForProductsOrASupplier() {
        Business business = business("biz-1", "{\"profile\":{\"storeTypes\":[\"restaurant\"]}}");
        when(businessRepository.findByIdAndDeletedAtIsNull("biz-1")).thenReturn(java.util.Optional.of(business));
        when(gateService.snapshot("biz-1")).thenReturn(snapshot(true, 0, 0, 0, false, false, false));
        when(opsAlertSettingsService.resolveForBusiness("biz-1")).thenReturn(new BusinessOpsAlertSettings());
        when(restaurantSetupFacts.getIfAvailable()).thenReturn(restaurantFacts);
        when(restaurantFacts.facts("biz-1"))
                .thenReturn(new zelisline.ub.restaurant.application.RestaurantSetupFacts.Facts(0, 0, false));

        var response = service.getForBusiness("biz-1");

        assertThat(response.visible()).isTrue();
        assertThat(response.currentStepKey()).isEqualTo("food_menu");
        assertThat(response.steps()).extracting(s -> s.key())
                .containsExactly("shop_created", "food_menu", "food_tables", "phone_verified", "food_staff",
                        "first_order", "food_recipes")
                .doesNotContain("stock_shelf", "supplier_loop", "first_sale");
    }

    @Test
    void aCafeIsNotAskedAboutTablesAndCanFinishWithNoProductNoSupplierAndNoRecipe() {
        Business business = business("biz-1", "{\"onboarding\":{\"answers\":{\"storeTypes\":[\"cafe\",\"fast-food\"]}}}");
        when(businessRepository.findByIdAndDeletedAtIsNull("biz-1")).thenReturn(java.util.Optional.of(business));
        // Nothing on a shelf, no supplier: for a product shop this could never be ready.
        when(gateService.snapshot("biz-1")).thenReturn(snapshot(true, 0, 0, 0, false, true, false));
        when(opsAlertSettingsService.resolveForBusiness("biz-1")).thenReturn(verifiedPhone());
        when(restaurantSetupFacts.getIfAvailable()).thenReturn(restaurantFacts);
        when(restaurantFacts.facts("biz-1"))
                .thenReturn(new zelisline.ub.restaurant.application.RestaurantSetupFacts.Facts(2, 0, false));

        var response = service.getForBusiness("biz-1");

        assertThat(response.steps()).extracting(s -> s.key()).doesNotContain("food_tables");
        assertThat(response.shopReady()).isTrue();
        assertThat(response.visible()).isFalse();
        // Staff and recipes are extras: leaving them does not hold the shop back.
        assertThat(response.currentStepKey()).isEqualTo("food_staff");
    }

    @Test
    void aShopThatMixesFoodWithRetailKeepsTheProductSteps() {
        Business business = business("biz-1", "{\"profile\":{\"storeTypes\":[\"cafe\",\"mini-mart\"]}}");
        when(businessRepository.findByIdAndDeletedAtIsNull("biz-1")).thenReturn(java.util.Optional.of(business));
        when(gateService.snapshot("biz-1")).thenReturn(snapshot(true, 0, 0, 0, false, false, false));
        when(opsAlertSettingsService.resolveForBusiness("biz-1")).thenReturn(new BusinessOpsAlertSettings());
        when(supplierProductRepository.countActiveLinksForBusiness("biz-1")).thenReturn(0L);
        when(itemRepository.existsActiveVariantByBusinessId("biz-1")).thenReturn(false);

        var response = service.getForBusiness("biz-1");

        assertThat(response.currentStepKey()).isEqualTo("stock_shelf");
    }

    private static Business business(String id, String settings) {
        Business b = new Business();
        b.setId(id);
        b.setSettings(settings);
        return b;
    }

    private static BusinessOpsAlertSettings verifiedPhone() {
        BusinessOpsAlertSettings s = new BusinessOpsAlertSettings();
        s.setPhone("+254700000000");
        s.setPhoneVerifiedAt(java.time.Instant.now());
        return s;
    }

    private static MerchantOnboardingGateService.Snapshot snapshot(
            boolean questionnaireDone,
            long sellable,
            long catalogImports,
            long suppliers,
            boolean supply,
            boolean sale,
            boolean staff) {
        return new MerchantOnboardingGateService.Snapshot(
                sellable,
                catalogImports,
                suppliers,
                sale ? 1L : 0L,
                supply,
                sale,
                false,
                questionnaireDone,
                questionnaireDone ? "completed" : "pending",
                null,
                false,
                staff,
                false,
                java.time.ZoneId.of("Africa/Nairobi"));
    }
}
