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
import lombok.Getter;
import lombok.Setter;

/**
 * A paper that lets one vehicle work: insurance, PSV, inspection, permit (transport scope §4, M2).
 * The file itself lives in the media store; this row holds the facts a manager needs to see and the
 * expiry the screens act on.
 *
 * <p>Replacing a paper never overwrites the old row: the old one is deactivated and a new row is
 * written, so "what did the officer see on 3 March" stays answerable. Retiring a vehicle leaves its
 * documents in place, read-only.
 */
@Getter
@Setter
@Entity
@Table(name = "vehicle_documents")
public class VehicleDocument {

    public static final String INSURANCE = "INSURANCE";
    public static final String PSV = "PSV";
    public static final String INSPECTION = "INSPECTION";
    public static final String PERMIT = "PERMIT";
    public static final String OTHER = "OTHER";
    public static final Set<String> TYPES = Set.of(INSURANCE, PSV, INSPECTION, PERMIT, OTHER);

    /**
     * The papers whose expiry decides whether a vehicle may legally carry passengers today. The
     * final list is a legal question for the owner (scope §9.8); this default is the brief's, and
     * {@code OTHER} is a place to keep a paper that does not gate anything.
     */
    public static final Set<String> ROAD_LEGAL_TYPES = Set.of(INSURANCE, PSV, INSPECTION, PERMIT);

    @Id
    @Column(name = "id", nullable = false, length = 36)
    private String id;

    @Column(name = "business_id", nullable = false, length = 36)
    private String businessId;

    @Column(name = "vehicle_id", nullable = false, length = 36)
    private String vehicleId;

    /** {@link #TYPES}. */
    @Column(name = "doc_type", nullable = false, length = 16)
    private String docType;

    @Column(name = "number", length = 64)
    private String number;

    @Column(name = "issuer", length = 120)
    private String issuer;

    @Column(name = "issued_on")
    private LocalDate issuedOn;

    /** Null means "no expiry recorded", not "expires today". */
    @Column(name = "expires_on")
    private LocalDate expiresOn;

    /** The media store's key for the scan or photo; null until a file is attached. */
    @Column(name = "file_key", length = 255)
    private String fileKey;

    /** The URL a browser can open, stored beside the key so a list read needs no URL building. */
    @Column(name = "file_url", length = 500)
    private String fileUrl;

    @Column(name = "verified_by", length = 36)
    private String verifiedBy;

    @Column(name = "verified_at")
    private Instant verifiedAt;

    @Column(name = "notes", length = 1000)
    private String notes;

    /** False once replaced: the row stays for history and is never shown as current. */
    @Column(name = "active", nullable = false)
    private boolean active = true;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    /** True when this paper has an expiry on or after {@code today} — the day it expires still counts. */
    public boolean isValidOn(LocalDate today) {
        return expiresOn == null || !expiresOn.isBefore(today);
    }

    public boolean isRoadLegalType() {
        return ROAD_LEGAL_TYPES.contains(docType);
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
