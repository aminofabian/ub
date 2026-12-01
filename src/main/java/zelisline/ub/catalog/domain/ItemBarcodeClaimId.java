package zelisline.ub.catalog.domain;

import java.io.Serializable;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;

import lombok.AllArgsConstructor;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Embeddable
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@EqualsAndHashCode
public class ItemBarcodeClaimId implements Serializable {

    private static final long serialVersionUID = 1L;

    @Column(name = "business_id", nullable = false, length = 36)
    private String businessId;

    @Column(name = "barcode", nullable = false, length = 191)
    private String barcode;
}
