package zelisline.ub.platform.installs;

import java.time.Instant;
import java.util.List;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

/** Desktop installs that have checked in with the platform, newest presence first. */
public interface DesktopInstallRepository extends JpaRepository<DesktopInstall, String> {

    /** The console's install list, most recently seen first. */
    List<DesktopInstall> findAllByOrderByLastSeenAtDesc(Pageable pageable);

    /** Installs connected to one cloud business (super-admin printer view). */
    List<DesktopInstall> findByCloudBusinessIdOrderByLastSeenAtDesc(String cloudBusinessId);

    /** Connected installs seen since {@code since} (super-admin printer summary). */
    List<DesktopInstall> findByCloudBusinessIdIsNotNullAndLastSeenAtGreaterThanEqual(Instant since);
}
