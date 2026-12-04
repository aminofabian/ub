package zelisline.ub.desktop.license;

import java.time.Instant;
import java.util.List;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** History of license tokens issued from the Super Admin console. */
public interface DesktopLicenseIssueRepository extends JpaRepository<DesktopLicenseIssue, String> {

    /** Newest issues first (the console's "Recent licenses" list). */
    List<DesktopLicenseIssue> findAllByOrderByCreatedAtDesc(Pageable pageable);

    /** Every token issued for a machine, newest first (per-install history). */
    List<DesktopLicenseIssue> findAllByMachineFingerprintOrderByCreatedAtDesc(
            String machineFingerprint,
            Pageable pageable);

    /**
     * Licences for this machine and shop that are still valid, longest-lasting
     * first (perpetual first) — a paid renewal extends from the end of the
     * best one (ADR 0073).
     */
    @Query("""
        select i from DesktopLicenseIssue i
         where i.machineFingerprint = :fingerprint
           and lower(i.businessName) = lower(:businessName)
           and (i.expiresAt is null or i.expiresAt > :now)
         order by case when i.expiresAt is null then 0 else 1 end, i.expiresAt desc
        """)
    List<DesktopLicenseIssue> findActiveForMachineAndBusiness(
            @Param("fingerprint") String fingerprint,
            @Param("businessName") String businessName,
            @Param("now") Instant now);

    /** Tokens for a machine that are still valid (perpetual, or not yet expired). */
    @Query("""
        select count(i) from DesktopLicenseIssue i
         where i.machineFingerprint = :fingerprint
           and (i.expiresAt is null or i.expiresAt > :now)
        """)
    long countActiveByMachineFingerprint(
            @Param("fingerprint") String fingerprint,
            @Param("now") Instant now);
}
