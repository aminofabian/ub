package zelisline.ub.transport.domain;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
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
 * What a passenger pays between two stages of one route, for a window of dates (transport scope §4,
 * milestone M3). A fare is <em>directional</em>: "stage 2 → stage 5" is its own rule, and "stage 5 →
 * stage 2" is another. Writing one with {@code bothWays} writes the mirror in the same transaction.
 *
 * <p>Money is never taken from a client: the sale prices the pair from this table at the moment of
 * sale (scope §3.2), and a pair with no live rule is refused by name, never sold at zero.
 *
 * <p>Only one live rule may cover a pair at a time. A new window that overlaps an existing one for
 * the same pair and category is refused (409) with the existing window named, rather than silently
 * preferring whichever row sorts first. That is the precedence: there is none.
 */
@Getter
@Setter
@Entity
@Table(name = "fare_rules")
public class FareRule {

    @Id
    @Column(name = "id", nullable = false, length = 36)
    private String id;

    @Column(name = "business_id", nullable = false, length = 36)
    private String businessId;

    @Column(name = "route_id", nullable = false, length = 36)
    private String routeId;

    @Column(name = "from_stage_id", nullable = false, length = 36)
    private String fromStageId;

    @Column(name = "to_stage_id", nullable = false, length = 36)
    private String toStageId;

    /** Whole shillings: fares are never fractions in Kenya. */
    @Column(name = "amount", nullable = false, precision = 12, scale = 2)
    private BigDecimal amount;

    /** Optional fare class on the business's transport category (a school fare, a night fare). */
    @Column(name = "category", length = 16)
    private String category;

    @Column(name = "valid_from", nullable = false)
    private LocalDate validFrom;

    /** Null means the rule has no end: it applies until another one replaces it. */
    @Column(name = "valid_to")
    private LocalDate validTo;

    @Column(name = "active", nullable = false)
    private boolean active = true;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    /** True when this rule is the one in force on {@code date}: started, not ended. */
    public boolean isLiveOn(LocalDate date) {
        if (date == null || validFrom.isAfter(date)) {
            return false;
        }
        return validTo == null || !validTo.isBefore(date);
    }

    /** True when two windows share a day. A null end is open-ended. */
    public boolean overlaps(LocalDate otherFrom, LocalDate otherTo) {
        LocalDate thisEnd = validTo == null ? LocalDate.MAX : validTo;
        LocalDate otherEnd = otherTo == null ? LocalDate.MAX : otherTo;
        return !thisEnd.isBefore(otherFrom) && !otherEnd.isBefore(validFrom);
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
