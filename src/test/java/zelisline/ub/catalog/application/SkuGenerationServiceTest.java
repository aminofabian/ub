package zelisline.ub.catalog.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import zelisline.ub.catalog.domain.Category;
import zelisline.ub.catalog.repository.CategoryRepository;
import zelisline.ub.catalog.repository.ItemRepository;

class SkuGenerationServiceTest {

    private static final String BUSINESS = "business-1";

    private final CategoryRepository categoryRepository = mock(CategoryRepository.class);
    private final ItemRepository itemRepository = mock(ItemRepository.class);
    private final SkuGenerationService service = new SkuGenerationService(categoryRepository, itemRepository);

    @Test
    void slugToCategoryPrefix_matchesTheExistingCategoryPrefixRules() {
        assertThat(SkuGenerationService.slugToCategoryPrefix("cakes")).isEqualTo("CAKES");
        assertThat(SkuGenerationService.slugToCategoryPrefix("beverages")).isEqualTo("BEVERA");
        assertThat(SkuGenerationService.slugToCategoryPrefix("fresh-milk")).isEqualTo("FRESHM");
        assertThat(SkuGenerationService.slugToCategoryPrefix("ab")).isEqualTo("CATAB");
        assertThat(SkuGenerationService.slugToCategoryPrefix("!!!")).isEqualTo("CAT");
        assertThat(SkuGenerationService.slugToCategoryPrefix("")).isEqualTo("SKU");
        assertThat(SkuGenerationService.slugToCategoryPrefix(null)).isEqualTo("SKU");
    }

    @ParameterizedTest
    @CsvSource({"1, 0001", "42, 0042", "9999, 9999", "10000, 10000", "123456, 123456"})
    void formatSequence_padsToFourDigitsAndGrowsPastThem(long sequence, String expected) {
        assertThat(SkuGenerationService.formatSequence(sequence)).isEqualTo(expected);
    }

    @Test
    void peekWithoutAnyExistingSkuStartsAt0001() {
        when(categoryRepository.findByIdAndBusinessId("cat-1", BUSINESS))
                .thenReturn(Optional.of(category("cakes")));
        when(itemRepository.findSkusByBusinessIdAll(BUSINESS)).thenReturn(List.of());

        assertThat(service.peekNextSku(BUSINESS, "cat-1")).isEqualTo("CAKES-0001");
    }

    @Test
    void nextSkuContinuesAfterTheHighestNumberForThatPrefixOnly() {
        when(categoryRepository.findByIdAndBusinessId("cat-1", BUSINESS))
                .thenReturn(Optional.of(category("cakes")));
        when(itemRepository.findSkusByBusinessIdAll(BUSINESS)).thenReturn(List.of(
                "CAKES-0001", "CAKES-0007", "CAKES-0003", "CAKES-0007-OLD", "CAKES-ABCD",
                "SKU-0042", "BEVERA-0009", "cakes-0008"));

        assertThat(service.peekNextSku(BUSINESS, "cat-1")).isEqualTo("CAKES-0008");
    }

    @Test
    void nextSkuGrowsToFiveDigitsAfter9999() {
        when(categoryRepository.findByIdAndBusinessId("cat-1", BUSINESS))
                .thenReturn(Optional.of(category("cakes")));
        when(itemRepository.findSkusByBusinessIdAll(BUSINESS)).thenReturn(List.of("CAKES-9999"));

        assertThat(service.peekNextSku(BUSINESS, "cat-1")).isEqualTo("CAKES-10000");
    }

    @Test
    void differentCategoryPrefixesHaveTheirOwnSeries() {
        when(categoryRepository.findByIdAndBusinessId("cat-cakes", BUSINESS))
                .thenReturn(Optional.of(category("cakes")));
        when(categoryRepository.findByIdAndBusinessId("cat-beverages", BUSINESS))
                .thenReturn(Optional.of(category("beverages")));
        when(itemRepository.findSkusByBusinessIdAll(BUSINESS)).thenReturn(List.of("CAKES-0001", "CAKES-0002"));

        assertThat(service.peekNextSku(BUSINESS, "cat-beverages")).isEqualTo("BEVERA-0001");
    }

    @Test
    void itemsWithoutACategoryUseTheSkuPrefix() {
        when(itemRepository.findSkusByBusinessIdAll(BUSINESS)).thenReturn(List.of());

        assertThat(service.peekNextSku(BUSINESS, null)).isEqualTo("SKU-0001");
        verify(categoryRepository, never()).findByIdAndBusinessId(null, BUSINESS);
    }

    @Test
    void allocateSkipsASkuThatBecameTakenAfterPeeking() {
        when(categoryRepository.findByIdAndBusinessId("cat-1", BUSINESS))
                .thenReturn(Optional.of(category("cakes")));
        when(itemRepository.findSkusByBusinessIdAll(BUSINESS)).thenReturn(List.of("CAKES-0007"));
        when(itemRepository.existsByBusinessIdAndSku(BUSINESS, "CAKES-0008")).thenReturn(true);
        when(itemRepository.existsByBusinessIdAndSku(BUSINESS, "CAKES-0009")).thenReturn(false);

        assertThat(service.allocateSku(BUSINESS, "cat-1")).isEqualTo("CAKES-0009");
    }

    private static Category category(String slug) {
        Category category = new Category();
        category.setSlug(slug);
        return category;
    }
}
