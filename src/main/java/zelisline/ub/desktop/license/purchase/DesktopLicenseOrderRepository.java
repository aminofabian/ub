package zelisline.ub.desktop.license.purchase;

import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import jakarta.persistence.LockModeType;

public interface DesktopLicenseOrderRepository extends JpaRepository<DesktopLicenseOrder, String> {

    Optional<DesktopLicenseOrder> findByIdAndBusinessId(String id, String businessId);

    Optional<DesktopLicenseOrder> findByPayTokenHash(String payTokenHash);

    /** Serialises payment confirmations for one order (two callbacks must not issue twice). */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from DesktopLicenseOrder o where o.id = :id")
    Optional<DesktopLicenseOrder> findByIdForUpdate(@Param("id") String id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from DesktopLicenseOrder o where o.payTokenHash = :hash")
    Optional<DesktopLicenseOrder> findByPayTokenHashForUpdate(@Param("hash") String hash);

    Optional<DesktopLicenseOrder> findByMpesaReceipt(String mpesaReceipt);

    /**
     * Claim the link for one M-Pesa prompt: only from AWAITING_PAYMENT and
     * under the attempt cap. Committed before the prompt is sent, so no row
     * lock is held while Safaricom answers. 1 = claimed.
     */
    @org.springframework.data.jpa.repository.Modifying
    @Query("""
            update DesktopLicenseOrder o
               set o.status = zelisline.ub.desktop.license.purchase.DesktopLicenseOrderStatus.PAYING,
                   o.paymentStartedAt = :now,
                   o.payAttempts = o.payAttempts + 1,
                   o.phoneNumber = :phone,
                   o.updatedAt = :now
             where o.id = :id
               and o.status = zelisline.ub.desktop.license.purchase.DesktopLicenseOrderStatus.AWAITING_PAYMENT
               and o.payAttempts < :maxAttempts
            """)
    int claimForPayment(
            @Param("id") String id,
            @Param("phone") String phone,
            @Param("now") java.time.Instant now,
            @Param("maxAttempts") int maxAttempts);
}
