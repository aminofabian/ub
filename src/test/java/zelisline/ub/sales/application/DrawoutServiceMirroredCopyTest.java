package zelisline.ub.sales.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.springframework.data.domain.PageImpl;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import zelisline.ub.audit.application.AuditEventBuilder;
import zelisline.ub.audit.application.AuditEventPublisher;
import zelisline.ub.finance.application.ExpenseService;
import zelisline.ub.identity.repository.RoleRepository;
import zelisline.ub.identity.repository.UserRepository;
import zelisline.ub.sales.SalesConstants;
import zelisline.ub.sales.api.dto.ApproveDrawoutRequest;
import zelisline.ub.sales.api.dto.DrawoutResponse;
import zelisline.ub.sales.api.dto.RejectDrawoutRequest;
import zelisline.ub.sales.api.dto.VoidDrawoutRequest;
import zelisline.ub.sales.domain.CashDrawout;
import zelisline.ub.sales.domain.Shift;
import zelisline.ub.sales.repository.CashDrawoutRepository;
import zelisline.ub.sales.repository.RecurringDrawoutItemRepository;
import zelisline.ub.sales.repository.ShiftAuditLogRepository;
import zelisline.ub.sales.repository.ShiftExpenseRepository;
import zelisline.ub.sales.repository.ShiftRepository;
import zelisline.ub.tenancy.application.FeatureFlagService;
import zelisline.ub.tenancy.repository.BusinessRepository;

/**
 * Drawouts copied from the other side of desktop sync (ADR 0072) are
 * read-only: every action that would move cash or post an expense answers 409
 * and touches nothing, and copies never appear in the pending-approval list.
 */
class DrawoutServiceMirroredCopyTest {

    private static final String BIZ = "biz-1";

    private final CashDrawoutRepository cashDrawoutRepository = mock(CashDrawoutRepository.class);
    private final ShiftRepository shiftRepository = mock(ShiftRepository.class);
    private final ShiftExpenseRepository shiftExpenseRepository = mock(ShiftExpenseRepository.class);
    private final ShiftAuditLogRepository shiftAuditLogRepository = mock(ShiftAuditLogRepository.class);
    private final CashDrawerLedgerService cashDrawerLedgerService = mock(CashDrawerLedgerService.class);
    private final DrawoutApprovalNotifier drawoutApprovalNotifier = mock(DrawoutApprovalNotifier.class);
    private final DrawoutApprovalToken drawoutApprovalToken = mock(DrawoutApprovalToken.class);
    private final ExpenseService expenseService = mock(ExpenseService.class);

    private final DrawoutService service = new DrawoutService(
            cashDrawoutRepository,
            mock(RecurringDrawoutItemRepository.class),
            shiftRepository,
            shiftExpenseRepository,
            shiftAuditLogRepository,
            mock(UserRepository.class),
            mock(RoleRepository.class),
            mock(FeatureFlagService.class),
            mock(AuditEventPublisher.class),
            mock(AuditEventBuilder.class, org.mockito.Mockito.RETURNS_DEEP_STUBS),
            cashDrawerLedgerService,
            drawoutApprovalNotifier,
            drawoutApprovalToken,
            mock(BusinessRepository.class),
            expenseService);

    private Shift shift;

    @BeforeEach
    void setUp() {
        shift = new Shift();
        shift.setId("shift-1");
        shift.setBusinessId(BIZ);
        shift.setBranchId("branch-1");
        shift.setStatus(SalesConstants.SHIFT_STATUS_OPEN);
        shift.setExpectedClosingCash(new BigDecimal("1000.00"));
        when(shiftRepository.findByIdAndBusinessId("shift-1", BIZ)).thenReturn(Optional.of(shift));
        when(shiftRepository.findById("shift-1")).thenReturn(Optional.of(shift));
        when(drawoutApprovalNotifier.resolveLinkActorUserId(BIZ)).thenReturn("owner-1");
    }

    private CashDrawout drawout(String id, String status, boolean mirrored) {
        CashDrawout d = new CashDrawout();
        d.setId(id);
        d.setShiftId("shift-1");
        d.setCategory(SalesConstants.DRAWOUT_CATEGORY_PETTY_CASH);
        d.setAmount(new BigDecimal("200.00"));
        d.setDescription("Tea");
        d.setRecipientName("Mama");
        d.setStatus(status);
        d.setApprovalTier(1);
        d.setInitiatedBy("cashier-1");
        d.setAppliedToTill(true);
        d.setMirrored(mirrored);
        d.setCreatedAt(Instant.parse("2026-12-03T08:00:00Z"));
        when(cashDrawoutRepository.findById(id)).thenReturn(Optional.of(d));
        when(drawoutApprovalToken.verifyDrawoutId("token-" + id)).thenReturn(id);
        return d;
    }

    private void assertRefused(CashDrawout copy, String statusBefore, Executable action) {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class, action);
        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        assertEquals(statusBefore, copy.getStatus(), "a refused copy is not changed");
        verify(cashDrawoutRepository, never()).save(any());
        verify(shiftRepository, never()).save(any());
        verifyNoInteractions(cashDrawerLedgerService, expenseService, shiftExpenseRepository);
    }

    @Test
    void approvingACopyIsRefused() {
        CashDrawout copy = drawout("d-1", SalesConstants.DRAWOUT_STATUS_PENDING_APPROVAL, true);
        assertRefused(copy, SalesConstants.DRAWOUT_STATUS_PENDING_APPROVAL,
            () -> service.approveDrawout(BIZ, "d-1", new ApproveDrawoutRequest("PIN"), "owner-1"));
    }

    @Test
    void rejectingACopyIsRefused() {
        CashDrawout copy = drawout("d-1", SalesConstants.DRAWOUT_STATUS_PENDING_APPROVAL, true);
        assertRefused(copy, SalesConstants.DRAWOUT_STATUS_PENDING_APPROVAL,
            () -> service.rejectDrawout(BIZ, "d-1", new RejectDrawoutRequest("not allowed"), "owner-1"));
    }

    @Test
    void voidingACopyIsRefused() {
        CashDrawout copy = drawout("d-1", SalesConstants.DRAWOUT_STATUS_APPROVED, true);
        assertRefused(copy, SalesConstants.DRAWOUT_STATUS_APPROVED,
            () -> service.voidDrawout(BIZ, "d-1", new VoidDrawoutRequest("entered twice by mistake"), "owner-1"));
    }

    @Test
    void classifyingACopyAsExpenseIsRefused() {
        CashDrawout copy = drawout("d-1", SalesConstants.DRAWOUT_STATUS_APPROVED, true);
        assertRefused(copy, SalesConstants.DRAWOUT_STATUS_APPROVED,
            () -> service.classifyDrawoutAsExpense(BIZ, "d-1", "office_supplies", "owner-1"));
    }

    @Test
    void approvingACopyByLinkIsRefused() {
        CashDrawout copy = drawout("d-1", SalesConstants.DRAWOUT_STATUS_PENDING_APPROVAL, true);
        assertRefused(copy, SalesConstants.DRAWOUT_STATUS_PENDING_APPROVAL,
            () -> service.approveByToken("token-d-1"));
    }

    @Test
    void rejectingACopyByLinkIsRefused() {
        CashDrawout copy = drawout("d-1", SalesConstants.DRAWOUT_STATUS_PENDING_APPROVAL, true);
        assertRefused(copy, SalesConstants.DRAWOUT_STATUS_PENDING_APPROVAL,
            () -> service.rejectByToken("token-d-1", "no"));
    }

    @Test
    void copyOfAnotherBusinessAnswersNotFoundNotConflict() {
        drawout("d-1", SalesConstants.DRAWOUT_STATUS_PENDING_APPROVAL, true);
        when(shiftRepository.findByIdAndBusinessId("shift-1", "other-biz")).thenReturn(Optional.empty());

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
            () -> service.approveDrawout("other-biz", "d-1", new ApproveDrawoutRequest("PIN"), "x"));

        assertEquals(HttpStatus.NOT_FOUND, ex.getStatusCode());
    }

    @Test
    void ownDrawoutCanStillBeRejected() {
        CashDrawout own = drawout("d-own", SalesConstants.DRAWOUT_STATUS_PENDING_APPROVAL, false);

        service.rejectDrawout(BIZ, "d-own", new RejectDrawoutRequest("not allowed"), "owner-1");

        assertEquals(SalesConstants.DRAWOUT_STATUS_REJECTED, own.getStatus());
        verify(cashDrawoutRepository, org.mockito.Mockito.atLeastOnce()).save(own);
    }

    @Test
    void pendingListExcludesCopies() {
        CashDrawout own = drawout("d-own", SalesConstants.DRAWOUT_STATUS_PENDING_APPROVAL, false);
        CashDrawout copy = drawout("d-copy", SalesConstants.DRAWOUT_STATUS_PENDING_APPROVAL, true);
        when(shiftRepository.findByBusinessIdFiltered(
                org.mockito.ArgumentMatchers.eq(BIZ), org.mockito.ArgumentMatchers.isNull(),
                org.mockito.ArgumentMatchers.eq(SalesConstants.SHIFT_STATUS_OPEN), any()))
            .thenReturn(new PageImpl<>(List.of(shift)));
        when(cashDrawoutRepository.findByShiftIdAndStatusOrderByCreatedAtDesc(
                anyString(), org.mockito.ArgumentMatchers.eq(SalesConstants.DRAWOUT_STATUS_PENDING_APPROVAL)))
            .thenReturn(List.of(copy, own));

        List<DrawoutResponse> pending = service.getPendingDrawouts(BIZ);

        assertEquals(1, pending.size());
        assertEquals("d-own", pending.get(0).id());
    }
}
