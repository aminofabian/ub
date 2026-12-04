package zelisline.ub.desktop.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import zelisline.ub.credits.application.CreditSaleDebtService;
import zelisline.ub.credits.domain.CreditAccount;
import zelisline.ub.credits.domain.Customer;
import zelisline.ub.credits.repository.CreditAccountRepository;
import zelisline.ub.credits.repository.CreditTransactionRepository;
import zelisline.ub.credits.repository.CustomerMovementCutoverLineRepository;
import zelisline.ub.credits.repository.CustomerMovementSyncRepository;
import zelisline.ub.credits.repository.CustomerRepository;
import zelisline.ub.credits.repository.LoyaltyTransactionRepository;
import zelisline.ub.credits.repository.WalletTransactionRepository;
import zelisline.ub.identity.domain.Permission;
import zelisline.ub.identity.domain.Role;
import zelisline.ub.identity.domain.RolePermission;
import zelisline.ub.identity.repository.PermissionRepository;
import zelisline.ub.identity.repository.RolePermissionRepository;
import zelisline.ub.identity.repository.RoleRepository;
import zelisline.ub.platform.security.TestAuthenticationFilter;
import zelisline.ub.tenancy.domain.Business;
import zelisline.ub.tenancy.repository.BusinessRepository;
import zelisline.ub.tenancy.repository.DomainMappingRepository;

/**
 * Cloud endpoints of the customer-money movement sync (ADR 0078 §2, §3): the owner's comparison, the
 * till's cut-over calls, movements both ways, and the absolute totals a movement-sync till no longer
 * overwrites. A second business is denied throughout.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@TestPropertySource(properties = "spring.jpa.hibernate.ddl-auto=create-drop")
class DesktopCustomerMovementControllerIT {

    private static final String SHOP = "33338888-aaaa-bbbb-cccc-000000000001";
    private static final String OTHER = "33338888-aaaa-bbbb-cccc-000000000002";
    private static final String ROLE_OWNER = "33338888-0000-0000-0000-00000000000a";
    private static final String ROLE_CASHIER = "33338888-0000-0000-0000-00000000000b";
    private static final String ROLE_SYNC_CLERK = "33338888-0000-0000-0000-00000000000c";
    private static final String PERM_SYNC = "33338888-1111-0000-0000-000000000479";
    private static final String TILL = "the-shop-pc";
    private static final String BASE = "/api/v1/desktop/sync/customer-movements";

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private BusinessRepository businessRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private PermissionRepository permissionRepository;
    @Autowired private RolePermissionRepository rolePermissionRepository;
    @Autowired private CustomerRepository customerRepository;
    @Autowired private CreditAccountRepository creditAccountRepository;
    @Autowired private CreditTransactionRepository creditTransactionRepository;
    @Autowired private WalletTransactionRepository walletTransactionRepository;
    @Autowired private LoyaltyTransactionRepository loyaltyTransactionRepository;
    @Autowired private CustomerMovementSyncRepository syncRepository;
    @Autowired private CustomerMovementCutoverLineRepository lineRepository;
    @Autowired private CreditSaleDebtService creditSaleDebtService;

    @MockitoBean
    @SuppressWarnings("unused")
    private DomainMappingRepository domainMappingRepository;

    private Customer ann;

    @BeforeEach
    void seed() {
        lineRepository.deleteAll();
        syncRepository.deleteAll();
        loyaltyTransactionRepository.deleteAll();
        walletTransactionRepository.deleteAll();
        creditTransactionRepository.deleteAll();
        creditAccountRepository.deleteAll();
        customerRepository.deleteAll();
        rolePermissionRepository.deleteAll();
        roleRepository.deleteAll();
        permissionRepository.deleteAll();
        businessRepository.deleteAll();
        business(SHOP);
        business(OTHER);
        role(ROLE_OWNER, "owner");
        role(ROLE_CASHIER, "cashier");
        role(ROLE_SYNC_CLERK, "sync_clerk");
        Permission sync = new Permission();
        sync.setId(PERM_SYNC);
        sync.setPermissionKey("desktop.sync.customer_money");
        sync.setDescription("sync");
        permissionRepository.save(sync);
        grant(ROLE_OWNER, PERM_SYNC);
        grant(ROLE_SYNC_CLERK, PERM_SYNC);

        ann = new Customer();
        ann.setBusinessId(SHOP);
        ann.setName("Ann");
        customerRepository.save(ann);
        CreditAccount acc = new CreditAccount();
        acc.setBusinessId(SHOP);
        acc.setCustomerId(ann.getId());
        acc.setBalanceOwed(new BigDecimal("100"));
        creditAccountRepository.save(acc);
    }

    @Test
    void onlyTheOwnerSeesOrStartsTheComparison() throws Exception {
        mockMvc.perform(as(SHOP, ROLE_CASHIER, get("/api/v1/credits/movement-sync"))).andExpect(status().isForbidden());
        mockMvc.perform(as(SHOP, ROLE_CASHIER, post("/api/v1/credits/movement-sync/start"))).andExpect(status().isForbidden());
        mockMvc.perform(as(SHOP, ROLE_OWNER, get("/api/v1/credits/movement-sync")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("none"));
    }

    @Test
    void aPcSignedInWithoutTheSyncPermissionCannotMoveCustomerMoney() throws Exception {
        mockMvc.perform(as(SHOP, ROLE_OWNER, post("/api/v1/credits/movement-sync/start"))).andExpect(status().isOk());
        Map<String, Object> snapshot = Map.of("tillId", TILL, "takenAt", Instant.now().toString(), "customers", List.of());
        mockMvc.perform(as(SHOP, ROLE_CASHIER, get(BASE + "/cutover").param("tillId", TILL)))
                .andExpect(status().isForbidden());
        mockMvc.perform(as(SHOP, ROLE_CASHIER, post(BASE + "/cutover/snapshot").contentType(APPLICATION_JSON)
                        .content(json(snapshot))))
                .andExpect(status().isForbidden());
        mockMvc.perform(as(SHOP, ROLE_CASHIER, post(BASE + "/cutover/applied").contentType(APPLICATION_JSON)
                        .content(json(Map.of("tillId", TILL)))))
                .andExpect(status().isForbidden());
        mockMvc.perform(as(SHOP, ROLE_CASHIER, post(BASE).contentType(APPLICATION_JSON)
                        .content(json(batch(TILL, debt(ann.getId(), "500"))))))
                .andExpect(status().isForbidden());
        mockMvc.perform(as(SHOP, ROLE_CASHIER, get(BASE).param("tillId", TILL))).andExpect(status().isForbidden());
        assertThat(owed(ann)).isEqualByComparingTo("100");
        // A role the shop granted the permission to may.
        mockMvc.perform(as(SHOP, ROLE_SYNC_CLERK, get(BASE + "/cutover").param("tillId", TILL)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("requested"));
    }

    @Test
    void cutOverThenMovementsBothWays() throws Exception {
        // Movements are refused before any cut-over.
        mockMvc.perform(as(SHOP, ROLE_OWNER, post(BASE).contentType(APPLICATION_JSON)
                        .content(json(batch(TILL, debt(ann.getId(), "5"))))))
                .andExpect(status().isConflict());

        mockMvc.perform(as(SHOP, ROLE_OWNER, post("/api/v1/credits/movement-sync/start")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("requested"));
        mockMvc.perform(as(SHOP, ROLE_OWNER, get(BASE + "/cutover").param("tillId", TILL)))
                .andExpect(jsonPath("$.status").value("requested"));

        // The till says Ann owes 160.
        Map<String, Object> snapshot = Map.of(
                "tillId", TILL,
                "takenAt", Instant.now().toString(),
                "customers", List.of(Map.of(
                        "customerId", ann.getId(), "owed", "160", "wallet", "0", "points", 0,
                        "changedAt", Instant.now().toString())));
        mockMvc.perform(as(SHOP, ROLE_OWNER, post(BASE + "/cutover/snapshot").contentType(APPLICATION_JSON)
                        .content(json(snapshot))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("compared"));

        // While the owner decides, a till's absolute totals no longer overwrite the cloud's.
        Map<String, Object> customerPush = Map.of("shifts", List.of(), "customers", List.of(Map.of(
                "id", ann.getId(), "name", "Ann", "phones", List.of(),
                "creditAccount", Map.of("balanceOwed", "999", "walletBalance", "0", "loyaltyPoints", 0))));
        mockMvc.perform(as(SHOP, ROLE_OWNER, post("/api/v1/desktop/sync/shifts").contentType(APPLICATION_JSON)
                        .content(json(customerPush))))
                .andExpect(status().isOk());
        assertThat(owed(ann)).isEqualByComparingTo("100");

        mockMvc.perform(as(SHOP, ROLE_OWNER, get("/api/v1/credits/movement-sync")))
                .andExpect(jsonPath("$.status").value("compared"))
                .andExpect(jsonPath("$.lines.length()").value(1))
                .andExpect(jsonPath("$.lines[0].suggestedSide").value("till"))
                .andExpect(jsonPath("$.lines[0].till.owed").value(160.0))
                .andExpect(jsonPath("$.lines[0].online.owed").value(100.0));
        mockMvc.perform(as(SHOP, ROLE_CASHIER, post("/api/v1/credits/movement-sync/resolve").contentType(APPLICATION_JSON)
                        .content(json(Map.of("choices", List.of(Map.of("customerId", ann.getId(), "side", "till")))))))
                .andExpect(status().isForbidden());
        mockMvc.perform(as(SHOP, ROLE_OWNER, post("/api/v1/credits/movement-sync/resolve").contentType(APPLICATION_JSON)
                        .content(json(Map.of("choices", List.of(Map.of("customerId", ann.getId(), "side", "till")))))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("resolved"));
        assertThat(owed(ann)).isEqualByComparingTo("160");

        // Another PC cannot finish it; this one can.
        mockMvc.perform(as(SHOP, ROLE_OWNER, post(BASE + "/cutover/applied").contentType(APPLICATION_JSON)
                        .content(json(Map.of("tillId", "another-pc")))))
                .andExpect(status().isConflict());
        mockMvc.perform(as(SHOP, ROLE_OWNER, get(BASE + "/cutover").param("tillId", TILL)))
                .andExpect(jsonPath("$.status").value("resolved"))
                .andExpect(jsonPath("$.adjustments.length()").value(0));
        mockMvc.perform(as(SHOP, ROLE_OWNER, post(BASE + "/cutover/applied").contentType(APPLICATION_JSON)
                        .content(json(Map.of("tillId", TILL)))))
                .andExpect(jsonPath("$.status").value("active"));

        // Till -> cloud: a tab sale made on the till. Applied once; a replay is "already had".
        Map<String, Object> sale = debt(ann.getId(), "40");
        JsonNode first = postMovements(SHOP, batch(TILL, sale));
        assertThat(first.path("outcomes").get(0).path("outcome").asText()).isEqualTo("applied");
        JsonNode again = postMovements(SHOP, batch(TILL, sale));
        assertThat(again.path("outcomes").get(0).path("outcome").asText()).isEqualTo("already_had");
        assertThat(owed(ann)).isEqualByComparingTo("200");

        // A row whose customer is not online yet is left out (the till sends it again).
        JsonNode waiting = postMovements(SHOP, batch(TILL, debt(UUID.randomUUID().toString(), "3")));
        assertThat(waiting.path("outcomes").size()).isZero();

        // Another PC of the same shop is refused.
        mockMvc.perform(as(SHOP, ROLE_OWNER, post(BASE).contentType(APPLICATION_JSON)
                        .content(json(batch("another-pc", debt(ann.getId(), "1"))))))
                .andExpect(status().isConflict());

        // Another business: no cut-over there, and this shop's customer is untouched.
        mockMvc.perform(as(OTHER, ROLE_OWNER, post(BASE).contentType(APPLICATION_JSON)
                        .content(json(batch(TILL, debt(ann.getId(), "1000"))))))
                .andExpect(status().isConflict());
        mockMvc.perform(as(OTHER, ROLE_OWNER, get(BASE).param("tillId", TILL))).andExpect(status().isConflict());
        assertThat(owed(ann)).isEqualByComparingTo("200");

        // Cloud -> till: a tab payment taken online. The till's own row does not come back.
        CreditAccount acc = creditAccountRepository.findByCustomerIdAndBusinessId(ann.getId(), SHOP).orElseThrow();
        creditSaleDebtService.applyInboundArPayment(SHOP, acc.getId(), new BigDecimal("25"), null);
        JsonNode page = objectMapper.readTree(mockMvc.perform(as(SHOP, ROLE_OWNER, get(BASE).param("tillId", TILL)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertThat(page.path("movements").size()).isEqualTo(1);
        assertThat(page.path("movements").get(0).path("txnType").asText()).isEqualTo("payment");
        assertThat(page.path("movements").get(0).path("delta").decimalValue()).isEqualByComparingTo("-25");
        assertThat(page.path("more").asBoolean()).isFalse();
        // After the cursor: nothing.
        JsonNode next = objectMapper.readTree(mockMvc.perform(as(SHOP, ROLE_OWNER, get(BASE).param("tillId", TILL)
                        .param("since", page.path("nextAt").asText()).param("sinceId", page.path("nextId").asText())))
                .andReturn().getResponse().getContentAsString());
        assertThat(next.path("movements").size()).isZero();
    }

    private JsonNode postMovements(String businessId, Map<String, Object> body) throws Exception {
        return objectMapper.readTree(mockMvc.perform(as(businessId, ROLE_OWNER, post(BASE).contentType(APPLICATION_JSON)
                        .content(json(body))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
    }

    private static Map<String, Object> batch(String tillId, Map<String, Object> movement) {
        return Map.of("tillId", tillId, "movements", List.of(movement));
    }

    private static Map<String, Object> debt(String customerId, String amount) {
        return Map.of(
                "id", UUID.randomUUID().toString(),
                "kind", "credit",
                "customerId", customerId,
                "txnType", "debt",
                "amount", amount,
                "delta", amount,
                "createdAt", Instant.now().plusSeconds(5).toString());
    }

    private BigDecimal owed(Customer c) {
        return creditAccountRepository.findByCustomerIdAndBusinessId(c.getId(), c.getBusinessId())
                .orElseThrow().getBalanceOwed();
    }

    private String json(Object o) throws Exception {
        return objectMapper.writeValueAsString(o);
    }

    private static MockHttpServletRequestBuilder as(String businessId, String roleId, MockHttpServletRequestBuilder b) {
        return b.header("X-Tenant-Id", businessId)
                .header(TestAuthenticationFilter.HEADER_USER_ID, "user-" + roleId.substring(roleId.length() - 1))
                .header(TestAuthenticationFilter.HEADER_ROLE_ID, roleId);
    }

    private void business(String id) {
        Business b = new Business();
        b.setId(id);
        b.setName(id);
        b.setSlug("s-" + id.substring(id.length() - 4));
        businessRepository.save(b);
    }

    private void grant(String roleId, String permissionId) {
        RolePermission rp = new RolePermission();
        rp.setId(new RolePermission.Id(roleId, permissionId));
        rolePermissionRepository.save(rp);
    }

    private void role(String id, String key) {
        Role r = new Role();
        r.setId(id);
        r.setBusinessId(null);
        r.setRoleKey(key);
        r.setName(key);
        r.setSystem(true);
        roleRepository.save(r);
    }
}
