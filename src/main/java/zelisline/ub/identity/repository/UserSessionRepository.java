package zelisline.ub.identity.repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import zelisline.ub.identity.domain.UserSession;

public interface UserSessionRepository extends JpaRepository<UserSession, String> {

    /** One user agent a user signed in with, for the super-admin device view. */
    interface DeviceUsageRow {
        String getBusinessId();

        String getUserId();

        String getUserAgent();

        Instant getFirstSeenAt();

        Instant getLastSeenAt();

        Long getSessionCount();
    }

    @Query("""
        select s.businessId as businessId, s.userId as userId, s.userAgent as userAgent,
               min(s.issuedAt) as firstSeenAt, max(s.lastSeenAt) as lastSeenAt,
               count(s) as sessionCount
          from UserSession s
         where s.lastSeenAt >= :since
         group by s.businessId, s.userId, s.userAgent
        """)
    List<DeviceUsageRow> findDeviceUsageSince(@Param("since") Instant since);

    @Query("""
        select s.businessId as businessId, s.userId as userId, s.userAgent as userAgent,
               min(s.issuedAt) as firstSeenAt, max(s.lastSeenAt) as lastSeenAt,
               count(s) as sessionCount
          from UserSession s
         where s.businessId = :businessId
           and s.lastSeenAt >= :since
         group by s.businessId, s.userId, s.userAgent
        """)
    List<DeviceUsageRow> findDeviceUsageForBusinessSince(
            @Param("businessId") String businessId,
            @Param("since") Instant since);

    Optional<UserSession> findByAccessTokenJtiAndRevokedAtIsNull(String accessTokenJti);

    Optional<UserSession> findByAccessTokenJti(String accessTokenJti);

    Optional<UserSession> findByPreviousAccessTokenJtiAndRevokedAtIsNull(String previousAccessTokenJti);

    Optional<UserSession> findByRefreshTokenHash(String refreshTokenHash);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT s FROM UserSession s WHERE s.refreshTokenHash = :hash")
    Optional<UserSession> findByRefreshTokenHashForUpdate(@Param("hash") String hash);

    @Modifying
    @Query("""
        update UserSession s
           set s.revokedAt = :revokedAt
         where s.userId = :userId
           and s.revokedAt is null
        """)
    int revokeAllActiveForUser(@Param("userId") String userId, @Param("revokedAt") Instant revokedAt);

    @Modifying
    @Query("""
        update UserSession s
           set s.revokedAt = :revokedAt
         where s.businessId = :businessId
           and s.revokedAt is null
        """)
    int revokeAllActiveForBusiness(
            @Param("businessId") String businessId,
            @Param("revokedAt") Instant revokedAt);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
        update UserSession s
           set s.lastSeenAt = :seenAt
         where s.accessTokenJti = :jti
           and s.revokedAt is null
           and (s.lastSeenAt is null or s.lastSeenAt < :threshold)
        """)
    int touchLastSeenIfStale(
            @Param("jti") String jti,
            @Param("seenAt") Instant seenAt,
            @Param("threshold") Instant threshold);
}
