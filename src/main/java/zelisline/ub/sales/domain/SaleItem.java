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
@Table(name = "sale_items")
public class SaleItem {

    @Id
    @Column(name = "id", nullable = false, length = 36)
    private String id;

    /** Tenant key copied from the sale; the contract migration makes it required. */
    @Column(name = "business_id", nullable = false, length = 36)
    private String businessId;

    @Column(name = "sale_id", nullable = false, length = 36)
    private String saleId;

    @Column(name = "line_index", nullable = false)
    private int lineIndex;

    @Column(name = "line_kind", nullable = false, length = 16)
    private String lineKind = SaleLineKinds.ITEM;

    @Column(name = "line_label", length = 255)
    private String lineLabel;

    /**
     * Canonical product title at the moment of sale (family + option).
     * Receipts and sales history read this snapshot so later catalog renames do not
     * rewrite what the customer was sold. Null on pre-snapshot rows.
     */
    @Column(name = "display_name", length = 500)
    private String displayName;

    @Column(name = "airtime_phone", length = 32)
    private String airtimePhone;

    @Column(name = "airtime_network", length = 16)
    private String airtimeNetwork;

    /** Set on {@code SERVICE} lines only: the service sold. */
    @Column(name = "service_id", length = 36)
    private String serviceId;

    /** Set on {@code SERVICE} lines only: the staff profile that performed the work. */
    @Column(name = "performer_staff_profile_id", length = 36)
    private String performerStaffProfileId;

    /** Set on {@code SERVICE} lines only: the service's planned duration when it was sold. */
    @Column(name = "service_minutes")
    private Integer serviceMinutes;

/**
     * Staff who shared this service line with its performer, as {@code id:percent;id:percent}
     * (see {@code ServiceHelpers}). Null when one person did it.
     */
    @Column(name = "service_helpers", length = 400)
    private String serviceHelpers;

    /** What the performer is paid for this service when set at the till; null means by their plan. */
    @Column(name = "performer_amount", precision = 14, scale = 2)
    private java.math.BigDecimal performerAmount;

    /** For {@code line_kind = DISH}: the menu item sold (scope RESTAURANT_OPERATIONS §3.2). */
    @Column(name = "menu_item_id", length = 36)
    private String menuItemId;

    /** Snapshot of the chosen modifier options (JSON): names and prices as sold. */
    @Column(name = "modifiers", length = 2000)
    private String modifiers;

    /** What the customer asked for on this line ("no onions"). */
    @Column(name = "line_note", length = 255)
    private String lineNote;

    @Column(name = "item_id", length = 36)
    private String itemId;

    @Column(name = "batch_id", length = 36)
    private String batchId;

    @Column(name = "quantity", nullable = false, precision = 14, scale = 4)
    private BigDecimal quantity;

    @Column(name = "unit_price", nullable = false, precision = 14, scale = 4)
    private BigDecimal unitPrice;

    @Column(name = "line_total", nullable = false, precision = 14, scale = 2)
    private BigDecimal lineTotal;

    @Column(name = "unit_cost", nullable = false, precision = 14, scale = 4)
    private BigDecimal unitCost;

    @Column(name = "cost_total", nullable = false, precision = 14, scale = 2)
    private BigDecimal costTotal;

    @Column(name = "profit", nullable = false, precision = 14, scale = 2)
    private BigDecimal profit;

    @Column(name = "regular_unit_price", precision = 14, scale = 4)
    private BigDecimal regularUnitPrice;

    @Column(name = "discount_amount", precision = 14, scale = 2)
    private BigDecimal discountAmount;

    @Column(name = "discount_id", length = 36)
    private String discountId;

    @Column(name = "discount_name")
    private String discountName;

    /** Effective tax rate resolved from the item's category chain at sale time. */
    @Column(name = "tax_rate_id", length = 36)
    private String taxRateId;

    @Column(name = "tax_rate_percent", precision = 7, scale = 3)
    private BigDecimal taxRatePercent;

    /** KRA eTIMS tax code (A/B/C/D/E) captured at sale time. */
    @Column(name = "tax_code", length = 8)
    private String taxCode;

    /** Tax contained in {@link #lineTotal} (prices are tax-inclusive). */
    @Column(name = "tax_amount", nullable = false, precision = 14, scale = 2)
    private BigDecimal taxAmount = BigDecimal.ZERO;

    @PrePersist
    void onCreate() {
        if (id == null || id.isBlank()) {
            id = UUID.randomUUID().toString();
        }
        if (lineKind == null || lineKind.isBlank()) {
            lineKind = SaleLineKinds.ITEM;
        }
    }

    public boolean isAirtime() {
        return SaleLineKinds.isAirtime(lineKind);
    }

    public boolean isCharge() {
        return SaleLineKinds.isCharge(lineKind);
    }

    public boolean isDish() {
        return SaleLineKinds.isDish(lineKind);
    }

    public boolean isService() {
        return SaleLineKinds.isService(lineKind);
    }

    public boolean isRoom() {
        return SaleLineKinds.isRoom(lineKind);
    }
}
