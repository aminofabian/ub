package zelisline.ub.notifications;

/** Stable notification type keys (inbox + realtime). */
public final class NotificationTypes {

    public static final String ORDER_RECEIVED = "order.received";
    public static final String ORDER_PAYMENT_RECEIVED = "order.payment_received";
    public static final String ORDER_CONFIRMED = "order.confirmed";
    public static final String ORDER_DISPATCHED = "order.dispatched";
    public static final String ORDER_DELIVERED = "order.delivered";
    public static final String STOREFRONT_ORDER_PLACED = "storefront.order.placed";
    public static final String STOREFRONT_ORDER_PAID = "storefront.order.paid";
    public static final String CREDIT_SALE_REMINDER = "credit_sale.reminder";
    public static final String BACK_IN_STOCK = "catalog.back_in_stock";
    public static final String PRICE_DROP = "promo.price_drop";
    public static final String FLASH_SALE = "promo.flash_sale";
    public static final String WEEKLY_DEALS = "promo.weekly_deals";
    public static final String WIN_BACK = "engagement.win_back";
    public static final String ABANDONED_CART = "insights.abandoned_cart";
    public static final String PEAK_HOURS = "insights.peak_hours";
    public static final String TOP_PRODUCTS = "insights.top_products";
    public static final String RESTOCK_DIGEST = "inventory.restock_digest";
    public static final String ACCOUNT_WELCOME = "account.welcome";
    public static final String ONBOARDING_FILL_SHELF = "onboarding.fill_shelf";
    public static final String ONBOARDING_SIZES_RIGHT = "onboarding.sizes_right";
    public static final String ONBOARDING_MONEY_LOOP = "onboarding.money_loop";
    public static final String ONBOARDING_FIRST_SALE = "onboarding.first_sale";
    public static final String ONBOARDING_GO_LIVE = "onboarding.go_live";
    public static final String ONBOARDING_TEAM_RHYTHM = "onboarding.team_rhythm";
    public static final String ONBOARDING_WEEK_CHECKIN = "onboarding.week_checkin";
    public static final String ONBOARDING_REENGAGE = "onboarding.reengage";
    public static final String ONBOARDING_LOOKALIKE = "onboarding.lookalike";
    public static final String ONBOARDING_CLOSE_SHIFT = "onboarding.close_shift";
    public static final String ONBOARDING_WEB_ORDER = "onboarding.web_order";
    public static final String DRAWOUT_APPROVAL_REQUESTED = "drawout.approval_requested";
    public static final String DRAWOUT_RECORDED = "drawout.recorded";
    /** A large store-room take-out is waiting for an approver with inventory.write. */
    public static final String STORE_ROOM_APPROVAL_REQUESTED = "store_room.approval_requested";
    /** A completed sale was voided. Owners and admins, except the person who voided it. */
    public static final String SALE_VOIDED = "sale.voided";
    public static final String TILL_ACCESS_REQUESTED = "till.access_requested";
    /** A staff member entered their own phone; approvers with users.update are asked. */
    public static final String STAFF_PHONE_REQUESTED = "staff.phone_requested";
    /** A staff member asked an owner/admin for a reference (ADR 0063). */
    public static final String STAFF_REFERENCE_REQUESTED = "staff.reference_requested";
    /** The referee wrote it; tells the staff member. */
    public static final String STAFF_REFERENCE_WRITTEN = "staff.reference_written";
    /** Purchase order or goods receipt aimed at one cashier till. */
    public static final String TILL_SLIP = "till.slip";
    /** A cashier opened the drawer. */
    public static final String SHIFT_OPENED = "shift.opened";
    /** A cashier counted out and closed the drawer. */
    public static final String SHIFT_CLOSED = "shift.closed";
    /** A cashier is handing their till to this person, who signs in there to count and confirm. */
    public static final String SHIFT_HANDOVER_REQUESTED = "shift.handover_requested";
    /** A supplier bill was posted and the goods are on the shelf. */
    public static final String SUPPLY_POSTED = "supply.posted";
    /** Today's completed sales crossed another KES 5,000. */
    public static final String SALES_MILESTONE = "sales.milestone";
    /** Money landed on a customer's tab. */
    public static final String CREDIT_PAYMENT = "credit.payment";

    private NotificationTypes() {
    }
}
