package zelisline.ub.catalog.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import zelisline.ub.catalog.api.dto.CreateItemRequest;
import zelisline.ub.catalog.domain.Item;
import zelisline.ub.catalog.repository.ItemBarcodeClaimRepository;
import zelisline.ub.catalog.repository.ItemRepository;
import zelisline.ub.catalog.repository.ItemTypeRepository;
import zelisline.ub.tenancy.domain.Business;
import zelisline.ub.tenancy.repository.BusinessRepository;
import zelisline.ub.tenancy.repository.DomainMappingRepository;

/**
 * ADR 0067: two writers of the same barcode in one business are serialised, and barcode lookups survive duplicates
 * that were stored before that.
 */
@SpringBootTest
@ActiveProfiles("test")
@TestPropertySource(properties = "spring.jpa.hibernate.ddl-auto=create-drop")
class ItemBarcodeRaceIT {

    private static final String TENANT_A = "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaab";
    private static final String TENANT_B = "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbc";
    private static final String CODE = "6161100007777";

    @Autowired private ItemCatalogService itemCatalogService;
    @Autowired private ItemRepository itemRepository;
    @Autowired private ItemBarcodeClaimRepository itemBarcodeClaimRepository;
    @Autowired private ItemTypeRepository itemTypeRepository;
    @Autowired private BusinessRepository businessRepository;
    @Autowired private CatalogBootstrapService catalogBootstrapService;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;

    @MockitoBean
    @SuppressWarnings("unused")
    private DomainMappingRepository domainMappingRepository;

    private final ExecutorService pool = Executors.newFixedThreadPool(2);

    private String first;
    private String second;

    @BeforeEach
    void seed() {
        itemBarcodeClaimRepository.deleteAll();
        itemRepository.deleteAll();
        businessRepository.deleteAll();
        insertBusiness(TENANT_A, "race-a");
        insertBusiness(TENANT_B, "race-b");
        catalogBootstrapService.seedDefaultItemTypesIfMissing(TENANT_A);
        catalogBootstrapService.seedDefaultItemTypesIfMissing(TENANT_B);
        first = create(TENANT_A, "RACE-1", null);
        second = create(TENANT_A, "RACE-2", null);
    }

    @AfterEach
    void stopPool() {
        pool.shutdownNow();
    }

    @Test
    void secondTillSavingTheSameCodeWaitsThenGetsConflict() throws Exception {
        CountDownLatch firstHasSaved = new CountDownLatch(1);
        CountDownLatch letFirstCommit = new CountDownLatch(1);
        TransactionTemplate tx = new TransactionTemplate(transactionManager);

        Future<?> tillOne = pool.submit(() -> tx.executeWithoutResult(status -> {
            itemCatalogService.setItemBarcode(TENANT_A, first, CODE, null);
            itemRepository.flush();
            firstHasSaved.countDown();
            await(letFirstCommit);
        }));
        assertThat(firstHasSaved.await(10, TimeUnit.SECONDS)).isTrue();

        Future<?> tillTwo = pool.submit(() -> itemCatalogService.setItemBarcode(TENANT_A, second, CODE, null));
        // Without the claim lock the second save would pass the check against till one's uncommitted row and finish.
        assertThatThrownBy(() -> tillTwo.get(300, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);

        letFirstCommit.countDown();
        tillOne.get(10, TimeUnit.SECONDS);

        assertThatThrownBy(() -> tillTwo.get(10, TimeUnit.SECONDS))
                .isInstanceOf(ExecutionException.class)
                .cause()
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
        assertThat(itemRepository.findAllLiveByBusinessIdAndBarcode(TENANT_A, CODE))
                .extracting(Item::getId)
                .containsExactly(first);
    }

    @Test
    void secondTillGetsTheCodeIfTheFirstRollsBack() throws Exception {
        CountDownLatch firstHasSaved = new CountDownLatch(1);
        CountDownLatch letFirstFinish = new CountDownLatch(1);
        TransactionTemplate tx = new TransactionTemplate(transactionManager);

        Future<?> tillOne = pool.submit(() -> tx.executeWithoutResult(status -> {
            itemCatalogService.setItemBarcode(TENANT_A, first, CODE, null);
            itemRepository.flush();
            firstHasSaved.countDown();
            await(letFirstFinish);
            status.setRollbackOnly();
        }));
        assertThat(firstHasSaved.await(10, TimeUnit.SECONDS)).isTrue();
        Future<?> tillTwo = pool.submit(() -> itemCatalogService.setItemBarcode(TENANT_A, second, CODE, null));
        letFirstFinish.countDown();
        tillOne.get(10, TimeUnit.SECONDS);
        tillTwo.get(10, TimeUnit.SECONDS);

        assertThat(itemRepository.findAllLiveByBusinessIdAndBarcode(TENANT_A, CODE))
                .extracting(Item::getId)
                .containsExactly(second);
    }

    @Test
    void anotherBusinessSavingTheSameCodeIsNotBlocked() throws Exception {
        String itemB = create(TENANT_B, "RACE-B", null);
        CountDownLatch firstHasSaved = new CountDownLatch(1);
        CountDownLatch letFirstCommit = new CountDownLatch(1);
        TransactionTemplate tx = new TransactionTemplate(transactionManager);

        Future<?> tillA = pool.submit(() -> tx.executeWithoutResult(status -> {
            itemCatalogService.setItemBarcode(TENANT_A, first, CODE, null);
            itemRepository.flush();
            firstHasSaved.countDown();
            await(letFirstCommit);
        }));
        assertThat(firstHasSaved.await(10, TimeUnit.SECONDS)).isTrue();
        try {
            pool.submit(() -> itemCatalogService.setItemBarcode(TENANT_B, itemB, CODE, null)).get(5, TimeUnit.SECONDS);
        } finally {
            letFirstCommit.countDown();
        }
        tillA.get(10, TimeUnit.SECONDS);
        assertThat(itemRepository.findAllLiveByBusinessIdAndBarcode(TENANT_B, CODE)).hasSize(1);
    }

    @Test
    void lookupOfADuplicatedBarcodePicksOneLiveItemInsteadOfFailing() {
        String inactiveOldest = storeWithoutCheck("DUP-0", false, Instant.now().minus(3, ChronoUnit.DAYS));
        String activeOlder = storeWithoutCheck("DUP-1", true, Instant.now().minus(2, ChronoUnit.DAYS));
        storeWithoutCheck("DUP-2", true, Instant.now().minus(1, ChronoUnit.DAYS));

        assertThat(itemRepository.findAllLiveByBusinessIdAndBarcode(TENANT_A, CODE)).hasSize(3);
        assertThat(itemRepository.findByBusinessIdAndBarcodeAndDeletedAtIsNull(TENANT_A, CODE))
                .get()
                .extracting(Item::getId)
                .isEqualTo(activeOlder);
        assertThat(inactiveOldest).isNotEqualTo(activeOlder);
        assertThat(itemRepository.findByBusinessIdAndBarcodeAndDeletedAtIsNull(TENANT_B, CODE)).isEmpty();
    }

    @Test
    void savingADuplicatedBarcodeOnAThirdItemIsAConflictNotAServerError() {
        storeWithoutCheck("DUP-1", true, Instant.now().minus(2, ChronoUnit.DAYS));
        storeWithoutCheck("DUP-2", true, Instant.now().minus(1, ChronoUnit.DAYS));

        assertThatThrownBy(() -> itemCatalogService.setItemBarcode(TENANT_A, first, CODE, null))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
        assertThatThrownBy(() -> create(TENANT_A, "RACE-3", CODE))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
    }

    /** A duplicate as legacy data has it: written straight to the table, around the service's check. */
    private String storeWithoutCheck(String sku, boolean active, Instant createdAt) {
        Item item = itemRepository.findById(create(TENANT_A, sku, null)).orElseThrow();
        item.setBarcode(CODE);
        item.setActive(active);
        itemRepository.saveAndFlush(item);
        // created_at is not updatable through the entity.
        jdbcTemplate.update("UPDATE items SET created_at = ? WHERE id = ?", java.sql.Timestamp.from(createdAt), item.getId());
        return item.getId();
    }

    private String create(String tenant, String sku, String barcode) {
        return itemCatalogService.createItem(tenant, minimalItem(sku, barcode, goodsTypeId(tenant)), null).body().id();
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("latch timed out");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static CreateItemRequest minimalItem(String sku, String barcode, String itemTypeId) {
        return new CreateItemRequest(sku, barcode, "Item " + sku, null, itemTypeId,
                null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null);
    }

    private String goodsTypeId(String tenant) {
        List<zelisline.ub.catalog.domain.ItemType> types = itemTypeRepository.findByBusinessIdOrderBySortOrderAsc(tenant);
        return types.stream().filter(t -> "goods".equals(t.getTypeKey())).findFirst().orElseThrow().getId();
    }

    private void insertBusiness(String id, String slug) {
        Business b = new Business();
        b.setId(id);
        b.setName("Test " + slug);
        b.setSlug(slug);
        b.setSettings("{}");
        businessRepository.save(b);
    }
}
