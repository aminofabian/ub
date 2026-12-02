package zelisline.ub.marketplace.api.dto;

/** The supplier's own shop. {@code opened} false means none yet and the other fields are null. */
public record SupplierShopResponse(
        boolean opened,
        String businessId,
        String slug,
        String name,
        /** Full host of the shop, e.g. acme.kiosk.ke; null where no platform domain is configured. */
        String host,
        /**
         * One-time owner claim, only from {@code open} while the shop has no users yet. Send it as
         * {@code ownerClaimToken} on the shop's first {@code /auth/register} (ADR 0069).
         */
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
        String ownerClaimToken
) {
    public SupplierShopResponse(boolean opened, String businessId, String slug, String name, String host) {
        this(opened, businessId, slug, name, host, null);
    }

    public static SupplierShopResponse none() {
        return new SupplierShopResponse(false, null, null, null, null);
    }

    public SupplierShopResponse withOwnerClaimToken(String token) {
        return new SupplierShopResponse(opened, businessId, slug, name, host, token);
    }
}
