package zelisline.ub.transport.repository;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

import zelisline.ub.transport.domain.RouteStage;

public interface RouteStageRepository extends JpaRepository<RouteStage, String> {

    List<RouteStage> findByBusinessIdAndRouteIdOrderBySequenceAsc(String businessId, String routeId);

    Optional<RouteStage> findByIdAndBusinessId(String id, String businessId);

    Optional<RouteStage> findByBusinessIdAndRouteIdAndSequence(String businessId, String routeId, int sequence);

    long countByRouteId(String routeId);

    long countByBusinessId(String businessId);
}
