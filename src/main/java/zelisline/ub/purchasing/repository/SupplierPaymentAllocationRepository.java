package zelisline.ub.purchasing.repository;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import zelisline.ub.purchasing.domain.SupplierPaymentAllocation;

public interface SupplierPaymentAllocationRepository extends JpaRepository<SupplierPaymentAllocation, String> {

    @Query("select coalesce(sum(a.amount), 0) from SupplierPaymentAllocation a where a.supplierInvoiceId = :invId")
    java.math.BigDecimal sumAmountBySupplierInvoiceId(@Param("invId") String supplierInvoiceId);

    List<SupplierPaymentAllocation> findBySupplierInvoiceIdOrderByCreatedAtAsc(String supplierInvoiceId);

    List<SupplierPaymentAllocation> findBySupplierPaymentIdIn(java.util.Collection<String> supplierPaymentIds);

    /**
     * Paid total per bill for the given bills of one business — every bill the
     * business owns comes back, with 0 when nothing is allocated, so a till can
     * tell "unpaid online" from "unknown online". Rows: [invoiceId, paid].
     */
    @Query("""
            select i.id, coalesce(sum(a.amount), 0)
              from SupplierInvoice i
              left join SupplierPaymentAllocation a on a.supplierInvoiceId = i.id
             where i.businessId = :businessId
               and i.id in :ids
             group by i.id
            """)
    List<Object[]> sumPaidByInvoiceIds(
            @Param("businessId") String businessId,
            @Param("ids") java.util.Collection<String> invoiceIds);
}
