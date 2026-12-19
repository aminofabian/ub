package zelisline.ub.credits.repository;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import jakarta.persistence.LockModeType;
import zelisline.ub.credits.domain.CreditAccount;

public interface CreditAccountRepository extends JpaRepository<CreditAccount, String> {

    Optional<CreditAccount> findByCustomerIdAndBusinessId(String customerId, String businessId);

    List<CreditAccount> findByCustomerIdIn(Collection<String> customerIds);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from CreditAccount c where c.id = :id and c.businessId = :businessId")
    Optional<CreditAccount> findByIdAndBusinessIdForUpdate(
            @Param("id") String id,
            @Param("businessId") String businessId
    );

    Optional<CreditAccount> findByIdAndBusinessId(String id, String businessId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from CreditAccount c where c.customerId = :customerId and c.businessId = :businessId")
    Optional<CreditAccount> findByCustomerIdAndBusinessIdForUpdate(
            @Param("customerId") String customerId,
            @Param("businessId") String businessId
    );

    /**
     * Accounts considered "overdue" by the reminder sweep: a positive open balance, no activity
     * since {@code staleBefore}, opted-in to reminders. Falls back to {@code createdAt} for
     * accounts that have never seen movement so the sweep covers freshly-funded tabs too.
     */
    @Query("""
            select c from CreditAccount c
            where c.balanceOwed > :minOwed
              and c.remindersOptOut = false
              and coalesce(c.lastActivityAt, c.createdAt) < :staleBefore
            order by coalesce(c.lastActivityAt, c.createdAt) asc
            """)
    List<CreditAccount> findOverdueForReminder(
            @Param("minOwed") BigDecimal minOwed,
            @Param("staleBefore") Instant staleBefore
    );

    /**
     * Accounts eligible for a recurring balance reminder: positive balance, opted-in,
     * reminder count below the cap, and either never reminded or last reminder older than
     * {@code staleBefore}.
     */
    @Query("""
            select c from CreditAccount c
            where c.balanceOwed >= :minOwed
              and c.remindersOptOut = false
              and c.balanceReminderCount < :maxCount
              and (c.lastBalanceReminderAt is null or c.lastBalanceReminderAt < :staleBefore)
            order by c.lastBalanceReminderAt asc
            """)
    List<CreditAccount> findEligibleForBalanceReminder(
            @Param("minOwed") BigDecimal minOwed,
            @Param("staleBefore") Instant staleBefore,
            @Param("maxCount") int maxCount
    );

    @Query("""
            select c from CreditAccount c
            where c.businessId = :businessId
              and c.balanceOwed > 0
            order by c.balanceOwed desc
            """)
    List<CreditAccount> findOutstandingByBusinessId(@Param("businessId") String businessId);

    List<CreditAccount> findByBusinessIdOrderById(String businessId);

    @Query("""
            select distinct c.businessId
            from CreditAccount c
            where c.balanceOwed > 0
            """)
    List<String> findDistinctBusinessIdsWithOutstanding();

    @Query("""
            select coalesce(sum(c.balanceOwed), 0)
            from CreditAccount c
            where c.businessId = :businessId
              and c.balanceOwed > 0
            """)
    BigDecimal sumOutstandingBalanceByBusinessId(@Param("businessId") String businessId);

    @Query("""
            select count(c)
            from CreditAccount c
            where c.businessId = :businessId
              and c.balanceOwed > 0
            """)
    long countOutstandingByBusinessId(@Param("businessId") String businessId);

    /** Cut-over (ADR 0078 §3): every account of the business, locked, so the compared totals are a clean cut. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from CreditAccount c where c.businessId = :businessId order by c.id")
    List<CreditAccount> findByBusinessIdForUpdate(@Param("businessId") String businessId);

    /** D2/D6: negative wallet or points, or a tab over its limit — possible only from received movements. */
    @Query("""
            select c from CreditAccount c
            where c.businessId = :businessId
              and (c.walletBalance < 0 or c.loyaltyPoints < 0
                   or (c.creditLimit is not null and c.balanceOwed > c.creditLimit)
                   or ((c.balanceOwed <> 0 or c.walletBalance <> 0 or c.loyaltyPoints <> 0)
                       and exists (select 1 from Customer x
                                   where x.id = c.customerId and x.deletedAt is not null)))
            order by c.updatedAt desc
            """)
    List<CreditAccount> findFlaggedForMovementSync(
            @Param("businessId") String businessId,
            org.springframework.data.domain.Pageable pageable);
}
