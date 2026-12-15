package zelisline.ub.inventory.domain;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@Entity
@Table(name = "order_pad_items")
public class OrderPadItem {

    @Id
    @Column(name = "id", nullable = false, length = 36)
    private String id;

    @Column(name = "business_id", nullable = false, length = 36)
    private String businessId;

    @Column(name = "branch_id", nullable = false, length = 36)
    private String branchId;

    @Column(name = "item_id", length = 36)
    private String itemId;

    @Column(name = "item_name", nullable = false, length = 500)
    private String itemName;

    @Column(name = "quantity", precision = 14, scale = 4)
    private BigDecimal quantity;

    @Column(name = "note", columnDefinition = "TEXT")
    private String note;

    @Column(name = "ordered", nullable = false)
    private boolean ordered;

    @Column(name = "ordered_by", length = 36)
    private String orderedBy;

    @Column(name = "ordered_at")
    private Instant orderedAt;

    @Column(name = "created_by", nullable = false, length = 36)
    private String createdBy;

    @Version
    @Column(name = "version", nullable = false)
    private long version;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    /**
     * Tombstone: a removed line stays in the table so the other side of the
     * desktop sync can learn it was removed instead of resurrecting it.
     */
    @Column(name = "deleted_at")
    private Instant deletedAt;

    /**
     * Desktop sync: null on a local create/edit/delete until the online shop
     * acknowledges it. Cloud-origin lines are mirrored with this stamped so
     * they are never pushed back.
     */
    @Column(name = "cloud_synced_at")
    private Instant cloudSyncedAt;

    @PrePersist
    void onCreate() {
        Instant now = Instant.now();
        if (id == null || id.isBlank()) {
            id = UUID.randomUUID().toString();
        }
        if (createdAt == null) {
            createdAt = now;
        }
        updatedAt = now;
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = Instant.now();
    }
}
