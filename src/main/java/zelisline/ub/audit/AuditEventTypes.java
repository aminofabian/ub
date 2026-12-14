package zelisline.ub.audit;

/**
 * Canonical event type strings for the unified audit log.
 *
 * <p>These are stored in {@code audit_events.event_type} and exposed to clients.
 * Prefer human-readable dotted names grouped by category.
 */
public final class AuditEventTypes {

    private AuditEventTypes() {}

    // Security & access
    public static final String LOGIN_SUCCEEDED = "login.succeeded";
    public static final String LOGIN_FAILED = "login.failed";
    /** Routine access-JWT expiry while the client is expected to refresh. */
    public static final String SESSION_TOKEN_EXPIRED = "session.token_expired";
    /** Sliding inactivity window elapsed ({@code app.auth.idle-timeout-hours}). */
    public static final String SESSION_IDLE_EXPIRED = "session.idle_expired";
    /** Session row revoked, rotated away, or refresh reuse outside grace. */
    public static final String SESSION_REVOKED = "session.revoked";
    /** JWT tenant claim does not match resolved host tenant. */
    public static final String SESSION_TENANT_MISMATCH = "session.tenant_mismatch";
    /** Deactivated, locked, or missing user still presenting a prior token. */
    public static final String SESSION_ACCESS_DENIED = "session.access_denied";
    public static final String LOGOUT = "logout";
    public static final String LOGOUT_ALL = "logout.all";
    /** Admin signed another user out of every device from the users console. */
    public static final String USER_SESSIONS_REVOKED = "user.sessions_revoked";
    /** Super-admin opened a short-lived tenant session as a tenant user. */
    public static final String IMPERSONATION_STARTED = "impersonation.started";
    public static final String PASSWORD_CHANGED = "password.changed";
    public static final String PASSWORD_RESET_REQUESTED = "password.reset.requested";
    public static final String PASSWORD_RESET_USED = "password.reset.used";
    public static final String PIN_CHANGED = "pin.changed";
    public static final String PIN_VIEWED = "pin.viewed";
    public static final String ACCOUNT_LOCKED_SOFT = "account.locked.soft";
    public static final String ACCOUNT_LOCKED_HARD = "account.locked.hard";
    public static final String ACCOUNT_UNLOCKED = "account.unlocked";
    public static final String API_KEY_CREATED = "api_key.created";
    public static final String API_KEY_REVOKED = "api_key.revoked";
    public static final String API_KEY_USED = "api_key.used";
    public static final String API_KEY_INVALID = "api_key.invalid";
    public static final String ROLE_CREATED = "role.created";
    public static final String ROLE_UPDATED = "role.updated";
    public static final String ROLE_DELETED = "role.deleted";
    public static final String USER_ROLE_ASSIGNED = "user.role.assigned";
    public static final String PERMISSION_DENIED = "permission.denied";

    // Staff & user management
    public static final String USER_CREATED = "user.created";
    public static final String USER_UPDATED = "user.updated";
    public static final String USER_DEACTIVATED = "user.deactivated";
    public static final String USER_DELETED = "user.deleted";
    public static final String USER_ACTIVATED = "user.activated";
    public static final String USER_ANONYMISED = "user.anonymised";
    /**
     * Desktop master pull replaced a differing local staff password with the
     * cloud copy (the cloud owns passwords — WP-12).
     */
    public static final String STAFF_PASSWORD_OVERRIDDEN = "staff.password_overridden";
    /**
     * Desktop master pull kept a till-set staff PIN and did not apply a
     * differing cloud copy (the till owns PINs — WP-12).
     */
    public static final String STAFF_PIN_KEPT_LOCAL = "staff.pin_kept_local";

    // Sales & payments
    public static final String SALE_COMPLETED = "sale.completed";
    public static final String SALE_VOIDED = "sale.voided";
    public static final String REFUND_ISSUED = "refund.issued";
    public static final String PAYMENT_TENDERED = "payment.tendered";
    public static final String PAYMENT_ADJUSTED = "payment.adjusted";
    public static final String PAYMENT_GATEWAY_WEBHOOK_RECEIVED = "payment.gateway.webhook.received";
    public static final String STK_PUSH_INITIATED = "stk_push.initiated";
    public static final String STK_PUSH_COMPLETED = "stk_push.completed";
    public static final String STK_PUSH_FAILED = "stk_push.failed";

    // Cash drawer & shifts
    public static final String SHIFT_OPENED = "shift.opened";
    public static final String SHIFT_SUSPENDED = "shift.suspended";
    public static final String SHIFT_RESUMED = "shift.resumed";
    public static final String SHIFT_CLOSED = "shift.closed";
    /** Owner/admin corrected opening float on an open shift. */
    public static final String SHIFT_OPENING_UPDATED = "shift.opening_updated";
    /** The opener moved their open shift to another till device. */
    public static final String SHIFT_TRANSFERRED = "shift.transferred";
    /** A cashier handed their till to another, confirmed by the incoming cashier's PIN. */
    public static final String SHIFT_HANDED_OVER = "shift.handed_over";
    public static final String CASH_PAID_IN = "cash.paid_in";
    public static final String CASH_PAID_OUT = "cash.paid_out";
    public static final String CASH_DROP = "cash.drop";
    public static final String CASH_SALE_ADDED = "cash.sale_added";
    /** The drawer opened: a till pulse, or a key the printer switch reported. */
    public static final String CASH_DRAWER_OPENED = "cash.drawer_opened";
    public static final String CASH_REFUND_REMOVED = "cash.refund_removed";
    public static final String CASH_VOID_REMOVED = "cash.void_removed";
    public static final String CASH_PAYMENT_ADJUSTED = "cash.payment_adjusted";
    public static final String VARIANCE_APPROVED = "variance.approved";
    public static final String DRAWOUT_INITIATED = "drawout.initiated";
    public static final String DRAWOUT_APPROVED = "drawout.approved";
    public static final String DRAWOUT_REJECTED = "drawout.rejected";
    public static final String DRAWOUT_VOIDED = "drawout.voided";
    public static final String DRAWOUT_EXPIRED = "drawout.expired";

    // Inventory & stock
    public static final String STOCK_RECEIVED = "stock.received";
    public static final String STOCK_ADJUSTED = "stock.adjusted";
    public static final String STOCK_TRANSFERRED_OUT = "stock.transferred_out";
    public static final String STOCK_TRANSFERRED_IN = "stock.transferred_in";
    public static final String STOCK_TRANSFER_CANCELLED = "stock.transfer_cancelled";
    public static final String STOCK_WASTED = "stock.wasted";
    public static final String BATCH_CLEARED = "batch.cleared";
    public static final String STOCK_TAKE_OPENED = "stock_take.opened";
    public static final String STOCK_TAKE_CLOSED = "stock_take.closed";
    public static final String STOCK_COUNT_SUBMITTED = "stock_count.submitted";
    public static final String STOCK_COUNT_EDITED = "stock_count.edited";

    // Orders & fulfillment
    public static final String ORDER_CREATED = "order.created";
    public static final String ORDER_PAID = "order.paid";
    public static final String ORDER_PAYMENT_FAILED = "order.payment_failed";
    public static final String ORDER_CONFIRMED = "order.confirmed";
    public static final String ORDER_DISPATCHED = "order.dispatched";
    public static final String ORDER_COMPLETED = "order.completed";
    public static final String ORDER_CANCELLED = "order.cancelled";
    public static final String ORDER_RETURNED = "order.returned";
    public static final String POS_DRAFT_CREATED = "pos_draft.created";
    public static final String POS_DRAFT_UPDATED = "pos_draft.updated";
    public static final String POS_DRAFT_CANCELLED = "pos_draft.cancelled";
    public static final String POS_DRAFT_COMPLETED = "pos_draft.completed";
    /** Cashier cleared an unpaid cart at the till (lines + value in metadata). */
    public static final String POS_SALE_CLEARED = "pos_sale.cleared";
    /** Cashier used "Clear all" to void every open till tab at once; one row per cart. */
    public static final String POS_SALES_CLEARED_ALL = "pos_sales.cleared_all";

    // Customers & loyalty
    public static final String CUSTOMER_CREATED = "customer.created";
    public static final String CUSTOMER_UPDATED = "customer.updated";
    public static final String CUSTOMER_CREDIT_LIMIT_CHANGED = "customer.credit_limit_changed";
    public static final String CUSTOMER_CREDIT_SUSPENDED = "customer.credit_suspended";
    public static final String CUSTOMER_DELETED = "customer.deleted";
    public static final String CUSTOMER_MERGED = "customer.merged";
    public static final String CUSTOMER_CREDIT_TRANSACTION = "customer.credit_transaction";
    public static final String CUSTOMER_WALLET_TRANSACTION = "customer.wallet_transaction";
    public static final String CUSTOMER_LOYALTY_TRANSACTION = "customer.loyalty_transaction";

    // Products & pricing
    public static final String ITEM_CREATED = "item.created";
    public static final String ITEM_UPDATED = "item.updated";
    public static final String ITEM_DELETED = "item.deleted";
    public static final String GLOBAL_PRODUCT_PROMOTED = "global_product.promoted";
    public static final String GLOBAL_PRODUCT_IMPORTED = "global_product.imported";
    public static final String GLOBAL_PRODUCT_PUBLISHED = "global_product.published";
    public static final String GLOBAL_PRODUCT_IMAGE_UPLOADED = "global_product.image_uploaded";
    /**
     * Intentional non-POS barcode scan (catalog, stock-take, missing-barcodes).
     * Not emitted for every cashier POS lookup.
     */
    public static final String ITEM_SCANNED = "item.scanned";
    public static final String SELLING_PRICE_CHANGED = "selling_price.changed";
    public static final String BUYING_PRICE_CHANGED = "buying_price.changed";
    public static final String TAX_RATE_CHANGED = "tax_rate.changed";
    /** Admin correction of an item's unit cost (rewrites active batch costs + reference cost). */
    public static final String ITEM_COST_ADJUSTED = "item.cost.adjusted";
    public static final String DISCOUNT_CREATED = "discount.created";
    public static final String DISCOUNT_PUBLISHED = "discount.published";
    public static final String DISCOUNT_UPDATED = "discount.updated";
    public static final String DISCOUNT_PAUSED = "discount.paused";
    public static final String DISCOUNT_RESUMED = "discount.resumed";
    public static final String DISCOUNT_EXPIRED = "discount.expired";
    public static final String DISCOUNT_DELETED = "discount.deleted";
    public static final String DISCOUNT_DUPLICATED = "discount.duplicated";

    // Suppliers
    public static final String SUPPLIER_CREATED = "supplier.created";
    public static final String SUPPLIER_UPDATED = "supplier.updated";
    public static final String SUPPLIER_DELETED = "supplier.deleted";
    public static final String SUPPLIER_CONTACT_ADDED = "supplier.contact_added";
    public static final String SUPPLIER_CONTACT_UPDATED = "supplier.contact_updated";
    public static final String SUPPLIER_CONTACT_DELETED = "supplier.contact_deleted";
    public static final String SUPPLIER_CLAIMED_ACCOUNT = "supplier.claimed_account";
    public static final String SUPPLIER_PORTAL_INVITE_CREATED = "supplier.portal_invite_created";
    public static final String SUPPLIER_PORTAL_USER_SUSPENDED = "supplier.portal_user_suspended";
    public static final String SUPPLIER_PORTAL_USER_UNSUSPENDED = "supplier.portal_user_unsuspended";
    public static final String SUPPLIER_PORTAL_PASSWORD_RESET = "supplier.portal_password_reset";
    public static final String SUPPLIER_PORTAL_FORCE_LOGOUT = "supplier.portal_force_logout";
    public static final String SUPPLIER_PORTAL_USER_UNLOCKED = "supplier.portal_user_unlocked";
    public static final String SUPPLIER_PORTAL_PAYMENT_DETAILS_UPDATED = "supplier.portal_payment_details_updated";
    public static final String SUPPLIER_MARKETPLACE_SUSPENDED = "supplier.marketplace_suspended";

    // System & integrations
    public static final String SCHEDULER_STARTED = "scheduler.started";
    public static final String SCHEDULER_COMPLETED = "scheduler.completed";
    public static final String SCHEDULER_FAILED = "scheduler.failed";
    public static final String WEBHOOK_DELIVERED = "webhook.delivered";
    public static final String WEBHOOK_FAILED = "webhook.failed";
    public static final String IMPORT_JOB_COMPLETED = "import_job.completed";
    public static final String IMPORT_JOB_FAILED = "import_job.failed";
    public static final String BACKUP_COMPLETED = "backup.completed";
    public static final String BACKUP_FAILED = "backup.failed";
    public static final String SYSTEM_EXCEPTION = "system.exception";

    // Meta Conversions API
    public static final String META_CAPI_DELIVERY_SENT = "meta_capi.delivery.sent";
    public static final String META_CAPI_DELIVERY_FAILED = "meta_capi.delivery.failed";
    public static final String META_CAPI_DELIVERY_SKIPPED = "meta_capi.delivery.skipped";

    // Onboarding / regional catalog funnel
    public static final String ONBOARDING_COUNTRY_SELECTED = "onboarding.country_selected";
    public static final String ONBOARDING_VERTICAL_SELECTED = "onboarding.vertical_selected";
    public static final String CATALOG_RESOLVED = "catalog.resolved";
    public static final String CATALOG_PACK_ADOPTED = "catalog.pack_adopted";
    public static final String BUSINESS_REGION_CHANGED = "business.region_changed";
    /** A shop switched its primary free address (name.kiosk.ke); old/new carry the hostnames. */
    public static final String BUSINESS_ADDRESS_CHANGED = "business.address_changed";
    /**
     * Owner/admin flipped a cashier capability flag (allow clear sale, price
     * edit, drawout, ...). One row per changed flag; old/new carry the boolean.
     */
    public static final String SETTINGS_CASHIER_CAPABILITY_CHANGED = "settings.cashier_capability_changed";

    public static final String PLATFORM_EMAIL_CAMPAIGN_SENT = "platform.email_campaign.sent";

    // Custom domain + theme offer
    public static final String DOMAIN_OFFER_CAMPAIGN_STARTED = "domain_offer.campaign_started";
    public static final String DOMAIN_OFFER_PAID = "domain_offer.paid";
    public static final String DOMAIN_OFFER_DELIVERED = "domain_offer.delivered";
    public static final String DOMAIN_OFFER_CANCELLED = "domain_offer.cancelled";
    public static final String DOMAIN_OFFER_REFUNDED = "domain_offer.refunded";


    // SMS credits & quotas
    public static final String SMS_CREDITS_PURCHASED = "sms_credits.purchased";
    public static final String SMS_CREDITS_GRANTED = "sms_credits.granted";
    public static final String SMS_CREDITS_CYCLE_RESET = "sms_credits.cycle_reset";

    // Subscription billing
    public static final String SUBSCRIPTION_ENTERED_GRACE = "subscription.entered_grace";
    public static final String SUBSCRIPTION_SUSPENDED = "subscription.suspended";
    public static final String SUBSCRIPTION_RENEWED = "subscription.renewed";
    public static final String SUBSCRIPTION_EXTENDED = "subscription.extended";
    public static final String SUBSCRIPTION_GRACE_EXTENDED = "subscription.grace_extended";
    public static final String SUBSCRIPTION_PLAN_ASSIGNED = "subscription.plan_assigned";
    public static final String SUBSCRIPTION_OVERRIDDEN = "subscription.overridden";
    public static final String SUBSCRIPTION_CAMPAIGN_SENT = "subscription.campaign_sent";
    public static final String SUBSCRIPTION_PRE_EXPIRY_SENT = "subscription.pre_expiry_sent";

    // Finance / expenses
    public static final String EXPENSE_CREATED = "expense.created";
    public static final String EXPENSE_APPROVED = "expense.approved";
    public static final String EXPENSE_REJECTED = "expense.rejected";
    public static final String EXPENSE_UPDATED = "expense.updated";
    public static final String EXPENSE_DELETED = "expense.deleted";
    public static final String EXPENSE_SCHEDULE_CREATED = "expense_schedule.created";
    public static final String EXPENSE_SCHEDULE_UPDATED = "expense_schedule.updated";
    public static final String EXPENSE_SCHEDULE_DEACTIVATED = "expense_schedule.deactivated";
    public static final String EXPENSE_OCCURRENCE_POSTED = "expense_occurrence.posted";
    public static final String EXPENSE_OCCURRENCE_SKIPPED = "expense_occurrence.skipped";
    public static final String EXPENSE_SCHEDULES_PROCESSED = "expense_schedules.processed";
    public static final String EXPENSE_DISBURSEMENT_INITIATED = "expense_disbursement.initiated";
    public static final String EXPENSE_DISBURSEMENT_CONFIRMED = "expense_disbursement.confirmed";
    public static final String EXPENSE_DISBURSEMENT_FAILED = "expense_disbursement.failed";
    public static final String EXPENSE_DISBURSEMENT_CANCELLED = "expense_disbursement.cancelled";

    // ── Pharmacy (ADR 0033) ─────────────────────────────────────────────
    public static final String CLINIC_VISIT_OPENED = "clinic.visit_opened";
    public static final String CLINIC_VISIT_VIEWED = "clinic.visit_viewed";
    public static final String CLINIC_PRESCRIPTION_SAVED = "clinic.prescription_saved";
    public static final String CLINIC_PRESCRIPTION_VIEWED = "clinic.prescription_viewed";
    public static final String CLINIC_PRESCRIPTION_PREPARED = "clinic.prescription_prepared";
    public static final String CLINIC_SETTINGS_UPDATED = "clinic.settings_updated";
    public static final String PHARMACY_MEDICINE_MARKED = "pharmacy.medicine_marked";
    public static final String PHARMACY_MEDICINE_UNMARKED = "pharmacy.medicine_unmarked";
    public static final String PHARMACY_CLASS_CHANGED = "pharmacy.class_changed";
    public static final String PHARMACY_PROFILE_UPDATED = "pharmacy.profile_updated";
    public static final String PHARMACY_DISPENSED = "pharmacy.dispensed";
    public static final String PHARMACY_RECORD_VIEWED = "pharmacy.record_viewed";
    public static final String PHARMACY_APPROVAL_GRANTED = "pharmacy.approval_granted";
    public static final String PHARMACY_APPROVAL_FAILED = "pharmacy.approval_failed";
    public static final String PHARMACY_RECORD_VERIFIED = "pharmacy.record_verified";
    public static final String PHARMACY_RECORD_CORRECTED = "pharmacy.record_corrected";
    public static final String PHARMACY_CLAIM_SAVED = "pharmacy.claim_saved";
    public static final String PHARMACY_PATIENT_VIEWED = "pharmacy.patient_viewed";
    public static final String PHARMACY_PATIENT_SAVED = "pharmacy.patient_saved";
    public static final String PHARMACY_REGISTER_VIEWED = "pharmacy.controlled_register_viewed";
    public static final String PHARMACY_TEMPERATURE_OUT_OF_RANGE = "pharmacy.temperature_out_of_range";
    public static final String PHARMACY_ADVERSE_EVENT_RECORDED = "pharmacy.adverse_event_recorded";
    public static final String INVENTORY_BATCH_QUARANTINED = "inventory.batch_quarantined";
    public static final String INVENTORY_BATCH_RELEASED = "inventory.batch_released";
    public static final String INVENTORY_BATCH_DISPOSED = "inventory.batch_disposed";
    public static final String INVENTORY_BATCH_DETAILS_EDITED = "inventory.batch_details_edited";

    // Transport & fleet (transport scope §3)
    /** Transport settings changed: service day, target model, verification, dispatch blocking, category. */
    public static final String TRANSPORT_SETTINGS_UPDATED = "transport.settings_updated";
    public static final String TRANSPORT_VEHICLE_CREATED = "transport.vehicle_created";
    public static final String TRANSPORT_VEHICLE_UPDATED = "transport.vehicle_updated";
    public static final String TRANSPORT_VEHICLE_STATUS_CHANGED = "transport.vehicle_status_changed";
    public static final String TRANSPORT_VEHICLE_RETIRED = "transport.vehicle_retired";
    public static final String TRANSPORT_VEHICLES_IMPORTED = "transport.vehicles_imported";
    public static final String TRANSPORT_DOCUMENT_ADDED = "transport.document_added";
    public static final String TRANSPORT_DOCUMENT_REPLACED = "transport.document_replaced";
    public static final String TRANSPORT_DOCUMENT_FILE_ATTACHED = "transport.document_file_attached";
    public static final String TRANSPORT_DOCUMENT_VERIFIED = "transport.document_verified";
    public static final String TRANSPORT_ROUTE_CREATED = "transport.route_created";
    public static final String TRANSPORT_ROUTE_UPDATED = "transport.route_updated";
    public static final String TRANSPORT_ROUTE_DEACTIVATED = "transport.route_deactivated";
    public static final String TRANSPORT_STAGE_CREATED = "transport.stage_created";
    public static final String TRANSPORT_STAGE_UPDATED = "transport.stage_updated";
    public static final String TRANSPORT_STAGE_DELETED = "transport.stage_deleted";
    public static final String TRANSPORT_STAGE_REORDERED = "transport.stages_reordered";
    public static final String TRANSPORT_FARE_CREATED = "transport.fare_created";
    public static final String TRANSPORT_FARE_UPDATED = "transport.fare_updated";
    public static final String TRANSPORT_FARE_DELETED = "transport.fare_deleted";
    public static final String TRANSPORT_ROUTES_IMPORTED = "transport.routes_imported";
    public static final String TRANSPORT_TRIP_CREATED = "transport.trip_created";
    public static final String TRANSPORT_TRIP_UPDATED = "transport.trip_updated";
    public static final String TRANSPORT_TRIP_ASSIGNED = "transport.trip_assigned";
    public static final String TRANSPORT_TRIP_DEPARTED = "transport.trip_departed";
    public static final String TRANSPORT_TRIP_COMPLETED = "transport.trip_completed";
    public static final String TRANSPORT_TRIP_ABORTED = "transport.trip_aborted";
}
