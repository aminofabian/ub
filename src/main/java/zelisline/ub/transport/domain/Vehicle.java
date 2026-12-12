package zelisline.ub.transport.domain;

import java.time.Instant;
import java.util.Locale;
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
 * A vehicle a transport business runs (transport scope §4, milestone M2): its plate, its legal
 * passenger capacity, who owns it, and what it is doing. A trip and its money hang off this row in
 * later milestones.
 *
 * <p>{@code registrationKey} carries the uniqueness: the plate normalised (upper case, no spaces).
 * It is set to null when the vehicle retires, because MySQL has no partial unique index and a
 * retired plate may legitimately be reused by a different vehicle. Everything that reads the plate
 * for a human reads {@code registration}, never the key.
 */
@Getter
@Setter
@Entity
@Table(name = "vehicles")
public class Vehicle {

    public static final String STATUS_AVAILABLE = "AVAILABLE";
    public static final String STATUS_ON_TRIP = "ON_TRIP";
    public static final String STATUS_MAINTENANCE = "MAINTENANCE";
    public static final String STATUS_GROUNDED = "GROUNDED";
    public static final String STATUS_RETIRED = "RETIRED";
    public static final java.util.Set<String> STATUSES = java.util.Set.of(
            STATUS_AVAILABLE, STATUS_ON_TRIP, STATUS_MAINTENANCE, STATUS_GROUNDED, STATUS_RETIRED);

    public static final String OWNED = "OWNED";
    public static final String LEASED = "LEASED";
    public static final String THIRD_PARTY = "THIRD_PARTY";
    public static final java.util.Set<String> OWNERSHIPS = java.util.Set.of(OWNED, LEASED, THIRD_PARTY);

    /** Owner-operator: the fares are this business's revenue. MANAGED is reserved for Phase 3. */
    public static final String REVENUE_OWNER_OPERATOR = "OWNER_OPERATOR";
    public static final String REVENUE_MANAGED = "MANAGED";
    public static final java.util.Set<String> REVENUE_MODELS =
            java.util.Set.of(REVENUE_OWNER_OPERATOR, REVENUE_MANAGED);

    @Id
    @Column(name = "id", nullable = false, length = 36)
    private String id;

    @Column(name = "business_id", nullable = false, length = 36)
    private String businessId;

    /** The depot that runs it; null means the business's main branch. */
    @Column(name = "branch_id", length = 36)
    private String branchId;

    /** The plate as a person writes it: "KDA 123A". */
    @Column(name = "registration", nullable = false, length = 32)
    private String registration;

    /** The plate as the uniqueness check sees it; null once retired. */
    @Column(name = "registration_key", length = 32)
    private String registrationKey;

    /** A {@code transport_settings} category: MATATU, TUK_TUK, COACH, SCHOOL, TOUR or TAXI. */
    @Column(name = "category", nullable = false, length = 16)
    private String category;

    /** The legal passenger limit on the PSV licence. A layout may never exceed it. */
    @Column(name = "approved_capacity", nullable = false)
    private int approvedCapacity;

    @Column(name = "make", length = 80)
    private String make;

    @Column(name = "model", length = 80)
    private String model;

    @Column(name = "model_year")
    private Integer modelYear;

    @Column(name = "chassis_no", length = 64)
    private String chassisNo;

    @Column(name = "engine_no", length = 64)
    private String engineNo;

    /** PETROL, DIESEL, ELECTRIC, HYBRID or null when not recorded. */
    @Column(name = "fuel_type", length = 16)
    private String fuelType;

    /** {@link #OWNED}, {@link #LEASED} or {@link #THIRD_PARTY}. */
    @Column(name = "ownership", nullable = false, length = 16)
    private String ownership = OWNED;

    /** Set when the vehicle belongs to someone else. Phase 1 records the owner; the portal is Phase 3. */
    @Column(name = "owner_id", length = 36)
    private String ownerId;

    /** {@link #REVENUE_OWNER_OPERATOR} or {@link #REVENUE_MANAGED} (refused until Phase 3). */
    @Column(name = "revenue_model", nullable = false, length = 16)
    private String revenueModel = REVENUE_OWNER_OPERATOR;

    @Column(name = "status", nullable = false, length = 16)
    private String status = STATUS_AVAILABLE;

    /** The reading the next fuel or trip record is measured from. */
    @Column(name = "odometer_km", nullable = false)
    private int odometerKm;

    @Column(name = "active", nullable = false)
    private boolean active = true;

    @Version
    @Column(name = "version", nullable = false)
    private long version;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    public boolean isRetired() {
        return STATUS_RETIRED.equals(status);
    }

    /** "KDA 123A" → "KDA123A", so "kda 123a" and "KDA  123A" are the same plate. */
    public static String registrationKey(String registration) {
        if (registration == null) {
            return null;
        }
        String key = registration.trim().toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", "");
        return key.isEmpty() ? null : key;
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
