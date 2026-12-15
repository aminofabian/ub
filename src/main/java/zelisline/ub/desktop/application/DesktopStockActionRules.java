package zelisline.ub.desktop.application;

import java.util.Set;

import zelisline.ub.inventory.InventoryConstants;

/**
 * Which local stock movements travel to the online shop.
 *
 * <p>Sales, supplies and transfers already have their own sync paths. Only
 * standalone actions the till recorded itself — stock-level adjustments,
 * stock-take results and spoilage/wastage — are sent as item-level movements.
 * Their reference types are the ones written by the local inventory ledger.
 */
public final class DesktopStockActionRules {

    public static final Set<String> PUSHABLE_REFERENCE_TYPES = Set.of(
            InventoryConstants.REF_OPERATION,
            InventoryConstants.REF_STOCK_ADJUSTMENT_REQUEST
    );

    private DesktopStockActionRules() {
    }

    public static boolean canPush(String referenceType) {
        return referenceType != null && PUSHABLE_REFERENCE_TYPES.contains(referenceType);
    }
}
