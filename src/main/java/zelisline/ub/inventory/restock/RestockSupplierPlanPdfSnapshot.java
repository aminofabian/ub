package zelisline.ub.inventory.restock;

import java.math.BigDecimal;
import java.util.List;

/**
 * The daily restock PDF, shaped for the owner rather than for a shelf audit:
 * one summary of what each supplier is owed, then one itemised sheet per
 * supplier. An unassigned group is kept last and labelled "Needs a supplier".
 */
public record RestockSupplierPlanPdfSnapshot(
        String businessName,
        String branchName,
        String runDateDisplay,
        String currency,
        List<Supplier> suppliers,
        BigDecimal total,
        BigDecimal units,
        int lineCount,
        int missingCostCount
) {
    public record Supplier(
            String name,
            List<RestockDigestPdfLine> lines,
            BigDecimal units,
            BigDecimal subtotal,
            int missingCostCount,
            boolean needsSupplier
    ) {}
}
