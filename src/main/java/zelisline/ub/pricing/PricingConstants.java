package zelisline.ub.pricing;

public final class PricingConstants {

    public static final String RULE_MARGIN_PERCENT = "MARGIN_PERCENT";
    public static final String BUYING_SOURCE_MANUAL = "manual";
    /** Recorded on buying prices created via POST /integrations/imports/legacy-buying-prices. */
    public static final String BUYING_SOURCE_LEGACY_JSON = "legacy_json";
    /** Recorded on buying prices created when a supply receipt is posted. */
    public static final String BUYING_SOURCE_SUPPLY_RECEIPT = "supply_receipt";
    /** Recorded on buying prices created by a catalog-level cost edit. */
    public static final String BUYING_SOURCE_CATALOG_EDIT = "catalog_edit";
    /** Recorded on buying prices created by editing a supplier link's default cost. */
    public static final String BUYING_SOURCE_SUPPLIER_LINK = "supplier_link";
    public static final String PARAM_MARGIN_PERCENT = "marginPercent";

    private PricingConstants() {
    }
}
