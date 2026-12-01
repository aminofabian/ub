package zelisline.ub.catalog.domain;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

/**
 * Lock row for one barcode in one business. A writer that is about to give an item this barcode first upserts
 * the row, which holds an exclusive row lock until its transaction ends, so two tills saving the same code are
 * serialised and the second sees the first's item (ADR 0067). The row carries no item reference and is never
 * cleaned up: it only names a code that has been claimed at some point.
 */
@Getter
@Setter
@Entity
@Table(name = "item_barcode_claims")
public class ItemBarcodeClaim {

    @EmbeddedId
    private ItemBarcodeClaimId id;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;
}
