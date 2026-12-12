package zelisline.ub.catalog.repository;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import jakarta.persistence.LockModeType;
import zelisline.ub.catalog.api.dto.CatalogRowTypeSum;
import zelisline.ub.catalog.domain.Item;

public interface ItemRepository extends JpaRepository<Item, String> {

    Optional<Item> findByIdAndBusinessIdAndDeletedAtIsNull(String id, String businessId);

    List<Item> findByBusinessIdAndDeletedAtIsNull(String businessId);

    boolean existsByBusinessIdAndDeletedAtIsNull(String businessId);

    long countByBusinessIdAndDeletedAtIsNullAndActiveTrue(String businessId);

    long countByBusinessIdAndDeletedAtIsNullAndActiveTrueAndWebPublishedTrue(String businessId);

    long countByBusinessIdAndDeletedAtIsNullAndActiveTrueAndSellableTrue(String businessId);

    long countByBusinessIdAndDeletedAtIsNullAndActiveTrueAndGlobalProductSourceIdIsNotNull(String businessId);

    @Query("""
            SELECT COUNT(i) > 0 FROM Item i
            WHERE i.businessId = :businessId
              AND i.deletedAt IS NULL
              AND i.active = TRUE
              AND i.variantOfItemId IS NOT NULL
            """)
    boolean existsActiveVariantByBusinessId(@Param("businessId") String businessId);

    List<Item> findByGlobalProductSourceIdAndDeletedAtIsNull(String globalProductSourceId);

    /**
     * Any tenant item (including soft-deleted) that still points at a product in this catalog.
     * Soft-deleted rows keep the FK and would block a hard product delete.
     */
    @Query("""
            select count(i) from Item i
             join GlobalProduct gp on gp.id = i.globalProductSourceId
             where gp.catalogId = :catalogId
            """)
    long countReferencingCatalogProducts(@Param("catalogId") String catalogId);

    List<Item> findByBusinessIdAndGlobalProductSourceIdInAndDeletedAtIsNull(
            String businessId,
            Collection<String> globalProductSourceIds
    );

    Optional<Item> findByBusinessIdAndLegacyImportSourceIdAndDeletedAtIsNull(
            String businessId,
            String legacyImportSourceId
    );

    List<Item> findByIdInAndBusinessIdAndDeletedAtIsNull(Collection<String> ids, String businessId);

    @Query("""
            select i from Item i
             where i.businessId = :businessId
               and i.deletedAt is null
               and (:q is null or :q = ''
                    or lower(i.name) like lower(concat('%', :q, '%'))
                    or lower(coalesce(i.brand, '')) like lower(concat('%', :q, '%'))
                    or lower(coalesce(i.barcode, '')) like lower(concat('%', :q, '%'))
                    or lower(i.sku) like lower(concat('%', :q, '%')))
            """)
    Page<Item> searchActiveByBusiness(
            @Param("businessId") String businessId,
            @Param("q") String q,
            Pageable pageable);

    /**
     * Products the kitchen may ask the store for: stocked, active, and matching a name, brand,
     * barcode or SKU. Deliberately a narrower answer than the catalogue list — a cook sees what
     * can be handed out, not prices or margins.
     */
    @Query("""
            select i from Item i
             where i.businessId = :businessId
               and i.deletedAt is null
               and i.stocked = true
               and i.active = true
               and (lower(i.name) like lower(concat('%', :q, '%'))
                    or lower(coalesce(i.brand, '')) like lower(concat('%', :q, '%'))
                    or lower(coalesce(i.barcode, '')) like lower(concat('%', :q, '%'))
                    or lower(i.sku) like lower(concat('%', :q, '%')))
             order by i.name asc
            """)
    List<Item> searchStockedForKitchen(
            @Param("businessId") String businessId,
            @Param("q") String q,
            Pageable pageable);

    boolean existsByBusinessIdAndSkuAndDeletedAtIsNull(String businessId, String sku);

    /** Includes soft-deleted rows — SKU unique key is business-wide regardless of deleted_at. */
    boolean existsByBusinessIdAndSku(String businessId, String sku);

    /** Includes soft-deleted rows (for reclaiming vacated SKUs after delete). */
    Optional<Item> findByBusinessIdAndSku(String businessId, String sku);

    @Query("select i.sku from Item i where i.businessId = :businessId and i.deletedAt is null")
    List<String> findSkusByBusinessIdActive(@Param("businessId") String businessId);

    /** All SKUs for a business (including soft-deleted) for sequence allocation. */
    @Query("select i.sku from Item i where i.businessId = :businessId")
    List<String> findSkusByBusinessIdAll(@Param("businessId") String businessId);

    Optional<Item> findByBusinessIdAndSkuAndDeletedAtIsNull(String businessId, String sku);

    /** Case-insensitive SKU lookup for filename-matched bulk image uploads. */
    Optional<Item> findByBusinessIdAndSkuIgnoreCaseAndDeletedAtIsNull(String businessId, String sku);

    /**
     * Every live item in a business carrying this barcode, best candidate first (active before inactive, then
     * oldest). Normally zero or one row; more than one is legacy data from before barcode writes were serialised
     * (ADR 0067) and must not break lookups.
     */
    @Query("""
            select i from Item i
             where i.businessId = :businessId
               and i.barcode = :barcode
               and i.deletedAt is null
             order by case when i.active = true then 0 else 1 end, i.createdAt asc, i.id asc
            """)
    List<Item> findAllLiveByBusinessIdAndBarcode(
            @Param("businessId") String businessId,
            @Param("barcode") String barcode
    );

    /**
     * Same rows as {@link #findAllLiveByBusinessIdAndBarcode} but read with a share lock, so the answer is the latest
     * committed state rather than the transaction's snapshot. Used by the uniqueness check after the barcode claim
     * is held (ADR 0067).
     */
    @Lock(LockModeType.PESSIMISTIC_READ)
    @Query("""
            select i from Item i
             where i.businessId = :businessId
               and i.barcode = :barcode
               and i.deletedAt is null
            """)
    List<Item> lockLiveByBusinessIdAndBarcode(
            @Param("businessId") String businessId,
            @Param("barcode") String barcode
    );

    /**
     * The live item a barcode resolves to. Tolerates duplicates that already exist: picks the first of
     * {@link #findAllLiveByBusinessIdAndBarcode} deterministically and logs, instead of failing with
     * {@code IncorrectResultSizeDataAccessException}.
     */
    default Optional<Item> findByBusinessIdAndBarcodeAndDeletedAtIsNull(String businessId, String barcode) {
        List<Item> matches = findAllLiveByBusinessIdAndBarcode(businessId, barcode);
        if (matches.size() > 1) {
            DuplicateBarcodeLog.LOG.warn(
                    "Barcode shared by {} live items in business {}; resolving to item {}",
                    matches.size(), businessId, matches.get(0).getId());
        }
        return matches.isEmpty() ? Optional.empty() : Optional.of(matches.get(0));
    }

    /** Holder so the interface does not expose a logger constant. */
    final class DuplicateBarcodeLog {
        private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(ItemRepository.class);

        private DuplicateBarcodeLog() {
        }
    }

    /** Id, name and barcode of one live catalogue row; enough to spot a duplicate without loading the item. */
    interface ItemIdentityRow {

        String getId();

        String getName();

        String getBarcode();
    }

    /** A shop's whole live catalogue as identity rows (used to match a supplier's shelf against it). */
    @Query("select i.id as id, i.name as name, i.barcode as barcode from Item i "
            + "where i.businessId = :businessId and i.deletedAt is null")
    List<ItemIdentityRow> findIdentitiesByBusinessId(@Param("businessId") String businessId);

    Optional<Item> findByBusinessIdAndPluCodeAndDeletedAtIsNull(String businessId, String pluCode);

    /** First published item matching scale PLU across all businesses. */
    @Query("""
            select i from Item i
             where i.pluCode = :pluCode
               and i.deletedAt is null
               and i.active = true
               and i.webPublished = true
             order by i.name asc
             limit 1
            """)
    Optional<Item> findFirstPublishedByPluCode(@Param("pluCode") String pluCode);

    /**
     * Published items whose name or variant name contains the query, across all businesses.
     * <p>
     * Compact-insensitive via {@code qCompact}: {@code "cocacola"} matches {@code "Coca-Cola"}
     * / {@code "Coca Cola"}, and {@code "blue band"} matches {@code "Blueband"}.
     * <p>
     * Returns standalone items and variants, but <strong>not</strong> parent items that have
     * variant children — parents are labels, not scannable products.
     */
    @Query("""
            select i from Item i
             where i.deletedAt is null
               and i.active = true
               and i.webPublished = true
               and (lower(i.name) like lower(concat('%', :q, '%'))
                    or lower(coalesce(i.variantName, '')) like lower(concat('%', :q, '%'))
                    or (:qCompact is not null
                        and (lower(replace(replace(i.name, ' ', ''), '-', ''))
                                 like lower(concat('%', :qCompact, '%'))
                             or lower(replace(replace(coalesce(i.variantName, ''), ' ', ''), '-', ''))
                                 like lower(concat('%', :qCompact, '%')))))
               and (i.variantOfItemId is not null
                    or not exists (
                      select 1 from Item ch
                      where ch.variantOfItemId = i.id
                        and ch.businessId = i.businessId
                        and ch.deletedAt is null
                    ))
             order by i.name asc
            """)
    List<Item> findPublishedByNameContaining(
            @Param("q") String q,
            @Param("qCompact") String qCompact,
            Pageable pageable);

    /** First published item matching barcode across all businesses. */
    @Query("""
            select i from Item i
             where i.barcode = :barcode
               and i.deletedAt is null
               and i.active = true
               and i.webPublished = true
             order by i.name asc
             limit 1
            """)
    Optional<Item> findFirstPublishedByBarcode(@Param("barcode") String barcode);

    boolean existsByBusinessIdAndVariantOfItemIdAndDeletedAtIsNull(String businessId, String variantOfItemId);

    /**
     * True when {@code parentId} is a stocked base product that sells at least one pack
     * (tray, crate, …). Such a family is one shelf: every option under it draws from the base pool.
     */
    @Query("""
            select count(c) > 0 from Item c, Item p
             where p.id = :parentId
               and p.businessId = :businessId
               and p.deletedAt is null
               and p.stocked = true
               and c.businessId = :businessId
               and c.variantOfItemId = :parentId
               and c.deletedAt is null
               and c.packageVariant = true
               and c.packagingUnitQty > 0
            """)
    boolean existsPackOnStockedParent(
            @Param("businessId") String businessId,
            @Param("parentId") String parentId);

    List<Item> findByBusinessIdAndVariantOfItemIdAndDeletedAtIsNullOrderBySkuAsc(
            String businessId,
            String variantOfItemId
    );

    List<Item> findByBusinessIdAndVariantOfItemIdInAndDeletedAtIsNullOrderBySkuAsc(
            String businessId,
            Collection<String> variantOfItemIds
    );

    @Query("""
            select i from Item i
             left join Item p on p.id = i.variantOfItemId and p.businessId = i.businessId and p.deletedAt is null
             where i.businessId = :businessId
               and i.deletedAt is null
               and (:inactiveOnly = false or i.active = false)
               and (:inactiveOnly = true or :includeInactive = true or i.active = true)
               and (:catUnset = true or i.categoryId in :categoryIds)
               and (:noBarcode = false or i.barcode is null or trim(i.barcode) = '')
               and (:barcodeExact is null or :barcodeExact = '' or i.barcode = :barcodeExact)
               and (:includeAllScopes = true
                    or (:parentsOnly = true and i.variantOfItemId is null
                        and exists (
                          select 1 from Item ch
                          where ch.variantOfItemId = i.id
                            and ch.businessId = i.businessId
                            and ch.deletedAt is null
                        ))
                    or (:variantsOnly = true and i.variantOfItemId is not null)
                    or (:skusOnly = true and i.sellable = true and (
                         i.variantOfItemId is not null
                         or not exists (
                           select 1 from Item ch
                           where ch.variantOfItemId = i.id
                             and ch.businessId = i.businessId
                             and ch.deletedAt is null
                         )
                       )))
               and (:filterByCatalogRowTypes = false
                    or (:includeParentRows = true and i.variantOfItemId is null
                        and exists (
                          select 1 from Item chp
                          where chp.variantOfItemId = i.id
                            and chp.businessId = i.businessId
                            and chp.deletedAt is null
                        ))
                    or (:includeVariantRows = true and i.variantOfItemId is not null)
                    or (:includeStandaloneRows = true and i.variantOfItemId is null
                        and not exists (
                          select 1 from Item chs
                          where chs.variantOfItemId = i.id
                            and chs.businessId = i.businessId
                            and chs.deletedAt is null
                        )))
               and (:q is null or :q = ''
                    or lower(i.name) like lower(concat('%', :q, '%'))
                    or lower(coalesce(i.variantName, '')) like lower(concat('%', :q, '%'))
                    or lower(coalesce(p.name, '')) like lower(concat('%', :q, '%'))
                    or lower(i.sku) like lower(concat('%', :q, '%'))
                    or lower(coalesce(i.barcode, '')) like lower(concat('%', :q, '%'))
                    or lower(coalesce(i.brand, '')) like lower(concat('%', :q, '%'))
                    or lower(coalesce(i.description, '')) like lower(concat('%', :q, '%')))
               and (:excludeLinkedSupplierId is null
                    or not exists (
                      select 1 from SupplierProduct sp
                       inner join Supplier s on s.id = sp.supplierId
                       where sp.itemId = i.id
                         and sp.supplierId = :excludeLinkedSupplierId
                         and s.businessId = i.businessId
                         and sp.deletedAt is null
                    ))
               and (:linkedSupplierId is null
                    or exists (
                      select 1 from SupplierProduct spIn
                       inner join Supplier sIn on sIn.id = spIn.supplierId
                       where sIn.businessId = i.businessId
                         and spIn.supplierId = :linkedSupplierId
                         and spIn.deletedAt is null
                         and spIn.active = true
                         and (spIn.itemId = i.id or spIn.itemId = i.variantOfItemId)
                    ))
               and ((:squashParentGroupsForSearch = false)
                    or (i.variantOfItemId is not null
                        or i.sellable = true
                        or i.stocked = true
                        or not exists (
                          select 1 from Item ch
                          where ch.variantOfItemId = i.id
                            and ch.businessId = i.businessId
                            and ch.deletedAt is null
                        )))
               and (:itemTypeUnset = true or i.itemTypeId = :itemTypeId)
               and (:aisleFilterUnset = true
                    or (:filterAisleUnset = true and (i.aisleId is null or trim(i.aisleId) = ''))
                    or (:filterAisleUnset = false and i.aisleId = :aisleId))
               and (:restrictByAllowedItemTypes = false or i.itemTypeId in :allowedItemTypeIds)
               and (:isWeighedUnset = true or i.weighed = :isWeighed)
               and (:filterNoPrice = false or (
                    i.sellable = true
                    and (i.bundlePrice is null or i.bundlePrice <= 0)
                    and not exists (
                      select 1 from SellingPrice sp
                       where sp.itemId = i.id
                         and sp.businessId = i.businessId
                         and sp.effectiveTo is null
                         and sp.price > 0
                    )))
               and (:filterNoBuyingPrice = false
                    or i.buyingPrice is null
                    or i.buyingPrice <= 0)
               and (:filterPriceLoss = false or (
                    i.buyingPrice is not null and i.buyingPrice > 0
                    and i.bundlePrice is not null and i.bundlePrice > 0
                    and i.bundlePrice < i.buyingPrice
               ))
               and (:filterPoorMargin = false or (
                    i.buyingPrice is not null and i.buyingPrice > 0
                    and i.bundlePrice is not null and i.bundlePrice > 0
                    and i.bundlePrice >= i.buyingPrice
                    and ((i.bundlePrice - i.buyingPrice) * 100 / i.buyingPrice)
                        < :poorMarginMaxPct
               ))
            """
            + PriceStatusJpql.FILTER
            + """
               and (:restrictItemIdsUnset = true or i.id in :restrictItemIds)
            """)
    Page<Item> search(
            @Param("businessId") String businessId,
            @Param("q") String q,
            @Param("barcodeExact") String barcodeExact,
            @Param("catUnset") boolean catUnset,
            @Param("categoryIds") Collection<String> categoryIds,
            @Param("noBarcode") boolean noBarcode,
            @Param("includeInactive") boolean includeInactive,
            @Param("inactiveOnly") boolean inactiveOnly,
            @Param("includeAllScopes") boolean includeAllScopes,
            @Param("parentsOnly") boolean parentsOnly,
            @Param("variantsOnly") boolean variantsOnly,
            @Param("skusOnly") boolean skusOnly,
            @Param("filterByCatalogRowTypes") boolean filterByCatalogRowTypes,
            @Param("includeParentRows") boolean includeParentRows,
            @Param("includeVariantRows") boolean includeVariantRows,
            @Param("includeStandaloneRows") boolean includeStandaloneRows,
            @Param("excludeLinkedSupplierId") String excludeLinkedSupplierId,
            @Param("linkedSupplierId") String linkedSupplierId,
            @Param("squashParentGroupsForSearch") boolean squashParentGroupsForSearch,
            @Param("itemTypeUnset") boolean itemTypeUnset,
            @Param("itemTypeId") String itemTypeId,
            @Param("restrictByAllowedItemTypes") boolean restrictByAllowedItemTypes,
            @Param("allowedItemTypeIds") Collection<String> allowedItemTypeIds,
            @Param("aisleFilterUnset") boolean aisleFilterUnset,
            @Param("filterAisleUnset") boolean filterAisleUnset,
            @Param("aisleId") String aisleId,
            @Param("filterNoPrice") boolean filterNoPrice,
            @Param("filterNoBuyingPrice") boolean filterNoBuyingPrice,
            @Param("filterPriceLoss") boolean filterPriceLoss,
            @Param("filterPoorMargin") boolean filterPoorMargin,
            @Param("poorMarginMaxPct") BigDecimal poorMarginMaxPct,
            @Param("restrictItemIdsUnset") boolean restrictItemIdsUnset,
            @Param("restrictItemIds") Collection<String> restrictItemIds,
            @Param("isWeighedUnset") boolean isWeighedUnset,
            @Param("isWeighed") boolean isWeighed,
            @Param("priceStatus") String priceStatus,
            Pageable pageable
    );

    @Query("""
            select new zelisline.ub.catalog.api.dto.CatalogRowTypeSum(
              coalesce(sum(case when i.variantOfItemId is null and exists (
                    select 1 from Item ch
                    where ch.variantOfItemId = i.id
                      and ch.businessId = i.businessId
                      and ch.deletedAt is null
                  ) then 1 else 0 end), 0L),
              coalesce(sum(case when i.variantOfItemId is not null then 1 else 0 end), 0L),
              coalesce(sum(case when i.variantOfItemId is null and not exists (
                    select 1 from Item ch
                    where ch.variantOfItemId = i.id
                      and ch.businessId = i.businessId
                      and ch.deletedAt is null
                  ) then 1 else 0 end), 0L)
            )
            from Item i
             left join Item p on p.id = i.variantOfItemId and p.businessId = i.businessId and p.deletedAt is null
             where i.businessId = :businessId
               and i.deletedAt is null
               and (:inactiveOnly = false or i.active = false)
               and (:inactiveOnly = true or :includeInactive = true or i.active = true)
               and (:catUnset = true or i.categoryId in :categoryIds)
               and (:noBarcode = false or i.barcode is null or trim(i.barcode) = '')
               and (:barcodeExact is null or :barcodeExact = '' or i.barcode = :barcodeExact)
               and (:includeAllScopes = true
                    or (:parentsOnly = true and i.variantOfItemId is null
                        and exists (
                          select 1 from Item ch
                          where ch.variantOfItemId = i.id
                            and ch.businessId = i.businessId
                            and ch.deletedAt is null
                        ))
                    or (:variantsOnly = true and i.variantOfItemId is not null)
                    or (:skusOnly = true and i.sellable = true and (
                         i.variantOfItemId is not null
                         or not exists (
                           select 1 from Item ch
                           where ch.variantOfItemId = i.id
                             and ch.businessId = i.businessId
                             and ch.deletedAt is null
                         )
                       )))
               and (:q is null or :q = ''
                    or lower(i.name) like lower(concat('%', :q, '%'))
                    or lower(coalesce(i.variantName, '')) like lower(concat('%', :q, '%'))
                    or lower(coalesce(p.name, '')) like lower(concat('%', :q, '%'))
                    or lower(i.sku) like lower(concat('%', :q, '%'))
                    or lower(coalesce(i.barcode, '')) like lower(concat('%', :q, '%'))
                    or lower(coalesce(i.brand, '')) like lower(concat('%', :q, '%'))
                    or lower(coalesce(i.description, '')) like lower(concat('%', :q, '%')))
               and (:excludeLinkedSupplierId is null
                    or not exists (
                      select 1 from SupplierProduct sp
                       inner join Supplier s on s.id = sp.supplierId
                       where sp.itemId = i.id
                         and sp.supplierId = :excludeLinkedSupplierId
                         and s.businessId = i.businessId
                         and sp.deletedAt is null
                    ))
               and (:itemTypeUnset = true or i.itemTypeId = :itemTypeId)
               and (:aisleFilterUnset = true
                    or (:filterAisleUnset = true and (i.aisleId is null or trim(i.aisleId) = ''))
                    or (:filterAisleUnset = false and i.aisleId = :aisleId))
               and (:restrictByAllowedItemTypes = false or i.itemTypeId in :allowedItemTypeIds)
            """)
    CatalogRowTypeSum sumCatalogRowTypes(
            @Param("businessId") String businessId,
            @Param("q") String q,
            @Param("barcodeExact") String barcodeExact,
            @Param("catUnset") boolean catUnset,
            @Param("categoryIds") Collection<String> categoryIds,
            @Param("noBarcode") boolean noBarcode,
            @Param("includeInactive") boolean includeInactive,
            @Param("inactiveOnly") boolean inactiveOnly,
            @Param("includeAllScopes") boolean includeAllScopes,
            @Param("parentsOnly") boolean parentsOnly,
            @Param("variantsOnly") boolean variantsOnly,
            @Param("skusOnly") boolean skusOnly,
            @Param("excludeLinkedSupplierId") String excludeLinkedSupplierId,
            @Param("itemTypeUnset") boolean itemTypeUnset,
            @Param("itemTypeId") String itemTypeId,
            @Param("restrictByAllowedItemTypes") boolean restrictByAllowedItemTypes,
            @Param("allowedItemTypeIds") Collection<String> allowedItemTypeIds,
            @Param("aisleFilterUnset") boolean aisleFilterUnset,
            @Param("filterAisleUnset") boolean filterAisleUnset,
            @Param("aisleId") String aisleId
    );

    @Query("""
            select count(i) from Item i
             left join Item p on p.id = i.variantOfItemId and p.businessId = i.businessId and p.deletedAt is null
             where i.businessId = :businessId
               and i.deletedAt is null
               and (:inactiveOnly = false or i.active = false)
               and (:inactiveOnly = true or :includeInactive = true or i.active = true)
               and (:catUnset = true or i.categoryId in :categoryIds)
               and (:noBarcode = false or i.barcode is null or trim(i.barcode) = '')
               and (:barcodeExact is null or :barcodeExact = '' or i.barcode = :barcodeExact)
               and (:includeAllScopes = true
                    or (:parentsOnly = true and i.variantOfItemId is null
                        and exists (
                          select 1 from Item ch
                          where ch.variantOfItemId = i.id
                            and ch.businessId = i.businessId
                            and ch.deletedAt is null
                        ))
                    or (:variantsOnly = true and i.variantOfItemId is not null)
                    or (:skusOnly = true and i.sellable = true and (
                         i.variantOfItemId is not null
                         or not exists (
                           select 1 from Item ch
                           where ch.variantOfItemId = i.id
                             and ch.businessId = i.businessId
                             and ch.deletedAt is null
                         )
                       )))
               and (:q is null or :q = ''
                    or lower(i.name) like lower(concat('%', :q, '%'))
                    or lower(coalesce(i.variantName, '')) like lower(concat('%', :q, '%'))
                    or lower(coalesce(p.name, '')) like lower(concat('%', :q, '%'))
                    or lower(i.sku) like lower(concat('%', :q, '%'))
                    or lower(coalesce(i.barcode, '')) like lower(concat('%', :q, '%'))
                    or lower(coalesce(i.brand, '')) like lower(concat('%', :q, '%'))
                    or lower(coalesce(i.description, '')) like lower(concat('%', :q, '%')))
               and (:excludeLinkedSupplierId is null
                    or not exists (
                      select 1 from SupplierProduct sp
                       inner join Supplier s on s.id = sp.supplierId
                       where sp.itemId = i.id
                         and sp.supplierId = :excludeLinkedSupplierId
                         and s.businessId = i.businessId
                         and sp.deletedAt is null
                    ))
               and (:itemTypeUnset = true or i.itemTypeId = :itemTypeId)
               and (:aisleFilterUnset = true
                    or (:filterAisleUnset = true and (i.aisleId is null or trim(i.aisleId) = ''))
                    or (:filterAisleUnset = false and i.aisleId = :aisleId))
               and (:restrictByAllowedItemTypes = false or i.itemTypeId in :allowedItemTypeIds)
               and (i.barcode is null or trim(i.barcode) = '')
               and not (i.variantOfItemId is null and exists (
                     select 1 from Item fam
                      where fam.variantOfItemId = i.id
                        and fam.businessId = i.businessId
                        and fam.deletedAt is null
                   ))
            """)
    long countCatalogMissingBarcodes(
            @Param("businessId") String businessId,
            @Param("q") String q,
            @Param("barcodeExact") String barcodeExact,
            @Param("catUnset") boolean catUnset,
            @Param("categoryIds") Collection<String> categoryIds,
            @Param("noBarcode") boolean noBarcode,
            @Param("includeInactive") boolean includeInactive,
            @Param("inactiveOnly") boolean inactiveOnly,
            @Param("includeAllScopes") boolean includeAllScopes,
            @Param("parentsOnly") boolean parentsOnly,
            @Param("variantsOnly") boolean variantsOnly,
            @Param("skusOnly") boolean skusOnly,
            @Param("excludeLinkedSupplierId") String excludeLinkedSupplierId,
            @Param("itemTypeUnset") boolean itemTypeUnset,
            @Param("itemTypeId") String itemTypeId,
            @Param("restrictByAllowedItemTypes") boolean restrictByAllowedItemTypes,
            @Param("allowedItemTypeIds") Collection<String> allowedItemTypeIds,
            @Param("aisleFilterUnset") boolean aisleFilterUnset,
            @Param("filterAisleUnset") boolean filterAisleUnset,
            @Param("aisleId") String aisleId
    );

    @Query("""
            select count(i) from Item i
             left join Item p on p.id = i.variantOfItemId and p.businessId = i.businessId and p.deletedAt is null
             where i.businessId = :businessId
               and i.deletedAt is null
               and (:catUnset = true or i.categoryId in :categoryIds)
               and (:barcodeExact is null or :barcodeExact = '' or i.barcode = :barcodeExact)
               and (:includeAllScopes = true
                    or (:parentsOnly = true and i.variantOfItemId is null
                        and exists (
                          select 1 from Item ch
                          where ch.variantOfItemId = i.id
                            and ch.businessId = i.businessId
                            and ch.deletedAt is null
                        ))
                    or (:variantsOnly = true and i.variantOfItemId is not null)
                    or (:skusOnly = true and i.sellable = true and (
                         i.variantOfItemId is not null
                         or not exists (
                           select 1 from Item ch
                           where ch.variantOfItemId = i.id
                             and ch.businessId = i.businessId
                             and ch.deletedAt is null
                         )
                       )))
               and (:q is null or :q = ''
                    or lower(i.name) like lower(concat('%', :q, '%'))
                    or lower(coalesce(i.variantName, '')) like lower(concat('%', :q, '%'))
                    or lower(coalesce(p.name, '')) like lower(concat('%', :q, '%'))
                    or lower(i.sku) like lower(concat('%', :q, '%'))
                    or lower(coalesce(i.barcode, '')) like lower(concat('%', :q, '%'))
                    or lower(coalesce(i.brand, '')) like lower(concat('%', :q, '%'))
                    or lower(coalesce(i.description, '')) like lower(concat('%', :q, '%')))
               and (:excludeLinkedSupplierId is null
                    or not exists (
                      select 1 from SupplierProduct sp
                       inner join Supplier s on s.id = sp.supplierId
                       where sp.itemId = i.id
                         and sp.supplierId = :excludeLinkedSupplierId
                         and s.businessId = i.businessId
                         and sp.deletedAt is null
                    ))
               and (:itemTypeUnset = true or i.itemTypeId = :itemTypeId)
               and (:aisleFilterUnset = true
                    or (:filterAisleUnset = true and (i.aisleId is null or trim(i.aisleId) = ''))
                    or (:filterAisleUnset = false and i.aisleId = :aisleId))
               and (:restrictByAllowedItemTypes = false or i.itemTypeId in :allowedItemTypeIds)
               and i.active = false
            """)
    long countCatalogInactive(
            @Param("businessId") String businessId,
            @Param("q") String q,
            @Param("barcodeExact") String barcodeExact,
            @Param("catUnset") boolean catUnset,
            @Param("categoryIds") Collection<String> categoryIds,
            @Param("includeAllScopes") boolean includeAllScopes,
            @Param("parentsOnly") boolean parentsOnly,
            @Param("variantsOnly") boolean variantsOnly,
            @Param("skusOnly") boolean skusOnly,
            @Param("excludeLinkedSupplierId") String excludeLinkedSupplierId,
            @Param("itemTypeUnset") boolean itemTypeUnset,
            @Param("itemTypeId") String itemTypeId,
            @Param("restrictByAllowedItemTypes") boolean restrictByAllowedItemTypes,
            @Param("allowedItemTypeIds") Collection<String> allowedItemTypeIds,
            @Param("aisleFilterUnset") boolean aisleFilterUnset,
            @Param("filterAisleUnset") boolean filterAisleUnset,
            @Param("aisleId") String aisleId
    );

    @Query("""
            select count(i) from Item i
             left join Item p on p.id = i.variantOfItemId and p.businessId = i.businessId and p.deletedAt is null
             where i.businessId = :businessId
               and i.deletedAt is null
               and (:inactiveOnly = false or i.active = false)
               and (:inactiveOnly = true or :includeInactive = true or i.active = true)
               and (:catUnset = true or i.categoryId in :categoryIds)
               and (:noBarcode = false or i.barcode is null or trim(i.barcode) = '')
               and (:barcodeExact is null or :barcodeExact = '' or i.barcode = :barcodeExact)
               and (:includeAllScopes = true
                    or (:parentsOnly = true and i.variantOfItemId is null
                        and exists (
                          select 1 from Item ch
                          where ch.variantOfItemId = i.id
                            and ch.businessId = i.businessId
                            and ch.deletedAt is null
                        ))
                    or (:variantsOnly = true and i.variantOfItemId is not null)
                    or (:skusOnly = true and i.sellable = true and (
                         i.variantOfItemId is not null
                         or not exists (
                           select 1 from Item ch
                           where ch.variantOfItemId = i.id
                             and ch.businessId = i.businessId
                             and ch.deletedAt is null
                         )
                       )))
               and (:q is null or :q = ''
                    or lower(i.name) like lower(concat('%', :q, '%'))
                    or lower(coalesce(i.variantName, '')) like lower(concat('%', :q, '%'))
                    or lower(coalesce(p.name, '')) like lower(concat('%', :q, '%'))
                    or lower(i.sku) like lower(concat('%', :q, '%'))
                    or lower(coalesce(i.barcode, '')) like lower(concat('%', :q, '%'))
                    or lower(coalesce(i.brand, '')) like lower(concat('%', :q, '%'))
                    or lower(coalesce(i.description, '')) like lower(concat('%', :q, '%')))
               and (:excludeLinkedSupplierId is null
                    or not exists (
                      select 1 from SupplierProduct sp
                       inner join Supplier s on s.id = sp.supplierId
                       where sp.itemId = i.id
                         and sp.supplierId = :excludeLinkedSupplierId
                         and s.businessId = i.businessId
                         and sp.deletedAt is null
                    ))
               and (:itemTypeUnset = true or i.itemTypeId = :itemTypeId)
               and (:aisleFilterUnset = true
                    or (:filterAisleUnset = true and (i.aisleId is null or trim(i.aisleId) = ''))
                    or (:filterAisleUnset = false and i.aisleId = :aisleId))
               and (:restrictByAllowedItemTypes = false or i.itemTypeId in :allowedItemTypeIds)
               and i.sellable = true
               and (i.bundlePrice is null or i.bundlePrice <= 0)
               and not exists (
                 select 1 from SellingPrice sp
                  where sp.itemId = i.id
                    and sp.businessId = i.businessId
                    and sp.effectiveTo is null
                    and sp.price > 0
               )
               and not (i.variantOfItemId is null and exists (
                     select 1 from Item fam
                      where fam.variantOfItemId = i.id
                        and fam.businessId = i.businessId
                        and fam.deletedAt is null
                   ))
            """)
    long countCatalogMissingPrices(
            @Param("businessId") String businessId,
            @Param("q") String q,
            @Param("barcodeExact") String barcodeExact,
            @Param("catUnset") boolean catUnset,
            @Param("categoryIds") Collection<String> categoryIds,
            @Param("noBarcode") boolean noBarcode,
            @Param("includeInactive") boolean includeInactive,
            @Param("inactiveOnly") boolean inactiveOnly,
            @Param("includeAllScopes") boolean includeAllScopes,
            @Param("parentsOnly") boolean parentsOnly,
            @Param("variantsOnly") boolean variantsOnly,
            @Param("skusOnly") boolean skusOnly,
            @Param("excludeLinkedSupplierId") String excludeLinkedSupplierId,
            @Param("itemTypeUnset") boolean itemTypeUnset,
            @Param("itemTypeId") String itemTypeId,
            @Param("restrictByAllowedItemTypes") boolean restrictByAllowedItemTypes,
            @Param("allowedItemTypeIds") Collection<String> allowedItemTypeIds,
            @Param("aisleFilterUnset") boolean aisleFilterUnset,
            @Param("filterAisleUnset") boolean filterAisleUnset,
            @Param("aisleId") String aisleId
    );

    @Query("""
            select count(i) from Item i
             left join Item p on p.id = i.variantOfItemId and p.businessId = i.businessId and p.deletedAt is null
             where i.businessId = :businessId
               and i.deletedAt is null
               and (:inactiveOnly = false or i.active = false)
               and (:inactiveOnly = true or :includeInactive = true or i.active = true)
               and (:catUnset = true or i.categoryId in :categoryIds)
               and (:noBarcode = false or i.barcode is null or trim(i.barcode) = '')
               and (:barcodeExact is null or :barcodeExact = '' or i.barcode = :barcodeExact)
               and (:includeAllScopes = true
                    or (:parentsOnly = true and i.variantOfItemId is null
                        and exists (
                          select 1 from Item ch
                          where ch.variantOfItemId = i.id
                            and ch.businessId = i.businessId
                            and ch.deletedAt is null
                        ))
                    or (:variantsOnly = true and i.variantOfItemId is not null)
                    or (:skusOnly = true and i.sellable = true and (
                         i.variantOfItemId is not null
                         or not exists (
                           select 1 from Item ch
                           where ch.variantOfItemId = i.id
                             and ch.businessId = i.businessId
                             and ch.deletedAt is null
                         )
                       )))
               and (:q is null or :q = ''
                    or lower(i.name) like lower(concat('%', :q, '%'))
                    or lower(coalesce(i.variantName, '')) like lower(concat('%', :q, '%'))
                    or lower(coalesce(p.name, '')) like lower(concat('%', :q, '%'))
                    or lower(i.sku) like lower(concat('%', :q, '%'))
                    or lower(coalesce(i.barcode, '')) like lower(concat('%', :q, '%'))
                    or lower(coalesce(i.brand, '')) like lower(concat('%', :q, '%'))
                    or lower(coalesce(i.description, '')) like lower(concat('%', :q, '%')))
               and (:excludeLinkedSupplierId is null
                    or not exists (
                      select 1 from SupplierProduct sp
                       inner join Supplier s on s.id = sp.supplierId
                       where sp.itemId = i.id
                         and sp.supplierId = :excludeLinkedSupplierId
                         and s.businessId = i.businessId
                         and sp.deletedAt is null
                    ))
               and (:itemTypeUnset = true or i.itemTypeId = :itemTypeId)
               and (:aisleFilterUnset = true
                    or (:filterAisleUnset = true and (i.aisleId is null or trim(i.aisleId) = ''))
                    or (:filterAisleUnset = false and i.aisleId = :aisleId))
               and (:restrictByAllowedItemTypes = false or i.itemTypeId in :allowedItemTypeIds)
               and i.buyingPrice is not null and i.buyingPrice > 0
               and i.bundlePrice is not null and i.bundlePrice > 0
               and i.bundlePrice < i.buyingPrice
            """)
    long countCatalogPriceLoss(
            @Param("businessId") String businessId,
            @Param("q") String q,
            @Param("barcodeExact") String barcodeExact,
            @Param("catUnset") boolean catUnset,
            @Param("categoryIds") Collection<String> categoryIds,
            @Param("noBarcode") boolean noBarcode,
            @Param("includeInactive") boolean includeInactive,
            @Param("inactiveOnly") boolean inactiveOnly,
            @Param("includeAllScopes") boolean includeAllScopes,
            @Param("parentsOnly") boolean parentsOnly,
            @Param("variantsOnly") boolean variantsOnly,
            @Param("skusOnly") boolean skusOnly,
            @Param("excludeLinkedSupplierId") String excludeLinkedSupplierId,
            @Param("itemTypeUnset") boolean itemTypeUnset,
            @Param("itemTypeId") String itemTypeId,
            @Param("restrictByAllowedItemTypes") boolean restrictByAllowedItemTypes,
            @Param("allowedItemTypeIds") Collection<String> allowedItemTypeIds,
            @Param("aisleFilterUnset") boolean aisleFilterUnset,
            @Param("filterAisleUnset") boolean filterAisleUnset,
            @Param("aisleId") String aisleId
    );

    @Query("""
            select i.id from Item i
             left join Item p on p.id = i.variantOfItemId and p.businessId = i.businessId and p.deletedAt is null
             where i.businessId = :businessId
               and i.deletedAt is null
               and (:inactiveOnly = false or i.active = false)
               and (:inactiveOnly = true or i.active = true)
               and i.stocked = true
               and i.sellable = true
               and (:catUnset = true or i.categoryId in :categoryIds)
               and (:noBarcode = false or i.barcode is null or trim(i.barcode) = '')
               and (:filterNoPrice = false or (
                    i.sellable = true
                    and (i.bundlePrice is null or i.bundlePrice <= 0)
                    and not exists (
                      select 1 from SellingPrice sp
                       where sp.itemId = i.id
                         and sp.businessId = i.businessId
                         and sp.effectiveTo is null
                         and sp.price > 0
                    )))
               and (:barcodeExact is null or :barcodeExact = '' or i.barcode = :barcodeExact)
               and (:includeAllScopes = true
                    or (:parentsOnly = true and i.variantOfItemId is null
                        and exists (
                          select 1 from Item ch
                          where ch.variantOfItemId = i.id
                            and ch.businessId = i.businessId
                            and ch.deletedAt is null
                        ))
                    or (:variantsOnly = true and i.variantOfItemId is not null)
                    or (:skusOnly = true and i.sellable = true and (
                         i.variantOfItemId is not null
                         or not exists (
                           select 1 from Item ch
                           where ch.variantOfItemId = i.id
                             and ch.businessId = i.businessId
                             and ch.deletedAt is null
                         )
                       )))
               and (:filterByCatalogRowTypes = false
                    or (:includeParentRows = true and i.variantOfItemId is null
                        and exists (
                          select 1 from Item chp
                          where chp.variantOfItemId = i.id
                            and chp.businessId = i.businessId
                            and chp.deletedAt is null
                        ))
                    or (:includeVariantRows = true and i.variantOfItemId is not null)
                    or (:includeStandaloneRows = true and i.variantOfItemId is null
                        and not exists (
                          select 1 from Item chs
                          where chs.variantOfItemId = i.id
                            and chs.businessId = i.businessId
                            and chs.deletedAt is null
                        )))
               and (:q is null or :q = ''
                    or lower(i.name) like lower(concat('%', :q, '%'))
                    or lower(coalesce(i.variantName, '')) like lower(concat('%', :q, '%'))
                    or lower(coalesce(p.name, '')) like lower(concat('%', :q, '%'))
                    or lower(i.sku) like lower(concat('%', :q, '%'))
                    or lower(coalesce(i.barcode, '')) like lower(concat('%', :q, '%'))
                    or lower(coalesce(i.brand, '')) like lower(concat('%', :q, '%'))
                    or lower(coalesce(i.description, '')) like lower(concat('%', :q, '%')))
               and (:excludeLinkedSupplierId is null
                    or not exists (
                      select 1 from SupplierProduct sp
                       inner join Supplier s on s.id = sp.supplierId
                       where sp.itemId = i.id
                         and sp.supplierId = :excludeLinkedSupplierId
                         and s.businessId = i.businessId
                         and sp.deletedAt is null
                    ))
               and (:linkedSupplierId is null
                    or exists (
                      select 1 from SupplierProduct spIn
                       inner join Supplier sIn on sIn.id = spIn.supplierId
                       where sIn.businessId = i.businessId
                         and spIn.supplierId = :linkedSupplierId
                         and spIn.deletedAt is null
                         and spIn.active = true
                         and (spIn.itemId = i.id or spIn.itemId = i.variantOfItemId)
                    ))
               and ((:squashParentGroupsForSearch = false)
                    or (i.variantOfItemId is not null
                        or i.sellable = true
                        or i.stocked = true
                        or not exists (
                          select 1 from Item ch
                          where ch.variantOfItemId = i.id
                            and ch.businessId = i.businessId
                            and ch.deletedAt is null
                        )))
               and (:itemTypeUnset = true or i.itemTypeId = :itemTypeId)
               and (:aisleFilterUnset = true
                    or (:filterAisleUnset = true and (i.aisleId is null or trim(i.aisleId) = ''))
                    or (:filterAisleUnset = false and i.aisleId = :aisleId))
               and (:restrictByAllowedItemTypes = false or i.itemTypeId in :allowedItemTypeIds)
            """)
    List<String> findCatalogStockAttentionItemIds(
            @Param("businessId") String businessId,
            @Param("q") String q,
            @Param("barcodeExact") String barcodeExact,
            @Param("catUnset") boolean catUnset,
            @Param("categoryIds") Collection<String> categoryIds,
            @Param("noBarcode") boolean noBarcode,
            @Param("filterNoPrice") boolean filterNoPrice,
            @Param("inactiveOnly") boolean inactiveOnly,
            @Param("includeAllScopes") boolean includeAllScopes,
            @Param("parentsOnly") boolean parentsOnly,
            @Param("variantsOnly") boolean variantsOnly,
            @Param("skusOnly") boolean skusOnly,
            @Param("filterByCatalogRowTypes") boolean filterByCatalogRowTypes,
            @Param("includeParentRows") boolean includeParentRows,
            @Param("includeVariantRows") boolean includeVariantRows,
            @Param("includeStandaloneRows") boolean includeStandaloneRows,
            @Param("excludeLinkedSupplierId") String excludeLinkedSupplierId,
            @Param("linkedSupplierId") String linkedSupplierId,
            @Param("squashParentGroupsForSearch") boolean squashParentGroupsForSearch,
            @Param("itemTypeUnset") boolean itemTypeUnset,
            @Param("itemTypeId") String itemTypeId,
            @Param("restrictByAllowedItemTypes") boolean restrictByAllowedItemTypes,
            @Param("allowedItemTypeIds") Collection<String> allowedItemTypeIds,
            @Param("aisleFilterUnset") boolean aisleFilterUnset,
            @Param("filterAisleUnset") boolean filterAisleUnset,
            @Param("aisleId") String aisleId
    );

    @Query("""
            select distinct i.variantOfItemId from Item i
             where i.businessId = :businessId
               and i.deletedAt is null
               and i.variantOfItemId in :parentIds
            """)
    List<String> findParentIdsHavingVariants(
            @Param("businessId") String businessId,
            @Param("parentIds") Collection<String> parentIds
    );

    @Query("""
            select i.id from Item i
             where i.businessId = :businessId
               and i.stocked = true
               and i.deletedAt is null
             order by i.id asc
            """)
    List<String> findStockedItemIdsByBusinessId(@Param("businessId") String businessId);

    @Query("""
            select distinct i.categoryId from Item i
             where i.businessId = :businessId
               and i.deletedAt is null
               and i.active = true
               and i.webPublished = true
               and i.categoryId is not null
               and i.categoryId <> ''
            """)
    List<String> findDistinctWebPublishedCategoryIds(@Param("businessId") String businessId);

    @Query("""
            select distinct i.itemTypeId from Item i
             where i.businessId = :businessId
               and i.deletedAt is null
               and i.active = true
               and i.webPublished = true
               and i.itemTypeId is not null
               and i.itemTypeId <> ''
            """)
    List<String> findDistinctWebPublishedItemTypeIds(@Param("businessId") String businessId);

    boolean existsByBusinessIdAndItemTypeIdAndDeletedAtIsNull(String businessId, String itemTypeId);

    @Query("""
            select i from Item i
             where i.businessId = :businessId
               and i.deletedAt is null
               and i.active = true
               and i.webPublished = true
               and lower(i.name) like lower(concat('%', :token, '%'))
            """)
    List<Item> findWebPublishedActiveByBusinessIdAndNameContaining(
            @Param("businessId") String businessId,
            @Param("token") String token
    );

    @Query("""
            select i from Item i
             left join Item p on p.id = i.variantOfItemId and p.businessId = i.businessId and p.deletedAt is null
             where i.businessId = :businessId
               and i.deletedAt is null
               and i.active = true
               and i.webPublished = true
               and (:catUnset = true or i.categoryId in :categoryIds)
               and (:deptUnset = true or i.itemTypeId = :departmentId)
               and (:q is null or :q = ''
                    or lower(i.name) like lower(concat('%', :q, '%'))
                    or lower(coalesce(i.variantName, '')) like lower(concat('%', :q, '%'))
                    or lower(coalesce(p.name, '')) like lower(concat('%', :q, '%'))
                    or lower(coalesce(i.description, '')) like lower(concat('%', :q, '%')))
               and ((:q is null or :q = '')
                    or i.variantOfItemId is not null
                    or not exists (
                      select 1 from Item ch
                      where ch.variantOfItemId = i.id
                        and ch.businessId = i.businessId
                        and ch.deletedAt is null
                    ))
               and (:cursor is null or :cursor = '' or i.id > :cursor)
             order by i.id asc
            """)
    Slice<Item> searchStorefrontCatalog(
            @Param("businessId") String businessId,
            @Param("q") String q,
            @Param("catUnset") boolean catUnset,
            @Param("categoryIds") Collection<String> categoryIds,
            @Param("deptUnset") boolean deptUnset,
            @Param("departmentId") String departmentId,
            @Param("cursor") String cursor,
            @Param("catalogBranchId") String catalogBranchId,
            Pageable pageable
    );

    @Query("""
            select count(i) from Item i
             left join Item p on p.id = i.variantOfItemId and p.businessId = i.businessId and p.deletedAt is null
             where i.businessId = :businessId
               and i.deletedAt is null
               and i.active = true
               and i.webPublished = true
               and (:catUnset = true or i.categoryId in :categoryIds)
               and (:deptUnset = true or i.itemTypeId = :departmentId)
               and (:q is null or :q = ''
                    or lower(i.name) like lower(concat('%', :q, '%'))
                    or lower(coalesce(i.variantName, '')) like lower(concat('%', :q, '%'))
                    or lower(coalesce(p.name, '')) like lower(concat('%', :q, '%'))
                    or lower(coalesce(i.description, '')) like lower(concat('%', :q, '%')))
               and ((:q is null or :q = '')
                    or i.variantOfItemId is not null
                    or not exists (
                      select 1 from Item ch
                      where ch.variantOfItemId = i.id
                        and ch.businessId = i.businessId
                        and ch.deletedAt is null
                    ))
               and (:cursor is null or :cursor = '' or i.id > :cursor)
            """)
    Long countStorefrontCatalog(
            @Param("businessId") String businessId,
            @Param("q") String q,
            @Param("catUnset") boolean catUnset,
            @Param("categoryIds") Collection<String> categoryIds,
            @Param("deptUnset") boolean deptUnset,
            @Param("departmentId") String departmentId,
            @Param("cursor") String cursor,
            @Param("catalogBranchId") String catalogBranchId
    );

    @Query("""
            select i.categoryId, count(i) from Item i
             where i.businessId = :businessId
               and i.deletedAt is null
               and i.active = true
               and i.webPublished = true
               and i.categoryId is not null
               and i.categoryId <> ''
             group by i.categoryId
            """)
    List<Object[]> countStorefrontItemsByCategory(
            @Param("businessId") String businessId,
            @Param("catalogBranchId") String catalogBranchId
    );

    /** Active SKUs grouped by their category — used by the AI guide to say how many products each category holds. */
    @Query("""
            select i.categoryId, count(i) from Item i
             where i.businessId = :businessId
               and i.deletedAt is null
               and i.active = true
               and i.categoryId is not null
               and i.categoryId <> ''
             group by i.categoryId
            """)
    List<Object[]> countActiveItemsByCategory(@Param("businessId") String businessId);

    @Query("""
            select i.aisleId, count(i) from Item i
             where i.businessId = :businessId
               and i.deletedAt is null
               and i.aisleId is not null
               and trim(i.aisleId) <> ''
               and (:itemTypeId is null or i.itemTypeId = :itemTypeId)
             group by i.aisleId
            """)
    List<Object[]> countItemsGroupedByAisleId(
            @Param("businessId") String businessId,
            @Param("itemTypeId") String itemTypeId);

    @Query("""
            select count(i) from Item i
             where i.businessId = :businessId
               and i.deletedAt is null
               and (i.aisleId is null or trim(i.aisleId) = '')
               and (:itemTypeId is null or i.itemTypeId = :itemTypeId)
            """)
    long countItemsWithNoAisle(
            @Param("businessId") String businessId,
            @Param("itemTypeId") String itemTypeId);
}
