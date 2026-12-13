package zelisline.ub.sales.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import zelisline.ub.identity.domain.Permission;
import zelisline.ub.identity.domain.Role;
import zelisline.ub.identity.domain.RolePermission;
import zelisline.ub.identity.domain.User;
import zelisline.ub.identity.domain.UserStatus;
import zelisline.ub.identity.repository.PermissionRepository;
import zelisline.ub.identity.repository.RolePermissionRepository;
import zelisline.ub.identity.repository.RoleRepository;
import zelisline.ub.identity.repository.UserRepository;
import zelisline.ub.sales.SalesConstants;
import zelisline.ub.sales.api.dto.AdjustSalePaymentsRequest;
import zelisline.ub.sales.api.dto.CreateDrawoutRequest;
import zelisline.ub.sales.api.dto.PatchUpdateShiftOpeningRequest;
import zelisline.ub.sales.api.dto.PostCloseShiftRequest;
import zelisline.ub.sales.api.dto.PostOpenShiftRequest;
import zelisline.ub.sales.api.dto.PostSalePaymentRequest;
import zelisline.ub.sales.api.dto.PostVoidSaleRequest;
import zelisline.ub.sales.domain.Sale;
import zelisline.ub.sales.domain.Shift;
import zelisline.ub.sales.repository.SaleRepository;
import zelisline.ub.sales.repository.ShiftRepository;
import zelisline.ub.tenancy.domain.Branch;
import zelisline.ub.tenancy.domain.Business;
import zelisline.ub.tenancy.repository.BranchRepository;
import zelisline.ub.tenancy.repository.BusinessRepository;
import zelisline.ub.tenancy.repository.DomainMappingRepository;

/**
 * ADR 0077 S4: on the cloud, a shift uploaded by a Kiosk Desktop till is a copy
 * the till owns ({@code mirrored}). The cloud must not sell into it,
 * move it to a web till, hand it over or edit its float. An owner or admin
 * may close or void it. The till's next
 * upload would overwrite a change made online, and the drawer would not add up. Opening
 * a separate online shift beside it stays possible.
 */
@SpringBootTest
@ActiveProfiles("test")
@TestPropertySource(properties = "spring.jpa.hibernate.ddl-auto=create-drop")
class MirroredShiftGuardIT {

    private static final String TENANT = "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbd1";
    private static final String ROLE = "22222222-0000-0000-0000-0000000000d1";
    private static final String DESKTOP_TILL = "desktop-lan-till-0001";
    private static final String WEB_TILL = "web-tablet-till-0002";

    @Autowired private ShiftService shiftService;
    @Autowired private OpenShiftResolver openShiftResolver;
    @Autowired private ShiftRepository shiftRepository;
    @Autowired private BusinessRepository businessRepository;
    @Autowired private BranchRepository branchRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private TransactionTemplate transactionTemplate;
    @Autowired private SaleRepository saleRepository;
    @Autowired private PermissionRepository permissionRepository;
    @Autowired private RolePermissionRepository rolePermissionRepository;
    @Autowired private SaleVoidService saleVoidService;
    @Autowired private SalePaymentAdjustService salePaymentAdjustService;
    @Autowired private DrawoutService drawoutService;

    @MockitoBean
    @SuppressWarnings("unused")
    private DomainMappingRepository domainMappingRepository;

    private String branchId;
    private String cashierId;

    @BeforeEach
    void seed() {
        saleRepository.deleteAll();
        shiftRepository.deleteAll();
        userRepository.deleteAll();
        rolePermissionRepository.deleteAll();
        roleRepository.deleteAll();
        permissionRepository.deleteAll();
        branchRepository.deleteAll();
        businessRepository.deleteAll();

        Business b = new Business();
        b.setId(TENANT);
        b.setName("Mirror Shop");
        b.setSlug("mirror-shift-shop");
        businessRepository.save(b);

        Branch br = new Branch();
        br.setBusinessId(TENANT);
        br.setName("Counter");
        branchRepository.save(br);
        branchId = br.getId();

        Role r = new Role();
        r.setId(ROLE);
        r.setBusinessId(null);
        r.setRoleKey("owner");
        r.setName("Owner");
        r.setSystem(true);
        roleRepository.save(r);
        Permission voidAny = new Permission();
        voidAny.setId("11111111-0000-0000-0000-0000000000d1");
        voidAny.setPermissionKey("sales.void.any");
        voidAny.setDescription("void any sale");
        permissionRepository.save(voidAny);
        RolePermission rp = new RolePermission();
        rp.setId(new RolePermission.Id(ROLE, voidAny.getId()));
        rolePermissionRepository.save(rp);

        User u = new User();
        u.setBusinessId(TENANT);
        u.setEmail("cashier-mirror@test");
        u.setName("Cashier");
        u.setRoleId(ROLE);
        u.setBranchId(branchId);
        u.setStatus(UserStatus.ACTIVE);
        u.setPasswordHash("$2a$10$stubstubstubstubstubstubstubstubst");
        cashierId = userRepository.save(u).getId();
    }

    private Shift tillShift(String tillKey, boolean autoManaged) {
        Shift s = new Shift();
        s.setId(java.util.UUID.randomUUID().toString());
        s.setBusinessId(TENANT);
        s.setBranchId(branchId);
        s.setOpenedBy(cashierId);
        s.setTillDeviceKey(tillKey);
        s.setStatus(SalesConstants.SHIFT_STATUS_OPEN);
        s.setOpeningCash(new BigDecimal("1000.00"));
        s.setExpectedClosingCash(new BigDecimal("1000.00"));
        s.setOpenedAt(Instant.now());
        s.setAutoManaged(autoManaged);
        s.setMirrored(true);
        return shiftRepository.save(s);
    }

    private static void assertConflict(Runnable call) {
        assertThatThrownBy(call::run)
            .isInstanceOf(ResponseStatusException.class)
            .satisfies(e -> assertThat(((ResponseStatusException) e).getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
    }

    @Test
    void aSaleFindsNoOpenShiftOnATillsShift() {
        tillShift(null, false);           // the till's shared branch drawer
        tillShift(WEB_TILL, false);       // even with this tablet's own key

        assertThat(openShiftResolver.findOpen(TENANT, branchId, null)).isEmpty();
        assertThat(openShiftResolver.findOpen(TENANT, branchId, WEB_TILL)).isEmpty();
        transactionTemplate.executeWithoutResult(tx -> {
            assertThat(openShiftResolver.findOpenForUpdate(TENANT, branchId, null)).isEmpty();
            assertThat(openShiftResolver.findOpenForUpdate(TENANT, branchId, WEB_TILL)).isEmpty();
        });
    }

    @Test
    void anOnlineShiftCanBeOpenedBesideATillsShift() {
        tillShift(null, false);
        tillShift(WEB_TILL, false);

        assertThat(openShiftResolver.hasOpenConflict(TENANT, branchId, WEB_TILL)).isFalse();
        assertThat(openShiftResolver.hasOpenConflict(TENANT, branchId, null)).isFalse();
        var opened = shiftService.openShift(TENANT,
            new PostOpenShiftRequest(branchId, BigDecimal.ZERO, null, null), cashierId, WEB_TILL);

        assertThat(openShiftResolver.findOpen(TENANT, branchId, WEB_TILL))
            .map(Shift::getId)
            .contains(opened.id());
    }

    @Test
    void aCashierCannotCloseATillsShiftOnline() {
        Shift s = tillShift(DESKTOP_TILL, false);
        String cashierRoleId = role("cashier", "33333333-0000-0000-0000-0000000000d1");

        assertConflict(() -> shiftService.closeShift(TENANT, s.getId(),
            new PostCloseShiftRequest(new BigDecimal("1000.00"), null, null, null, null),
            cashierId, cashierRoleId, DESKTOP_TILL));
        assertThat(shiftRepository.findById(s.getId()).orElseThrow().getStatus())
            .isEqualTo(SalesConstants.SHIFT_STATUS_OPEN);
    }

    @Test
    void anOwnerCanCloseATillsShiftOnline() {
        Shift s = tillShift(DESKTOP_TILL, false);

        var closed = shiftService.closeShift(TENANT, s.getId(),
            new PostCloseShiftRequest(new BigDecimal("1000.00"), "Closed from Shifts.", null, null, null),
            cashierId, ROLE, null);

        assertThat(closed.status()).isEqualTo(SalesConstants.SHIFT_STATUS_CLOSED);
        Shift stored = shiftRepository.findById(s.getId()).orElseThrow();
        assertThat(stored.getStatus()).isEqualTo(SalesConstants.SHIFT_STATUS_CLOSED);
        assertThat(stored.getClosedBy()).isEqualTo(cashierId);
    }

    @Test
    void anAdminCanVoidATillsShiftOnlineAtTheExpectedCash() {
        Shift s = tillShift(DESKTOP_TILL, false);
        String adminRoleId = role("admin", "44444444-0000-0000-0000-0000000000d1");

        var closed = shiftService.closeShift(TENANT, s.getId(),
            new PostCloseShiftRequest(new BigDecimal("1000.00"),
                "Voided from Shifts. Closed at the expected cash without a drawer count.", null, null, null),
            cashierId, adminRoleId, null);

        assertThat(closed.status()).isEqualTo(SalesConstants.SHIFT_STATUS_CLOSED);
        assertThat(closed.closingVariance()).isEqualByComparingTo("0.00");
    }

    private String role(String key, String id) {
        Role role = new Role();
        role.setId(id);
        role.setBusinessId(null);
        role.setRoleKey(key);
        role.setName(key);
        role.setSystem(true);
        return roleRepository.save(role).getId();
    }

    @Test
    void aTillsShiftIsNotOfferedOrMovedToAWebTill() {
        Shift s = tillShift(DESKTOP_TILL, false);

        assertThat(shiftService.listTransferableShifts(TENANT, branchId, cashierId, WEB_TILL)).isEmpty();
        assertConflict(() -> shiftService.transferShiftToThisTill(
            TENANT, s.getId(), cashierId, ROLE, branchId, WEB_TILL));
        assertThat(shiftRepository.findById(s.getId()).orElseThrow().getTillDeviceKey()).isEqualTo(DESKTOP_TILL);
    }

    @Test
    void aTillsShiftOpeningFloatCannotBeEditedOnline() {
        Shift s = tillShift(DESKTOP_TILL, false);

        assertConflict(() -> shiftService.updateOpening(TENANT, s.getId(),
            new PatchUpdateShiftOpeningRequest(new BigDecimal("500.00"), null, null, "wrong float"), cashierId));
    }

    @Test
    void autoCloseLeavesATillsHiddenShiftAlone() {
        Shift s = tillShift(DESKTOP_TILL, true);

        assertThat(shiftService.closeAutoManagedShifts(TENANT, cashierId)).isZero();
        assertThat(shiftRepository.findById(s.getId()).orElseThrow().getStatus())
            .isEqualTo(SalesConstants.SHIFT_STATUS_OPEN);
    }

    @Test
    void anOrdinaryOnlineShiftIsStillFound() {
        Shift s = tillShift(WEB_TILL, false);
        s.setMirrored(false);
        shiftRepository.save(s);

        assertThat(openShiftResolver.findOpen(TENANT, branchId, WEB_TILL)).map(Shift::getId).contains(s.getId());
        assertThat(shiftService.listTransferableShifts(TENANT, branchId, cashierId, "another-tablet-0003"))
            .hasSize(1);
    }

    private Sale tillSale(Shift shift) {
        Sale sale = new Sale();
        sale.setId(java.util.UUID.randomUUID().toString());
        sale.setBusinessId(TENANT);
        sale.setBranchId(branchId);
        sale.setShiftId(shift.getId());
        sale.setStatus(SalesConstants.SALE_STATUS_COMPLETED);
        sale.setIdempotencyKey("idem-" + sale.getId());
        sale.setGrandTotal(new BigDecimal("700.00"));
        sale.setSoldBy(cashierId);
        sale.setSoldAt(Instant.now());
        return saleRepository.save(sale);
    }

    private static void assertConflictSaying(Runnable call, String detail) {
        assertThatThrownBy(call::run)
            .isInstanceOf(ResponseStatusException.class)
            .satisfies(e -> {
                ResponseStatusException rse = (ResponseStatusException) e;
                assertThat(rse.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
                assertThat(rse.getReason()).isEqualTo(detail);
            });
    }

    @Test
    void aTillsSaleCannotBeVoidedOnline() {
        Shift s = tillShift(DESKTOP_TILL, false);
        Sale sale = tillSale(s);

        assertConflictSaying(() -> saleVoidService.voidSale(
            TENANT, sale.getId(), cashierId, ROLE, null, new PostVoidSaleRequest("wrong item")),
            TillShiftGuard.SALE_DETAIL);
        assertThat(saleRepository.findById(sale.getId()).orElseThrow().getStatus())
            .isEqualTo(SalesConstants.SALE_STATUS_COMPLETED);
        assertThat(shiftRepository.findById(s.getId()).orElseThrow().getExpectedClosingCash())
            .isEqualByComparingTo("1000.00");
    }

    @Test
    void aTillsSaleCannotBeReTenderedOnline() {
        Sale sale = tillSale(tillShift(DESKTOP_TILL, false));

        assertConflictSaying(() -> salePaymentAdjustService.adjustPayments(TENANT, sale.getId(),
            new AdjustSalePaymentsRequest(
                List.of(new PostSalePaymentRequest(SalesConstants.PAYMENT_METHOD_CASH, new BigDecimal("700.00"), null)),
                "was cash"),
            cashierId),
            TillShiftGuard.SALE_DETAIL);
    }

    @Test
    void noDrawoutCanBeTakenFromATillsShiftOnline() {
        Shift s = tillShift(DESKTOP_TILL, false);

        assertConflictSaying(() -> drawoutService.initiateDrawout(TENANT, s.getId(),
            new CreateDrawoutRequest(new BigDecimal("100.00"), "SUPPLIES", "milk", "Kamau", null, null, null),
            cashierId),
            TillShiftGuard.SHIFT_DETAIL);
    }

    @Test
    void theApiSaysWhichShiftsBelongToATill() {
        Shift tills = tillShift(DESKTOP_TILL, false);
        Shift online = tillShift(WEB_TILL, false);
        online.setMirrored(false);
        shiftRepository.save(online);

        assertThat(shiftService.getShiftDetail(TENANT, tills.getId()).ownedByTill()).isTrue();
        assertThat(shiftService.getShiftDetail(TENANT, tills.getId()).toListItem().ownedByTill()).isTrue();
        assertThat(shiftService.getShiftDetail(TENANT, online.getId()).ownedByTill()).isFalse();
        assertThat(shiftService.listTransferableShifts(TENANT, branchId, cashierId, "another-tablet-0003"))
            .singleElement()
            .satisfies(r -> assertThat(r.ownedByTill()).isFalse());
    }

    @Test
    void aTillReSendsOnlyItsOwnOpenShiftsAtStartup() {
        // On a till: its own open shift, a copy of an online shift, a closed shift — all uploaded.
        Instant uploaded = Instant.parse("2026-12-01T08:00:00Z");
        Shift open = tillShift(DESKTOP_TILL, false);
        Shift copy = tillShift("cloud:" + WEB_TILL, false);
        Shift closed = tillShift("desktop-lan-till-0009", false);
        for (Shift s : List.of(open, copy, closed)) {
            s.setMirrored(false);
            s.setCloudSyncedAt(uploaded);
        }
        copy.setStatus("open_remote");
        closed.setStatus(SalesConstants.SHIFT_STATUS_CLOSED);
        shiftRepository.saveAll(List.of(open, copy, closed));
        Instant openUpdatedAt = shiftRepository.findById(open.getId()).orElseThrow().getUpdatedAt();

        int requeued = shiftRepository.requeueOpenShiftsForUpload(TENANT, SalesConstants.SHIFT_STATUS_OPEN);

        assertThat(requeued).isEqualTo(1);
        Shift reread = shiftRepository.findById(open.getId()).orElseThrow();
        assertThat(reread.getCloudSyncedAt()).isNull();
        assertThat(reread.getUpdatedAt()).isEqualTo(openUpdatedAt);
        assertThat(shiftRepository.findById(copy.getId()).orElseThrow().getCloudSyncedAt()).isEqualTo(uploaded);
        assertThat(shiftRepository.findById(closed.getId()).orElseThrow().getCloudSyncedAt()).isEqualTo(uploaded);
    }
}
