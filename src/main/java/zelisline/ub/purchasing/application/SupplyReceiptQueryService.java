package zelisline.ub.purchasing.application;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import lombok.RequiredArgsConstructor;
import zelisline.ub.purchasing.PurchasingConstants;
import zelisline.ub.purchasing.api.dto.PathBSupplyListRow;
import zelisline.ub.purchasing.api.dto.SupplyPaymentHistoryRow;
import zelisline.ub.purchasing.domain.GoodsReceipt;
import zelisline.ub.purchasing.domain.RawPurchaseSession;
import zelisline.ub.purchasing.domain.SupplierInvoice;
import zelisline.ub.purchasing.domain.SupplierPayment;
import zelisline.ub.purchasing.domain.SupplierPaymentAllocation;
import zelisline.ub.purchasing.repository.GoodsReceiptRepository;
import zelisline.ub.purchasing.repository.RawPurchaseSessionRepository;
import zelisline.ub.purchasing.repository.SupplierInvoiceLineRepository;
import zelisline.ub.purchasing.repository.SupplierInvoiceRepository;
import zelisline.ub.purchasing.repository.SupplierPaymentAllocationRepository;
import zelisline.ub.purchasing.repository.SupplierPaymentRepository;
import zelisline.ub.suppliers.domain.Supplier;
import zelisline.ub.suppliers.repository.SupplierRepository;

@Service
@RequiredArgsConstructor
public class SupplyReceiptQueryService {

    private static final BigDecimal MONEY = new BigDecimal("0.01");

    private final SupplierInvoiceRepository supplierInvoiceRepository;
    private final SupplierInvoiceLineRepository supplierInvoiceLineRepository;
    private final SupplierPaymentAllocationRepository allocationRepository;
    private final SupplierPaymentRepository supplierPaymentRepository;
    private final SupplierRepository supplierRepository;
    private final RawPurchaseSessionRepository rawPurchaseSessionRepository;
    private final GoodsReceiptRepository goodsReceiptRepository;
    private final PathBAssociatedCostService pathBAssociatedCostService;

    @Transactional(readOnly = true)
    public List<PathBSupplyListRow> listPathBSupplies(String businessId, String branchId) {
        List<SupplierInvoice> invs = supplierInvoiceRepository
                .findByBusinessIdAndStatusOrderByCreatedAtDescIdDesc(
                        businessId, PurchasingConstants.INVOICE_POSTED)
                .stream()
                .filter(SupplyReceiptQueryService::isSupplyBoardInvoice)
                .toList();
        if (invs.isEmpty()) {
            return List.of();
        }

        Set<String> sessionIds = new HashSet<>();
        Set<String> grnIds = new HashSet<>();
        for (SupplierInvoice inv : invs) {
            if (hasText(inv.getRawPurchaseSessionId())) {
                sessionIds.add(inv.getRawPurchaseSessionId());
            }
            if (hasText(inv.getGoodsReceiptId())) {
                grnIds.add(inv.getGoodsReceiptId());
            }
        }

        Map<String, String> branchBySessionId = new HashMap<>();
        if (!sessionIds.isEmpty()) {
            for (RawPurchaseSession session : rawPurchaseSessionRepository.findAllById(sessionIds)) {
                if (businessId.equals(session.getBusinessId())) {
                    branchBySessionId.put(session.getId(), session.getBranchId());
                }
            }
        }

        Map<String, String> branchByGrnId = new HashMap<>();
        if (!grnIds.isEmpty()) {
            for (GoodsReceipt grn : goodsReceiptRepository.findAllById(grnIds)) {
                if (businessId.equals(grn.getBusinessId())) {
                    branchByGrnId.put(grn.getId(), grn.getBranchId());
                }
            }
        }

        String branchFilter = branchId != null ? branchId.trim() : "";
        Set<String> supplierIds = invs.stream().map(SupplierInvoice::getSupplierId).collect(Collectors.toSet());
        Map<String, Supplier> supMap = supplierRepository.findAllById(supplierIds).stream()
                .filter(s -> businessId.equals(s.getBusinessId()))
                .collect(Collectors.toMap(Supplier::getId, s -> s, (a, b) -> a));

        Map<String, BigDecimal> extrasBySession =
                pathBAssociatedCostService.sumBySessionIds(businessId, sessionIds);

        List<PathBSupplyListRow> rows = new ArrayList<>(invs.size());
        for (SupplierInvoice inv : invs) {
            String rowBranchId = resolveBranchId(inv, branchBySessionId, branchByGrnId);
            if (!branchFilter.isEmpty() && !branchFilter.equals(rowBranchId)) {
                continue;
            }
            Supplier sup = supMap.get(inv.getSupplierId());
            String supName;
            if (sup == null) {
                supName = "Unknown supplier";
            } else if (sup.getDeletedAt() != null) {
                String base = sup.getName() == null || sup.getName().isBlank() ? "Supplier" : sup.getName().trim();
                supName = base + " (deleted)";
            } else {
                supName = sup.getName();
            }
            long cnt = supplierInvoiceLineRepository.countByInvoiceId(inv.getId());
            BigDecimal extras = BigDecimal.ZERO;
            if (hasText(inv.getRawPurchaseSessionId())) {
                extras = extrasBySession
                        .getOrDefault(inv.getRawPurchaseSessionId(), BigDecimal.ZERO)
                        .setScale(2, RoundingMode.HALF_UP);
            }
            BigDecimal grand = inv.getGrandTotal()
                    .add(extras)
                    .setScale(2, RoundingMode.HALF_UP);
            // Payments recorded on this side, plus (desktop till) what was paid
            // online — the till does not hold online payment rows (ADR 0071).
            BigDecimal paid = nz(allocationRepository.sumAmountBySupplierInvoiceId(inv.getId()))
                    .add(nz(inv.getCloudAmountPaid()))
                    .setScale(2, RoundingMode.HALF_UP);
            BigDecimal open = grand.subtract(paid).setScale(2, RoundingMode.HALF_UP);
            String status = paymentStatus(open, paid);
            String source = hasText(inv.getRawPurchaseSessionId()) ? "path_b" : "path_a";
            rows.add(new PathBSupplyListRow(
                    inv.getId(),
                    inv.getSupplierId(),
                    supName,
                    inv.getInvoiceNumber(),
                    inv.getCreatedAt(),
                    inv.getInvoiceDate(),
                    (int) cnt,
                    grand,
                    paid,
                    open,
                    status,
                    rowBranchId,
                    source));
        }
        return rows;
    }

    @Transactional(readOnly = true)
    public List<PathBSupplyListRow> listPathBSupplies(String businessId) {
        return listPathBSupplies(businessId, null);
    }

    @Transactional(readOnly = true)
    public List<SupplyPaymentHistoryRow> paymentHistoryForSupplyInvoice(String businessId, String invoiceId) {
        SupplierInvoice inv = supplierInvoiceRepository.findByIdAndBusinessId(invoiceId, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Invoice not found"));
        if (!isSupplyBoardInvoice(inv)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Not a supply invoice");
        }
        List<SupplierPaymentAllocation> allocs = allocationRepository.findBySupplierInvoiceIdOrderByCreatedAtAsc(invoiceId);
        if (allocs.isEmpty()) {
            return List.of();
        }
        Set<String> paymentIds = allocs.stream().map(SupplierPaymentAllocation::getSupplierPaymentId).collect(Collectors.toSet());
        List<SupplierPayment> pays = supplierPaymentRepository.findAllById(paymentIds);
        Map<String, SupplierPayment> byPayId = new HashMap<>();
        for (SupplierPayment p : pays) {
            if (businessId.equals(p.getBusinessId())) {
                byPayId.put(p.getId(), p);
            }
        }
        List<SupplyPaymentHistoryRow> out = new ArrayList<>();
        for (SupplierPaymentAllocation a : allocs) {
            SupplierPayment p = byPayId.get(a.getSupplierPaymentId());
            if (p == null) {
                continue;
            }
            out.add(new SupplyPaymentHistoryRow(
                    p.getId(),
                    a.getId(),
                    p.getPaidAt(),
                    p.getPaymentMethod(),
                    p.getAmount().setScale(2, RoundingMode.HALF_UP),
                    a.getAmount().setScale(2, RoundingMode.HALF_UP),
                    p.getReference(),
                    p.getNotes()));
        }
        return out;
    }

    private static boolean isSupplyBoardInvoice(SupplierInvoice inv) {
        return hasText(inv.getRawPurchaseSessionId()) || hasText(inv.getGoodsReceiptId());
    }

    private static String resolveBranchId(
            SupplierInvoice inv,
            Map<String, String> branchBySessionId,
            Map<String, String> branchByGrnId
    ) {
        if (hasText(inv.getRawPurchaseSessionId())) {
            return branchBySessionId.get(inv.getRawPurchaseSessionId());
        }
        if (hasText(inv.getGoodsReceiptId())) {
            return branchByGrnId.get(inv.getGoodsReceiptId());
        }
        return null;
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private static String paymentStatus(BigDecimal open, BigDecimal paid) {
        if (open.compareTo(MONEY) <= 0) {
            return "PAID";
        }
        if (paid.compareTo(MONEY) <= 0) {
            return "UNPAID";
        }
        return "PARTIAL";
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }
}
