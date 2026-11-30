package zelisline.ub.sales.domain;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.Getter;
import lombok.Setter;

/**
 * One cashier handing their open till to another at the same counter. Pending until the
 * incoming cashier counts the drawer and confirms with their PIN, or either side calls it off.
 */
@Getter
@Setter
@Entity
@Table(name = "shift_handovers")
public class ShiftHandover {

    public static final String STATUS_PENDING = "pending";
    public static final String STATUS_ACCEPTED = "accepted";
    public static final String STATUS_CANCELLED = "cancelled";
    public static final String STATUS_DECLINED = "declined";
    public static final String STATUS_EXPIRED = "expired";

    @Id
    @Column(name = "id", nullable = false, length = 36)
    private String id;

    @Column(name = "business_id", nullable = false, length = 36)
    private String businessId;

    @Column(name = "branch_id", nullable = false, length = 36)
    private String branchId;

    /** The outgoing cashier's shift. */
    @Column(name = "shift_id", nullable = false, length = 36)
    private String shiftId;

    /** The till the handover happens at; null for the legacy shared branch drawer. */
    @Column(name = "till_device_key", length = 64)
    private String tillDeviceKey;

    @Column(name = "from_user_id", nullable = false, length = 36)
    private String fromUserId;

    @Column(name = "to_user_id", nullable = false, length = 36)
    private String toUserId;

    @Column(name = "status", nullable = false, length = 16)
    private String status;

    @Column(name = "requested_at", nullable = false)
    private Instant requestedAt;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    @Column(name = "resolved_at")
    private Instant resolvedAt;

    @Column(name = "resolved_by", length = 36)
    private String resolvedBy;

    @Column(name = "counted_cash", precision = 14, scale = 2)
    private BigDecimal countedCash;

    /** The incoming cashier's shift, once accepted. */
    @Column(name = "new_shift_id", length = 36)
    private String newShiftId;

    @Version
    @Column(name = "version", nullable = false)
    private long version;

    @PrePersist
    void onCreate() {
        if (id == null || id.isBlank()) {
            id = UUID.randomUUID().toString();
        }
        if (requestedAt == null) {
            requestedAt = Instant.now();
        }
    }

    public boolean isPending() {
        return STATUS_PENDING.equals(status);
    }
}
