package zelisline.ub.sales.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.Instant;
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

import zelisline.ub.grocery.GroceryConstants;
import zelisline.ub.grocery.domain.GroceryInvoice;
import zelisline.ub.grocery.repository.GroceryInvoiceRepository;
import zelisline.ub.finance.repository.JournalEntryRepository;
import zelisline.ub.finance.repository.JournalLineRepository;
import zelisline.ub.finance.repository.LedgerAccountRepository;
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
import zelisline.ub.sales.domain.Shift;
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
class ShiftTransferIT {

    private static final String TENANT = "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbc7";
    private static final String P_SO = "11111111-0000-0000-0000-000000000064";
    private static final String P_SC = "11111111-0000-0000-0000-000000000065";
    private static final String P_SR = "11111111-0000-0000-0000-000000000066";
    private static final String P_SU = "11111111-0000-0000-0000-000000000092";
    private static final String ROLE_POS = "22222222-0000-0000-0000-0000000000aa";
    private static final String ROLE_ADMIN = "22222222-0000-0000-0000-0000000000ab";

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
    private zelisline.ub.sales.repository.ShiftTillTransferRepository shiftTillTransferRepository;
    @Autowired
    private GroceryInvoiceRepository groceryInvoiceRepository;
    @Autowired
    private JournalLineRepository journalLineRepository;
    @Autowired
    private JournalEntryRepository journalEntryRepository;
    @Autowired
    private LedgerAccountRepository ledgerAccountRepository;

    @MockitoBean
    @SuppressWarnings("unused")
    private DomainMappingRepository domainMappingRepository;

    private static final String TILL_A = "till-front-counter-01";
    private static final String TILL_B = "till-back-counter-02";
    private static final String OTHER_TENANT = "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbc8";

    private User cashier;
    private User cashier2;
    private User admin;
    private String branchId;

    @BeforeEach
    void seed() {
        groceryInvoiceRepository.deleteAll();
        journalLineRepository.deleteAll();
        journalEntryRepository.deleteAll();
        shiftTillTransferRepository.deleteAll();
        shiftRepository.deleteAll();
        ledgerAccountRepository.deleteAll();
        userRepository.deleteAll();
        rolePermissionRepository.deleteAll();
        roleRepository.deleteAll();
        permissionRepository.deleteAll();
        branchRepository.deleteAll();
        businessRepository.deleteAll();

        Business b = new Business();
        b.setId(TENANT);
        b.setName("Shift Shop");
        b.setSlug("shift-transfer-shop");
        businessRepository.save(b);

        Branch br = new Branch();
        br.setBusinessId(TENANT);
        br.setName("Till");
        branchRepository.save(br);
        branchId = br.getId();

        permissionRepository.save(perm(P_SO, "shifts.open", "o"));
        permissionRepository.save(perm(P_SC, "shifts.close", "c"));
        permissionRepository.save(perm(P_SR, "shifts.read", "r"));
        permissionRepository.save(perm(P_SU, "shifts.update", "u"));

        Role r = new Role();
        r.setId(ROLE_POS);
        r.setBusinessId(null);
        r.setRoleKey("pos_test");
        r.setName("POS Test");
        r.setSystem(true);
        roleRepository.save(r);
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
        for (String pid : List.of(P_SO, P_SC, P_SR, P_SU)) {
            RolePermission rp = new RolePermission();
            rp.setId(new RolePermission.Id(ROLE_ADMIN, pid));
            rolePermissionRepository.save(rp);
        }

        cashier = new User();
        cashier.setBusinessId(TENANT);
        cashier.setEmail("cashier-transfer@test");
        cashier.setName("Cashier");
        cashier.setRoleId(ROLE_POS);
        cashier.setBranchId(branchId);
        cashier.setStatus(UserStatus.ACTIVE);
        cashier.setPasswordHash("$2a$10$stubstubstubstubstubstubstubstubst");
        userRepository.save(cashier);

        cashier2 = new User();
        cashier2.setBusinessId(TENANT);
        cashier2.setEmail("cashier2-transfer@test");
        cashier2.setName("Cashier Two");
        cashier2.setRoleId(ROLE_POS);
        cashier2.setBranchId(branchId);
        cashier2.setStatus(UserStatus.ACTIVE);
        cashier2.setPasswordHash("$2a$10$stubstubstubstubstubstubstubstubst");
        userRepository.save(cashier2);

        Business other = new Business();
        other.setId(OTHER_TENANT);
        other.setName("Other Shop");
        other.setSlug("other-transfer-shop");
        businessRepository.save(other);

        admin = new User();
        admin.setBusinessId(TENANT);
        admin.setEmail("admin-transfer@test");
        admin.setName("Admin");
        admin.setRoleId(ROLE_ADMIN);
        admin.setStatus(UserStatus.ACTIVE);
        admin.setPasswordHash("$2a$10$stubstubstubstubstubstubstubstubst");
        userRepository.save(admin);
    }

    @Test
    void cashierMovesOwnShiftToNewDevice_withOpenBills() throws Exception {
        String shiftId = open(cashier, TILL_A);
        GroceryInvoice bill = new GroceryInvoice();
        bill.setBusinessId(TENANT);
        bill.setBranchId(branchId);
        bill.setStatus(GroceryConstants.STATUS_PENDING_PAYMENT);
        bill.setBarcodeCode("BILL-TRANSFER-1");
        bill.setSubtotal(new BigDecimal("50.00"));
        bill.setGrandTotal(new BigDecimal("50.00"));
        bill.setCreatedBy(cashier.getId());
        bill.setExpiresAt(Instant.now().plusSeconds(3600));
        bill.setRemote(true);
        bill.setTillDeviceKey(TILL_A);
        groceryInvoiceRepository.save(bill);

        // On the new device: nothing open here, but the old drawer is offered.
        mockMvc.perform(as(get("/api/v1/shifts/current").param("branchId", branchId), cashier, TILL_B))
                .andExpect(status().isNotFound());
        JsonNode list = json(mockMvc.perform(
                        as(get("/api/v1/shifts/transferable").param("branchId", branchId), cashier, TILL_B))
                .andExpect(status().isOk()).andReturn());
        assertThat(list).hasSize(1);
        assertThat(list.get(0).get("id").asText()).isEqualTo(shiftId);

        // Not offered on the till it already sits on.
        JsonNode sameTill = json(mockMvc.perform(
                        as(get("/api/v1/shifts/transferable").param("branchId", branchId), cashier, TILL_A))
                .andExpect(status().isOk()).andReturn());
        assertThat(sameTill).isEmpty();

        JsonNode moved = json(mockMvc.perform(as(post("/api/v1/shifts/%s/transfer".formatted(shiftId)), cashier, TILL_B))
                .andExpect(status().isOk()).andReturn());
        assertThat(moved.get("id").asText()).isEqualTo(shiftId);
        assertThat(moved.get("tillDeviceKey").asText()).isEqualTo(TILL_B);

        JsonNode current = json(mockMvc.perform(
                        as(get("/api/v1/shifts/current").param("branchId", branchId), cashier, TILL_B))
                .andExpect(status().isOk()).andReturn());
        assertThat(current.get("id").asText()).isEqualTo(shiftId);
        assertThat(current.get("openingCash").decimalValue()).isEqualByComparingTo(new BigDecimal("100.00"));
        mockMvc.perform(as(get("/api/v1/shifts/current").param("branchId", branchId), cashier, TILL_A))
                .andExpect(status().isNotFound());

        assertThat(groceryInvoiceRepository.findById(bill.getId()).orElseThrow().getTillDeviceKey())
                .isEqualTo(TILL_B);

        // Repeating the move (retry after a dropped response) is harmless.
        mockMvc.perform(as(post("/api/v1/shifts/%s/transfer".formatted(shiftId)), cashier, TILL_B))
                .andExpect(status().isOk());
    }

    @Test
    void anotherCashier_cannotTakeTheShift() throws Exception {
        String shiftId = open(cashier, TILL_A);
        JsonNode list = json(mockMvc.perform(
                        as(get("/api/v1/shifts/transferable").param("branchId", branchId), cashier2, TILL_B))
                .andExpect(status().isOk()).andReturn());
        assertThat(list).isEmpty();
        mockMvc.perform(as(post("/api/v1/shifts/%s/transfer".formatted(shiftId)), cashier2, TILL_B))
                .andExpect(status().isForbidden());
        assertThat(shiftRepository.findById(shiftId).orElseThrow().getTillDeviceKey()).isEqualTo(TILL_A);
    }

    @Test
    void targetTillWithOpenShift_isRefused() throws Exception {
        String shiftId = open(cashier, TILL_A);
        open(cashier2, TILL_B);
        mockMvc.perform(as(post("/api/v1/shifts/%s/transfer".formatted(shiftId)), cashier, TILL_B))
                .andExpect(status().isConflict());
        assertThat(shiftRepository.findById(shiftId).orElseThrow().getTillDeviceKey()).isEqualTo(TILL_A);
    }

    @Test
    void closedShift_cannotMove() throws Exception {
        String shiftId = open(cashier, TILL_A);
        Shift s = shiftRepository.findById(shiftId).orElseThrow();
        s.setStatus(SalesConstants.SHIFT_STATUS_CLOSED);
        shiftRepository.save(s);
        mockMvc.perform(as(post("/api/v1/shifts/%s/transfer".formatted(shiftId)), cashier, TILL_B))
                .andExpect(status().isConflict());
    }

    @Test
    void deviceWithoutTillId_isRejected() throws Exception {
        String shiftId = open(cashier, TILL_A);
        mockMvc.perform(post("/api/v1/shifts/%s/transfer".formatted(shiftId))
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isBadRequest());
    }

    @Test
    void otherTenant_cannotSeeOrMoveTheShift() throws Exception {
        String shiftId = open(cashier, TILL_A);
        mockMvc.perform(post("/api/v1/shifts/%s/transfer".formatted(shiftId))
                        .header("X-Tenant-Id", OTHER_TENANT)
                        .header("X-Till-Device-Id", TILL_B)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_ADMIN))
                .andExpect(status().isNotFound());
        assertThat(shiftRepository.findById(shiftId).orElseThrow().getTillDeviceKey()).isEqualTo(TILL_A);
    }

    private String open(User user, String till) throws Exception {
        MvcResult r = mockMvc.perform(as(post("/api/v1/shifts/open")
                                .contentType(APPLICATION_JSON)
                                .content("""
                                        {"branchId":"%s","openingCash":100.00}
                                        """.formatted(branchId)),
                        user, till))
                .andExpect(status().isCreated())
                .andReturn();
        return json(r).get("id").asText();
    }

    private static org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder as(
            org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder req, User user, String till) {
        return req.header("X-Tenant-Id", TENANT)
                .header("X-Till-Device-Id", till)
                .header(TestAuthenticationFilter.HEADER_USER_ID, user.getId())
                .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS);
    }

    private JsonNode json(MvcResult r) throws Exception {
        return objectMapper.readTree(r.getResponse().getContentAsString());
    }

    private static Permission perm(String id, String key, String name) {
        Permission p = new Permission();
        p.setId(id);
        p.setPermissionKey(key);
        p.setDescription(name);
        return p;
    }
}
