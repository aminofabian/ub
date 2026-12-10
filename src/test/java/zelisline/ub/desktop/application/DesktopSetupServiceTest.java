package zelisline.ub.desktop.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import zelisline.ub.catalog.application.CatalogBootstrapService;
import zelisline.ub.desktop.api.dto.DesktopSetupRequest;
import zelisline.ub.finance.application.LedgerBootstrapService;
import zelisline.ub.identity.application.IdentityService;
import zelisline.ub.identity.domain.Role;
import zelisline.ub.identity.domain.User;
import zelisline.ub.identity.repository.RoleRepository;
import zelisline.ub.identity.repository.UserRepository;
import zelisline.ub.sales.application.ShiftService;
import zelisline.ub.sales.repository.ShiftRepository;
import zelisline.ub.tenancy.application.BusinessOnboardingSettingsService;
import zelisline.ub.tenancy.application.BusinessProfileSettingsService;
import zelisline.ub.tenancy.domain.Branch;
import zelisline.ub.tenancy.domain.Business;
import zelisline.ub.tenancy.repository.BranchRepository;
import zelisline.ub.tenancy.repository.BusinessRepository;

/**
 * {@code isSetupRequired} routes the first launch to {@code /setup}. It must
 * key off the live Business row, not the {@code .initialized} marker — the
 * marker could be left behind by a first run that failed to commit, and
 * trusting it would strand the user on {@code /login} with no owner account.
 */
class DesktopSetupServiceTest {

    private final BusinessRepository businessRepository = mock(BusinessRepository.class);

    private DesktopSetupService service() {
        return new DesktopSetupService(
            businessRepository,
            mock(UserRepository.class),
            mock(RoleRepository.class),
            mock(BranchRepository.class),
            mock(PasswordEncoder.class),
            mock(BusinessOnboardingSettingsService.class),
            mock(CatalogBootstrapService.class),
            mock(LedgerBootstrapService.class),
            mock(ShiftService.class),
            mock(ShiftRepository.class),
            mock(DesktopInitializationService.class),
            mock(CloudSyncSession.class),
            new BusinessProfileSettingsService(new ObjectMapper()));
    }

    @Test
    void blankBusinessIdAlwaysRequiresSetup() {
        DesktopSetupService service = service();
        ReflectionTestUtils.setField(service, "desktopBusinessId", "");
        assertTrue(service.isSetupRequired());
    }

    @Test
    void noLiveBusinessRequiresSetup() {
        DesktopSetupService service = service();
        ReflectionTestUtils.setField(service, "desktopBusinessId", "biz-1");
        when(businessRepository.findByIdAndDeletedAtIsNull("biz-1"))
            .thenReturn(Optional.empty());
        assertTrue(service.isSetupRequired());
    }

    @Test
    void liveBusinessDoesNotRequireSetup() {
        DesktopSetupService service = service();
        ReflectionTestUtils.setField(service, "desktopBusinessId", "biz-1");
        when(businessRepository.findByIdAndDeletedAtIsNull("biz-1"))
            .thenReturn(Optional.of(mock(Business.class)));
        assertFalse(service.isSetupRequired());
    }

    @Test
    void completeSetupStoresTheChosenShopFormat() throws Exception {
        UserRepository userRepository = mock(UserRepository.class);
        RoleRepository roleRepository = mock(RoleRepository.class);
        BranchRepository branchRepository = mock(BranchRepository.class);
        PasswordEncoder passwordEncoder = mock(PasswordEncoder.class);
        BusinessOnboardingSettingsService onboardingSettings =
            mock(BusinessOnboardingSettingsService.class);
        CatalogBootstrapService catalogBootstrap = mock(CatalogBootstrapService.class);
        LedgerBootstrapService ledgerBootstrap = mock(LedgerBootstrapService.class);
        ShiftService shiftService = mock(ShiftService.class);
        ShiftRepository shiftRepository = mock(ShiftRepository.class);
        DesktopInitializationService initializationService =
            mock(DesktopInitializationService.class);
        CloudSyncSession cloudSyncSession = mock(CloudSyncSession.class);

        Role ownerRole = mock(Role.class);
        when(ownerRole.getId()).thenReturn("role-owner");
        when(roleRepository.findSystemRoleByKey(IdentityService.OWNER_ROLE_KEY))
            .thenReturn(Optional.of(ownerRole));
        when(businessRepository.findByIdAndDeletedAtIsNull("biz-1"))
            .thenReturn(Optional.empty());
        when(businessRepository.save(any(Business.class)))
            .thenAnswer(invocation -> invocation.getArgument(0));
        when(onboardingSettings.mergeInitialPending(anyString()))
            .thenAnswer(invocation -> invocation.getArgument(0));
        Branch savedBranch = new Branch();
        savedBranch.setId("branch-1");
        when(branchRepository.save(any(Branch.class))).thenReturn(savedBranch);
        when(userRepository.findAllByBusinessIdAndEmailIgnoreDeleted(anyString(), anyString()))
            .thenReturn(List.of());
        when(userRepository.save(any(User.class)))
            .thenAnswer(invocation -> invocation.getArgument(0));
        when(passwordEncoder.encode(anyString())).thenReturn("hash");

        DesktopSetupService service = new DesktopSetupService(
            businessRepository,
            userRepository,
            roleRepository,
            branchRepository,
            passwordEncoder,
            onboardingSettings,
            catalogBootstrap,
            ledgerBootstrap,
            shiftService,
            shiftRepository,
            initializationService,
            cloudSyncSession,
            new BusinessProfileSettingsService(new ObjectMapper()));
        ReflectionTestUtils.setField(service, "desktopBusinessId", "biz-1");

        DesktopSetupRequest request = new DesktopSetupRequest(
            "Eastleigh Chemist",
            null,
            "KES",
            "KE",
            "Africa/Nairobi",
            "Owner",
            "owner@example.com",
            "password123",
            null,
            null,
            null,
            null,
            null,
            null,
            List.of("pharmacy"));

        service.completeSetup(request);

        ArgumentCaptor<Business> saved = ArgumentCaptor.forClass(Business.class);
        verify(businessRepository, atLeastOnce()).save(saved.capture());
        JsonNode profile = new ObjectMapper()
            .readTree(saved.getValue().getSettings())
            .path("profile");
        assertEquals("pharmacy", profile.path("storeTypes").get(0).asText());
    }
}
