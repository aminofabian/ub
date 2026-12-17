package zelisline.ub.inventory.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatusCode;
import org.springframework.web.server.ResponseStatusException;

import zelisline.ub.catalog.domain.Item;
import zelisline.ub.catalog.repository.ItemRepository;
import zelisline.ub.inventory.api.dto.SupplyBatchItemSalesHistory;
import zelisline.ub.inventory.api.dto.SupplyBatchSaleLineResponse;
import zelisline.ub.inventory.api.dto.SupplyBatchSalesHistoryResponse;
import zelisline.ub.inventory.domain.SupplyBatch;
import zelisline.ub.inventory.repository.SupplyBatchExpenseRepository;
import zelisline.ub.inventory.repository.SupplyBatchRepository;
import zelisline.ub.purchasing.domain.InventoryBatch;
import zelisline.ub.purchasing.repository.InventoryBatchRepository;
import zelisline.ub.purchasing.repository.StockMovementRepository;
import zelisline.ub.pricing.application.PricingService;
import zelisline.ub.sales.SalesConstants;
import zelisline.ub.sales.domain.Sale;
import zelisline.ub.sales.domain.SaleItem;
import zelisline.ub.sales.repository.SaleItemRepository;
import zelisline.ub.sales.repository.SaleRepository;
import zelisline.ub.suppliers.repository.SupplierRepository;

@ExtendWith(MockitoExtension.class)
class SupplyBatchItemSalesHistoryTest {

    @Mock private SupplyBatchRepository supplyBatchRepository;
    @Mock private InventoryBatchRepository inventoryBatchRepository;
    @Mock private StockMovementRepository stockMovementRepository;
    @Mock private ItemRepository itemRepository;
    @Mock private SupplierRepository supplierRepository;
    @Mock private SaleItemRepository saleItemRepository;
    @Mock private SaleRepository saleRepository;
    @Mock private PricingService pricingService;
    @Mock private SupplyBatchExpenseRepository supplyBatchExpenseRepository;

    @InjectMocks
    private SupplyBatchReportService service;

    @Test
    void itemSalesHistoryLeavesOutVoidedAndOtherTenantSales() {
        String businessId = "business-1";
        SupplyBatch batch = new SupplyBatch();
        batch.setId("batch-1");
        batch.setBusinessId(businessId);
        batch.setBranchId("branch-1");
        batch.setBatchNumber("SB-700");
        when(supplyBatchRepository.findByIdAndBusinessId("batch-1", businessId))
                .thenReturn(Optional.of(batch));

        InventoryBatch line = new InventoryBatch();
        line.setId("inventory-1");
        line.setBusinessId(businessId);
        line.setItemId("item-1");
        line.setBatchNumber("IB-1");
        line.setInitialQuantity(new BigDecimal("100"));
        line.setQuantityRemaining(new BigDecimal("60"));
        line.setUnitCost(new BigDecimal("10"));
        line.setStatus("active");
        when(inventoryBatchRepository.findBySupplyBatchId("batch-1"))
                .thenReturn(List.of(line));

        Item parent = new Item();
        parent.setId("parent-1");
        parent.setBusinessId(businessId);
        parent.setName("Fresh milk");
        parent.setSku("MILK-PARENT");
        when(itemRepository.findByIdAndBusinessIdAndDeletedAtIsNull("parent-1", businessId))
                .thenReturn(Optional.of(parent));

        Item item = new Item();
        item.setId("item-1");
        item.setBusinessId(businessId);
        item.setName("Fresh milk 500ml");
        item.setSku("MILK-1");
        item.setVariantOfItemId("parent-1");
        item.setVariantName("500ml");
        when(itemRepository.findByIdAndBusinessIdAndDeletedAtIsNull("item-1", businessId))
                .thenReturn(Optional.of(item));
        when(stockMovementRepository.findByBatchIdAndMovementType(eq("inventory-1"), anyString()))
                .thenReturn(List.of());
        when(pricingService.getCurrentOpenSellingPricesForItems(
                businessId, "branch-1", List.of("item-1")))
                .thenReturn(Map.of("item-1", new BigDecimal("150")));

        SaleItem earlyValid = saleItem("si-1", "sale-1", "inventory-1", "7", "70", 1);
        SaleItem lateValid = saleItem("si-2", "sale-2", "inventory-1", "5", "50", 2);
        SaleItem voided = saleItem("si-3", "sale-void", "inventory-1", "20", "200", 3);
        SaleItem otherTenant = saleItem("si-4", "sale-other", "inventory-1", "40", "400", 4);
        when(saleItemRepository.findByBatchIdIn(List.of("inventory-1")))
                .thenReturn(List.of(earlyValid, lateValid, voided, otherTenant));
        when(saleItemRepository.findByBatchId("inventory-1"))
                .thenReturn(List.of(earlyValid, lateValid, voided, otherTenant));

        Sale validEarly = sale("sale-1", businessId, 12L, "2026-12-01T10:00:00Z", "completed", null);
        Sale validLate = sale("sale-2", businessId, 13L, "2026-12-01T12:00:00Z", "completed", null);
        Sale voidedSale = sale(
                "sale-void", businessId, 14L, "2026-12-01T11:00:00Z",
                SalesConstants.SALE_STATUS_VOIDED, "2026-12-01T11:30:00Z");
        Sale otherSale = sale("sale-other", "business-2", 15L, "2026-12-01T09:00:00Z", "completed", null);
        when(saleRepository.findAllById(Set.of("sale-1", "sale-2", "sale-void", "sale-other")))
                .thenReturn(List.of(validEarly, validLate, voidedSale, otherSale));

        SupplyBatchSalesHistoryResponse history =
                service.getSupplyBatchSalesHistory(businessId, "batch-1");

        assertThat(history.batchNumber()).isEqualTo("SB-700");
        assertThat(history.items()).hasSize(1);
        SupplyBatchItemSalesHistory itemHistory = history.items().getFirst();
        assertThat(itemHistory.itemName()).isEqualTo("Fresh milk 500ml");
        assertThat(itemHistory.parentName()).isEqualTo("Fresh milk");
        assertThat(itemHistory.variantName()).isEqualTo("500ml");
        assertThat(itemHistory.initialQuantity()).isEqualByComparingTo("100");
        assertThat(itemHistory.quantitySold()).isEqualByComparingTo("12");
        assertThat(itemHistory.quantityRemaining()).isEqualByComparingTo("60");
        assertThat(itemHistory.revenue()).isEqualByComparingTo("120");
        assertThat(itemHistory.costOfGoods()).isEqualByComparingTo("70");
        assertThat(itemHistory.grossProfit()).isEqualByComparingTo("70");
        assertThat(itemHistory.currentSellingPrice()).isEqualByComparingTo("150");
        assertThat(itemHistory.sales()).extracting(SupplyBatchSaleLineResponse::saleId)
                .containsExactly("sale-1", "sale-2");
        assertThat(itemHistory.sales().getFirst().receiptNo()).isEqualTo(12L);
        assertThat(itemHistory.sales().getFirst().soldAt())
                .isEqualTo(Instant.parse("2026-12-01T10:00:00Z"));
    }

    @Test
    void itemSalesHistoryIsHiddenFromAnotherTenant() {
        when(supplyBatchRepository.findByIdAndBusinessId("batch-1", "business-other"))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getSupplyBatchSalesHistory("business-other", "batch-1"))
                .isInstanceOfSatisfying(ResponseStatusException.class, error ->
                        assertThat(error.getStatusCode()).isEqualTo(HttpStatusCode.valueOf(404)));
    }

    private static SaleItem saleItem(
            String id, String saleId, String batchId, String quantity, String lineTotal, int lineIndex
    ) {
        SaleItem item = new SaleItem();
        item.setId(id);
        item.setSaleId(saleId);
        item.setBatchId(batchId);
        item.setItemId("item-1");
        item.setLineIndex(lineIndex);
        item.setQuantity(new BigDecimal(quantity));
        item.setUnitPrice(new BigDecimal("10"));
        item.setLineTotal(new BigDecimal(lineTotal));
        item.setUnitCost(new BigDecimal("5"));
        item.setCostTotal(new BigDecimal("35"));
        item.setProfit(new BigDecimal("35"));
        return item;
    }

    private static Sale sale(
            String id, String businessId, Long receiptNo, String soldAt,
            String status, String voidedAt
    ) {
        Sale sale = new Sale();
        sale.setId(id);
        sale.setBusinessId(businessId);
        sale.setReceiptNo(receiptNo);
        sale.setSoldAt(Instant.parse(soldAt));
        sale.setStatus(status);
        sale.setVoidedAt(voidedAt == null ? null : Instant.parse(voidedAt));
        return sale;
    }
}
