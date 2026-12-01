package zelisline.ub.catalog.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;

import java.math.BigDecimal;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import zelisline.ub.catalog.domain.Item;
import zelisline.ub.catalog.repository.ItemRepository;

/** A buying pack on a SKU that is already a multi-unit pack would expand the stock twice. */
@ExtendWith(MockitoExtension.class)
class PackageVariantMultiUnitPackTest {

    @Mock
    private ItemRepository itemRepository;

    private PackageVariantStockResolver resolver;

    @BeforeEach
    void setUp() {
        resolver = new PackageVariantStockResolver(itemRepository);
        lenient().when(itemRepository.existsPackOnStockedParent(anyString(), anyString())).thenReturn(true);
    }

    @Test
    void trayOfThirtyIsAMultiUnitPackAndRejectsABuyingPack() {
        Item tray = child("Eggs Tray", true, "30", false);

        assertThat(resolver.isMultiUnitPack(tray)).isTrue();
        assertThatThrownBy(() -> resolver.rejectBuyingPackOnPackSku(tray, new BigDecimal("30")))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(e -> assertThat(((ResponseStatusException) e).getStatusCode())
                        .isEqualTo(HttpStatus.BAD_REQUEST))
                .hasMessageContaining("already a pack of 30");
    }

    @Test
    void trayWithoutABuyingPackIsAllowed() {
        Item tray = child("Eggs Tray", true, "30", false);

        assertThatCode(() -> resolver.rejectBuyingPackOnPackSku(tray, null)).doesNotThrowAnyException();
        assertThatCode(() -> resolver.rejectBuyingPackOnPackSku(tray, BigDecimal.ONE)).doesNotThrowAnyException();
    }

    @Test
    void oneUnitSingleMayStillBeBoughtByTheTray() {
        Item single = child("Eggs Single", true, "1", true);

        assertThat(resolver.isMultiUnitPack(single)).isFalse();
        assertThatCode(() -> resolver.rejectBuyingPackOnPackSku(single, new BigDecimal("30")))
                .doesNotThrowAnyException();
    }

    @Test
    void standaloneProductIsNotAPack() {
        Item loose = new Item();
        loose.setId("loose");
        loose.setBusinessId("biz");
        loose.setName("Sugar");
        loose.setStocked(true);

        assertThat(resolver.isMultiUnitPack(loose)).isFalse();
        assertThat(resolver.isMultiUnitPack(null)).isFalse();
    }

    private static Item child(String name, boolean packageVariant, String units, boolean stocked) {
        Item item = new Item();
        item.setId(name.toLowerCase().replace(' ', '-'));
        item.setBusinessId("biz");
        item.setName(name);
        item.setVariantOfItemId("eggs");
        item.setPackageVariant(packageVariant);
        item.setPackagingUnitQty(new BigDecimal(units));
        item.setStocked(stocked);
        return item;
    }
}
