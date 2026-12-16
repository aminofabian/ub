package zelisline.ub.tenancy.domain;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.Getter;
import lombok.Setter;

/**
 * One value that may never be used to sign up again. The source business is a
 * snapshot, not a live link: deleting that tenant must preserve the denial.
 */
@Getter
@Setter
@Entity
@Table(
        name = "signup_blacklist_entries",
        uniqueConstraints = @UniqueConstraint(
                name = "uq_signup_blacklist_kind_value",
                columnNames = {"kind", "normalized_value"}
        ),
        indexes = @Index(
                name = "idx_signup_blacklist_source_business",
                columnList = "source_business_id"
        )
)
public class SignupBlacklistEntry {

    @Id
    @Column(name = "id", nullable = false, length = 36)
    private String id;

    @Column(name = "source_business_id", nullable = false, length = 36)
    private String sourceBusinessId;

    @Enumerated(EnumType.STRING)
    @Column(name = "kind", nullable = false, length = 16)
    private SignupBlacklistKind kind;

    @Column(name = "normalized_value", nullable = false, length = 255)
    private String value;

    @Column(name = "blocked_by", length = 36)
    private String blockedBy;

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
