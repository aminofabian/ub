package zelisline.ub.storeroom.repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import zelisline.ub.storeroom.domain.StoreItem;

public interface StoreItemRepository extends JpaRepository<StoreItem, String> {

    List<StoreItem> findByBusinessIdOrderByNameAsc(String businessId);

    List<StoreItem> findByBusinessIdAndBranchIdOrderByNameAsc(String businessId, String branchId);

    Optional<StoreItem> findByIdAndBusinessId(String id, String businessId);

    Optional<StoreItem> findByIdAndBusinessIdAndBranchId(String id, String businessId, String branchId);

    boolean existsByBusinessIdAndBarcode(String businessId, String barcode);

    boolean existsByBusinessIdAndBarcodeAndIdNot(String businessId, String barcode, String id);

    boolean existsByBusinessIdAndBranchIdAndBarcode(String businessId, String branchId, String barcode);

    boolean existsByBusinessIdAndBranchIdAndBarcodeAndIdNot(
            String businessId, String branchId, String barcode, String id);

    /** Rows still waiting on a catalogue link — candidates for barcode auto-linking. */
    List<StoreItem> findByBusinessIdAndItemIdIsNullOrderByNameAsc(String businessId);

    List<StoreItem> findByBusinessIdAndBranchIdAndItemIdIsNullOrderByNameAsc(
            String businessId, String branchId);

    long countByBusinessId(String businessId);

    long countByBusinessIdAndItemIdIsNotNull(String businessId);

    long countByBusinessIdAndBranchId(String businessId, String branchId);

    long countByBusinessIdAndBranchIdAndItemIdIsNotNull(String businessId, String branchId);

    List<StoreItem> findByBusinessIdAndItemId(String businessId, String itemId);

    List<StoreItem> findByBusinessIdAndBranchIdAndItemId(String businessId, String branchId, String itemId);

    /** Removes register rows that mirror products which no longer exist. */
    @Modifying
    @Query("delete from StoreItem s where s.businessId = :businessId and s.itemId in :itemIds")
    int deleteByBusinessIdAndItemIdIn(
            @Param("businessId") String businessId,
            @Param("itemIds") Collection<String> itemIds);
}
