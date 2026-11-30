package zelisline.ub.till.repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

import zelisline.ub.till.domain.TillPrinterStatus;

public interface TillPrinterStatusRepository extends JpaRepository<TillPrinterStatus, String> {

    Optional<TillPrinterStatus> findByBusinessIdAndDeviceKey(String businessId, String deviceKey);

    List<TillPrinterStatus> findByBusinessIdOrderByReportedAtDesc(String businessId);

    /** Every till that reported since {@code since} — the super-admin summary. */
    List<TillPrinterStatus> findByReportedAtGreaterThanEqual(Instant since);
}
