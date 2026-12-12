package zelisline.ub.catalog.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

public record CatalogRowTypeCountsResponse(
        @JsonProperty("parents") long parents,
        @JsonProperty("variants") long variants,
        @JsonProperty("standalones") long standalones,
        @JsonProperty("missingBarcode") long missingBarcode,
        @JsonProperty("inactive") long inactive,
        @JsonProperty("missingPrice") long missingPrice,
        @JsonProperty("zeroStock") long zeroStock,
        @JsonProperty("lowStock") long lowStock,
        /**
         * Things the shop can actually sell: packs plus standalone items. A family row only
         * groups its packs, so it is not a product in its own right and is left out.
         */
        @JsonProperty("products") long products,
        /** Shelf price set and below the buying price. Same rule as {@code priceLoss} on the item list. */
        @JsonProperty("priceLoss") long priceLoss
) {
}
