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
 * The person a vehicle belongs to when it is not the business itself (transport scope §4, M2).
 * Phase 1 records the owner so a vehicle can say whose it is and a statement can be addressed to
 * them later; there is no login, no portal and no payable until Phase 3.
 *
 * <p>{@code phone} is personal data: normalised on the way in ({@code 2547XXXXXXXX}), never logged,
 * and never copied into an audit event.
 */
@Getter
@Setter
@Entity
@Table(name = "vehicle_owners")
public class VehicleOwner {

    @Id
    @Column(name = "id", nullable = false, length = 36)
    private String id;

    @Column(name = "business_id", nullable = false, length = 36)
    private String businessId;

    @Column(name = "name", nullable = false, length = 160)
    private String name;

    /** Normalised `2547XXXXXXXX`, or null when nobody wrote a number. */
    @Column(name = "phone", length = 32)
    private String phone;

    /** The customer record for this owner, when one exists — links history, statements and credit. */
    @Column(name = "customer_id", length = 36)
    private String customerId;

    /** How this owner is paid: a paybill, a phone, a bank. Free text for now. */
    @Column(name = "payout_notes", length = 500)
    private String payoutNotes;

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
