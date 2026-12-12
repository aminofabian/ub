package zelisline.ub.transport.repository;

import org.springframework.data.jpa.repository.JpaRepository;

import zelisline.ub.transport.domain.TransportSettings;

public interface TransportSettingsRepository extends JpaRepository<TransportSettings, String> {
}
