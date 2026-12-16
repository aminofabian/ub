package zelisline.ub.suppliers.domain;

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
@Table(name = "suppliers")
public class Supplier {

    @Id
    @Column(name = "id", nullable = false, length = 36)
    private String id;

    @Column(name = "business_id", nullable = false, length = 36)
    private String businessId;

    @Column(name = "name", nullable = false, length = 255)
    private String name;

    @Column(name = "code", length = 64)
    private String code;

    @Column(name = "supplier_type", nullable = false, length = 32)
    private String supplierType = "distributor";

    /** Shop department (item type). Null means the supplier is not limited to one department. */
    @Column(name = "item_type_id", length = 36)
    private String itemTypeId;

    @Column(name = "vat_pin", length = 64)
    private String vatPin;

    @Column(name = "is_tax_exempt", nullable = false)
    private boolean taxExempt;

    @Column(name = "credit_terms_days")
    private Integer creditTermsDays;

    @Column(name = "credit_limit", precision = 14, scale = 2)
    private BigDecimal creditLimit;

    /** Markup on cost. 25 means the selling price is 125% of the buying price. Null means no override. */
    @Column(name = "default_markup_pct", precision = 9, scale = 4)
    private BigDecimal defaultMarkupPct;

    @Column(name = "rating", precision = 5, scale = 2)
    private BigDecimal rating;

    @Column(name = "status", nullable = false, length = 16)
    private String status = "active";

    @Column(name = "notes", columnDefinition = "TEXT")
    private String notes;

    @Column(name = "payment_method_preferred", length = 32)
    private String paymentMethodPreferred;

    @Column(name = "payment_details", columnDefinition = "TEXT")
    private String paymentDetails;

    /** {@link SupplierPayoutTypes}: manual, mobile_wallet, till, paybill. */
    @Column(name = "payout_type", nullable = false, length = 32)
    private String payoutType = SupplierPayoutTypes.MANUAL;

    /** Normalized MSISDN (254…) for KopoKopo Send Money mobile_wallet. */
    @Column(name = "payout_phone", length = 32)
    private String payoutPhone;

    /** Buy Goods till for KopoKopo Send Money {@code type: till}. */
    @Column(name = "payout_till_number", length = 32)
    private String payoutTillNumber;

    /** Paybill shortcode for KopoKopo Send Money {@code type: paybill}. */
    @Column(name = "payout_paybill_number", length = 32)
    private String payoutPaybillNumber;

    /** Paybill account / reference for KopoKopo Send Money {@code type: paybill}. */
    @Column(name = "payout_paybill_account", length = 64)
    private String payoutPaybillAccount;

    /**
     * When set, {@code payout_phone} was OTP-verified for automated Send Money.
     * Cleared when payout type or phone changes.
     */
    @Column(name = "payout_phone_verified_at")
    private Instant payoutPhoneVerifiedAt;

    @Column(name = "kopokopo_external_recipient_url", length = 512)
    private String kopokopoExternalRecipientUrl;

    @Column(name = "prepayment_balance", nullable = false, precision = 14, scale = 2)
    private BigDecimal prepaymentBalance = BigDecimal.ZERO;

    @Version
    @Column(name = "version", nullable = false)
    private long version;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Column(name = "deleted_at")
    private Instant deletedAt;

    /** Desktop sync: set when this supplier was last acknowledged by the cloud. */
    @Column(name = "cloud_synced_at")
    private Instant cloudSyncedAt;

    /** Legacy export id for mapping imported buying prices to this supplier. */
    @Column(name = "legacy_import_source_id", length = 36)
    private String legacyImportSourceId;

    /** Nullable link to platform marketplace supplier when connected via directory. */
    @Column(name = "marketplace_supplier_id", length = 36)
    private String marketplaceSupplierId;

    @Column(name = "page_sealed", nullable = false)
    private boolean pageSealed;

    @Column(name = "page_pin_hash", length = 255)
    private String pagePinHash;

    @Column(name = "page_seal_verified_at")
    private Instant pageSealVerifiedAt;

    @Column(name = "page_seal_updated_at")
    private Instant pageSealUpdatedAt;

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
