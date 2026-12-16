package zelisline.ub.tenancy.repository;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

import zelisline.ub.tenancy.domain.SignupBlacklistEntry;
import zelisline.ub.tenancy.domain.SignupBlacklistKind;

public interface SignupBlacklistRepository extends JpaRepository<SignupBlacklistEntry, String> {

    boolean existsByKindAndValue(SignupBlacklistKind kind, String value);

    List<SignupBlacklistEntry> findBySourceBusinessId(String sourceBusinessId);

    List<SignupBlacklistEntry> findByKindAndValue(SignupBlacklistKind kind, String value);
}
