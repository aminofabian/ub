package zelisline.ub.suppliers.api.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * Supplier replenishment ("Generate Order") request and response shapes.
 */
public final class SupplierReplenishmentDtos {

    private SupplierReplenishmentDtos() {
    }

    public record GenerateSupplierReplenishmentOrderRequest(
            @NotBlank String branchId,
            /**
             * Null keeps the original "Generate Order" behaviour. 7 / 30 keep only
             * products sold or bought in that many days; 0 explicitly refreshes with
             * no activity window while preserving the reviewer's edits.
             */
            Integer activityWindowDays
    ) {
    }

    public record AddSupplierReplenishmentOrderLineRequest(
            @NotBlank String itemId,
            @NotNull @DecimalMin("0.0001") BigDecimal qtyOrdered,
            @NotNull @DecimalMin("0") BigDecimal unitEstimatedCost
    ) {
    }

    public record UpdateSupplierReplenishmentOrderLineRequest(
            @DecimalMin("0.0001") BigDecimal qtyOrdered,
            @DecimalMin("0") BigDecimal unitEstimatedCost
    ) {
    }

    public record RecordSupplierOrderActivityRequest(
            @NotBlank @Size(max = 24) String event,
            @Size(max = 500) String detail
    ) {
    }

    /** One till (an order prints to exactly one cashier till). */
    public record PrintSupplierReplenishmentOrderRequest(
            @NotEmpty List<String> targetUserIds
    ) {
    }

    /**
     * One line of a generated draft. The stock figures are a read-time snapshot
     * (they move) and are there to let the reviewer judge the suggestion.
     */
    public record SupplierReplenishmentLineResponse(
            String id,
            String itemId,
            String itemName,
            String sku,
            String barcode,
            String unit,
            BigDecimal qtyOrdered,
            BigDecimal qtyReceived,
            BigDecimal unitEstimatedCost,
            BigDecimal lineTotal,
            BigDecimal stockOnHand,
            BigDecimal reorderLevel,
            /** True when reorderLevel was estimated as half the usual purchase (no configured level). */
            boolean estimatedReorderLevel,
            BigDecimal inboundQty,
            BigDecimal historicalAvgQty,
            int purchaseCount,
            /** Last completed, non-voided sale of this product at this branch. */
            Instant lastSoldAt,
            /** Last purchase receipt of this product at this branch. */
            Instant lastBoughtAt,
            String evidence
    ) {
    }

    public record SupplierReplenishmentOrderResponse(
            String id,
            String poNumber,
            String supplierId,
            String supplierName,
            String branchId,
            String branchName,
            String status,
            String source,
            String notes,
            LocalDate expectedDate,
            Instant createdAt,
            boolean editable,
            BigDecimal total,
            int lineCount,
            List<SupplierReplenishmentLineResponse> lines
    ) {
    }

    public record SupplierReplenishmentSkipped(
            String itemId,
            String itemName,
            String reason
    ) {
    }

    public record SupplierReplenishmentGenerateResponse(
            /** Null when there is nothing to order right now. */
            SupplierReplenishmentOrderResponse order,
            boolean reusedExistingDraft,
            String message,
            int consideredCount,
            int lowStockCount,
            List<SupplierReplenishmentSkipped> skipped,
            /** The window used for this check: 7 or 30; 0 for an explicit all-time check. */
            Integer activityWindowDays,
            /** Low-stock products that were ready to order but had no recent movement. */
            int activityFilteredCount
    ) {
    }

    public record SupplierOrderActivityResponse(
            String event,
            Instant createdAt,
            String actorUserId,
            String detail
    ) {
    }

    public record SupplierReplenishmentHistoryRow(
            String id,
            String poNumber,
            String status,
            Instant createdAt,
            BigDecimal total,
            int lineCount,
            List<SupplierOrderActivityResponse> activities
    ) {
    }
}
