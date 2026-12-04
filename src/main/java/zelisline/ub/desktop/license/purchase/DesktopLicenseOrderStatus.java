package zelisline.ub.desktop.license.purchase;

/** Life of a desktop licence order (ADR 0073). */
public enum DesktopLicenseOrderStatus {
    /** Link handed to the till; nobody has paid yet. */
    AWAITING_PAYMENT,
    /** M-Pesa prompt sent; waiting for the payment confirmation. */
    PAYING,
    /** Paid and the licence is issued; the till installs it. */
    ISSUED,
    /** Link expired unpaid. */
    EXPIRED
}
