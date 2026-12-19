package zelisline.ub.sales.domain;

import java.math.BigDecimal;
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
@Table(name = "sale_payments")
public class SalePayment {

    @Id
    @Column(name = "id", nullable = false, length = 36)
    private String id;

    /** Tenant key copied from the sale; the contract migration makes it required. */
    @Column(name = "business_id", nullable = false, length = 36)
    private String businessId;

    @Column(name = "sale_id", nullable = false, length = 36)
    private String saleId;

    @Column(name = "method", nullable = false, length = 24)
    private String method;

    @Column(name = "amount", nullable = false, precision = 14, scale = 2)
    private BigDecimal amount;

    @Column(name = "reference", length = 128)
    private String reference;

    @Column(name = "sort_order", nullable = false)
    private int sortOrder;

    @Column(name = "gateway_txn_id", length = 128)
    private String gatewayTxnId;

    @PrePersist
    void onCreate() {
        if (id == null || id.isBlank()) {
            id = UUID.randomUUID().toString();
        }
    }
}
