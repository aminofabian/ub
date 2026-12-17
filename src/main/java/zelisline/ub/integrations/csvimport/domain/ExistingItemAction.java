package zelisline.ub.integrations.csvimport.domain;

import java.util.Locale;

/**
 * What an item CSV import should do when a non-blank SKU already belongs to a live item.
 */
public enum ExistingItemAction {
    /** Report a validation error (the historical behaviour). */
    FAIL,
    /** Update the matched item from the row. Stock is only posted when the item has none. */
    REPLACE,
    /** Leave the matched item alone and skip the row. */
    SKIP,
    /** Create another item, suffixing its SKU until it is unique. */
    NEW_SKU;

    /**
     * Reads the query/form value. Accepts a few everyday aliases so an operator can
     * type "update" or "new" without knowing the canonical enum spelling.
     *
     * @throws IllegalArgumentException when the value is not a known action
     */
    public static ExistingItemAction fromParam(String raw) {
        if (raw == null || raw.isBlank()) {
            return FAIL;
        }
        String value = raw.trim().toLowerCase(Locale.ROOT).replace('-', '_');
        return switch (value) {
            case "fail", "reject", "error" -> FAIL;
            case "replace", "update" -> REPLACE;
            case "skip" -> SKIP;
            case "new_sku", "newsku", "new" -> NEW_SKU;
            default -> throw new IllegalArgumentException(raw);
        };
    }
}
