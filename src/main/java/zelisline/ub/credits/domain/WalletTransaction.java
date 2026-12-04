package zelisline.ub.credits.domain;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@Entity
@Table(name = "wallet_transactions")
public class WalletTransaction {

    @Id
    @Column(name = "id", nullable = false, length = 36)
    private String id;

    @Column(name = "business_id", nullable = false, length = 36)
    private String businessId;

    @Column(name = "credit_account_id", nullable = false, length = 36)
    private String creditAccountId;

    @Column(name = "sale_id", length = 36)
    private String saleId;

    @Column(name = "txn_type", nullable = false, length = 40)
    private String txnType;

    @Column(name = "amount", nullable = false, precision = 14, scale = 2)
    private BigDecimal amount;

    /** The customer this row belongs to; the same id on the till and the cloud (ADR 0078). */
    @Column(name = "customer_id", length = 36)
    private String customerId;

    /**
     * {@code local} written here (travels to the other side), {@code remote} received from it,
     * {@code cutover} this side's cut-over adjustment; null for rows written before ADR 0078.
     */
    @Column(name = "origin", length = 8)
    private String origin;

    /** Signed change this row made to its stored total; null for rows written before ADR 0078. */
    @Column(name = "delta", precision = 14, scale = 2)
    private BigDecimal delta;

    /** Till only: when the cloud confirmed it has this row. */
    @Column(name = "synced_at")
    private Instant syncedAt;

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
