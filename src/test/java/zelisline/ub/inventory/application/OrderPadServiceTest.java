package zelisline.ub.inventory.application;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;

import zelisline.ub.catalog.repository.ItemRepository;
import zelisline.ub.identity.repository.UserRepository;
import zelisline.ub.inventory.domain.OrderPadItem;
import zelisline.ub.inventory.repository.OrderPadItemRepository;
import zelisline.ub.tenancy.application.BranchResolutionService;

class OrderPadServiceTest {

    private final OrderPadItemRepository orderPadItemRepository = mock(OrderPadItemRepository.class);
    private final ItemRepository itemRepository = mock(ItemRepository.class);
    private final UserRepository userRepository = mock(UserRepository.class);
    private final BranchResolutionService branchResolutionService = mock(BranchResolutionService.class);

    private OrderPadService service() {
        return new OrderPadService(
            orderPadItemRepository, itemRepository, userRepository, branchResolutionService);
    }

    @Test
    void deletingAnOrderPadLineLeavesATombstoneForDesktopSync() {
        OrderPadItem row = row();
        when(orderPadItemRepository.findByIdAndBusinessIdAndDeletedAtIsNull("op-1", "biz"))
            .thenReturn(Optional.of(row));

        service().delete("biz", "u1", true, "op-1");

        verify(orderPadItemRepository).save(row);
        verify(orderPadItemRepository, never()).delete(any());
        assertNotNull(row.getDeletedAt());
        assertNull(row.getCloudSyncedAt());
    }

    @Test
    void markingAnOrderPadLineOrderedMarksItDirtyForDesktopSync() {
        OrderPadItem row = row();
        when(orderPadItemRepository.findByIdAndBusinessIdAndDeletedAtIsNull("op-1", "biz"))
            .thenReturn(Optional.of(row));
        when(userRepository.findAllById(any())).thenReturn(List.of());

        service().setOrdered("biz", "u1", "op-1", true);

        verify(orderPadItemRepository).save(row);
        assertTrue(row.isOrdered());
        assertNull(row.getCloudSyncedAt());
    }

    private static OrderPadItem row() {
        OrderPadItem row = new OrderPadItem();
        row.setId("op-1");
        row.setBusinessId("biz");
        row.setBranchId("branch-1");
        row.setItemName("Sugar");
        row.setCreatedBy("u1");
        return row;
    }
}
