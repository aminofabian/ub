package zelisline.ub.sales.domain;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

/**
 * One move of an open shift from one till device to another. Kept so a sale the old till
 * queued offline, replayed later under its own till id, still lands on the shift it was
 * rung up on.
 */
@Getter
@Setter
@Entity
@Table(name = "shift_till_transfers")
public class ShiftTillTransfer {

    @Id
    @Column(name = "id", nullable = false, length = 36)
    private String id;

    @Column(name = "business_id", nullable = false, length = 36)
    private String businessId;

    @Column(name = "branch_id", nullable = false, length = 36)
    private String branchId;

    @Column(name = "shift_id", nullable = false, length = 36)
    private String shiftId;

    @Column(name = "from_till_key", nullable = false, length = 64)
    private String fromTillKey;

    @Column(name = "to_till_key", nullable = false, length = 64)
    private String toTillKey;

    @Column(name = "transferred_by", nullable = false, length = 36)
    private String transferredBy;

    @Column(name = "transferred_at", nullable = false)
    private Instant transferredAt;

    @PrePersist
    void onCreate() {
        if (id == null || id.isBlank()) {
            id = UUID.randomUUID().toString();
        }
        if (transferredAt == null) {
            transferredAt = Instant.now();
        }
    }
}
