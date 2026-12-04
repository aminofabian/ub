package zelisline.ub.till.domain;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.Getter;
import lombok.Setter;

/**
 * Latest receipt-printer state one browser till reported (ADR 0065). Keyed by
 * the business and the browser's {@code X-Till-Device-Id}, whether or not the
 * till is registered in {@code till_devices}.
 */
@Getter
@Setter
@Entity
@Table(
        name = "till_printer_status",
        uniqueConstraints = @UniqueConstraint(name = "uq_tps_device", columnNames = {"business_id", "device_key"}))
public class TillPrinterStatus {

    @Id
    @Column(name = "id", nullable = false, length = 36)
    private String id;

    @Column(name = "business_id", nullable = false, length = 36)
    private String businessId;

    @Column(name = "device_key", nullable = false, length = 64)
    private String deviceKey;

    @Column(name = "branch_id", length = 36)
    private String branchId;

    @Column(name = "last_user_id", length = 36)
    private String lastUserId;

    /** {@code system} (USB / OS print queue), {@code network} (raw 9100) or {@code none}. */
    @Column(name = "connection_type", nullable = false, length = 16)
    private String connectionType;

    @Column(name = "printer_name", length = 191)
    private String printerName;

    /** Network printers only (ADR 0075); the host is never stored. */
    @Column(name = "printer_port")
    private Integer printerPort;

    @Column(name = "bridge_version", length = 32)
    private String bridgeVersion;

    @Column(name = "bridge_platform", length = 32)
    private String bridgePlatform;

    /** {@code printed|failed|no_printer|bridge_down|configured}. */
    @Column(name = "last_outcome", nullable = false, length = 16)
    private String lastOutcome;

    @Column(name = "last_failure", length = 191)
    private String lastFailure;

    @Column(name = "reported_at", nullable = false)
    private Instant reportedAt;

    @Column(name = "last_printed_at")
    private Instant lastPrintedAt;

    @Column(name = "last_failed_at")
    private Instant lastFailedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @PrePersist
    void onCreate() {
        if (id == null || id.isBlank()) {
            id = UUID.randomUUID().toString();
        }
        Instant now = Instant.now();
        createdAt = now;
        updatedAt = now;
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = Instant.now();
    }
}
