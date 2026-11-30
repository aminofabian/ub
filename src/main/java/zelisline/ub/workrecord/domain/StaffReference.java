package zelisline.ub.workrecord.domain;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

/**
 * A reference a staff member asked an owner or admin of the same shop for (ADR 0063). The
 * referee writes or declines it; the staff member decides whether it goes on their CV.
 */
@Getter
@Setter
@Entity
@Table(name = "staff_references")
public class StaffReference {

    public static final String STATUS_REQUESTED = "requested";
    public static final String STATUS_WRITTEN = "written";
    public static final String STATUS_DECLINED = "declined";
    public static final String STATUS_WITHDRAWN = "withdrawn";

    @Id
    @Column(name = "id", nullable = false, length = 36)
    private String id;

    @Column(name = "business_id", nullable = false, length = 36)
    private String businessId;

    @Column(name = "user_id", nullable = false, length = 36)
    private String userId;

    @Column(name = "referee_user_id", nullable = false, length = 36)
    private String refereeUserId;

    @Column(name = "status", nullable = false, length = 16)
    private String status;

    @Column(name = "request_note", length = 500)
    private String requestNote;

    @Column(name = "reference_text", columnDefinition = "TEXT")
    private String referenceText;

    /** Snapshot when written, so the CV keeps the name if the referee's account goes. */
    @Column(name = "referee_name", length = 255)
    private String refereeName;

    @Column(name = "referee_title", length = 120)
    private String refereeTitle;

    /** The referee agreed to show their phone and email on the CV. */
    @Column(name = "share_contact", nullable = false)
    private boolean shareContact;

    @Column(name = "include_on_cv", nullable = false)
    private boolean includeOnCv;

    @Column(name = "requested_at", nullable = false)
    private Instant requestedAt;

    @Column(name = "responded_at")
    private Instant respondedAt;

    @PrePersist
    void onCreate() {
        if (id == null || id.isBlank()) {
            id = UUID.randomUUID().toString();
        }
        if (requestedAt == null) {
            requestedAt = Instant.now();
        }
    }
}
