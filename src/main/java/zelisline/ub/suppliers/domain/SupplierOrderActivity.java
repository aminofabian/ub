package zelisline.ub.suppliers.domain;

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
 * One thing that happened to a supplier order the shop generated for review.
 * Kept in its own table so the ordinary Path A purchase order stays the source
 * of truth for lines and totals; this is only the trail.
 */
@Getter
@Setter
@Entity
@Table(name = "supplier_order_activities")
public class SupplierOrderActivity {

    public static final String EVENT_GENERATED = "generated";
    public static final String EVENT_EDITED = "edited";
    public static final String EVENT_DOWNLOADED = "downloaded";
    public static final String EVENT_SHARED = "shared";
    public static final String EVENT_SENT = "sent";
    public static final String EVENT_PRINTED = "printed";
    public static final String EVENT_REFRESHED = "refreshed";
    /** The reviewer applied a sales / purchase movement window to the draft. */
    public static final String EVENT_FILTERED = "filtered";
    public static final String EVENT_DISCARDED = "discarded";

    @Id
    @Column(name = "id", nullable = false, length = 36)
    private String id;

    @Column(name = "business_id", nullable = false, length = 36)
    private String businessId;

    @Column(name = "supplier_id", nullable = false, length = 36)
    private String supplierId;

    @Column(name = "purchase_order_id", nullable = false, length = 36)
    private String purchaseOrderId;

    @Column(name = "event", nullable = false, length = 24)
    private String event;

    @Column(name = "actor_user_id", length = 36)
    private String actorUserId;

    @Column(name = "detail", length = 500)
    private String detail;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @PrePersist
    void onCreate() {
        if (id == null || id.isBlank()) {
            id = UUID.randomUUID().toString();
        }
        if (createdAt == null) {
            createdAt = Instant.now();
        }
    }
}
