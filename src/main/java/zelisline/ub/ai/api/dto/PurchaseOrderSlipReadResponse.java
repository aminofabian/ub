package zelisline.ub.ai.api.dto;

import java.math.BigDecimal;
import java.util.List;

/**
 * What the vision model saw on a handwritten purchase list. Names stay as
 * written; catalogue matching and price reconciliation happen in the order UI.
 */
public record PurchaseOrderSlipReadResponse(
        List<SlipLine> lines,
        BigDecimal handwrittenTotal,
        String provider,
        String model
) {
    public record SlipLine(
            String rawText,
            String writtenName,
            BigDecimal quantity,
            String unit,
            BigDecimal lineTotal,
            Double confidence,
            String note
    ) {}
}
