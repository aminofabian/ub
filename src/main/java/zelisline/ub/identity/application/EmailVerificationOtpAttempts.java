package zelisline.ub.identity.application;

import java.util.List;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import lombok.RequiredArgsConstructor;
import zelisline.ub.identity.repository.EmailVerificationTokenRepository;

/**
 * Counts wrong 6-digit codes in its own transaction, so the count survives the
 * 401 that rolls back the verify-email request (ADR 0069).
 */
@Component
@RequiredArgsConstructor
public class EmailVerificationOtpAttempts {

    private final EmailVerificationTokenRepository repository;

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordFailure(List<String> tokenIds) {
        if (tokenIds == null || tokenIds.isEmpty()) {
            return;
        }
        repository.incrementOtpFailedAttempts(tokenIds);
    }
}
