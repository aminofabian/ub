package zelisline.ub.desktop.lan;

import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import zelisline.ub.identity.domain.Permission;
import zelisline.ub.identity.domain.Role;
import zelisline.ub.identity.domain.RolePermission;
import zelisline.ub.identity.domain.User;
import zelisline.ub.identity.domain.UserStatus;
import zelisline.ub.identity.repository.PermissionRepository;
import zelisline.ub.identity.repository.RolePermissionRepository;
import zelisline.ub.identity.repository.RoleRepository;
import zelisline.ub.identity.repository.UserRepository;
import zelisline.ub.platform.security.TestAuthenticationFilter;
import zelisline.ub.tenancy.domain.Business;
import zelisline.ub.tenancy.repository.BusinessRepository;
import zelisline.ub.tenancy.repository.DomainMappingRepository;

/**
 * LAN sharing endpoints. Any signed-in device on the shop network can reach
 * them, so changing anything (turning sharing on/off, clearing the
 * address-changed warning) needs {@code business.manage_settings}; reading the
 * status does not.
 *
 * <p>The controller is {@code @Profile("desktop")}; it is registered through a
 * {@code @Bean} here so the cloud test profile can exercise its security, with
 * the service mocked (no marker files, no netsh).
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@TestPropertySource(properties = "spring.jpa.hibernate.ddl-auto=create-drop")
@Import(DesktopLanControllerIT.LanControllerConfig.class)
class DesktopLanControllerIT {

    private static final String TENANT_A = "aaaaaaaa-aaaa-aaaa-aaaa-0000000000c1";
    private static final String P_SETTINGS = "11111111-aaaa-bbbb-cccc-000000007401";
    private static final String ROLE_OWNER = "22222222-aaaa-bbbb-cccc-000000007401";
    private static final String ROLE_CASHIER = "22222222-aaaa-bbbb-cccc-000000007402";

    @TestConfiguration
    static class LanControllerConfig {
        @Bean
        DesktopLanController desktopLanController(DesktopLanService lanService) {
            return new DesktopLanController(lanService);
        }
    }

    @Autowired private MockMvc mockMvc;
    @Autowired private BusinessRepository businessRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private PermissionRepository permissionRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private RolePermissionRepository rolePermissionRepository;

    @MockitoBean private DesktopLanService lanService;

    @MockitoBean
    @SuppressWarnings("unused")
    private DomainMappingRepository domainMappingRepository;

    private String ownerA;
    private String cashierA;

    @BeforeEach
    void seed() {
        userRepository.deleteAll();
        rolePermissionRepository.deleteAll();
        roleRepository.deleteAll();
        permissionRepository.deleteAll();
        businessRepository.deleteAll();

        Business b = new Business();
        b.setId(TENANT_A);
        b.setName("Shop lan-a");
        b.setSlug("lan-shop-a");
        b.setSettings("{}");
        businessRepository.save(b);

        Permission p = new Permission();
        p.setId(P_SETTINGS);
        p.setPermissionKey("business.manage_settings");
        p.setDescription("manage settings");
        permissionRepository.save(p);
        roleRepository.save(role(ROLE_OWNER, "owner"));
        roleRepository.save(role(ROLE_CASHIER, "cashier"));
        RolePermission rp = new RolePermission();
        rp.setId(new RolePermission.Id(ROLE_OWNER, P_SETTINGS));
        rolePermissionRepository.save(rp);

        ownerA = userRepository.save(user("owner@lan.test", ROLE_OWNER)).getId();
        cashierA = userRepository.save(user("cashier@lan.test", ROLE_CASHIER)).getId();

        LanStatus on = new LanStatus(true, "http://192.168.1.5:5050", List.of("192.168.1.5"), 5050);
        when(lanService.getStatus()).thenReturn(on);
        when(lanService.toggle()).thenReturn(on);
        when(lanService.acknowledgeAddress()).thenReturn(on);
    }

    @Test
    void aCashierCannotTurnSharingOnOrOff() throws Exception {
        mockMvc.perform(as(post("/api/v1/desktop/lan/toggle"), cashierA, ROLE_CASHIER))
            .andExpect(status().isForbidden());
        verify(lanService, never()).toggle();
    }

    @Test
    void aCashierCannotClearTheAddressChangedWarning() throws Exception {
        mockMvc.perform(as(post("/api/v1/desktop/lan/acknowledge-address"), cashierA, ROLE_CASHIER))
            .andExpect(status().isForbidden());
        verify(lanService, never()).acknowledgeAddress();
    }

    @Test
    void aCashierCanStillReadTheStatus() throws Exception {
        mockMvc.perform(as(get("/api/v1/desktop/lan/status"), cashierA, ROLE_CASHIER))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.lanUrl").value("http://192.168.1.5:5050"));
    }

    @Test
    void theOwnerCanToggleAndAcknowledge() throws Exception {
        mockMvc.perform(as(post("/api/v1/desktop/lan/toggle"), ownerA, ROLE_OWNER))
            .andExpect(status().isOk());
        mockMvc.perform(as(post("/api/v1/desktop/lan/acknowledge-address"), ownerA, ROLE_OWNER))
            .andExpect(status().isOk());
        verify(lanService).toggle();
        verify(lanService).acknowledgeAddress();
    }

    @Test
    void signedOutCallsAreRefused() throws Exception {
        mockMvc.perform(post("/api/v1/desktop/lan/toggle").header("X-Tenant-Id", TENANT_A))
            .andExpect(status().is4xxClientError());
        verify(lanService, never()).toggle();
    }

    private static MockHttpServletRequestBuilder as(
            MockHttpServletRequestBuilder req, String userId, String roleId) {
        return req.header("X-Tenant-Id", TENANT_A)
            .header(TestAuthenticationFilter.HEADER_USER_ID, userId)
            .header(TestAuthenticationFilter.HEADER_ROLE_ID, roleId);
    }

    private static Role role(String id, String key) {
        Role r = new Role();
        r.setId(id);
        r.setBusinessId(null);
        r.setRoleKey(key);
        r.setName(key);
        r.setSystem(true);
        return r;
    }

    private static User user(String email, String roleId) {
        User u = new User();
        u.setBusinessId(TENANT_A);
        u.setEmail(email);
        u.setName(email);
        u.setRoleId(roleId);
        u.setStatus(UserStatus.ACTIVE);
        u.setPasswordHash("$2a$10$stubstubstubstubstubstubstubstubst");
        return u;
    }
}
