package zelisline.ub.transport.repository;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

import zelisline.ub.transport.domain.Route;

public interface RouteRepository extends JpaRepository<Route, String> {

    Optional<Route> findByIdAndBusinessId(String id, String businessId);

    List<Route> findByBusinessIdAndActiveTrueOrderByNameAsc(String businessId);

    List<Route> findByBusinessIdAndBranchIdAndActiveTrueOrderByNameAsc(String businessId, String branchId);

    long countByBusinessIdAndActiveTrue(String businessId);
}
