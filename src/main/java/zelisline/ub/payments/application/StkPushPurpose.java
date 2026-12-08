package zelisline.ub.payments.application;

import java.util.List;

/**
 * What one super-admin payment row was for. {@code settlesTo} is {@code kiosk}
 * when the tenant paid Kiosk, {@code shop} when the money was collected for the shop.
 */
public record StkPushPurpose(
        String headline,
        String detail,
        String settlesTo,
        List<String> lines
) {
    public static final String KIOSK = "kiosk";
    public static final String SHOP = "shop";
}
