package zelisline.ub.credits.domain;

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

/** Cloud only: one customer whose totals differed between the till and the cloud at cut-over (ADR 0078 §3). */
@Getter
@Setter
@Entity
@Table(name = "customer_movement_cutover_lines")
public class CustomerMovementCutoverLine {

    public static final String SIDE_TILL = "till";
    public static final String SIDE_CLOUD = "cloud";

    @Id
    @Column(name = "id", nullable = false, length = 36)
    private String id;

    @Column(name = "business_id", nullable = false, length = 36)
    private String businessId;

    @Column(name = "customer_id", nullable = false, length = 36)
    private String customerId;

    @Column(name = "customer_name", length = 255)
    private String customerName;

    @Column(name = "till_owed", precision = 14, scale = 2)
    private BigDecimal tillOwed;

    @Column(name = "till_wallet", precision = 14, scale = 2)
    private BigDecimal tillWallet;

    @Column(name = "till_points")
    private Integer tillPoints;

    @Column(name = "till_changed_at")
    private Instant tillChangedAt;

    @Column(name = "cloud_owed", precision = 14, scale = 2)
    private BigDecimal cloudOwed;

    @Column(name = "cloud_wallet", precision = 14, scale = 2)
    private BigDecimal cloudWallet;

    @Column(name = "cloud_points")
    private Integer cloudPoints;

    @Column(name = "cloud_changed_at")
    private Instant cloudChangedAt;

    @Column(name = "suggested_side", nullable = false, length = 8)
    private String suggestedSide;

    @Column(name = "chosen_side", length = 8)
    private String chosenSide;

    @Column(name = "till_applied_at")
    private Instant tillAppliedAt;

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
