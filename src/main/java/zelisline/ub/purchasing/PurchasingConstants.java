package zelisline.ub.purchasing;

public final class PurchasingConstants {

    public static final String BATCH_SOURCE_PATH_B = "path_b_breakdown";
    public static final String BATCH_SOURCE_PATH_A_GRN = "path_a_grn";
    public static final String JOURNAL_SOURCE_PATH_B = "path_b_purchase";
    public static final String JOURNAL_SOURCE_PATH_A_GRN = "path_a_grn";
    public static final String JOURNAL_SOURCE_PATH_A_INVOICE = "path_a_invoice";
    public static final String STOCK_REF_RAW_LINE = "raw_purchase_line";
    public static final String STOCK_REF_GRN_LINE = "goods_receipt_line";
    public static final String MOVEMENT_RECEIPT = "receipt";
    public static final String MOVEMENT_WASTAGE = "wastage";
    /** Compensating movement booked when a posted Path B supply line is reversed (keeps the ledger append-only). */
    public static final String MOVEMENT_PURCHASE_REVERSAL = "purchase_reversal";

    public static final String SESSION_DRAFT = "draft";
    public static final String SESSION_POSTED = "posted";
    public static final String SESSION_CANCELLED = "cancelled";

    public static final String PO_DRAFT = "draft";
    public static final String PO_SENT = "sent";
    public static final String PO_RECEIVED = "received";
    public static final String PO_CANCELLED = "cancelled";

    public static final String PO_SOURCE_MANUAL = "manual";
    public static final String PO_SOURCE_RESTOCK = "restock";
    /** Auto-generated from a supplier's own supply history and current stock, waiting for review. */
    public static final String PO_SOURCE_REPLENISHMENT = "replenishment";
    public static final String PO_SOURCE_MARKETPLACE = "marketplace";
    /** Proposed by the supplier from the portal; stays a draft until the shop sends it (ADR 0038, P0.3). */
    public static final String PO_SOURCE_SUPPLIER_PORTAL = "supplier_portal";
    /** Made by the shop from an order a connected supplier sent it (ADR 0041). */
    public static final String PO_SOURCE_TRADE_ORDER = "trade_order";

    public static final String SUPPLIER_LINE_PENDING = "pending";
    public static final String SUPPLIER_LINE_ACCEPTED = "accepted";
    public static final String SUPPLIER_LINE_REJECTED = "rejected";
    public static final String SUPPLIER_LINE_PARTIALLY_ACCEPTED = "partially_accepted";

    public static final String DELIVERY_NOT_SHIPPED = "not_shipped";
    public static final String DELIVERY_IN_TRANSIT = "in_transit";
    public static final String DELIVERY_PARTIALLY_DELIVERED = "partially_delivered";
    public static final String DELIVERY_DELIVERED = "delivered";

    public static final String GRN_DRAFT = "draft";
    public static final String GRN_POSTED = "posted";

    public static final String LINE_PENDING = "pending";
    public static final String LINE_POSTED = "posted";

    public static final String INVOICE_POSTED = "posted";

    public static final String THREE_WAY_OFF = "off";
    public static final String THREE_WAY_WARN = "warn";
    public static final String THREE_WAY_BLOCK = "block";

    public static final String PAYMENT_POSTED = "posted";
    public static final String PAY_METHOD_CASH = "cash";
    public static final String PAY_METHOD_BANK = "bank";
    public static final String PAY_METHOD_MPESA = "mpesa";

    public static final String JOURNAL_SOURCE_SUPPLIER_PAYMENT = "supplier_payment";

    private PurchasingConstants() {
    }
}
