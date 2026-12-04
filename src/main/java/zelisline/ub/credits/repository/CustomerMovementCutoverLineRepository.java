package zelisline.ub.credits.repository;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import zelisline.ub.credits.domain.CustomerMovementCutoverLine;

public interface CustomerMovementCutoverLineRepository extends JpaRepository<CustomerMovementCutoverLine, String> {

    List<CustomerMovementCutoverLine> findByBusinessIdOrderByCustomerNameAsc(String businessId);

    @Modifying
    @Query("delete from CustomerMovementCutoverLine l where l.businessId = :businessId")
    int deleteByBusinessId(@Param("businessId") String businessId);
}
