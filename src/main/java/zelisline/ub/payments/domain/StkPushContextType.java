package zelisline.ub.payments.domain;

public enum StkPushContextType {
    WEB_ORDER,
    POS_PAYMENT,
    /** Public storefront cart / checkout awaiting Buy Goods (no order yet). */
    STOREFRONT_CART,
    WALLET_INTENT,
    /** Customer tab / AR paydown via public phone portal or staff STK. */
    CREDIT_AR,
    /** Remote grocery / delivery invoice awaiting M-Pesa. */
    GROCERY_INVOICE,
    /** Kenyan TLD purchase — Palmart platform till; settles via DomainPurchaseService.markPaid. */
    DOMAIN_ORDER,
    /** Storefront airtime purchase awaiting the shopper's payment before dispatch. */
    AIRTIME_ORDER,
    /** Merchant funding their own Kiosk Pay wallet (airtime float). */
    KIOSK_PAY_TOPUP,
    /** Tenant buying SMS credit top-ups via platform M-Pesa STK. */
    SMS_CREDIT_PURCHASE,
    /** Subscription renewal via platform M-Pesa STK. */
    SUBSCRIPTION_RENEWAL,
    /** KES 1,000 custom-domain + theme offer (platform M-Pesa Express). */
    DOMAIN_THEME_OFFER,
    /** Onboarding “prove my till/paybill works” KES 1 STK ping. */
    ONBOARDING_RECEIVE_TEST,
    /** Profit Pocket destination test (KES 1 Express to PartyB). */
    PROFIT_POCKET_TEST,
    /** Profit Pocket confirm — Express STK to owner destination PartyB. */
    PROFIT_POCKET,
    /** Customer payment prompt sent from a WhatsApp conversation (M5). */
    WHATSAPP_CHAT,
    /** Online room-booking deposit paid by a public guest via M-Pesa STK (ADR 0031). */
    ROOM_BOOKING_DEPOSIT,
    /** Desktop licence bought through a till's pay link, paid to Kiosk (ADR 0073). */
    DESKTOP_LICENSE_PURCHASE
}
