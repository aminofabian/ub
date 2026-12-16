package zelisline.ub.storeroom.domain;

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

@Getter
@Setter
@Entity
@Table(name = "store_items")
public class StoreItem {

    @Id
    @Column(name = "id", nullable = false, length = 36)
    private String id;

    @Column(name = "business_id", nullable = false, length = 36)
    private String businessId;

    /**
     * Branch whose back room this row belongs to. Existing rows are assigned to the
     * business's default branch by V492; a business with no branch yet can hold null.
     */
    @Column(name = "branch_id", length = 36)
    private String branchId;

    @Column(name = "name", nullable = false, length = 255)
    private String name;

    @Column(name = "barcode", length = 191)
    private String barcode;

    /**
     * Catalogue product this row mirrors, or {@code null} while the row stands alone.
     * Set when the business connects the store room to inventory (auto-linked by
     * barcode, or picked by hand).
     */
    @Column(name = "item_id", length = 36)
    private String itemId;

    /**
     * Manual count. Dormant while {@link #itemId} is set and the store room is
     * connected — the live inventory count wins and this field is ignored.
     */
    @Column(name = "quantity", nullable = false)
    private int quantity;

    @Column(name = "expiry_date")
    private LocalDate expiryDate;

    @Column(name = "buying_price", precision = 14, scale = 2)
    private BigDecimal buyingPrice;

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
