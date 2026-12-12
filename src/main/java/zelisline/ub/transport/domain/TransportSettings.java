package zelisline.ub.transport.domain;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Set;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

/**
 * How one transport business runs: when its service day starts, what it measures a crew against,
 * whether a declared collection needs a second person's verification, whether an expired document
 * may block a dispatch, and its default category (transport scope §4). One row per business, created
 * on first read — no business is seeded one at signup.
 *
 * <p>The category is data only: it picks wording and which trip fields a screen shows. No backend
 * behaviour branches on it, and adding a category must never mean a new store-type code.
 */
@Getter
@Setter
@Entity
@Table(name = "transport_settings")
public class TransportSettings {

    /** The categories a Kenyan passenger-transport business may pick. Data, not behaviour. */
    public static final Set<String> CATEGORIES =
            Set.of("MATATU", "TUK_TUK", "COACH", "SCHOOL", "TOUR", "TAXI");

    /** The target models a crew may be measured against. A management control, never a posting. */
    public static final Set<String> TARGET_MODELS = Set.of("NONE", "FIXED_DAILY", "PERCENT");

    @Id
    @Column(name = "business_id", nullable = false, length = 36)
    private String businessId;

    /**
     * Minutes after midnight, Nairobi time, at which a service day starts. A 23:40 departure belongs
     * to that day, not to the next one.
     */
    @Column(name = "day_starts_at_minute", nullable = false)
    private int dayStartsAtMinute;

    /** {@link #TARGET_MODELS}; {@code NONE} means crews are not measured against a target. */
    @Column(name = "target_model", nullable = false, length = 16)
    private String targetModel = "NONE";

    /** The default daily target for a crew, if the target model is {@code FIXED_DAILY}. */
    @Column(name = "default_crew_target", precision = 14, scale = 2)
    private BigDecimal defaultCrewTarget;

    /** The default commission a crew earns, if the target model is {@code PERCENT}. */
    @Column(name = "default_crew_commission_percent", precision = 5, scale = 2)
    private BigDecimal defaultCrewCommissionPercent;

    /**
     * True: a declared collection is only money once a second person verifies it — the transport
     * version of a till count. Off is allowed for a one-person operation, and says so in the UI.
     */
    @Column(name = "collections_require_verification", nullable = false)
    private boolean collectionsRequireVerification = true;

    /**
     * True: a trip may not depart on a vehicle whose documents have expired. False (the default)
     * warns instead, because the legal list of what gates a PSV differs by category (scope §9.8).
     */
    @Column(name = "block_dispatch_on_expired_document", nullable = false)
    private boolean blockDispatchOnExpiredDocument;

    /**
     * How many days before a paper expires it starts showing as "expiring": 30 by default. Only the
     * warning window — whether an expired paper stops a dispatch is the flag below.
     */
    @Column(name = "document_warning_days", nullable = false)
    private int documentWarningDays = 30;

    /** {@link #CATEGORIES}; null until the owner picks one. Labels and screens only. */
    @Column(name = "default_transport_category", length = 16)
    private String defaultTransportCategory;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @PrePersist
    @PreUpdate
    void touch() {
        updatedAt = Instant.now();
    }
}
