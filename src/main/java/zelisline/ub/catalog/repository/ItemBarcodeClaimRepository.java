package zelisline.ub.catalog.repository;

import java.time.Instant;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import zelisline.ub.catalog.domain.ItemBarcodeClaim;
import zelisline.ub.catalog.domain.ItemBarcodeClaimId;

public interface ItemBarcodeClaimRepository extends JpaRepository<ItemBarcodeClaim, ItemBarcodeClaimId> {

    /**
     * Creates the claim row or, if it exists, touches it; either way the caller holds an exclusive lock on it until
     * the transaction ends. A concurrent caller for the same business and barcode waits here. Works on MySQL,
     * MariaDB and H2 in MySQL mode.
     */
    @Modifying(flushAutomatically = true)
    @Query(value = """
            INSERT INTO item_barcode_claims (business_id, barcode, created_at)
            VALUES (:businessId, :barcode, :now)
            ON DUPLICATE KEY UPDATE created_at = created_at
            """, nativeQuery = true)
    int claim(@Param("businessId") String businessId, @Param("barcode") String barcode, @Param("now") Instant now);
}
