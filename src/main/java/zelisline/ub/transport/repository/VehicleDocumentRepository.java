package zelisline.ub.transport.repository;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

import zelisline.ub.transport.domain.VehicleDocument;

public interface VehicleDocumentRepository extends JpaRepository<VehicleDocument, String> {

    List<VehicleDocument> findByBusinessIdAndVehicleIdAndActiveTrueOrderByDocTypeAsc(String businessId, String vehicleId);

    List<VehicleDocument> findByBusinessIdAndActiveTrue(String businessId);

    List<VehicleDocument> findByBusinessIdAndActiveTrueAndExpiresOnBetween(
            String businessId, LocalDate from, LocalDate to);

    List<VehicleDocument> findByBusinessIdAndActiveTrueAndExpiresOnBefore(String businessId, LocalDate date);

    Optional<VehicleDocument> findByIdAndBusinessId(String id, String businessId);
}
