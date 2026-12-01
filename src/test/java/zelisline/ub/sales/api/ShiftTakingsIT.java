package zelisline.ub.sales.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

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
import zelisline.ub.sales.SalesConstants;
import zelisline.ub.sales.domain.Sale;
import zelisline.ub.sales.repository.CashDrawerMovementRepository;
import zelisline.ub.sales.repository.CashDrawoutRepository;
import zelisline.ub.sales.repository.SalePaymentRepository;
import zelisline.ub.sales.repository.SaleRepository;
import zelisline.ub.sales.repository.ShiftRepository;
import zelisline.ub.tenancy.domain.Branch;
import zelisline.ub.tenancy.domain.Business;
import zelisline.ub.tenancy.repository.BranchRepository;
import zelisline.ub.tenancy.repository.BusinessRepository;
import zelisline.ub.tenancy.repository.DomainMappingRepository;

/**
 * The shifts list and detail say what each shift's sales came to: completed sales less refunds on
 * them, tips and voided sales left out, and only the caller's own business counted.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@TestPropertySource(properties = "spring.jpa.hibernate.ddl-auto=create-drop")
class ShiftTakingsIT {

    private static final String TENANT = "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbd1";
    private static final String OTHER_TENANT = "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbd2";
    private static final String P_SO = "11111111-0000-0000-0000-0000000000d1";
    private static final String P_SR = "11111111-0000-0000-0000-0000000000d2";
    private static final String ROLE_OWNER = "22222222-0000-0000-0000-0000000000d1";

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private BusinessRepository businessRepository;
    @Autowired
    private BranchRepository branchRepository;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private PermissionRepository permissionRepository;
    @Autowired
    private RoleRepository roleRepository;
    @Autowired
    private RolePermissionRepository rolePermissionRepository;
    @Autowired
    private ShiftRepository shiftRepository;
    @Autowired
    private SaleRepository saleRepository;
    @Autowired
    private SalePaymentRepository salePaymentRepository;
    @Autowired
    private CashDrawoutRepository cashDrawoutRepository;
    @Autowired
    private CashDrawerMovementRepository movementRepository;

    @MockitoBean
    @SuppressWarnings("unused")
    private DomainMappingRepository domainMappingRepository;

    private User owner;
    private User otherOwner;
    private String branchId;

    @BeforeEach
    void seed() {
        movementRepository.deleteAll();
        cashDrawoutRepository.deleteAll();
        salePaymentRepository.deleteAll();
        saleRepository.deleteAll();
        shiftRepository.deleteAll();
        userRepository.deleteAll();
        rolePermissionRepository.deleteAll();
        roleRepository.deleteAll();
        permissionRepository.deleteAll();
        branchRepository.deleteAll();
        businessRepository.deleteAll();

        businessRepository.save(business(TENANT, "takings-shop"));
        businessRepository.save(business(OTHER_TENANT, "takings-other-shop"));

        Branch br = new Branch();
        br.setBusinessId(TENANT);
        br.setName("Main");
        branchRepository.save(br);
        branchId = br.getId();

        permissionRepository.save(perm(P_SO, "shifts.open"));
        permissionRepository.save(perm(P_SR, "shifts.read"));

        Role role = new Role();
        role.setId(ROLE_OWNER);
        role.setBusinessId(null);
        role.setRoleKey("owner_takings_test");
        role.setName("Owner (test)");
        role.setSystem(true);
        roleRepository.save(role);
        for (String pid : List.of(P_SO, P_SR)) {
            RolePermission rp = new RolePermission();
            rp.setId(new RolePermission.Id(ROLE_OWNER, pid));
            rolePermissionRepository.save(rp);
        }

        owner = userRepository.save(user(TENANT, "owner-takings@test"));
        otherOwner = userRepository.save(user(OTHER_TENANT, "owner-takings-other@test"));
    }

    @Test
    void listAndDetail_sayWhatTheShiftTook() throws Exception {
        String shiftId = openShift();

        // Counted: 700 (its 50 tip is not revenue), 500 less 200 refunded, 300 refunded in full.
        sale(TENANT, shiftId, SalesConstants.SALE_STATUS_COMPLETED, "700.00", "50.00", "0.00", null);
        sale(TENANT, shiftId, SalesConstants.SALE_STATUS_COMPLETED, "500.00", "0.00", "200.00", null);
        sale(TENANT, shiftId, SalesConstants.SALE_STATUS_REFUNDED, "300.00", "0.00", "300.00", null);
        // Not counted: a voided sale, and a row from another business that names this shift.
        sale(TENANT, shiftId, SalesConstants.SALE_STATUS_VOIDED, "1000.00", "0.00", "0.00", Instant.now());
        sale(OTHER_TENANT, shiftId, SalesConstants.SALE_STATUS_COMPLETED, "9999.00", "0.00", "0.00", null);

        JsonNode list = getJson("/api/v1/shifts?branchId=" + branchId, TENANT, owner);
        JsonNode row = list.get("shifts").get(0);
        assertThat(row.get("id").asText()).isEqualTo(shiftId);
        assertThat(row.get("transactionCount").asInt()).isEqualTo(3);
        assertThat(row.get("totalSales").decimalValue()).isEqualByComparingTo("1000.00");

        JsonNode detail = getJson("/api/v1/shifts/" + shiftId, TENANT, owner);
        assertThat(detail.get("transactionCount").asInt()).isEqualTo(3);
        assertThat(detail.get("totalSales").decimalValue()).isEqualByComparingTo("1000.00");
    }

    @Test
    void aShiftWithNoSales_tookNothing() throws Exception {
        String shiftId = openShift();

        JsonNode detail = getJson("/api/v1/shifts/" + shiftId, TENANT, owner);
        assertThat(detail.get("transactionCount").asInt()).isZero();
        assertThat(detail.get("totalSales").decimalValue()).isEqualByComparingTo("0.00");
    }

    @Test
    void anotherBusiness_cannotSeeTheShiftOrItsTakings() throws Exception {
        String shiftId = openShift();
        sale(TENANT, shiftId, SalesConstants.SALE_STATUS_COMPLETED, "700.00", "0.00", "0.00", null);

        mockMvc.perform(get("/api/v1/shifts/" + shiftId)
                        .header("X-Tenant-Id", OTHER_TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, otherOwner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isNotFound());

        JsonNode list = getJson("/api/v1/shifts?branchId=" + branchId, OTHER_TENANT, otherOwner);
        assertThat(list.get("shifts")).isEmpty();
    }

    // ========================================================================
    // HELPERS
    // ========================================================================

    private String openShift() throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/shifts/open")
                        .contentType(APPLICATION_JSON)
                        .content("{\"branchId\":\"%s\",\"openingCash\":1000.00}".formatted(branchId))
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).get("id").asText();
    }

    private JsonNode getJson(String path, String tenant, User who) throws Exception {
        MvcResult res = mockMvc.perform(get(path)
                        .header("X-Tenant-Id", tenant)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, who.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString());
    }

    private void sale(String businessId, String shiftId, String status, String total, String tip,
                      String refunded, Instant voidedAt) {
        Sale s = new Sale();
        s.setBusinessId(businessId);
        s.setBranchId(branchId);
        s.setShiftId(shiftId);
        s.setStatus(status);
        s.setIdempotencyKey(UUID.randomUUID().toString());
        s.setGrandTotal(new BigDecimal(total));
        s.setTipTotal(new BigDecimal(tip));
        s.setRefundedTotal(new BigDecimal(refunded));
        s.setSoldBy(owner.getId());
        s.setVoidedAt(voidedAt);
        saleRepository.save(s);
    }

    private static Business business(String id, String slug) {
        Business b = new Business();
        b.setId(id);
        b.setName(slug);
        b.setSlug(slug);
        return b;
    }

    private static Permission perm(String id, String key) {
        Permission p = new Permission();
        p.setId(id);
        p.setPermissionKey(key);
        p.setDescription(key);
        return p;
    }

    private User user(String businessId, String email) {
        User u = new User();
        u.setBusinessId(businessId);
        u.setEmail(email);
        u.setName("Owner");
        u.setRoleId(ROLE_OWNER);
        u.setStatus(UserStatus.ACTIVE);
        u.setPasswordHash("$2a$10$stubstubstubstubstubstubstubstubst");
        return u;
    }
}
