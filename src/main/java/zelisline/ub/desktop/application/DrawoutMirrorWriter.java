package zelisline.ub.desktop.application;

import java.util.List;

import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;
import zelisline.ub.desktop.api.dto.DrawoutSyncData;
import zelisline.ub.identity.repository.UserRepository;
import zelisline.ub.sales.domain.CashDrawout;
import zelisline.ub.sales.domain.Shift;
import zelisline.ub.sales.repository.CashDrawoutRepository;

/**
 * Cash drawouts copied with their shift between a till and the online shop
 * (ADR 0072). Used on both sides: the cloud stores a till shift's drawouts,
 * the till stores an online shift's drawouts.
 *
 * <p>Copies are for display. Each is saved as already applied to the drawer
 * ({@code appliedToTill = true}) because the shift's expected cash, which
 * travels with the shift, already includes it — so closing the copied shift
 * can never take the money out a second time. No drawer or ledger entries are
 * written here. Register and recurring-item links are dropped (they point at
 * rows the other side does not have); people unknown on this side fall back to
 * whoever opened the shift (the initiator is required) or are left empty.
 */
@Component
@RequiredArgsConstructor
public class DrawoutMirrorWriter {

    private final CashDrawoutRepository cashDrawoutRepository;
    private final UserRepository userRepository;

    /** Outgoing copy of a drawout. */
    public static DrawoutSyncData toData(CashDrawout d) {
        return new DrawoutSyncData(
            d.getId(),
            d.getCategory(),
            d.getAmount(),
            d.getDescription(),
            d.getRecipientName(),
            d.getRecipientContact(),
            d.getReference(),
            d.getStatus(),
            d.getApprovalTier(),
            d.getInitiatedBy(),
            d.getApprovedBy(),
            d.getApprovedAt(),
            d.getRejectionReason(),
            d.getVoidReason(),
            d.getVoidedAt(),
            d.getCreatedAt());
    }

    public static List<DrawoutSyncData> toDataList(List<CashDrawout> rows) {
        return rows.stream().map(DrawoutMirrorWriter::toData).toList();
    }

    /** This side's own drawouts of a shift (copies from the other side are never sent back). */
    public List<DrawoutSyncData> dataForShift(String shiftId) {
        return cashDrawoutRepository.findByShiftIdOrderByCreatedAtDesc(shiftId).stream()
            .filter(d -> !d.isMirrored())
            .map(DrawoutMirrorWriter::toData)
            .toList();
    }

    /** Shifts whose own drawouts changed after the shift was last uploaded (approved, rejected, voided at the till). */
    public List<String> shiftIdsWithDrawoutChangesAfterUpload(String businessId) {
        return cashDrawoutRepository.findShiftIdsWithDrawoutChangesAfterUpload(businessId);
    }

    /**
     * Upsert the copies for {@code shift}, which the caller has already
     * checked belongs to {@code businessId}. A drawout id that exists under a
     * different shift is left alone (never moved or overwritten), which also
     * keeps one business from touching another's rows.
     *
     * @return number of drawouts inserted or updated
     */
    public int upsert(String businessId, Shift shift, List<DrawoutSyncData> drawouts) {
        if (drawouts == null || drawouts.isEmpty()) {
            return 0;
        }
        int written = 0;
        for (DrawoutSyncData d : drawouts) {
            if (d == null || d.id() == null || d.amount() == null) {
                continue;
            }
            CashDrawout row = cashDrawoutRepository.findById(d.id()).orElse(null);
            if (row != null && !shift.getId().equals(row.getShiftId())) {
                continue;
            }
            if (row == null) {
                row = new CashDrawout();
                row.setId(d.id());
                row.setShiftId(shift.getId());
                row.setCreatedAt(d.createdAt());
            }
            row.setBusinessId(businessId);
            row.setRegisterId(null);
            row.setRecurringItemId(null);
            row.setCategory(d.category());
            row.setAmount(d.amount());
            row.setDescription(d.description() == null ? "" : d.description());
            row.setRecipientName(d.recipientName() == null ? "" : d.recipientName());
            row.setRecipientContact(d.recipientContact());
            row.setReference(d.reference());
            row.setStatus(d.status());
            row.setApprovalTier(d.approvalTier());
            row.setInitiatedBy(knownUser(businessId, d.initiatedBy(), shift.getOpenedBy()));
            row.setApprovedBy(knownUser(businessId, d.approvedBy(), null));
            row.setApprovedAt(d.approvedAt());
            row.setRejectionReason(d.rejectionReason());
            row.setVoidReason(d.voidReason());
            row.setVoidedAt(d.voidedAt());
            row.setExpiresAt(null);
            row.setAppliedToTill(true);
            row.setMirrored(true);
            cashDrawoutRepository.save(row);
            written++;
        }
        return written;
    }

    private String knownUser(String businessId, String userId, String fallback) {
        if (userId != null
                && userRepository.findByIdAndBusinessIdAndDeletedAtIsNull(userId, businessId).isPresent()) {
            return userId;
        }
        return fallback;
    }
}
