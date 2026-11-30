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
class ShiftHandoverIT {

    private static final String TENANT = "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbd1";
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
    private zelisline.ub.sales.repository.ShiftHandoverRepository shiftHandoverRepository;
    @Autowired
    private zelisline.ub.notifications.repository.NotificationRepository notificationRepository;
    @Autowired
    private org.springframework.security.crypto.password.PasswordEncoder passwordEncoder;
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
    private static final String OTHER_TENANT = "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbd2";

    private User cashier;
    private User cashier2;
    private User elsewhere;
    private User admin;
    private String branchId;

    @BeforeEach
    void seed() {
        notificationRepository.deleteAll();
        shiftHandoverRepository.deleteAll();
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
        b.setSlug("shift-handover-shop");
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
        cashier.setEmail("cashier-handover@test");
        cashier.setName("Cashier");
        cashier.setRoleId(ROLE_POS);
        cashier.setBranchId(branchId);
        cashier.setStatus(UserStatus.ACTIVE);
        cashier.setPasswordHash("$2a$10$stubstubstubstubstubstubstubstubst");
        cashier.setPinHash(passwordEncoder.encode(TENANT + ":1234"));
        userRepository.save(cashier);

        cashier2 = new User();
        cashier2.setBusinessId(TENANT);
        cashier2.setEmail("cashier2-handover@test");
        cashier2.setName("Cashier Two");
        cashier2.setRoleId(ROLE_POS);
        cashier2.setBranchId(branchId);
        cashier2.setStatus(UserStatus.ACTIVE);
        cashier2.setPasswordHash("$2a$10$stubstubstubstubstubstubstubstubst");
        cashier2.setPinHash(passwordEncoder.encode(TENANT + ":5678"));
        userRepository.save(cashier2);

        Branch otherBranch = new Branch();
        otherBranch.setBusinessId(TENANT);
        otherBranch.setName("Other till");
        branchRepository.save(otherBranch);
        elsewhere = new User();
        elsewhere.setBusinessId(TENANT);
        elsewhere.setEmail("elsewhere-handover@test");
        elsewhere.setName("Elsewhere");
        elsewhere.setRoleId(ROLE_POS);
        elsewhere.setBranchId(otherBranch.getId());
        elsewhere.setStatus(UserStatus.ACTIVE);
        elsewhere.setPasswordHash("$2a$10$stubstubstubstubstubstubstubstubst");
        elsewhere.setPinHash(passwordEncoder.encode(TENANT + ":9999"));
        userRepository.save(elsewhere);

        Business other = new Business();
        other.setId(OTHER_TENANT);
        other.setName("Other Shop");
        other.setSlug("other-handover-shop");
        businessRepository.save(other);

        admin = new User();
        admin.setBusinessId(TENANT);
        admin.setEmail("admin-handover@test");
        admin.setName("Admin");
        admin.setRoleId(ROLE_ADMIN);
        admin.setStatus(UserStatus.ACTIVE);
        admin.setPasswordHash("$2a$10$stubstubstubstubstubstubstubstubst");
        userRepository.save(admin);
    }

    @Test
    void outgoingAsks_incomingCountsWithPin_shiftsSwapOnTheSameTill() throws Exception {
        String shiftA = open(cashier, TILL_A);

        JsonNode candidates = json(mockMvc.perform(
                        as(get("/api/v1/shifts/handover-candidates").param("branchId", branchId), cashier, TILL_A))
                .andExpect(status().isOk()).andReturn());
        assertThat(candidates).hasSize(1);
        assertThat(candidates.get(0).get("userId").asText()).isEqualTo(cashier2.getId());

        String handoverId = requestHandover(shiftA, cashier2, TILL_A);

        // B is told, wherever they are signed in.
        var told = notificationRepository.findAll().stream()
                .filter(n -> "shift.handover_requested".equals(n.getType()))
                .toList();
        assertThat(told).hasSize(1);
        assertThat(told.get(0).getUserId()).isEqualTo(cashier2.getId());
        assertThat(told.get(0).getPayloadJson()).contains("Cashier is handing you").contains(handoverId);

        // B signs in on the same till and sees it, without the expected cash.
        JsonNode incoming = json(mockMvc.perform(
                        as(get("/api/v1/shifts/handovers/incoming").param("branchId", branchId), cashier2, TILL_A))
                .andExpect(status().isOk()).andReturn());
        assertThat(incoming).hasSize(1);
        assertThat(incoming.get(0).get("fromUserName").asText()).isEqualTo("Cashier");
        assertThat(incoming.get(0).has("expectedClosingCash")).isFalse();
        // Not on another till.
        JsonNode elsewhereTill = json(mockMvc.perform(
                        as(get("/api/v1/shifts/handovers/incoming").param("branchId", branchId), cashier2, TILL_B))
                .andExpect(status().isOk()).andReturn());
        assertThat(elsewhereTill).isEmpty();

        String accept = """
                {"countedCash":0,"pin":"5678","denominations":[
                  {"denomination":50,"denominationType":"note","quantity":1},
                  {"denomination":20,"denominationType":"coin","quantity":2}]}
                """;
        JsonNode newShift = json(mockMvc.perform(as(post("/api/v1/shifts/handovers/%s/accept".formatted(handoverId))
                                .contentType(APPLICATION_JSON).content(accept), cashier2, TILL_A))
                .andExpect(status().isOk()).andReturn());
        String shiftB = newShift.get("id").asText();
        assertThat(shiftB).isNotEqualTo(shiftA);
        assertThat(newShift.get("openedBy").asText()).isEqualTo(cashier2.getId());
        assertThat(newShift.get("openingCash").decimalValue()).isEqualByComparingTo("90.00");
        assertThat(newShift.get("tillDeviceKey").asText()).isEqualTo(TILL_A);

        Shift closed = shiftRepository.findById(shiftA).orElseThrow();
        assertThat(closed.getStatus()).isEqualTo(SalesConstants.SHIFT_STATUS_CLOSED);
        assertThat(closed.getCountedClosingCash()).isEqualByComparingTo("90.00");
        assertThat(closed.getClosingVariance()).isEqualByComparingTo("-10.00");
        assertThat(closed.getClosedBy()).isEqualTo(cashier2.getId());

        JsonNode current = json(mockMvc.perform(
                        as(get("/api/v1/shifts/current").param("branchId", branchId), cashier2, TILL_A))
                .andExpect(status().isOk()).andReturn());
        assertThat(current.get("id").asText()).isEqualTo(shiftB);

        // A retry after a lost answer returns the same shift and changes nothing.
        JsonNode again = json(mockMvc.perform(as(post("/api/v1/shifts/handovers/%s/accept".formatted(handoverId))
                                .contentType(APPLICATION_JSON).content(accept), cashier2, TILL_A))
                .andExpect(status().isOk()).andReturn());
        assertThat(again.get("id").asText()).isEqualTo(shiftB);
        assertThat(shiftRepository.count()).isEqualTo(2);
    }

    @Test
    void wrongPin_changesNothing_andCountsTowardLockout() throws Exception {
        String shiftA = open(cashier, TILL_A);
        String handoverId = requestHandover(shiftA, cashier2, TILL_A);
        mockMvc.perform(as(post("/api/v1/shifts/handovers/%s/accept".formatted(handoverId))
                                .contentType(APPLICATION_JSON).content("{\"countedCash\":100,\"pin\":\"0000\"}"),
                        cashier2, TILL_A))
                .andExpect(status().isUnprocessableEntity());
        assertThat(shiftRepository.findById(shiftA).orElseThrow().getStatus())
                .isEqualTo(SalesConstants.SHIFT_STATUS_OPEN);
        assertThat(shiftHandoverRepository.findById(handoverId).orElseThrow().getStatus()).isEqualTo("pending");
        assertThat(userRepository.findById(cashier2.getId()).orElseThrow().getFailedAttempts()).isEqualTo(1);
    }

    @Test
    void acceptOnAnotherTill_isRefused() throws Exception {
        String shiftA = open(cashier, TILL_A);
        String handoverId = requestHandover(shiftA, cashier2, TILL_A);
        mockMvc.perform(as(post("/api/v1/shifts/handovers/%s/accept".formatted(handoverId))
                                .contentType(APPLICATION_JSON).content("{\"countedCash\":100,\"pin\":\"5678\"}"),
                        cashier2, TILL_B))
                .andExpect(status().isConflict());
        assertThat(shiftRepository.findById(shiftA).orElseThrow().getStatus())
                .isEqualTo(SalesConstants.SHIFT_STATUS_OPEN);
    }

    @Test
    void someoneElse_cannotAccept_andTheirPinIsNotTried() throws Exception {
        String shiftA = open(cashier, TILL_A);
        String handoverId = requestHandover(shiftA, cashier2, TILL_A);
        mockMvc.perform(as(post("/api/v1/shifts/handovers/%s/accept".formatted(handoverId))
                                .contentType(APPLICATION_JSON).content("{\"countedCash\":100,\"pin\":\"0000\"}"),
                        cashier, TILL_A))
                .andExpect(status().isForbidden());
        assertThat(userRepository.findById(cashier.getId()).orElseThrow().getFailedAttempts()).isZero();
    }

    @Test
    void onlyTheOpener_canHandOver_fromTheTillTheShiftIsOn() throws Exception {
        String shiftA = open(cashier, TILL_A);
        mockMvc.perform(as(post("/api/v1/shifts/%s/handovers".formatted(shiftA))
                                .contentType(APPLICATION_JSON)
                                .content("{\"toUserId\":\"%s\"}".formatted(cashier.getId())),
                        cashier2, TILL_A))
                .andExpect(status().isForbidden());
        mockMvc.perform(as(post("/api/v1/shifts/%s/handovers".formatted(shiftA))
                                .contentType(APPLICATION_JSON)
                                .content("{\"toUserId\":\"%s\"}".formatted(cashier2.getId())),
                        cashier, TILL_B))
                .andExpect(status().isConflict());
        // Nobody without a PIN or from another branch.
        mockMvc.perform(as(post("/api/v1/shifts/%s/handovers".formatted(shiftA))
                                .contentType(APPLICATION_JSON)
                                .content("{\"toUserId\":\"%s\"}".formatted(elsewhere.getId())),
                        cashier, TILL_A))
                .andExpect(status().isBadRequest());
        mockMvc.perform(as(post("/api/v1/shifts/%s/handovers".formatted(shiftA))
                                .contentType(APPLICATION_JSON)
                                .content("{\"toUserId\":\"%s\"}".formatted(admin.getId())),
                        cashier, TILL_A))
                .andExpect(status().isBadRequest());
    }

    @Test
    void declined_orExpired_cannotBeAccepted() throws Exception {
        String shiftA = open(cashier, TILL_A);
        String declined = requestHandover(shiftA, cashier2, TILL_A);
        mockMvc.perform(as(post("/api/v1/shifts/handovers/%s/cancel".formatted(declined)), cashier2, TILL_A))
                .andExpect(status().isOk());
        assertThat(shiftHandoverRepository.findById(declined).orElseThrow().getStatus()).isEqualTo("declined");
        mockMvc.perform(as(post("/api/v1/shifts/handovers/%s/accept".formatted(declined))
                                .contentType(APPLICATION_JSON).content("{\"countedCash\":100,\"pin\":\"5678\"}"),
                        cashier2, TILL_A))
                .andExpect(status().isConflict());

        String stale = requestHandover(shiftA, cashier2, TILL_A);
        var h = shiftHandoverRepository.findById(stale).orElseThrow();
        h.setExpiresAt(Instant.now().minusSeconds(60));
        shiftHandoverRepository.save(h);
        mockMvc.perform(as(post("/api/v1/shifts/handovers/%s/accept".formatted(stale))
                                .contentType(APPLICATION_JSON).content("{\"countedCash\":100,\"pin\":\"5678\"}"),
                        cashier2, TILL_A))
                .andExpect(status().isConflict());
        assertThat(shiftRepository.findById(shiftA).orElseThrow().getStatus())
                .isEqualTo(SalesConstants.SHIFT_STATUS_OPEN);
    }

    @Test
    void otherTenant_cannotSeeOrAcceptTheHandover() throws Exception {
        String shiftA = open(cashier, TILL_A);
        String handoverId = requestHandover(shiftA, cashier2, TILL_A);
        mockMvc.perform(post("/api/v1/shifts/handovers/%s/accept".formatted(handoverId))
                        .contentType(APPLICATION_JSON).content("{\"countedCash\":100,\"pin\":\"5678\"}")
                        .header("X-Tenant-Id", OTHER_TENANT)
                        .header("X-Till-Device-Id", TILL_A)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier2.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_ADMIN))
                .andExpect(status().isNotFound());
        assertThat(shiftRepository.findById(shiftA).orElseThrow().getStatus())
                .isEqualTo(SalesConstants.SHIFT_STATUS_OPEN);
    }

    private String requestHandover(String shiftId, User to, String till) throws Exception {
        return json(mockMvc.perform(as(post("/api/v1/shifts/%s/handovers".formatted(shiftId))
                                .contentType(APPLICATION_JSON)
                                .content("{\"toUserId\":\"%s\"}".formatted(to.getId())),
                        cashier, till))
                .andExpect(status().isCreated()).andReturn()).get("id").asText();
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
