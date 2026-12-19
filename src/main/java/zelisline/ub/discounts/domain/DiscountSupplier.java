package zelisline.ub.discounts.domain;

import java.io.Serializable;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@Entity
@Table(name = "discount_suppliers")
public class DiscountSupplier {

    @EmbeddedId
    private DiscountSupplierId id;

    @Column(name = "business_id", nullable = false, length = 36)
    private String businessId;

    @Column(name = "include_any_linked", nullable = false)
    private boolean includeAnyLinked;

    @Embeddable
    @Getter
    @Setter
    @EqualsAndHashCode
    public static class DiscountSupplierId implements Serializable {
        @Column(name = "discount_id", nullable = false, length = 36)
        private String discountId;

        @Column(name = "supplier_id", nullable = false, length = 36)
        private String supplierId;
    }
}
