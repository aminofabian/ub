package zelisline.ub.catalog.api.dto;

import jakarta.validation.constraints.Size;

/**
 * Body of {@code PUT /api/v1/items/{id}/barcode}: the till's "fix this barcode" call. A blank or missing
 * {@code barcode} removes it; anything else must be a code that scans (digits, 4 or more).
 */
public record SetItemBarcodeRequest(@Size(max = 64) String barcode) {
}
