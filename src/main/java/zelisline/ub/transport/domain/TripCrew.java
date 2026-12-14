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
 * A person working one trip, in a role, from when they took it until they handed it over
 * (transport scope §4, milestone M4). Reassignment ends the old row and starts a new one, so who
 * drove the 14:00 is answerable later without a unique-key trick.
 *
 * <p>Many conductors will never sign in: a crew row points at a staff profile, which the payroll
 * module already allows without a login.
 */
@Getter
@Setter
@Entity
@Table(name = "trip_crew")
public class TripCrew {

    @Id
    @Column(name = "id", nullable = false, length = 36)
    private String id;

    @Column(name = "business_id", nullable = false, length = 36)
    private String businessId;

    @Column(name = "trip_id", nullable = false, length = 36)
    private String tripId;

    @Column(name = "staff_profile_id", nullable = false, length = 36)
    private String staffProfileId;

    /** DRIVER, CONDUCTOR, ATTENDANT or GUIDE — see {@link Trip#CREW_ROLES}. */
    @Column(name = "role", nullable = false, length = 16)
    private String role;

    @Column(name = "started_at", nullable = false)
    private Instant startedAt;

    /** Null while they are still on the trip; set when the role is handed to someone else. */
    @Column(name = "ended_at")
    private Instant endedAt;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    public boolean isActive() {
        return endedAt == null;
    }

    @PrePersist
    void onCreate() {
        Instant now = Instant.now();
        if (id == null || id.isBlank()) {
            id = UUID.randomUUID().toString();
        }
        if (startedAt == null) {
            startedAt = now;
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
