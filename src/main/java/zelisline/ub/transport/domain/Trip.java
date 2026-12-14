package zelisline.ub.transport.domain;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Set;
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

/**
 * One departure (transport scope §4, milestone M4): a route, a vehicle, a crew, a planned window,
 * and — once it runs — what actually happened.
 *
 * <p>A trip exists before any money and survives the shift: it is not a sale, not a cart and not a
 * ticket. Its scheduled window is what overlap is checked on; its actual instants are what the
 * odometer and the day's collections are measured against.
 *
 * <p>The lifecycle is forward-only except for abort: {@code PLANNED → ASSIGNED → (INSPECTED) →
 * DEPARTED → COMPLETED → RECONCILED → CLOSED}, with {@code ABORTED} reachable from any open state
 * with a reason. {@code RECONCILED} needs a verified collection (M5) and {@code CLOSED} needs
 * {@code RECONCILED}, so neither is reachable until collections exist — a status that cannot be
 * wrong is better than one that can.
 */
@Getter
@Setter
@Entity
@Table(name = "trips")
public class Trip {

    public static final String PLANNED = "PLANNED";
    public static final String ASSIGNED = "ASSIGNED";
    public static final String INSPECTED = "INSPECTED";
    public static final String DEPARTED = "DEPARTED";
    public static final String COMPLETED = "COMPLETED";
    public static final String RECONCILED = "RECONCILED";
    public static final String CLOSED = "CLOSED";
    public static final String ABORTED = "ABORTED";

    public static final Set<String> STATUSES = Set.of(
            PLANNED, ASSIGNED, INSPECTED, DEPARTED, COMPLETED, RECONCILED, CLOSED, ABORTED);

    /** Statuses that still hold the vehicle and the crew: their windows count for overlap. */
    public static final Set<String> OPEN_STATUSES = Set.of(PLANNED, ASSIGNED, INSPECTED, DEPARTED);

    public static final String ROLE_DRIVER = "DRIVER";
    public static final String ROLE_CONDUCTOR = "CONDUCTOR";
    public static final String ROLE_ATTENDANT = "ATTENDANT";
    public static final String ROLE_GUIDE = "GUIDE";
    public static final Set<String> CREW_ROLES = Set.of(ROLE_DRIVER, ROLE_CONDUCTOR, ROLE_ATTENDANT, ROLE_GUIDE);

    /** Roles that only one person may hold on a trip at a time. */
    public static final Set<String> SINGLE_ROLES = Set.of(ROLE_DRIVER, ROLE_CONDUCTOR);

    @Id
    @Column(name = "id", nullable = false, length = 36)
    private String id;

    @Column(name = "business_id", nullable = false, length = 36)
    private String businessId;

    /** The depot that dispatched it; null means the business's main branch. */
    @Column(name = "branch_id", length = 36)
    private String branchId;

    @Column(name = "route_id", nullable = false, length = 36)
    private String routeId;

    /** Null while the trip is planned but not yet given a vehicle. */
    @Column(name = "vehicle_id", length = 36)
    private String vehicleId;

    /** The service day the departure belongs to, measured from the business's day start. */
    @Column(name = "service_date", nullable = false)
    private LocalDate serviceDate;

    @Column(name = "scheduled_departure", nullable = false)
    private Instant scheduledDeparture;

    @Column(name = "scheduled_arrival", nullable = false)
    private Instant scheduledArrival;

    @Column(name = "actual_departure")
    private Instant actualDeparture;

    @Column(name = "actual_arrival")
    private Instant actualArrival;

    @Column(name = "odometer_open_km")
    private Integer odometerOpenKm;

    @Column(name = "odometer_close_km")
    private Integer odometerCloseKm;

    @Column(name = "status", nullable = false, length = 16)
    private String status = PLANNED;

    /** The outbox's idempotency key; unique per business so a replay cannot make a second trip. */
    @Column(name = "client_trip_id", length = 64)
    private String clientTripId;

    @Column(name = "abort_reason", length = 300)
    private String abortReason;

    @Column(name = "notes", length = 1000)
    private String notes;

    @Version
    @Column(name = "version", nullable = false)
    private long version;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    public boolean isOpen() {
        return OPEN_STATUSES.contains(status);
    }

    public boolean isTerminal() {
        return CLOSED.equals(status) || ABORTED.equals(status);
    }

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
