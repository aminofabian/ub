package zelisline.ub.desktop.license.purchase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.jayway.jsonpath.JsonPath;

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
 * Cloud endpoints of the self-serve desktop licence (ADR 0073): the till's
 * order endpoints need the owner's sign-in and are scoped to the caller's
 * business; the pay page is public and keyed only by the link token.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@TestPropertySource(properties = "spring.jpa.hibernate.ddl-auto=create-drop")
class DesktopLicensePurchaseIT {

    private static final String TENANT_A = "aaaaaaaa-aaaa-aaaa-aaaa-0000000000a1";
    private static final String TENANT_B = "bbbbbbbb-bbbb-bbbb-bbbb-0000000000b1";
    private static final String P_SUB = "11111111-aaaa-bbbb-cccc-000000007301";
    private static final String ROLE_OWNER = "22222222-aaaa-bbbb-cccc-000000007301";
    private static final String ROLE_CASHIER = "22222222-aaaa-bbbb-cccc-000000007302";
    private static final String FP = "ab12cd34" + "0".repeat(56);

    @Autowired private MockMvc mockMvc;
    @Autowired private BusinessRepository businessRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private PermissionRepository permissionRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private RolePermissionRepository rolePermissionRepository;
    @Autowired private DesktopLicensePriceRepository priceRepository;
    @Autowired private DesktopLicenseOrderRepository orderRepository;

    @MockitoBean
    @SuppressWarnings("unused")
    private DomainMappingRepository domainMappingRepository;

    private String ownerA;
    private String ownerB;
    private String cashierA;

    @BeforeEach
    void seed() {
        orderRepository.deleteAll();
        priceRepository.deleteAll();
        userRepository.deleteAll();
        rolePermissionRepository.deleteAll();
        roleRepository.deleteAll();
        permissionRepository.deleteAll();
        businessRepository.deleteAll();

        business(TENANT_A, "dlic-shop-a");
        business(TENANT_B, "dlic-shop-b");

        Permission p = new Permission();
        p.setId(P_SUB);
        p.setPermissionKey("business.manage_subscription");
        p.setDescription("manage subscription");
        permissionRepository.save(p);
        roleRepository.save(role(ROLE_OWNER, "owner"));
        roleRepository.save(role(ROLE_CASHIER, "cashier"));
        RolePermission rp = new RolePermission();
        rp.setId(new RolePermission.Id(ROLE_OWNER, P_SUB));
        rolePermissionRepository.save(rp);

        ownerA = userRepository.save(user("owner@a.test", TENANT_A, ROLE_OWNER)).getId();
        ownerB = userRepository.save(user("owner@b.test", TENANT_B, ROLE_OWNER)).getId();
        cashierA = userRepository.save(user("cashier@a.test", TENANT_A, ROLE_CASHIER)).getId();

        DesktopLicensePrice month = new DesktopLicensePrice();
        month.setPlanCode("month");
        month.setDisplayName("1 month");
        month.setDurationDays(30);
        month.setPriceKes(new BigDecimal("600.00"));
        month.setActive(true);
        month.setSortOrder(1);
        priceRepository.save(month);
    }

    @Test
    void ownerCreatesAnOrderAndThePayPageIsPublic() throws Exception {
        String body = mockMvc.perform(as(post("/api/v1/desktop-license/orders"), TENANT_A, ownerA, ROLE_OWNER)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"machineId\":\"" + FP + "\",\"plan\":\"month\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.amountKes").value(600.0))
            .andReturn().getResponse().getContentAsString();
        String orderId = JsonPath.read(body, "$.orderId");
        String payUrl = JsonPath.read(body, "$.payUrl");
        assertThat(payUrl).contains("/desktop-licence/pay#t=");
        String token = payUrl.substring(payUrl.indexOf("#t=") + 3);

        DesktopLicenseOrder stored = orderRepository.findById(orderId).orElseThrow();
        assertThat(stored.getPayTokenHash()).isEqualTo(DesktopLicensePurchaseService.sha256(token));
        assertThat(stored.getBusinessId()).isEqualTo(TENANT_A);

        // Public: no sign-in at all.
        mockMvc.perform(get("/api/v1/public/desktop-license/" + token))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.businessName").value("Shop dlic-shop-a"))
            .andExpect(jsonPath("$.machineIdShort").value("AB12-CD34"))
            .andExpect(jsonPath("$.status").value("AWAITING_PAYMENT"));
        mockMvc.perform(get("/api/v1/public/desktop-license/" + token + "/status"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("AWAITING_PAYMENT"));
        mockMvc.perform(get("/api/v1/public/desktop-license/not-a-real-token"))
            .andExpect(status().isNotFound());

        // Till view: own business only.
        mockMvc.perform(as(get("/api/v1/desktop-license/orders/" + orderId), TENANT_A, ownerA, ROLE_OWNER))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("AWAITING_PAYMENT"))
            .andExpect(jsonPath("$.licenseToken").doesNotExist());
        mockMvc.perform(as(get("/api/v1/desktop-license/orders/" + orderId), TENANT_B, ownerB, ROLE_OWNER))
            .andExpect(status().isNotFound());
    }

    @Test
    void tillEndpointsNeedASignedInOwner() throws Exception {
        mockMvc.perform(post("/api/v1/desktop-license/orders")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"machineId\":\"" + FP + "\",\"plan\":\"month\"}"))
            .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/v1/desktop-license/orders/whatever"))
            .andExpect(status().isUnauthorized());
        mockMvc.perform(as(post("/api/v1/desktop-license/orders"), TENANT_A, cashierA, ROLE_CASHIER)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"machineId\":\"" + FP + "\",\"plan\":\"month\"}"))
            .andExpect(status().isForbidden());
        assertThat(orderRepository.count()).isZero();
    }

    @Test
    void aBadMachineIdIsRejected() throws Exception {
        mockMvc.perform(as(post("/api/v1/desktop-license/orders"), TENANT_A, ownerA, ROLE_OWNER)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"machineId\":\"not-a-fingerprint\",\"plan\":\"month\"}"))
            .andExpect(status().isBadRequest());
        assertThat(orderRepository.count()).isZero();
    }

    private static MockHttpServletRequestBuilder as(
            MockHttpServletRequestBuilder req, String tenant, String userId, String roleId) {
        return req.header("X-Tenant-Id", tenant)
            .header(TestAuthenticationFilter.HEADER_USER_ID, userId)
            .header(TestAuthenticationFilter.HEADER_ROLE_ID, roleId);
    }

    private void business(String id, String slug) {
        Business b = new Business();
        b.setId(id);
        b.setName("Shop " + slug);
        b.setSlug(slug);
        b.setSettings("{}");
        businessRepository.save(b);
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

    private static User user(String email, String tenant, String roleId) {
        User u = new User();
        u.setBusinessId(tenant);
        u.setEmail(email);
        u.setName(email);
        u.setRoleId(roleId);
        u.setStatus(UserStatus.ACTIVE);
        u.setPasswordHash("$2a$10$stubstubstubstubstubstubstubstubst");
        return u;
    }
}
