package zelisline.ub.credits.repository;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import zelisline.ub.credits.domain.LoyaltyTransaction;

public interface LoyaltyTransactionRepository extends JpaRepository<LoyaltyTransaction, String> {

    List<LoyaltyTransaction> findBySaleIdOrderByCreatedAtAsc(String saleId);

    List<LoyaltyTransaction> findByCreditAccountIdOrderByCreatedAtDesc(String creditAccountId);

    List<LoyaltyTransaction> findByCreditAccountIdOrderByCreatedAtAsc(String creditAccountId);

    @Query("select coalesce(sum(t.points), 0) from LoyaltyTransaction t "
            + "where t.saleId = :saleId and t.txnType = :type")
    long sumPointsBySaleAndType(@Param("saleId") String saleId, @Param("type") String txnType);

    /** Movement sync (ADR 0078): this side's rows of {@code origin} after a (created_at, id) cursor, oldest first. */
    @org.springframework.data.jpa.repository.Query("""
            select t from LoyaltyTransaction t
            where t.businessId = :businessId
              and t.origin = :origin
              and t.createdAt >= :floor
              and (t.createdAt > :afterAt or (t.createdAt = :afterAt and t.id > :afterId))
            order by t.createdAt asc, t.id asc
            """)
    java.util.List<LoyaltyTransaction> findMovementsAfter(
            @org.springframework.data.repository.query.Param("businessId") String businessId,
            @org.springframework.data.repository.query.Param("origin") String origin,
            @org.springframework.data.repository.query.Param("floor") java.time.Instant floor,
            @org.springframework.data.repository.query.Param("afterAt") java.time.Instant afterAt,
            @org.springframework.data.repository.query.Param("afterId") String afterId,
            org.springframework.data.domain.Pageable pageable
    );

    /** Till: rows written here since the cut-over that the cloud has not confirmed yet. */
    @org.springframework.data.jpa.repository.Query("""
            select t from LoyaltyTransaction t
            where t.businessId = :businessId
              and t.origin = 'local'
              and t.syncedAt is null
              and t.createdAt >= :floor
            order by t.createdAt asc, t.id asc
            """)
    java.util.List<LoyaltyTransaction> findUnsyncedLocal(
            @org.springframework.data.repository.query.Param("businessId") String businessId,
            @org.springframework.data.repository.query.Param("floor") java.time.Instant floor,
            org.springframework.data.domain.Pageable pageable
    );

    /** F-06 reconciliation: signed points sum and rows whose legacy delta is unknown. */
    @Query("""
            select t.creditAccountId, coalesce(sum(t.delta), 0),
                   sum(case when t.delta is null then 1 else 0 end)
            from LoyaltyTransaction t
            where t.businessId = :businessId
            group by t.creditAccountId
            """)
    java.util.List<Object[]> sumDeltaAndCountMissingForBusiness(@Param("businessId") String businessId);
}
