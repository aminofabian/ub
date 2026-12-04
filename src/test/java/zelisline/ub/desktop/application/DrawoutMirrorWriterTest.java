package zelisline.ub.desktop.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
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
import org.mockito.ArgumentCaptor;

import zelisline.ub.desktop.api.dto.DrawoutSyncData;
import zelisline.ub.identity.domain.User;
import zelisline.ub.identity.repository.UserRepository;
import zelisline.ub.sales.domain.CashDrawout;
import zelisline.ub.sales.domain.Shift;
import zelisline.ub.sales.repository.CashDrawoutRepository;

/**
 * Drawouts copied with their shift (ADR 0072): the receiving side stores
 * display copies that are already applied to the drawer, drops links to rows
 * it does not have, and never touches a drawout that belongs to another shift.
 */
class DrawoutMirrorWriterTest {

    private static final String BIZ = "biz-1";
    private static final Instant CREATED = Instant.parse("2026-11-30T09:15:00Z");

    private final CashDrawoutRepository cashDrawoutRepository = mock(CashDrawoutRepository.class);
    private final UserRepository userRepository = mock(UserRepository.class);
    private final DrawoutMirrorWriter writer = new DrawoutMirrorWriter(cashDrawoutRepository, userRepository);

    private Shift shift;

    @BeforeEach
    void setUp() {
        shift = new Shift();
        shift.setId("shift-1");
        shift.setBusinessId(BIZ);
        shift.setOpenedBy("opener");
        when(cashDrawoutRepository.findById(anyString())).thenReturn(Optional.empty());
        when(userRepository.findByIdAndBusinessIdAndDeletedAtIsNull(anyString(), anyString()))
            .thenReturn(Optional.empty());
        when(userRepository.findByIdAndBusinessIdAndDeletedAtIsNull("known-user", BIZ))
            .thenReturn(Optional.of(mock(User.class)));
    }

    private static DrawoutSyncData data(String id, String initiatedBy, String approvedBy) {
        return new DrawoutSyncData(
            id, "EXPENSE", new BigDecimal("250.00"), "Tea", "Mama Mboga", null, "REF-1",
            "APPROVED", 1, initiatedBy, approvedBy, CREATED.plusSeconds(60), null, null, null, CREATED);
    }

    private CashDrawout savedOne() {
        ArgumentCaptor<CashDrawout> captor = ArgumentCaptor.forClass(CashDrawout.class);
        verify(cashDrawoutRepository).save(captor.capture());
        return captor.getValue();
    }

    @Test
    void insertedCopyIsAlreadyAppliedWithoutRegisterOrRecurringLinksAndKeepsCreatedAt() {
        int written = writer.upsert(BIZ, shift, List.of(data("d-1", "known-user", "known-user")));

        assertEquals(1, written);
        CashDrawout row = savedOne();
        assertEquals("d-1", row.getId());
        assertEquals("shift-1", row.getShiftId());
        assertTrue(row.isAppliedToTill(), "copy must never be applied to the drawer again");
        assertTrue(row.isMirrored(), "copy is marked as belonging to the other side");
        assertNull(row.getRegisterId());
        assertNull(row.getRecurringItemId());
        assertNull(row.getExpiresAt());
        assertEquals(CREATED, row.getCreatedAt());
        assertEquals(0, new BigDecimal("250.00").compareTo(row.getAmount()));
        assertEquals("known-user", row.getInitiatedBy());
        assertEquals("known-user", row.getApprovedBy());
    }

    @Test
    void updateOfExistingCopyClearsLinksAndForcesApplied() {
        CashDrawout existing = new CashDrawout();
        existing.setId("d-1");
        existing.setShiftId("shift-1");
        existing.setRegisterId("reg-1");
        existing.setRecurringItemId("rec-1");
        existing.setAppliedToTill(false);
        existing.setCreatedAt(Instant.parse("2026-11-01T00:00:00Z"));
        when(cashDrawoutRepository.findById("d-1")).thenReturn(Optional.of(existing));

        assertEquals(1, writer.upsert(BIZ, shift, List.of(data("d-1", "known-user", null))));

        CashDrawout row = savedOne();
        assertTrue(row.isAppliedToTill());
        assertTrue(row.isMirrored());
        assertNull(row.getRegisterId());
        assertNull(row.getRecurringItemId());
        assertEquals(Instant.parse("2026-11-01T00:00:00Z"), row.getCreatedAt(),
            "created_at is not updatable; an existing row keeps its own");
    }

    @Test
    void unknownInitiatorFallsBackToShiftOpenerAndUnknownApproverIsNull() {
        writer.upsert(BIZ, shift, List.of(data("d-1", "ghost-1", "ghost-2")));

        CashDrawout row = savedOne();
        assertEquals("opener", row.getInitiatedBy());
        assertNull(row.getApprovedBy());
    }

    @Test
    void userOfAnotherBusinessCountsAsUnknown() {
        when(userRepository.findByIdAndBusinessIdAndDeletedAtIsNull("known-user", "other-biz"))
            .thenReturn(Optional.empty());
        Shift foreignShift = new Shift();
        foreignShift.setId("shift-9");
        foreignShift.setOpenedBy("opener-9");

        writer.upsert("other-biz", foreignShift, List.of(data("d-9", "known-user", "known-user")));

        CashDrawout row = savedOne();
        assertEquals("opener-9", row.getInitiatedBy());
        assertNull(row.getApprovedBy());
    }

    @Test
    void drawoutIdBelongingToAnotherShiftIsNotTouched() {
        CashDrawout other = new CashDrawout();
        other.setId("d-1");
        other.setShiftId("someone-elses-shift");
        other.setAmount(new BigDecimal("10.00"));
        other.setAppliedToTill(false);
        when(cashDrawoutRepository.findById("d-1")).thenReturn(Optional.of(other));

        int written = writer.upsert(BIZ, shift, List.of(data("d-1", "known-user", null)));

        assertEquals(0, written);
        verify(cashDrawoutRepository, never()).save(any());
        assertEquals("someone-elses-shift", other.getShiftId());
        assertEquals(0, new BigDecimal("10.00").compareTo(other.getAmount()));
    }

    @Test
    void nullOrEmptyListWritesNothing() {
        assertEquals(0, writer.upsert(BIZ, shift, null));
        assertEquals(0, writer.upsert(BIZ, shift, List.of()));
        verifyNoInteractions(cashDrawoutRepository);
    }

    @Test
    void rowsWithoutIdOrAmountAreSkipped() {
        DrawoutSyncData noAmount = new DrawoutSyncData(
            "d-2", "EXPENSE", null, null, null, null, null, "APPROVED", 1,
            null, null, null, null, null, null, CREATED);
        java.util.List<DrawoutSyncData> rows = new java.util.ArrayList<>();
        rows.add(null);
        rows.add(noAmount);
        rows.add(data("d-3", null, null));

        assertEquals(1, writer.upsert(BIZ, shift, rows));
        CashDrawout row = savedOne();
        assertEquals("d-3", row.getId());
        assertEquals("opener", row.getInitiatedBy(), "missing initiator also falls back to the opener");
    }

    @Test
    void toDataCarriesTheRowAcross() {
        CashDrawout d = new CashDrawout();
        d.setId("d-1");
        d.setShiftId("shift-1");
        d.setCategory("EXPENSE");
        d.setAmount(new BigDecimal("99.00"));
        d.setStatus("PENDING_APPROVAL");
        d.setInitiatedBy("u-1");
        d.setCreatedAt(CREATED);

        DrawoutSyncData out = DrawoutMirrorWriter.toData(d);

        assertEquals("d-1", out.id());
        assertEquals("PENDING_APPROVAL", out.status());
        assertEquals("u-1", out.initiatedBy());
        assertEquals(CREATED, out.createdAt());
        assertEquals(1, DrawoutMirrorWriter.toDataList(List.of(d)).size());
    }

    @Test
    void dataForShiftSendsOnlyThisSidesOwnDrawouts() {
        CashDrawout own = new CashDrawout();
        own.setId("own");
        own.setAmount(BigDecimal.ONE);
        CashDrawout copy = new CashDrawout();
        copy.setId("copy");
        copy.setAmount(BigDecimal.ONE);
        copy.setMirrored(true);
        when(cashDrawoutRepository.findByShiftIdOrderByCreatedAtDesc("shift-1")).thenReturn(List.of(own, copy));

        List<DrawoutSyncData> out = writer.dataForShift("shift-1");

        assertEquals(1, out.size());
        assertEquals("own", out.get(0).id());
    }

    @Test
    void shiftIdsWithDrawoutChangesAreScopedToTheBusiness() {
        when(cashDrawoutRepository.findShiftIdsWithDrawoutChangesAfterUpload(BIZ)).thenReturn(List.of("shift-1"));

        assertEquals(List.of("shift-1"), writer.shiftIdsWithDrawoutChangesAfterUpload(BIZ));
        verify(cashDrawoutRepository).findShiftIdsWithDrawoutChangesAfterUpload(BIZ);
    }
}
