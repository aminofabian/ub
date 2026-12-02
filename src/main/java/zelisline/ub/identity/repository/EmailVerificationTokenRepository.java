package zelisline.ub.identity.repository;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import zelisline.ub.identity.domain.EmailVerificationToken;

public interface EmailVerificationTokenRepository extends JpaRepository<EmailVerificationToken, String> {

    Optional<EmailVerificationToken> findByTokenHashAndUsedAtIsNull(String tokenHash);

    List<EmailVerificationToken> findByOtpHashAndUsedAtIsNull(String otpHash);

    /**
     * Unused, unexpired rows with a 6-digit code for this address, limited to one shop
     * when {@code businessId} is not null. Used to check a code and to count wrong guesses.
     */
    @Query("""
           select t from EmailVerificationToken t, User u
            where u.id = t.userId
              and lower(u.email) = :email
              and u.deletedAt is null
              and (:businessId is null or u.businessId = :businessId)
              and t.usedAt is null
              and t.otpHash is not null
              and t.expiresAt > :now
           """)
    List<EmailVerificationToken> findLiveOtpRowsForEmail(
            @Param("email") String email,
            @Param("businessId") String businessId,
            @Param("now") java.time.Instant now);

    @Modifying
    @Query("""
           update EmailVerificationToken t
              set t.otpFailedAttempts = t.otpFailedAttempts + 1
            where t.id in :ids
           """)
    int incrementOtpFailedAttempts(@Param("ids") List<String> ids);

    @Modifying
    @Query("""
           delete from EmailVerificationToken t
            where t.userId = :userId and t.usedAt is null
           """)
    void deleteUnusedByUserId(@Param("userId") String userId);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("delete from EmailVerificationToken t where t.userId in :userIds")
    void deleteAllByUserIdIn(@Param("userIds") List<String> userIds);
}
