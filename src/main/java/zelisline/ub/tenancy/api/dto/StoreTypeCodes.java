package zelisline.ub.tenancy.api.dto;

import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Canonical onboarding / profile shop-format identifiers.
 */
public final class StoreTypeCodes {

    public static final String PATTERN =
            "butchery|mini-mart|full-grocery|fresh-market|mixed-shop|cosmetics|wines-spirits|pharmacy|other"
                    + "|barbershop|salon|spa|nail-studio|beauty-parlour"
                    + "|restaurant|cafe|fast-food|bar"
                    + "|lodging"
                    + "|clinic"
                    + "|transport";

    /** Every valid code, derived from {@link #PATTERN} so the two never drift. */
    public static final List<String> ALL = List.of(PATTERN.split("\\|"));

    /**
     * A wholesale supplier's shop (ADR 0038). Assigned by the platform when a supplier opens its
     * shop from the supplier portal; it is not in {@link #PATTERN} or {@link #ALL}, so onboarding
     * and the formats picker never offer it and a request cannot ask for it. As with every other
     * format, branch on {@link #isSupplierBusiness}, never on the code by name.
     */
    public static final Set<String> SUPPLIER_TYPES = Set.of("supplier");

    /** Formats only the platform sets or clears. A shop keeps them through any change it makes itself. */
    public static final Set<String> SYSTEM_TYPES = SUPPLIER_TYPES;

    private static final Set<String> ALL_SET = java.util.stream.Stream
            .concat(ALL.stream(), SYSTEM_TYPES.stream())
            .collect(java.util.stream.Collectors.toUnmodifiableSet());

    /** True when one of the business's formats is a supplier's wholesale shop. */
    public static boolean isSupplierBusiness(Collection<String> storeTypes) {
        if (storeTypes == null) {
            return false;
        }
        for (String raw : storeTypes) {
            if (raw != null && SUPPLIER_TYPES.contains(raw.trim().toLowerCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    /** True when {@code code} is a known store-format code (case-insensitive, trimmed). */
    public static boolean isValidCode(String code) {
        if (code == null) {
            return false;
        }
        return ALL_SET.contains(code.trim().toLowerCase(Locale.ROOT));
    }

    /**
     * Shop formats that take orders and prepare food or drink (ADR 0020). As with service formats,
     * a type only picks defaults and wording; no backend behaviour may branch on an individual one.
     */
    public static final Set<String> FOOD_TYPES = Set.of("restaurant", "cafe", "fast-food", "bar");

    /** True when any of the business's shop formats is a food format. */
    public static boolean isFoodBusiness(Collection<String> storeTypes) {
        if (storeTypes == null) {
            return false;
        }
        for (String raw : storeTypes) {
            if (raw != null && FOOD_TYPES.contains(raw.trim().toLowerCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    /**
     * Shop formats that sell services (ADR 0014). A store type only picks defaults and wording;
     * no backend behaviour may branch on an individual type — use {@link #isServiceBusiness}.
     */
    public static final Set<String> SERVICE_TYPES =
            Set.of("barbershop", "salon", "spa", "nail-studio", "beauty-parlour");

    /** True when any of the business's shop formats is a service format. */
    public static boolean isServiceBusiness(Collection<String> storeTypes) {
        if (storeTypes == null) {
            return false;
        }
        for (String raw : storeTypes) {
            if (raw != null && SERVICE_TYPES.contains(raw.trim().toLowerCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    /** Food formats where customers sit and pay after eating; a café or fast-food counter takes payment first. */
    public static final Set<String> TABLE_SERVICE_TYPES = Set.of("restaurant", "bar");

    /**
     * Shop formats that let rooms for the night (ADR 0028): a guest house, or a bar with rooms above
     * it. An add-on capability, not an exclusive format — a tenant is usually a bar <em>and</em>
     * lodging. A store type only picks defaults and wording; branch on {@link #isLodgingBusiness}.
     */
    public static final Set<String> LODGING_TYPES = Set.of("lodging");

    /** True when any of the business's shop formats lets rooms. */
    public static boolean isLodgingBusiness(Collection<String> storeTypes) {
        if (storeTypes == null) {
            return false;
        }
        for (String raw : storeTypes) {
            if (raw != null && LODGING_TYPES.contains(raw.trim().toLowerCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    /** True when the business has shop formats and every one of them is a food format. */
    public static boolean isFoodOnlyBusiness(Collection<String> storeTypes) {
        if (storeTypes == null || storeTypes.isEmpty()) {
            return false;
        }
        boolean any = false;
        for (String raw : storeTypes) {
            if (raw == null || raw.isBlank()) {
                continue;
            }
            if (!FOOD_TYPES.contains(raw.trim().toLowerCase(Locale.ROOT))) {
                return false;
            }
            any = true;
        }
        return any;
    }

    /** True for a food-only business with at least one format that seats people at tables. */
    public static boolean isTableServiceBusiness(Collection<String> storeTypes) {
        if (!isFoodOnlyBusiness(storeTypes)) {
            return false;
        }
        for (String raw : storeTypes) {
            if (raw != null && TABLE_SERVICE_TYPES.contains(raw.trim().toLowerCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    /** True when the business has shop formats and every one of them is a service format: it sells no goods. */
    public static boolean isServiceOnlyBusiness(Collection<String> storeTypes) {
        if (storeTypes == null || storeTypes.isEmpty()) {
            return false;
        }
        boolean any = false;
        for (String raw : storeTypes) {
            if (raw == null || raw.isBlank()) {
                continue;
            }
            if (!SERVICE_TYPES.contains(raw.trim().toLowerCase(Locale.ROOT))) {
                return false;
            }
            any = true;
        }
        return any;
    }

    /**
     * Shop formats that run vehicles, routes and trips rather than shelves (transport scope §3.1).
     * One code for every category — a matatu, a tuk-tuk, a coach, a school run — because the
     * category is data on the business and the vehicle, never a behavioural branch. As with the
     * other sets, branch on {@link #isTransportBusiness}, never on the code by name.
     */
    public static final Set<String> TRANSPORT_TYPES = Set.of("transport");

    /** True when any of the business's formats is a transport format. */
    public static boolean isTransportBusiness(Collection<String> storeTypes) {
        if (storeTypes == null) {
            return false;
        }
        for (String raw : storeTypes) {
            if (raw != null && TRANSPORT_TYPES.contains(raw.trim().toLowerCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    /** True when the business has formats and every one of them is a transport format. */
    public static boolean isTransportOnlyBusiness(Collection<String> storeTypes) {
        if (storeTypes == null || storeTypes.isEmpty()) {
            return false;
        }
        boolean any = false;
        for (String raw : storeTypes) {
            if (raw == null || raw.isBlank()) {
                continue;
            }
            if (!TRANSPORT_TYPES.contains(raw.trim().toLowerCase(Locale.ROOT))) {
                return false;
            }
            any = true;
        }
        return any;
    }

    /**
     * True for a transport-led tenant: the sidebar and the hub belong to the day's trips, not to
     * shelves (the {@code isFoodLedBusiness} rule in ADR 0031). Formats that are add-ons rather than
     * a different business are set aside first — today transport has none, so this equals
     * {@link #isTransportOnlyBusiness}. A Sacco office that also runs a shop is not transport-led and
     * keeps its product sidebar.
     */
    public static boolean isTransportLedBusiness(Collection<String> storeTypes) {
        return isTransportOnlyBusiness(storeTypes);
    }

    private StoreTypeCodes() {}
}
