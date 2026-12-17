package zelisline.ub.catalog.api.dto;

import java.math.BigDecimal;

import com.fasterxml.jackson.databind.annotation.JsonDeserialize;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record CreateVariantRequest(
        /** When null or blank, the next category SKU is allocated (same rules as parent create). */
        @JsonDeserialize(using = EmptyToNullStringDeserializer.class)
        @Size(max = 191) String sku,
        @NotBlank @Size(max = 255) String variantName,
        @Size(max = 191) String barcode,
        /**
         * Optional display name. When omitted, defaults to {@code variantName} so backend
         * lists and history can tell sibling SKUs apart without a second edit.
         */
        @Size(max = 500) String name,
        @Size(max = 10_000) String description,
        @Size(max = 36) String categoryId,
        @Size(max = 36) String aisleId,
        @Size(max = 16) String unitType,
        Boolean isWeighed,
        Boolean isSellable,
        Boolean isStocked,
        /** When true, sells as a package and deducts stock from the parent using {@code packagingUnitQty}. */
        Boolean packageVariant,
        @Size(max = 255) String packagingUnitName,
        BigDecimal packagingUnitQty,
        Integer bundleQty,
        BigDecimal bundlePrice,
        BigDecimal buyingPrice,
        @Size(max = 255) String bundleName,
        BigDecimal minStockLevel,
        BigDecimal reorderLevel,
        BigDecimal reorderQty,
        @Size(max = 2048) String imageKey,
        @Size(max = 255) String brand,
        @Size(max = 50) String size
) {
}
