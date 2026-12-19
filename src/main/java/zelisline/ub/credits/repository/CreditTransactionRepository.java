package zelisline.ub.credits.repository;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import zelisline.ub.credits.api.dto.CreditCollectionRowResponse;
import zelisline.ub.credits.domain.CreditTransaction;

public interface CreditTransactionRepository extends JpaRepository<CreditTransaction, String> {

    List<CreditTransaction> findByCreditAccountIdOrderByCreatedAtAsc(String creditAccountId);

    List<CreditTransaction> findBySaleIdOrderByCreatedAtAsc(String saleId);

    List<CreditTransaction> findByCreditAccountIdAndTxnTypeAndSaleIdIsNotNullOrderByCreatedAtDesc(
            String creditAccountId,
            String txnType,
            Pageable pageable
    );

    /** Latest transaction of a type on an account — payments may have a null sale id. */
    List<CreditTransaction> findByCreditAccountIdAndTxnTypeOrderByCreatedAtDesc(
            String creditAccountId,
            String txnType,
            Pageable pageable
    );

    @Query("""
            select coalesce(sum(t.amount), 0)
            from CreditTransaction t
            where t.businessId = :businessId
              and t.txnType = :txnType
              and t.createdAt >= :fromInclusive
              and t.createdAt < :toExclusive
            """)
    BigDecimal sumAmountByBusinessIdAndTxnTypeAndCreatedAtRange(
            @Param("businessId") String businessId,
            @Param("txnType") String txnType,
            @Param("fromInclusive") Instant fromInclusive,
            @Param("toExclusive") Instant toExclusive
    );

    @Query("""
            select count(t)
            from CreditTransaction t
            where t.businessId = :businessId
              and t.txnType = :txnType
              and t.createdAt >= :fromInclusive
              and t.createdAt < :toExclusive
            """)
    long countByBusinessIdAndTxnTypeAndCreatedAtRange(
            @Param("businessId") String businessId,
            @Param("txnType") String txnType,
            @Param("fromInclusive") Instant fromInclusive,
            @Param("toExclusive") Instant toExclusive
    );

    @Query("""
            select new zelisline.ub.credits.api.dto.CreditCollectionRowResponse(
                t.id,
                a.customerId,
                c.name,
                t.createdAt,
                t.amount
            )
            from CreditTransaction t
            join CreditAccount a on a.id = t.creditAccountId
            join Customer c on c.id = a.customerId
            where t.businessId = :businessId
              and t.txnType = :txnType
              and t.createdAt >= :fromInclusive
              and t.createdAt < :toExclusive
              and c.deletedAt is null
            order by t.createdAt desc
            """)
    List<CreditCollectionRowResponse> findCollectionsByBusinessIdAndTxnTypeAndCreatedAtRange(
            @Param("businessId") String businessId,
            @Param("txnType") String txnType,
            @Param("fromInclusive") Instant fromInclusive,
            @Param("toExclusive") Instant toExclusive,
            Pageable pageable
    );

    /** Movement sync (ADR 0078): this side's rows of {@code origin} after a (created_at, id) cursor, oldest first. */
    @org.springframework.data.jpa.repository.Query("""
            select t from CreditTransaction t
            where t.businessId = :businessId
              and t.origin = :origin
              and t.createdAt >= :floor
              and (t.createdAt > :afterAt or (t.createdAt = :afterAt and t.id > :afterId))
            order by t.createdAt asc, t.id asc
            """)
    java.util.List<CreditTransaction> findMovementsAfter(
            @org.springframework.data.repository.query.Param("businessId") String businessId,
            @org.springframework.data.repository.query.Param("origin") String origin,
            @org.springframework.data.repository.query.Param("floor") java.time.Instant floor,
            @org.springframework.data.repository.query.Param("afterAt") java.time.Instant afterAt,
            @org.springframework.data.repository.query.Param("afterId") String afterId,
            org.springframework.data.domain.Pageable pageable
    );

    /** Till: rows written here since the cut-over that the cloud has not confirmed yet. */
    @org.springframework.data.jpa.repository.Query("""
            select t from CreditTransaction t
            where t.businessId = :businessId
              and t.origin = 'local'
              and t.syncedAt is null
              and t.createdAt >= :floor
            order by t.createdAt asc, t.id asc
            """)
    java.util.List<CreditTransaction> findUnsyncedLocal(
            @org.springframework.data.repository.query.Param("businessId") String businessId,
            @org.springframework.data.repository.query.Param("floor") java.time.Instant floor,
            org.springframework.data.domain.Pageable pageable
    );

    /** F-06 reconciliation: signed movement sum and rows whose legacy delta is unknown. */
    @Query("""
            select t.creditAccountId, coalesce(sum(t.delta), 0),
                   sum(case when t.delta is null then 1 else 0 end)
            from CreditTransaction t
            where t.businessId = :businessId
            group by t.creditAccountId
            """)
    List<Object[]> sumDeltaAndCountMissingForBusiness(@Param("businessId") String businessId);
}
