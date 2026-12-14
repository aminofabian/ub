package zelisline.ub.transport.repository;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import zelisline.ub.transport.domain.FareRule;

public interface FareRuleRepository extends JpaRepository<FareRule, String> {

    List<FareRule> findByBusinessIdAndRouteIdOrderByFromStageIdAscToStageIdAsc(String businessId, String routeId);

    List<FareRule> findByBusinessIdAndRouteIdAndActiveTrue(String businessId, String routeId);

    Optional<FareRule> findByIdAndBusinessId(String id, String businessId);

    boolean existsByFromStageIdOrToStageId(String fromStageId, String toStageId);

    long countByBusinessIdAndActiveTrue(String businessId);

    /**
     * The rules in force for one pair on one date, newest window first. A pair has at most one live
     * rule per category, so this returns zero, one, or a handful of categories to choose between.
     */
    @Query("""
            select f from FareRule f
            where f.businessId = :businessId
              and f.routeId = :routeId
              and f.active = true
              and f.fromStageId = :from
              and f.toStageId = :to
              and f.validFrom <= :date
              and (f.validTo is null or f.validTo >= :date)
            order by f.validFrom desc
            """)
    List<FareRule> findLiveForPair(
            @Param("businessId") String businessId,
            @Param("routeId") String routeId,
            @Param("from") String fromStageId,
            @Param("to") String toStageId,
            @Param("date") LocalDate date);
}
