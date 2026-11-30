package zelisline.ub.sales.repository;

import java.time.Instant;
import java.util.List;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import zelisline.ub.sales.domain.ShiftTillTransfer;

public interface ShiftTillTransferRepository extends JpaRepository<ShiftTillTransfer, String> {

    /**
     * Moves away from a till at or after a moment, earliest first. The first one is the move of
     * whichever shift was on that till at that moment (if one was).
     */
    @Query("""
            select t from ShiftTillTransfer t
             where t.businessId = :businessId
               and t.branchId = :branchId
               and t.fromTillKey = :fromTillKey
               and t.transferredAt >= :at
             order by t.transferredAt asc
            """)
    List<ShiftTillTransfer> findMovesAwayFromTillSince(
            @Param("businessId") String businessId,
            @Param("branchId") String branchId,
            @Param("fromTillKey") String fromTillKey,
            @Param("at") Instant at,
            Pageable pageable
    );

    List<ShiftTillTransfer> findByShiftIdOrderByTransferredAtAsc(String shiftId);
}
