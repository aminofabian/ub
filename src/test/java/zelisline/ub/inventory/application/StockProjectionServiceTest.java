package zelisline.ub.inventory.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import zelisline.ub.catalog.domain.Item;
import zelisline.ub.catalog.repository.ItemRepository;
import zelisline.ub.inventory.InventoryConstants;
import zelisline.ub.purchasing.repository.InventoryBatchRepository;

@ExtendWith(MockitoExtension.class)
class StockProjectionServiceTest {

    @Mock
    private InventoryBatchRepository inventoryBatchRepository;
    @Mock
    private ItemRepository itemRepository;
    @InjectMocks
    private StockProjectionService service;

    @Test
    void rebuildsBusinessWideProjectionAndRepairsDriftedCurrentStock() {
        Item driftedHigh = item("i-1", "99.0000");
        Item driftedToZero = item("i-2", "5.0000");
        Item alreadyCorrect = item("i-3", "0.0000");

        when(itemRepository.findByBusinessIdAndDeletedAtIsNull("biz"))
                .thenReturn(List.of(driftedHigh, driftedToZero, alreadyCorrect));
        when(inventoryBatchRepository.sumQuantityRemainingByItemForBusiness(
                "biz", InventoryConstants.BATCH_STATUS_ACTIVE))
                .thenReturn(List.of(
                        new Object[] {"i-1", new BigDecimal("12.0000")},
                        new Object[] {"i-2", BigDecimal.ZERO}));

        StockProjectionService.Result result = service.reconcileBusiness("biz");

        assertThat(result.itemsChecked()).isEqualTo(3);
        assertThat(result.itemsDrifted()).isEqualTo(2);
        assertThat(result.absoluteDrift()).isEqualByComparingTo("92.0000");
        assertThat(driftedHigh.getCurrentStock()).isEqualByComparingTo("12.0000");
        assertThat(driftedToZero.getCurrentStock()).isEqualByComparingTo("0");
        assertThat(alreadyCorrect.getCurrentStock()).isEqualByComparingTo("0");
        assertThat(driftedHigh.getStockReconciledAt()).isNotNull();
        verify(itemRepository, times(3)).save(any(Item.class));
    }

    @Test
    void reconcileItemUsesBusinessWideBatchSum() {
        Item item = item("i-1", "55.0000");
        when(inventoryBatchRepository.sumQuantityRemainingForItemForBusiness(
                "biz", InventoryConstants.BATCH_STATUS_ACTIVE, "i-1"))
                .thenReturn(new BigDecimal("17.0000"));

        BigDecimal expected = service.reconcileItem(item, "biz");

        assertThat(expected).isEqualByComparingTo("17.0000");
        assertThat(item.getCurrentStock()).isEqualByComparingTo("17.0000");
        assertThat(item.getStockReconciledAt()).isNotNull();
        verify(itemRepository).save(item);
    }

    private static Item item(String id, String currentStock) {
        Item item = new Item();
        item.setId(id);
        item.setBusinessId("biz");
        item.setCurrentStock(new BigDecimal(currentStock));
        return item;
    }
}
