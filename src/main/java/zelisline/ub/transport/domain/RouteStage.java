package zelisline.ub.transport.domain;

import java.time.Instant;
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
 * One stop on a route, in order (transport scope §4, milestone M3). Fares reference the stage's id,
 * never its position, so moving a stage up or down never changes what a fare is for.
 *
 * <p>The name is unique on the route and the sequence is unique on the route: two stages cannot
 * share a slot or a name. This is the {@code requireRoomFreeForStay} rule applied to ordering —
 * the check and the write happen in one transaction, and the unique keys are the last line.
 */
@Getter
@Setter
@Entity
@Table(name = "route_stages")
public class RouteStage {

    @Id
    @Column(name = "id", nullable = false, length = 36)
    private String id;

    @Column(name = "business_id", nullable = false, length = 36)
    private String businessId;

    @Column(name = "route_id", nullable = false, length = 36)
    private String routeId;

    /** 1-based position along the route. */
    @Column(name = "sequence", nullable = false)
    private int sequence;

    @Column(name = "name", nullable = false, length = 120)
    private String name;

    /** True for the first and last stop; the UI marks them so a passenger sees where a trip ends. */
    @Column(name = "is_terminal", nullable = false)
    private boolean isTerminal;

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
