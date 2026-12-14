package zelisline.ub.transport.domain;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

/**
 * A route a vehicle runs: the stages it stops at, in order, and the fares between them
 * (transport scope §4, milestone M3).
 *
 * <p>A route is never deleted; it is deactivated, because fares and (from M4) trips point at it.
 * Stages are ordered by {@code sequence} and fares reference stage <em>ids</em>, so reordering the
 * stages never moves a fare to a different pair.
 */
@Getter
@Setter
@Entity
@Table(name = "routes")
public class Route {

    /** Thika Road → town, town → Thika Road, or a loop that ends where it started. */
    public static final String OUTBOUND = "OUTBOUND";
    public static final String INBOUND = "INBOUND";
    public static final String CIRCULAR = "CIRCULAR";
    public static final Set<String> DIRECTIONS = Set.of(OUTBOUND, INBOUND, CIRCULAR);

    @Id
    @Column(name = "id", nullable = false, length = 36)
    private String id;

    @Column(name = "business_id", nullable = false, length = 36)
    private String businessId;

    /** The depot that runs it; null means the business's main branch. */
    @Column(name = "branch_id", length = 36)
    private String branchId;

    @Column(name = "name", nullable = false, length = 120)
    private String name;

    /** A short label a dispatcher calls it by ("R46"), not an identity. */
    @Column(name = "code", length = 32)
    private String code;

    /** {@link #DIRECTIONS}; null when nobody has said. Wording only — it never prices anything. */
    @Column(name = "direction", length = 16)
    private String direction;

    @Column(name = "notes", length = 1000)
    private String notes;

    @Column(name = "active", nullable = false)
    private boolean active = true;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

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
