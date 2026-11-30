package zelisline.ub.platform.pageseal.domain;

public final class PageSealScopes {

    public static final String SUPPLIER_SLUG = "supplier_slug";
    /** Tenant shop supplier public portal at /s/{slug}. */
    public static final String SHOP_SUPPLIER = "shop_supplier";
    public static final String CUSTOMER_TAB = "customer_tab";
    /** Staff "My profile" lock; subject is the sign-in session id (ADR 0061). */
    public static final String STAFF_PROFILE = "staff_profile";

    private PageSealScopes() {
    }
}
