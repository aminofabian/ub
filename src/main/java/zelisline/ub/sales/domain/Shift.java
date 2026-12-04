package zelisline.ub.sales.domain;

import java.math.BigDecimal;
import java.time.Instant;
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

@Getter
@Setter
@Entity
@Table(name = "shifts")
public class Shift {

    @Id
    @Column(name = "id", nullable = false, length = 36)
    private String id;

    @Column(name = "business_id", nullable = false, length = 36)
    private String businessId;

    @Column(name = "branch_id", nullable = false, length = 36)
    private String branchId;

    @Column(name = "opened_by", nullable = false, length = 36)
    private String openedBy;

    /** Client till id ({@code X-Till-Device-Id}); null = legacy shared branch drawer. */
    @Column(name = "till_device_key", length = 64)
    private String tillDeviceKey;

    @Column(name = "status", nullable = false, length = 16)
    private String status;

    @Column(name = "opening_cash", nullable = false, precision = 14, scale = 2)
    private BigDecimal openingCash;

    @Column(name = "expected_closing_cash", nullable = false, precision = 14, scale = 2)
    private BigDecimal expectedClosingCash;

    @Column(name = "counted_closing_cash", precision = 14, scale = 2)
    private BigDecimal countedClosingCash;

    /** Cash removed from the till at close (owner drop / safe). Not OpEx. */
    @Column(name = "cash_taken_out", precision = 14, scale = 2)
    private BigDecimal cashTakenOut;

    @Column(name = "closing_variance", precision = 14, scale = 2)
    private BigDecimal closingVariance;

    @Column(name = "opening_notes", length = 2000)
    private String openingNotes;

    @Column(name = "closing_notes", length = 2000)
    private String closingNotes;

    @Column(name = "variance_reason", length = 2000)
    private String varianceReason;

    @Column(name = "closed_by", length = 36)
    private String closedBy;

    @Column(name = "close_journal_entry_id", length = 36)
    private String closeJournalEntryId;

    @Column(name = "supervisor_id", length = 36)
    private String supervisorId;

    @Column(name = "reconciled_by", length = 36)
    private String reconciledBy;

    @Column(name = "opened_at", nullable = false)
    private Instant openedAt;

    @Column(name = "closed_at")
    private Instant closedAt;

    @Column(name = "reconciled_at")
    private Instant reconciledAt;

    @Column(name = "blind_closing")
    private boolean blindClosing;

    /**
     * True for the hidden shift the system opens when a shop has turned shifts off
     * ({@code shifts.disabled}). No cashier opened it, so it is never counted or reconciled;
     * it is closed automatically if shifts are switched back on.
     */
    @Column(name = "auto_managed", nullable = false)
    private boolean autoManaged;

    /**
     * True on the cloud for a shift a Kiosk Desktop till uploaded: the till
     * owns it and re-sends it, so the cloud never sells into it, closes it,
     * moves it to a web till, hands it over or edits its float (ADR 0077 S4).
     * Always false on a till, which marks its copies of online shifts with
     * the {@code open_remote} status instead (ADR 0072).
     */
    @Column(name = "mirrored", nullable = false)
    private boolean mirrored;

    /** When the desktop install uploaded this shift to the cloud (null = pending). */
    @Column(name = "cloud_synced_at")
    private Instant cloudSyncedAt;

    @Version
    @Column(name = "version", nullable = false)
    private long version;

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
        if (openedAt == null) {
            openedAt = now;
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
