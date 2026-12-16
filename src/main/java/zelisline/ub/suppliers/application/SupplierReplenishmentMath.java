package zelisline.ub.suppliers.application;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Optional;

/**
 * Pure replenishment math for one supplier product. No Spring or JPA so the
 * edge cases (no reorder level, inbound cover, pack rounding, a minimum order
 * and a typical historical purchase) are unit-testable on their own.
 *
 * <p>All quantities are in stock / base units, like {@code purchase_order_lines.qty_ordered}.
 * The reorder level is the trigger; the order quantity (or twice the reorder
 * level when no order quantity is set) is the level to bring stock back to —
 * the same reading the nightly restock digest already uses.</p>
 */
final class SupplierReplenishmentMath {

    private static final int SCALE = 4;

    private SupplierReplenishmentMath() {
    }

    record Result(BigDecimal targetLevel, BigDecimal suggestedQty, String evidence) {
    }

    static Optional<Result> compute(
            BigDecimal onHand,
            BigDecimal inbound,
            BigDecimal reorderLevel,
            BigDecimal reorderQty,
            BigDecimal typicalQty,
            BigDecimal packSize,
            BigDecimal minOrderQty
    ) {
        if (reorderLevel == null) {
            return Optional.empty();
        }
        BigDecimal stock = qty(onHand);
        BigDecimal ordered = qty(inbound);
        BigDecimal effective = stock.add(ordered);
        BigDecimal threshold = qty(reorderLevel);
        if (effective.compareTo(threshold) > 0) {
            return Optional.empty();
        }

        boolean hasOrderQty = reorderQty != null && reorderQty.signum() > 0;
        BigDecimal target = hasOrderQty
                ? qty(reorderQty)
                : threshold.multiply(BigDecimal.valueOf(2));
        // With no explicit order quantity, a supplier's usual purchase size is
        // a better target than an arbitrary doubling of the trigger level.
        if (!hasOrderQty && typicalQty != null && typicalQty.compareTo(target) > 0) {
            target = qty(typicalQty);
        }

        BigDecimal needed = target.subtract(effective);
        if (needed.signum() <= 0) {
            return Optional.empty();
        }

        BigDecimal pack = packSize == null ? null : qty(packSize);
        if (pack != null && pack.compareTo(BigDecimal.ONE) > 0) {
            BigDecimal packs = needed.divide(pack, 0, RoundingMode.CEILING);
            needed = packs.multiply(pack);
        }
        BigDecimal minimum = minOrderQty == null ? null : qty(minOrderQty);
        if (minimum != null && minimum.compareTo(needed) > 0) {
            needed = minimum;
        }

        BigDecimal suggested = needed.setScale(SCALE, RoundingMode.HALF_UP);
        String evidence = "At or below reorder level "
                + plain(threshold)
                + " · "
                + plain(stock)
                + " on hand + "
                + plain(ordered)
                + " on open orders · target "
                + plain(target)
                + (typicalQty != null && typicalQty.signum() > 0
                        ? " · usual purchase " + plain(typicalQty)
                        : "");
        return Optional.of(new Result(target, suggested, evidence));
    }

    private static BigDecimal qty(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }

    private static String plain(BigDecimal value) {
        return value.stripTrailingZeros().toPlainString();
    }
}
