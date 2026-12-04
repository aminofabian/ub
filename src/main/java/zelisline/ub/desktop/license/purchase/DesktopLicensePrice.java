package zelisline.ub.desktop.license.purchase;

import java.math.BigDecimal;
import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

/** A desktop licence on sale (ADR 0073). {@code durationDays} null = all-time. */
@Entity
@Table(name = "desktop_license_prices")
@Getter
@Setter
public class DesktopLicensePrice {

    @Id
    @Column(name = "plan_code", nullable = false, length = 16)
    private String planCode;

    @Column(name = "display_name", nullable = false, length = 64)
    private String displayName;

    @Column(name = "duration_days")
    private Integer durationDays;

    @Column(name = "price_kes", nullable = false, precision = 12, scale = 2)
    private BigDecimal priceKes;

    @Column(name = "active", nullable = false)
    private boolean active;

    @Column(name = "sort_order", nullable = false)
    private int sortOrder;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @PrePersist
    @PreUpdate
    void touch() {
        updatedAt = Instant.now();
    }
}
