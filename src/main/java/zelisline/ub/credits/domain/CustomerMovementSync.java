package zelisline.ub.credits.domain;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.Getter;
import lombok.Setter;

/**
 * State of the till/cloud customer-money movement sync for one business, on each side (ADR 0078).
 * Cloud: requested -> compared -> resolved -> active. Till: compared -> active.
 */
@Getter
@Setter
@Entity
@Table(name = "customer_movement_sync")
public class CustomerMovementSync {

    public static final String REQUESTED = "requested";
    public static final String COMPARED = "compared";
    public static final String RESOLVED = "resolved";
    public static final String ACTIVE = "active";

    @Id
    @Column(name = "business_id", nullable = false, length = 36)
    private String businessId;

    @Column(name = "status", nullable = false, length = 16)
    private String status;

    /** Cloud: the PC (its local business id) the cut-over was done with. */
    @Column(name = "till_id", length = 64)
    private String tillId;

    /** Till movements created at or after this (till clock) travel. */
    @Column(name = "till_floor_at")
    private Instant tillFloorAt;

    /** Cloud movements created at or after this (cloud clock) travel. */
    @Column(name = "cloud_floor_at")
    private Instant cloudFloorAt;

    @Column(name = "requested_at")
    private Instant requestedAt;

    @Column(name = "requested_by", length = 36)
    private String requestedBy;

    @Column(name = "compared_at")
    private Instant comparedAt;

    @Column(name = "resolved_at")
    private Instant resolvedAt;

    @Column(name = "resolved_by", length = 36)
    private String resolvedBy;

    @Column(name = "activated_at")
    private Instant activatedAt;

    /** Till: the cloud -> till cursor. */
    @Column(name = "pull_cursor_at")
    private Instant pullCursorAt;

    @Column(name = "pull_cursor_id", length = 36)
    private String pullCursorId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    @Column(name = "version", nullable = false)
    private long version;

    @PrePersist
    void onCreate() {
        Instant now = Instant.now();
        if (createdAt == null) {
            createdAt = now;
        }
        updatedAt = now;
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = Instant.now();
    }

    /** Absolute totals no longer travel once a cut-over has begun (the comparison fixes the baseline). */
    public boolean movementMode() {
        return COMPARED.equals(status) || RESOLVED.equals(status) || ACTIVE.equals(status);
    }
}
