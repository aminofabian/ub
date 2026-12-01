package zelisline.ub.storefront.api.dto;

import java.math.BigDecimal;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record PublicCatalogItemCardResponse(
        String id,
        String sku,
        String name,
        String variantName,
        String imageUrl,
        /**
         * Final storefront price after applying any active catalog discounts.
         * This is what shoppers pay.
         */
        BigDecimal price,
        /**
         * Regular storefront price before any active catalog discounts.
         * Non-null only when a discount is active for this item.
         */
        BigDecimal regularPrice,
        /** Amount saved versus regular price (after rounding). */
        BigDecimal savedAmount,
        /** Discount label shown for shoppers (e.g. "Weekend Sale"). */
        String discountName,
        /** On-hand quantity at the storefront catalog branch (active inventory batches). */
        BigDecimal qtyOnHand,
        /** Latest buying price across all suppliers (most recent effectiveFrom). */
        BigDecimal buyingPrice,
        /** {@link zelisline.ub.storefront.application.StorefrontOnlinePurchaseRules#WEB_CART}. */
        String onlinePurchaseMode,
        /** When true, shoppers may order fractional quantities (kg / weight). */
        boolean weighed,
        /** Sale unit label (e.g. kg, each). */
        String unitType,
        /** The parent product's id when this card is itself a variant; omitted otherwise. */
        String variantOfItemId,
        /**
         * On a parent product: its published, in-stock variants, so a shopper can pick one from the card.
         * Omitted when there are none.
         */
        List<PublicCatalogVariantResponse> variants
) {
}
