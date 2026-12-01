package zelisline.ub.sales.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.util.List;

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
import zelisline.ub.finance.repository.ExpenseRepository;
import zelisline.ub.platform.security.TestAuthenticationFilter;
import zelisline.ub.sales.application.DrawoutApprovalNotifier;
import zelisline.ub.sales.repository.CashDrawoutRepository;
import zelisline.ub.sales.repository.CashDrawerMovementRepository;
import zelisline.ub.sales.repository.ShiftExpenseRepository;
import zelisline.ub.sales.repository.ShiftRepository;
import zelisline.ub.tenancy.domain.Branch;
import zelisline.ub.tenancy.domain.Business;
import zelisline.ub.tenancy.repository.BranchRepository;
import zelisline.ub.tenancy.repository.BusinessRepository;
import zelisline.ub.tenancy.repository.DomainMappingRepository;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@TestPropertySource(properties = "spring.jpa.hibernate.ddl-auto=create-drop")
class DrawoutIT {

    private static final String TENANT = "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbd1";
    private static final String OTHER_TENANT = "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbd9";
    private static final String P_SO = "11111111-0000-0000-0000-000000000064";
    private static final String P_SC = "11111111-0000-0000-0000-000000000065";
    private static final String P_SR = "11111111-0000-0000-0000-000000000066";
    private static final String P_DA = "11111111-0000-0000-0000-000000000710";
    private static final String ROLE_POS = "22222222-0000-0000-0000-0000000000d1";
    private static final String ROLE_ADMIN = "22222222-0000-0000-0000-0000000000d2";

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
    private CashDrawoutRepository cashDrawoutRepository;
    @Autowired
    private ShiftExpenseRepository shiftExpenseRepository;
    @Autowired
    private CashDrawerMovementRepository cashDrawerMovementRepository;
    @Autowired
    private ExpenseRepository expenseRepository;

    @MockitoBean
    @SuppressWarnings("unused")
    private DomainMappingRepository domainMappingRepository;

    @MockitoBean
    @SuppressWarnings("unused")
    private DrawoutApprovalNotifier drawoutApprovalNotifier;

    private User cashier;
    private User admin;
    /** A manager of another business, with every drawout permission there. */
    private User otherAdmin;
    private String branchId;

    @BeforeEach
    void seed() {
        cashDrawerMovementRepository.deleteAll();
        shiftExpenseRepository.deleteAll();
        cashDrawoutRepository.deleteAll();
        shiftRepository.deleteAll();
        userRepository.deleteAll();
        rolePermissionRepository.deleteAll();
        roleRepository.deleteAll();
        permissionRepository.deleteAll();
        branchRepository.deleteAll();
        businessRepository.deleteAll();

        Business b = new Business();
        b.setId(TENANT);
        b.setName("Drawout Shop");
        b.setSlug("drawout-shop");
        businessRepository.save(b);

        Branch br = new Branch();
        br.setBusinessId(TENANT);
        br.setName("Till");
        branchRepository.save(br);
        branchId = br.getId();

        permissionRepository.save(perm(P_SO, "shifts.open", "o"));
        permissionRepository.save(perm(P_SC, "shifts.close", "c"));
        permissionRepository.save(perm(P_SR, "shifts.read", "r"));
        permissionRepository.save(perm(P_DA, "shifts.drawouts.approve", "a"));

        Role pos = new Role();
        pos.setId(ROLE_POS);
        pos.setBusinessId(null);
        pos.setRoleKey("pos_test");
        pos.setName("POS Test");
        pos.setSystem(true);
        roleRepository.save(pos);
        for (String pid : List.of(P_SO, P_SC, P_SR)) {
            RolePermission rp = new RolePermission();
            rp.setId(new RolePermission.Id(ROLE_POS, pid));
            rolePermissionRepository.save(rp);
        }

        Role adminRole = new Role();
        adminRole.setId(ROLE_ADMIN);
        adminRole.setBusinessId(null);
        adminRole.setRoleKey("admin");
        adminRole.setName("Admin Test");
        adminRole.setSystem(true);
        roleRepository.save(adminRole);
        for (String pid : List.of(P_SO, P_SC, P_SR, P_DA)) {
            RolePermission rp = new RolePermission();
            rp.setId(new RolePermission.Id(ROLE_ADMIN, pid));
            rolePermissionRepository.save(rp);
        }

        cashier = new User();
        cashier.setBusinessId(TENANT);
        cashier.setEmail("cashier-drawout@test");
        cashier.setName("Cashier");
        cashier.setRoleId(ROLE_POS);
        cashier.setBranchId(branchId);
        cashier.setStatus(UserStatus.ACTIVE);
        cashier.setPasswordHash("$2a$10$stubstubstubstubstubstubstubstubst");
        userRepository.save(cashier);

        admin = new User();
        admin.setBusinessId(TENANT);
        admin.setEmail("admin-drawout@test");
        admin.setName("Admin");
        admin.setRoleId(ROLE_ADMIN);
        admin.setStatus(UserStatus.ACTIVE);
        admin.setPasswordHash("$2a$10$stubstubstubstubstubstubstubstubst");
        userRepository.save(admin);

        Business other = new Business();
        other.setId(OTHER_TENANT);
        other.setName("Other Shop");
        other.setSlug("drawout-other-shop");
        businessRepository.save(other);

        otherAdmin = new User();
        otherAdmin.setBusinessId(OTHER_TENANT);
        otherAdmin.setEmail("admin-drawout-other@test");
        otherAdmin.setName("Other Admin");
        otherAdmin.setRoleId(ROLE_ADMIN);
        otherAdmin.setStatus(UserStatus.ACTIVE);
        otherAdmin.setPasswordHash("$2a$10$stubstubstubstubstubstubstubstubst");
        userRepository.save(otherAdmin);
    }

    @Test
    void pendingDrawout_reducesExpectedCash_andApproveDoesNotDoubleCount() throws Exception {
        String shiftId = openShift("1000.00");

        JsonNode created = postDrawout(shiftId, "750.00", cashier);
        assertThat(created.get("status").asText()).isEqualTo("PENDING_APPROVAL");
        assertThat(expectedCash(shiftId)).isEqualByComparingTo("250.00");

        mockMvc.perform(post("/api/v1/drawouts/%s/approve".formatted(created.get("id").asText()))
                        .contentType(APPLICATION_JSON)
                        .content("{\"approvalMethod\":\"PIN\"}")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, admin.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_ADMIN))
                .andExpect(status().isOk());

        assertThat(expectedCash(shiftId)).isEqualByComparingTo("250.00");
    }

    @Test
    void rejectPendingDrawout_restoresExpectedCash() throws Exception {
        String shiftId = openShift("1000.00");
        JsonNode created = postDrawout(shiftId, "750.00", cashier);
        assertThat(expectedCash(shiftId)).isEqualByComparingTo("250.00");

        mockMvc.perform(post("/api/v1/drawouts/%s/reject".formatted(created.get("id").asText()))
                        .contentType(APPLICATION_JSON)
                        .content("{\"rejectionReason\":\"Not authorised\"}")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, admin.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_ADMIN))
                .andExpect(status().isOk());

        assertThat(expectedCash(shiftId)).isEqualByComparingTo("1000.00");
    }

    @Test
    void selfApprovedDrawout_reducesExpectedCashImmediately() throws Exception {
        String shiftId = openShift("1000.00");
        JsonNode created = postDrawout(shiftId, "200.00", cashier);
        assertThat(created.get("status").asText()).isEqualTo("APPROVED");
        assertThat(expectedCash(shiftId)).isEqualByComparingTo("800.00");
    }

    @Test
    void closeShift_includesPendingDrawoutInExpectedAndVariance() throws Exception {
        String shiftId = openShift("1000.00");
        postDrawout(shiftId, "750.00", cashier);
        assertThat(expectedCash(shiftId)).isEqualByComparingTo("250.00");

        MvcResult closed = mockMvc.perform(post("/api/v1/shifts/%s/close".formatted(shiftId))
                        .contentType(APPLICATION_JSON)
                        .content("{\"countedClosingCash\":250.00}")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode json = objectMapper.readTree(closed.getResponse().getContentAsString());
        assertThat(json.get("expectedClosingCash").decimalValue()).isEqualByComparingTo("250.00");
        assertThat(json.get("closingVariance").decimalValue()).isEqualByComparingTo("0.00");
    }

    @Test
    void closeShift_appliesLegacyPendingDrawoutThatNeverLeftTheTill() throws Exception {
        String shiftId = openShift("1000.00");
        JsonNode created = postDrawout(shiftId, "750.00", cashier);

        var shift = shiftRepository.findById(shiftId).orElseThrow();
        shift.setExpectedClosingCash(new BigDecimal("1000.00"));
        shiftRepository.save(shift);
        var drawout = cashDrawoutRepository.findById(created.get("id").asText()).orElseThrow();
        drawout.setAppliedToTill(false);
        cashDrawoutRepository.save(drawout);

        MvcResult closed = mockMvc.perform(post("/api/v1/shifts/%s/close".formatted(shiftId))
                        .contentType(APPLICATION_JSON)
                        .content("{\"countedClosingCash\":250.00}")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode json = objectMapper.readTree(closed.getResponse().getContentAsString());
        assertThat(json.get("expectedClosingCash").decimalValue()).isEqualByComparingTo("250.00");
        assertThat(json.get("closingVariance").decimalValue()).isEqualByComparingTo("0.00");
    }

    @Test
    void cashierCannotApprovePendingDrawout() throws Exception {
        String shiftId = openShift("1000.00");
        JsonNode created = postDrawout(shiftId, "750.00", cashier);

        mockMvc.perform(post("/api/v1/drawouts/%s/approve".formatted(created.get("id").asText()))
                        .contentType(APPLICATION_JSON)
                        .content("{\"approvalMethod\":\"PIN\"}")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isForbidden());
    }

    @Test
    void approvedOperatingDrawout_postsOperatingExpense() throws Exception {
        String shiftId = openShift("1000.00");
        JsonNode created = postDrawout(shiftId, "200.00", "PETTY_CASH", cashier);
        String drawoutId = created.get("id").asText();
        assertThat(created.get("status").asText()).isEqualTo("APPROVED");

        var expense = expenseRepository
                .findByBusinessIdAndSourceAndSourceReference(TENANT, "drawer", drawoutId)
                .orElseThrow();
        assertThat(expense.getAmount()).isEqualByComparingTo("200.00");
        assertThat(expense.getApprovalStatus()).isEqualTo("posted");
        assertThat(expense.getJournalEntryId()).isNotNull();
        // The drawout already moved the drawer; the expense must not move it again.
        assertThat(expense.isIncludeInCashDrawer()).isFalse();
    }

    @Test
    void supplierPaymentDrawout_doesNotPostExpense() throws Exception {
        String shiftId = openShift("1000.00");
        JsonNode created = postDrawout(shiftId, "200.00", "SUPPLIER_PAYMENT", cashier);
        assertThat(created.get("status").asText()).isEqualTo("APPROVED");

        assertThat(expenseRepository.findByBusinessIdAndSourceAndSourceReference(
                TENANT, "drawer", created.get("id").asText())).isEmpty();
    }

    @Test
    void voidApprovedDrawout_reversesOperatingExpense() throws Exception {
        String shiftId = openShift("1000.00");
        JsonNode created = postDrawout(shiftId, "200.00", "PETTY_CASH", cashier);
        String drawoutId = created.get("id").asText();
        assertThat(expenseRepository.findByBusinessIdAndSourceAndSourceReference(
                TENANT, "drawer", drawoutId)).isPresent();

        mockMvc.perform(post("/api/v1/drawouts/%s/void".formatted(drawoutId))
                        .contentType(APPLICATION_JSON)
                        .content("{\"voidReason\":\"Recorded by mistake\"}")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, admin.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_ADMIN))
                .andExpect(status().isOk());

        assertThat(expenseRepository.findByBusinessIdAndSourceAndSourceReference(
                TENANT, "drawer", drawoutId)).isEmpty();
    }

    @Test
    void classifyOtherDrawoutAsExpense_postsOnce() throws Exception {
        String shiftId = openShift("1000.00");
        JsonNode created = postDrawout(shiftId, "200.00", "OTHER", cashier);
        String drawoutId = created.get("id").asText();
        assertThat(created.get("status").asText()).isEqualTo("APPROVED");
        assertThat(expenseRepository.findByBusinessIdAndSourceAndSourceReference(
                TENANT, "drawer", drawoutId)).isEmpty();

        postExpense(drawoutId, "transport").andExpect(status().isOk());

        var expense = expenseRepository
                .findByBusinessIdAndSourceAndSourceReference(TENANT, "drawer", drawoutId)
                .orElseThrow();
        assertThat(expense.getCategoryCode()).isEqualTo("transport");
        assertThat(expense.getAmount()).isEqualByComparingTo("200.00");

        // Idempotent: classifying again must not double-post.
        postExpense(drawoutId, "transport").andExpect(status().isOk());
        assertThat(expenseRepository.findAll().stream()
                .filter(x -> "drawer".equals(x.getSource()) && drawoutId.equals(x.getSourceReference()))
                .count()).isEqualTo(1);
    }

    @Test
    void anotherBusiness_cannotApproveRejectOrReadAPendingDrawout() throws Exception {
        String shiftId = openShift("1000.00");
        String drawoutId = postDrawout(shiftId, "750.00", cashier).get("id").asText();

        asOtherBusiness(post("/api/v1/drawouts/%s/approve".formatted(drawoutId)), "{\"approvalMethod\":\"PIN\"}")
                .andExpect(status().isNotFound());
        asOtherBusiness(post("/api/v1/drawouts/%s/reject".formatted(drawoutId)), "{\"rejectionReason\":\"Not ours\"}")
                .andExpect(status().isNotFound());
        asOtherBusiness(get("/api/v1/drawouts/%s".formatted(drawoutId)), null)
                .andExpect(status().isNotFound());

        assertThat(cashDrawoutRepository.findById(drawoutId).orElseThrow().getStatus()).isEqualTo("PENDING_APPROVAL");
        assertThat(expectedCash(shiftId)).isEqualByComparingTo("250.00");
    }

    @Test
    void anotherBusiness_getsTheSameNotFoundForARunOutDrawout_andCannotExpireIt() throws Exception {
        String shiftId = openShift("1000.00");
        String drawoutId = postDrawout(shiftId, "750.00", cashier).get("id").asText();
        var drawout = cashDrawoutRepository.findById(drawoutId).orElseThrow();
        drawout.setExpiresAt(java.time.Instant.now().minusSeconds(60));
        cashDrawoutRepository.save(drawout);

        // Its owner would hear 410 Gone; another business must not learn even that it exists.
        asOtherBusiness(post("/api/v1/drawouts/%s/approve".formatted(drawoutId)), "{\"approvalMethod\":\"PIN\"}")
                .andExpect(status().isNotFound());
        asOtherBusiness(post("/api/v1/drawouts/%s/reject".formatted(drawoutId)), "{\"rejectionReason\":\"Not ours\"}")
                .andExpect(status().isNotFound());

        assertThat(cashDrawoutRepository.findById(drawoutId).orElseThrow().getStatus()).isEqualTo("PENDING_APPROVAL");
        assertThat(expectedCash(shiftId)).isEqualByComparingTo("250.00");
    }

    @Test
    void anotherBusiness_getsTheSameNotFoundForADecidedDrawout() throws Exception {
        String shiftId = openShift("1000.00");
        String drawoutId = postDrawout(shiftId, "200.00", "OTHER", cashier).get("id").asText();
        assertThat(cashDrawoutRepository.findById(drawoutId).orElseThrow().getStatus()).isEqualTo("APPROVED");

        // Its owner would hear 409 for these; another business hears only "not found".
        asOtherBusiness(post("/api/v1/drawouts/%s/approve".formatted(drawoutId)), "{\"approvalMethod\":\"PIN\"}")
                .andExpect(status().isNotFound());
        asOtherBusiness(post("/api/v1/drawouts/%s/reject".formatted(drawoutId)), "{\"rejectionReason\":\"Not ours\"}")
                .andExpect(status().isNotFound());
        asOtherBusiness(post("/api/v1/drawouts/%s/void".formatted(drawoutId)), "{\"voidReason\":\"Recorded by mistake\"}")
                .andExpect(status().isNotFound());
        asOtherBusiness(post("/api/v1/drawouts/%s/expense".formatted(drawoutId)), "{\"categoryCode\":\"transport\"}")
                .andExpect(status().isNotFound());

        assertThat(cashDrawoutRepository.findById(drawoutId).orElseThrow().getStatus()).isEqualTo("APPROVED");
        assertThat(expenseRepository.findByBusinessIdAndSourceAndSourceReference(TENANT, "drawer", drawoutId)).isEmpty();
    }

    private org.springframework.test.web.servlet.ResultActions asOtherBusiness(
            org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder call, String body) throws Exception {
        if (body != null) {
            call = call.contentType(APPLICATION_JSON).content(body);
        }
        return mockMvc.perform(call
                .header("X-Tenant-Id", OTHER_TENANT)
                .header(TestAuthenticationFilter.HEADER_USER_ID, otherAdmin.getId())
                .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_ADMIN));
    }

    private String openShift(String opening) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/shifts/open")
                        .contentType(APPLICATION_JSON)
                        .content("""
                                {"branchId":"%s","openingCash":%s}
                                """.formatted(branchId, opening))
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).get("id").asText();
    }

    private JsonNode postDrawout(String shiftId, String amount, User actor) throws Exception {
        return postDrawout(shiftId, amount, "PETTY_CASH", actor);
    }

    private JsonNode postDrawout(String shiftId, String amount, String category, User actor) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/shifts/%s/drawouts".formatted(shiftId))
                        .contentType(APPLICATION_JSON)
                        .content("""
                                {"amount":%s,"category":"%s","description":"Water delivery for shop",
                                 "recipientName":"John"}
                                """.formatted(amount, category))
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, actor.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, actor.getRoleId()))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }

    private org.springframework.test.web.servlet.ResultActions postExpense(
            String drawoutId, String categoryCode) throws Exception {
        return mockMvc.perform(post("/api/v1/drawouts/%s/expense".formatted(drawoutId))
                .contentType(APPLICATION_JSON)
                .content("{\"categoryCode\":\"%s\"}".formatted(categoryCode))
                .header("X-Tenant-Id", TENANT)
                .header(TestAuthenticationFilter.HEADER_USER_ID, admin.getId())
                .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_ADMIN));
    }

    private BigDecimal expectedCash(String shiftId) throws Exception {
        MvcResult result = mockMvc.perform(get("/api/v1/shifts/%s".formatted(shiftId))
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode json = objectMapper.readTree(result.getResponse().getContentAsString());
        JsonNode expected = json.get("expectedClosingCash");
        if (expected == null || expected.isNull()) {
            expected = json.get("expectedCash");
        }
        return expected.decimalValue();
    }

    private static Permission perm(String id, String key, String desc) {
        Permission p = new Permission();
        p.setId(id);
        p.setPermissionKey(key);
        p.setDescription(desc);
        return p;
    }
}
