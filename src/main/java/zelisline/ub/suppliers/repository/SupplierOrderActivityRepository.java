package zelisline.ub.suppliers.repository;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

import zelisline.ub.suppliers.domain.SupplierOrderActivity;

public interface SupplierOrderActivityRepository extends JpaRepository<SupplierOrderActivity, String> {

    List<SupplierOrderActivity> findByBusinessIdAndPurchaseOrderIdOrderByCreatedAtAscIdAsc(
            String businessId, String purchaseOrderId);

    long countByBusinessIdAndSupplierId(String businessId, String supplierId);

    boolean existsByBusinessIdAndPurchaseOrderIdAndEvent(
            String businessId, String purchaseOrderId, String event);
}
