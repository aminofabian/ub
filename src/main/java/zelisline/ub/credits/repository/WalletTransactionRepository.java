package zelisline.ub.credits.repository;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

import zelisline.ub.credits.domain.WalletTransaction;

public interface WalletTransactionRepository extends JpaRepository<WalletTransaction, String> {

    List<WalletTransaction> findByCreditAccountIdOrderByCreatedAtDesc(String creditAccountId);

    List<WalletTransaction> findByCreditAccountIdOrderByCreatedAtAsc(String creditAccountId);

    List<WalletTransaction> findBySaleIdOrderByCreatedAtAsc(String saleId);

    /** Movement sync (ADR 0078): this side's rows of {@code origin} after a (created_at, id) cursor, oldest first. */
    @org.springframework.data.jpa.repository.Query("""
            select t from WalletTransaction t
            where t.businessId = :businessId
              and t.origin = :origin
              and t.createdAt >= :floor
              and (t.createdAt > :afterAt or (t.createdAt = :afterAt and t.id > :afterId))
            order by t.createdAt asc, t.id asc
            """)
    java.util.List<WalletTransaction> findMovementsAfter(
            @org.springframework.data.repository.query.Param("businessId") String businessId,
            @org.springframework.data.repository.query.Param("origin") String origin,
            @org.springframework.data.repository.query.Param("floor") java.time.Instant floor,
            @org.springframework.data.repository.query.Param("afterAt") java.time.Instant afterAt,
            @org.springframework.data.repository.query.Param("afterId") String afterId,
            org.springframework.data.domain.Pageable pageable
    );

    /** Till: rows written here since the cut-over that the cloud has not confirmed yet. */
    @org.springframework.data.jpa.repository.Query("""
            select t from WalletTransaction t
            where t.businessId = :businessId
              and t.origin = 'local'
              and t.syncedAt is null
              and t.createdAt >= :floor
            order by t.createdAt asc, t.id asc
            """)
    java.util.List<WalletTransaction> findUnsyncedLocal(
            @org.springframework.data.repository.query.Param("businessId") String businessId,
            @org.springframework.data.repository.query.Param("floor") java.time.Instant floor,
            org.springframework.data.domain.Pageable pageable
    );

    /** F-06 reconciliation: signed movement sum and rows whose legacy delta is unknown. */
    @org.springframework.data.jpa.repository.Query("""
            select t.creditAccountId, coalesce(sum(t.delta), 0),
                   sum(case when t.delta is null then 1 else 0 end)
            from WalletTransaction t
            where t.businessId = :businessId
            group by t.creditAccountId
            """)
    java.util.List<Object[]> sumDeltaAndCountMissingForBusiness(
            @org.springframework.data.repository.query.Param("businessId") String businessId
    );
}
