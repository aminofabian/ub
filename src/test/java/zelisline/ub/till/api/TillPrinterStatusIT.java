package zelisline.ub.till.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import zelisline.ub.identity.domain.Role;
import zelisline.ub.identity.domain.SuperAdmin;
import zelisline.ub.identity.domain.User;
import zelisline.ub.identity.domain.UserStatus;
import zelisline.ub.identity.repository.RoleRepository;
import zelisline.ub.identity.repository.SuperAdminRepository;
import zelisline.ub.identity.repository.UserRepository;
import zelisline.ub.identity.repository.UserSessionRepository;
import zelisline.ub.platform.installs.DesktopInstallRepository;
import zelisline.ub.tenancy.domain.Branch;
import zelisline.ub.tenancy.domain.Business;
import zelisline.ub.tenancy.repository.BranchRepository;
import zelisline.ub.tenancy.repository.BusinessRepository;
import zelisline.ub.till.domain.TillPrinterStatus;
import zelisline.ub.till.repository.TillPrinterStatusRepository;

/**
 * Receipt-printer reporting (ADR 0065): {@code POST /till-printer-status} from a
 * till, and the super-admin read side
 * ({@code /super-admin/businesses/printer-summary}, {@code /{id}/printers}).
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@TestPropertySource(properties = "spring.jpa.hibernate.ddl-auto=create-drop")
class TillPrinterStatusIT {

    private static final String OWNER_ROLE_ID = "22222222-0000-0000-0000-000000000001";
    private static final String TILL_A = "till-device-aaaa-1111";

    @Autowired private MockMvc mockMvc;
    @Autowired private SuperAdminRepository superAdminRepository;
    @Autowired private BusinessRepository businessRepository;
    @Autowired private BranchRepository branchRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private UserSessionRepository userSessionRepository;
    @Autowired private TillPrinterStatusRepository statusRepository;
    @Autowired private DesktopInstallRepository desktopInstallRepository;
    @Autowired private PasswordEncoder passwordEncoder;

    private String saToken;
    private String businessA;
    private String businessB;
    private String branchA;
    private String branchB;
    private String userA;
    private String userB;

    @BeforeEach
    void seed() throws Exception {
        statusRepository.deleteAll();
        desktopInstallRepository.deleteAll();
        superAdminRepository.deleteAll();
        userSessionRepository.deleteAll();
        userRepository.deleteAll();
        roleRepository.deleteAll();
        branchRepository.deleteAll();
        businessRepository.deleteAll();

        SuperAdmin admin = new SuperAdmin();
        admin.setEmail("ops@example.com");
        admin.setName("Ops");
        admin.setPasswordHash(passwordEncoder.encode("super-secret-pass"));
        admin.setActive(true);
        superAdminRepository.save(admin);

        Role owner = new Role();
        owner.setId(OWNER_ROLE_ID);
        owner.setBusinessId(null);
        owner.setRoleKey("owner");
        owner.setName("Owner");
        owner.setSystem(true);
        roleRepository.save(owner);

        businessA = business("Alpha Shop", "alpha-shop");
        businessB = business("Beta Shop", "beta-shop");
        branchA = branch(businessA, "Alpha Counter");
        branchB = branch(businessB, "Beta Counter");
        userA = user(businessA, "Amina", "amina@alpha.test");
        userB = user(businessB, "Baraka", "baraka@beta.test");

        String json = mockMvc.perform(post("/api/v1/super-admin/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"ops@example.com","password":"super-secret-pass"}
                                """))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        saToken = JsonPath.read(json, "$.accessToken");
    }

    @Test
    void tillReportShowsInSuperAdminViews() throws Exception {
        report(businessA, userA, TILL_A, body(branchA, "system", "XP-80", "printed", now()))
                .andExpect(status().isNoContent());

        mockMvc.perform(get("/api/v1/super-admin/businesses/{b}/printers", businessA)
                        .header("Authorization", "Bearer " + saToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tills", hasSize(1)))
                .andExpect(jsonPath("$.tills[0].deviceKey").value(TILL_A))
                .andExpect(jsonPath("$.tills[0].branchName").value("Alpha Counter"))
                .andExpect(jsonPath("$.tills[0].lastUserName").value("Amina"))
                .andExpect(jsonPath("$.tills[0].connection").value("system"))
                .andExpect(jsonPath("$.tills[0].printerName").value("XP-80"))
                .andExpect(jsonPath("$.tills[0].bridgeVersion").value("1.4.0"))
                .andExpect(jsonPath("$.tills[0].lastOutcome").value("printed"))
                .andExpect(jsonPath("$.tills[0].lastPrintedAt").isNotEmpty())
                .andExpect(jsonPath("$.desktopInstalls", hasSize(0)));

        mockMvc.perform(get("/api/v1/super-admin/businesses/printer-summary")
                        .header("Authorization", "Bearer " + saToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].businessId").value(businessA))
                .andExpect(jsonPath("$[0].tills").value(1))
                .andExpect(jsonPath("$[0].printing").value(1))
                .andExpect(jsonPath("$[0].failing").value(0));
    }

    @Test
    void sameDeviceKeyInTwoTenantsStaysSeparate() throws Exception {
        report(businessA, userA, TILL_A, body(branchA, "system", "XP-80", "printed", now()))
                .andExpect(status().isNoContent());
        report(businessB, userB, TILL_A, body(branchB, "network", null, "failed", now()))
                .andExpect(status().isNoContent());

        assertThat(statusRepository.findAll()).hasSize(2);
        mockMvc.perform(get("/api/v1/super-admin/businesses/{b}/printers", businessA)
                        .header("Authorization", "Bearer " + saToken))
                .andExpect(jsonPath("$.tills", hasSize(1)))
                .andExpect(jsonPath("$.tills[0].lastOutcome").value("printed"));
        mockMvc.perform(get("/api/v1/super-admin/businesses/{b}/printers", businessB)
                        .header("Authorization", "Bearer " + saToken))
                .andExpect(jsonPath("$.tills", hasSize(1)))
                .andExpect(jsonPath("$.tills[0].lastOutcome").value("failed"));
    }

    @Test
    void anotherTenantsBranchIsRefused() throws Exception {
        report(businessA, userA, TILL_A, body(branchB, "system", "XP-80", "printed", now()))
                .andExpect(status().isNotFound());
        assertThat(statusRepository.findAll()).isEmpty();
    }

    @Test
    void tenantCannotReportIntoAnotherTenantByHeader() throws Exception {
        // A real JWT for tenant A (the test-auth headers take the tenant from the
        // header, so they cannot express this), sent with tenant B's id.
        String json = mockMvc.perform(post("/api/v1/super-admin/businesses/{b}/impersonate", businessA)
                        .header("Authorization", "Bearer " + saToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        String tokenA = JsonPath.read(json, "$.accessToken");

        mockMvc.perform(post("/api/v1/till-printer-status")
                        .header("Authorization", "Bearer " + tokenA)
                        .header("X-Tenant-Id", businessB)
                        .header("X-Till-Device-Id", TILL_A)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(null, "system", "XP-80", "printed", now())))
                .andExpect(status().is4xxClientError());
        assertThat(statusRepository.findAll().stream().map(TillPrinterStatus::getBusinessId))
                .doesNotContain(businessB);
    }

    @Test
    void missingOrBadDeviceKeyIs400() throws Exception {
        mockMvc.perform(post("/api/v1/till-printer-status")
                        .header("X-Tenant-Id", businessA)
                        .header("X-Test-User-Id", userA)
                        .header("X-Test-Role-Id", OWNER_ROLE_ID)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(branchA, "system", "XP-80", "printed", now())))
                .andExpect(status().isBadRequest());
        report(businessA, userA, "bad key!", body(branchA, "system", "XP-80", "printed", now()))
                .andExpect(status().isBadRequest());
    }

    @Test
    void unknownOutcomeOrConnectionIs400() throws Exception {
        report(businessA, userA, TILL_A, body(branchA, "system", "XP-80", "exploded", now()))
                .andExpect(status().isBadRequest());
        report(businessA, userA, TILL_A, body(branchA, "bluetooth", "XP-80", "printed", now()))
                .andExpect(status().isBadRequest());
    }

    @Test
    void duplicateReportIsHarmless() throws Exception {
        String same = body(branchA, "system", "XP-80", "printed", now());
        report(businessA, userA, TILL_A, same).andExpect(status().isNoContent());
        report(businessA, userA, TILL_A, same).andExpect(status().isNoContent());
        assertThat(statusRepository.findAll()).hasSize(1);
    }

    @Test
    void lateReportDoesNotReplaceNewerOutcome() throws Exception {
        Instant newer = Instant.now().minus(1, ChronoUnit.MINUTES);
        Instant older = newer.minus(1, ChronoUnit.HOURS);
        report(businessA, userA, TILL_A, body(branchA, "system", "XP-80", "failed", newer))
                .andExpect(status().isNoContent());
        // An offline print from an hour ago arrives late.
        report(businessA, userA, TILL_A, body(branchA, "system", "XP-80", "printed", older))
                .andExpect(status().isNoContent());

        TillPrinterStatus row = statusRepository.findByBusinessIdAndDeviceKey(businessA, TILL_A).orElseThrow();
        assertThat(row.getLastOutcome()).isEqualTo("failed");
        assertThat(row.getLastPrintedAt()).isNotNull();
        assertThat(row.getReportedAt().truncatedTo(ChronoUnit.MILLIS))
                .isEqualTo(newer.truncatedTo(ChronoUnit.MILLIS));
    }

    @Test
    void futureTillClockIsClampedToServerTime() throws Exception {
        Instant future = Instant.now().plus(2, ChronoUnit.DAYS);
        report(businessA, userA, TILL_A, body(branchA, "system", "XP-80", "printed", future))
                .andExpect(status().isNoContent());
        TillPrinterStatus row = statusRepository.findByBusinessIdAndDeviceKey(businessA, TILL_A).orElseThrow();
        assertThat(row.getReportedAt()).isBefore(Instant.now().plus(1, ChronoUnit.MINUTES));
    }

    @Test
    void noPrinterReportDropsPrinterName() throws Exception {
        report(businessA, userA, TILL_A, body(branchA, "none", "should-not-store", "no_printer", now()))
                .andExpect(status().isNoContent());
        TillPrinterStatus row = statusRepository.findByBusinessIdAndDeviceKey(businessA, TILL_A).orElseThrow();
        assertThat(row.getPrinterName()).isNull();
        assertThat(row.getLastOutcome()).isEqualTo("no_printer");
    }

    @Test
    void networkPrinterKeepsPortButNeverHost() throws Exception {
        report(businessA, userA, TILL_A, withPort(body(branchA, "network", null, "printed", now()), 9101))
                .andExpect(status().isNoContent());
        TillPrinterStatus row = statusRepository.findByBusinessIdAndDeviceKey(businessA, TILL_A).orElseThrow();
        assertThat(row.getConnectionType()).isEqualTo("network");
        assertThat(row.getPrinterPort()).isEqualTo(9101);
        assertThat(row.getPrinterName()).isNull();
    }

    @Test
    void portIsDroppedForOtherConnectionsAndWhenTheTillMovesOffNetwork() throws Exception {
        Instant first = Instant.now().minus(2, ChronoUnit.MINUTES);
        report(businessA, userA, TILL_A, withPort(body(branchA, "network", null, "printed", first), 9100))
                .andExpect(status().isNoContent());
        report(businessA, userA, TILL_A, withPort(body(branchA, "system", "XP-80", "printed", now()), 9100))
                .andExpect(status().isNoContent());
        TillPrinterStatus row = statusRepository.findByBusinessIdAndDeviceKey(businessA, TILL_A).orElseThrow();
        assertThat(row.getConnectionType()).isEqualTo("system");
        assertThat(row.getPrinterPort()).isNull();

        report(businessB, userB, TILL_A, withPort(body(branchB, "none", null, "no_printer", now()), 9100))
                .andExpect(status().isNoContent());
        assertThat(statusRepository.findByBusinessIdAndDeviceKey(businessB, TILL_A).orElseThrow().getPrinterPort())
                .isNull();
    }

    @Test
    void lateReportDoesNotReplaceNewerPort() throws Exception {
        Instant newer = Instant.now().minus(1, ChronoUnit.MINUTES);
        report(businessA, userA, TILL_A, withPort(body(branchA, "network", null, "printed", newer), 9100))
                .andExpect(status().isNoContent());
        report(businessA, userA, TILL_A,
                        withPort(body(branchA, "network", null, "printed", newer.minus(1, ChronoUnit.HOURS)), 6001))
                .andExpect(status().isNoContent());
        assertThat(statusRepository.findByBusinessIdAndDeviceKey(businessA, TILL_A).orElseThrow().getPrinterPort())
                .isEqualTo(9100);
    }

    @Test
    void portOutOfRangeIs400() throws Exception {
        report(businessA, userA, TILL_A, withPort(body(branchA, "network", null, "printed", now()), 0))
                .andExpect(status().isBadRequest());
        report(businessA, userA, TILL_A, withPort(body(branchA, "network", null, "printed", now()), 65536))
                .andExpect(status().isBadRequest());
        assertThat(statusRepository.findAll()).isEmpty();
    }

    @Test
    void reportWithoutPortFromOlderTillsStillWorks() throws Exception {
        report(businessA, userA, TILL_A, body(branchA, "network", null, "printed", now()))
                .andExpect(status().isNoContent());
        assertThat(statusRepository.findByBusinessIdAndDeviceKey(businessA, TILL_A).orElseThrow().getPrinterPort())
                .isNull();
    }

    @Test
    void desktopCheckInCountsTowardsItsTenant() throws Exception {
        mockMvc.perform(post("/api/v1/platform/desktop-installs")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"installId":"install-1234","machineId":"abc123","businessName":"Alpha Shop",
                                 "cloudBusinessId":"%s","printerMode":"network","printerConfigured":true}
                                """.formatted(businessA)))
                .andExpect(status().isCreated());

        mockMvc.perform(get("/api/v1/super-admin/businesses/printer-summary")
                        .header("Authorization", "Bearer " + saToken))
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].businessId").value(businessA))
                .andExpect(jsonPath("$[0].tills").value(0))
                .andExpect(jsonPath("$[0].desktopInstalls").value(1))
                .andExpect(jsonPath("$[0].desktopWithPrinter").value(1));
        mockMvc.perform(get("/api/v1/super-admin/businesses/{b}/printers", businessA)
                        .header("Authorization", "Bearer " + saToken))
                .andExpect(jsonPath("$.desktopInstalls", hasSize(1)))
                .andExpect(jsonPath("$.desktopInstalls[0].printerMode").value("network"));
    }

    @Test
    void unknownBusinessIs404() throws Exception {
        mockMvc.perform(get("/api/v1/super-admin/businesses/{b}/printers", "00000000-0000-0000-0000-000000000000")
                        .header("Authorization", "Bearer " + saToken))
                .andExpect(status().isNotFound());
    }

    @Test
    void tenantUserCannotReadSuperAdminPrinterViews() throws Exception {
        mockMvc.perform(get("/api/v1/super-admin/businesses/printer-summary")
                        .header("X-Tenant-Id", businessA)
                        .header("X-Test-User-Id", userA)
                        .header("X-Test-Role-Id", OWNER_ROLE_ID))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/super-admin/businesses/{b}/printers", businessA)
                        .header("X-Tenant-Id", businessA)
                        .header("X-Test-User-Id", userA)
                        .header("X-Test-Role-Id", OWNER_ROLE_ID))
                .andExpect(status().isForbidden());
    }

    @Test
    void anonymousCannotReport() throws Exception {
        mockMvc.perform(post("/api/v1/till-printer-status")
                        .header("X-Tenant-Id", businessA)
                        .header("X-Till-Device-Id", TILL_A)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(branchA, "system", "XP-80", "printed", now())))
                .andExpect(status().is4xxClientError());
        assertThat(statusRepository.findAll()).isEmpty();
    }

    private ResultActions report(String businessId, String userId, String deviceKey, String json) throws Exception {
        return mockMvc.perform(post("/api/v1/till-printer-status")
                .header("X-Tenant-Id", businessId)
                .header("X-Test-User-Id", userId)
                .header("X-Test-Role-Id", OWNER_ROLE_ID)
                .header("X-Till-Device-Id", deviceKey)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json));
    }

    private static Instant now() {
        return Instant.now();
    }

    private static String body(String branchId, String connection, String printerName, String outcome, Instant at) {
        return """
                {"branchId":%s,"connection":"%s","printerName":%s,"bridgeVersion":"1.4.0",
                 "bridgePlatform":"windows","outcome":"%s","failure":"paper out","reportedAt":"%s"}
                """.formatted(
                branchId == null ? "null" : "\"" + branchId + "\"",
                connection,
                printerName == null ? "null" : "\"" + printerName + "\"",
                outcome,
                at.toString());
    }

    /** Adds {@code printerPort} to a report body. */
    private static String withPort(String json, int port) {
        return json.replaceFirst("\\{", "{\"printerPort\":" + port + ",");
    }

    private String business(String name, String slug) {
        Business b = new Business();
        b.setName(name);
        b.setSlug(slug);
        b.setActive(true);
        businessRepository.save(b);
        return b.getId();
    }

    private String branch(String businessId, String name) {
        Branch br = new Branch();
        br.setBusinessId(businessId);
        br.setName(name);
        branchRepository.save(br);
        return br.getId();
    }

    private String user(String businessId, String name, String email) {
        User u = new User();
        u.setBusinessId(businessId);
        u.setEmail(email);
        u.setName(name);
        u.setRoleId(OWNER_ROLE_ID);
        u.setStatus(UserStatus.ACTIVE);
        u.setPasswordHash(passwordEncoder.encode("p"));
        userRepository.save(u);
        return u.getId();
    }
}
