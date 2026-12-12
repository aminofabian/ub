package zelisline.ub.transport.repository;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

import zelisline.ub.transport.domain.VehicleOwner;

public interface VehicleOwnerRepository extends JpaRepository<VehicleOwner, String> {

    List<VehicleOwner> findByBusinessIdAndActiveTrueOrderByNameAsc(String businessId);

    java.util.Optional<VehicleOwner> findByIdAndBusinessId(String id, String businessId);
}
