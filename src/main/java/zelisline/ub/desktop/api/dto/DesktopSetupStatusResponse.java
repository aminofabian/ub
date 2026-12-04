package zelisline.ub.desktop.api.dto;

/**
 * Shape consumed by the frontend's root router to decide between {@code /setup}
 * (first-run wizard) and {@code /login}.
 *
 * @param setupRequired {@code true} when no {@code Business} row exists for the
 *     configured {@code app.desktop.business-id} — the UI must route to the
 *     wizard.
 * @param businessId the configured desktop business ID.
 * @param shopName local business display name when setup is complete.
 * @param shopHost storefront host when known: the shop's custom domain when it
 *     has one (e.g. {@code mamashop.co.ke}), otherwise {@code <slug>.kiosk.ke}.
 * @param cloudOrigin online API origin from {@code cloud-sync.json} when connected.
 * @param customDomain the shop's custom domain, or null when its primary host is
 *     a {@code kiosk.ke} subdomain. The desktop shell names the LAN till after it
 *     ({@code mamashop.local}), falling back to {@code kiosk.local}.
 */
public record DesktopSetupStatusResponse(
        boolean setupRequired,
        String businessId,
        String shopName,
        String shopHost,
        String cloudOrigin,
        String customDomain
) {
}
