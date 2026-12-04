package zelisline.ub.desktop.license.purchase;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

/**
 * One request to buy a desktop licence for one machine (ADR 0073). The pay
 * link carries a random token; only its SHA-256 is stored.
 */
@Entity
@Table(name = "desktop_license_orders")
@Getter
@Setter
public class DesktopLicenseOrder {

    @Id
    @Column(name = "id", nullable = false, length = 36)
    private String id;

    @Column(name = "business_id", nullable = false, length = 36)
    private String businessId;

    @Column(name = "machine_fingerprint", nullable = false, length = 128)
    private String machineFingerprint;

    @Column(name = "plan_code", nullable = false, length = 16)
    private String planCode;

    @Column(name = "plan_label", nullable = false, length = 64)
    private String planLabel;

    @Column(name = "duration_days")
    private Integer durationDays;

    @Column(name = "amount_kes", nullable = false, precision = 12, scale = 2)
    private BigDecimal amountKes;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 16)
    private DesktopLicenseOrderStatus status;

    @Column(name = "pay_token_hash", nullable = false, length = 64)
    private String payTokenHash;

    @Column(name = "pay_token_expires_at", nullable = false)
    private Instant payTokenExpiresAt;

    @Column(name = "phone_number", length = 32)
    private String phoneNumber;

    @Column(name = "stk_push_id", length = 36)
    private String stkPushId;

    @Column(name = "payment_started_at")
    private Instant paymentStartedAt;

    /** M-Pesa prompts sent from this link (capped; a leaked link must not spam a phone). */
    @Column(name = "pay_attempts", nullable = false)
    private int payAttempts;

    @Column(name = "mpesa_receipt", length = 64)
    private String mpesaReceipt;

    @Column(name = "paid_at")
    private Instant paidAt;

    @Column(name = "license_issue_id", length = 36)
    private String licenseIssueId;

    @Column(name = "created_at", nullable = false, updatable = false)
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
