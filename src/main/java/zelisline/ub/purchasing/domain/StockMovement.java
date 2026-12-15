package zelisline.ub.purchasing.domain;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@Entity
@Table(name = "stock_movements")
public class StockMovement {

    @Id
    @Column(name = "id", nullable = false, length = 36)
    private String id;

    @Column(name = "business_id", nullable = false, length = 36)
    private String businessId;

    @Column(name = "branch_id", nullable = false, length = 36)
    private String branchId;

    @Column(name = "item_id", nullable = false, length = 36)
    private String itemId;

    @Column(name = "batch_id", length = 36)
    private String batchId;

    @Column(name = "movement_type", nullable = false, length = 24)
    private String movementType;

    @Column(name = "reference_type", nullable = false, length = 64)
    private String referenceType;

    @Column(name = "reference_id", nullable = false, length = 36)
    private String referenceId;

    @Column(name = "quantity_delta", nullable = false, precision = 14, scale = 4)
    private BigDecimal quantityDelta;

    @Column(name = "unit_cost", precision = 14, scale = 4)
    private BigDecimal unitCost;

    @Column(name = "reason", length = 255)
    private String reason;

    @Column(name = "wastage_reason", length = 32)
    private String wastageReason;

    @Column(name = "notes", length = 2000)
    private String notes;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "created_by", length = 36)
    private String createdBy;

    /**
     * Desktop sync: set once this movement is already represented in the online
     * shop's stock. Null on a standalone local action until it is pushed; set on
     * movements mirrored down from the cloud so they are never pushed back.
     */
    @Column(name = "cloud_synced_at")
    private Instant cloudSyncedAt;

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
