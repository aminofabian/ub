package zelisline.ub.purchasing.application;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import lombok.RequiredArgsConstructor;
import zelisline.ub.catalog.domain.Item;
import zelisline.ub.catalog.repository.ItemRepository;
import zelisline.ub.inventory.domain.SupplyBatch;
import zelisline.ub.inventory.domain.SupplyBatchExpense;
import zelisline.ub.inventory.repository.SupplyBatchExpenseRepository;
import zelisline.ub.inventory.repository.SupplyBatchRepository;
import zelisline.ub.purchasing.PurchasingConstants;
import zelisline.ub.purchasing.api.dto.PatchPathBSupplyInvoiceRequest;
import zelisline.ub.purchasing.api.dto.PathBSupplyExpenseDto;
import zelisline.ub.purchasing.api.dto.PathBSupplyInvoiceDetailDto;
import zelisline.ub.purchasing.api.dto.PathBSupplyInvoiceLineDto;
import zelisline.ub.purchasing.domain.GoodsReceipt;
import zelisline.ub.purchasing.domain.RawPurchaseLine;
import zelisline.ub.purchasing.domain.RawPurchaseSession;
import zelisline.ub.purchasing.domain.SupplierInvoice;
import zelisline.ub.purchasing.domain.SupplierInvoiceLine;
import zelisline.ub.purchasing.repository.GoodsReceiptRepository;
import zelisline.ub.purchasing.repository.RawPurchaseLineRepository;
import zelisline.ub.purchasing.repository.RawPurchaseSessionRepository;
import zelisline.ub.purchasing.repository.SupplierInvoiceLineRepository;
import zelisline.ub.purchasing.repository.SupplierInvoiceRepository;
import zelisline.ub.purchasing.repository.SupplierPaymentAllocationRepository;
import zelisline.ub.suppliers.domain.Supplier;
import zelisline.ub.suppliers.repository.SupplierRepository;

@Service
@RequiredArgsConstructor
public class SupplyInvoiceEditService {

    private static final BigDecimal MONEY = new BigDecimal("0.01");

    private final SupplierInvoiceRepository supplierInvoiceRepository;
    private final SupplierInvoiceLineRepository supplierInvoiceLineRepository;
    private final SupplierPaymentAllocationRepository allocationRepository;
    private final SupplierRepository supplierRepository;
    private final PathBPurchaseService pathBPurchaseService;
    private final RawPurchaseLineRepository rawPurchaseLineRepository;
    private final RawPurchaseSessionRepository rawPurchaseSessionRepository;
    private final GoodsReceiptRepository goodsReceiptRepository;
    private final SupplyBatchRepository supplyBatchRepository;
    private final SupplyBatchExpenseRepository supplyBatchExpenseRepository;
    private final PathBAssociatedCostService pathBAssociatedCostService;
    private final ItemRepository itemRepository;

    @Transactional(readOnly = true)
    public PathBSupplyInvoiceDetailDto getPathBInvoiceDetail(String businessId, String invoiceId) {
        SupplierInvoice inv = supplierInvoiceRepository.findByIdAndBusinessId(invoiceId, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Invoice not found"));
        requireSupplyBoardInvoice(inv);
        return toDetail(businessId, inv);
    }

    @Transactional
    public PathBSupplyInvoiceDetailDto patchPathBInvoice(
            String businessId,
            String invoiceId,
            PatchPathBSupplyInvoiceRequest req
    ) {
        SupplierInvoice inv = supplierInvoiceRepository.findByIdAndBusinessId(invoiceId, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Invoice not found"));
        requireSupplyBoardInvoice(inv);
        if (!PurchasingConstants.INVOICE_POSTED.equals(inv.getStatus())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Only posted invoices can be edited");
        }
        boolean pathB = isPathB(inv);
        if (req.lines() != null && !req.lines().isEmpty()) {
            if (!pathB) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "Order delivery invoices can only update the bill header from Supplies");
            }
            BigDecimal paid = nz(allocationRepository.sumAmountBySupplierInvoiceId(invoiceId))
                    .add(nz(inv.getCloudAmountPaid()));
            if (paid.compareTo(MONEY) >= 0) {
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT,
                        "Remove payments from this invoice before editing quantities or line amounts, or update header only");
            }
            pathBPurchaseService.rebalancePostedSupplyInvoiceLines(businessId, invoiceId, req.lines());
            inv = supplierInvoiceRepository.findByIdAndBusinessId(invoiceId, businessId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Invoice not found"));
        }
        String trimmedNo = req.invoiceNumber().trim();
        if (trimmedNo.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invoice number is required");
        }
        if (!trimmedNo.equals(inv.getInvoiceNumber())
                && supplierInvoiceRepository.existsByBusinessIdAndInvoiceNumberAndIdNot(
                        businessId, trimmedNo, inv.getId())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Invoice number already exists");
        }
        inv.setInvoiceNumber(trimmedNo);
        inv.setInvoiceDate(req.invoiceDate());
        inv.setDueDate(req.dueDate());
        String notes = req.notes();
        inv.setNotes(notes == null || notes.isBlank() ? null : notes.trim());
        try {
            supplierInvoiceRepository.save(inv);
        } catch (DataIntegrityViolationException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Invoice number already exists");
        }
        return toDetail(businessId, inv);
    }

    private PathBSupplyInvoiceDetailDto toDetail(String businessId, SupplierInvoice inv) {
        Supplier sup = supplierRepository.findById(inv.getSupplierId()).orElse(null);
        if (sup != null && !businessId.equals(sup.getBusinessId())) {
            sup = null;
        }
        String supName;
        if (sup == null) {
            supName = "Unknown supplier";
        } else if (sup.getDeletedAt() != null) {
            String base = sup.getName() == null || sup.getName().isBlank() ? "Supplier" : sup.getName().trim();
            supName = base + " (deleted)";
        } else {
            supName = sup.getName();
        }
        BigDecimal grand = pathBAssociatedCostService
                .payableGrandTotal(businessId, inv)
                .setScale(2, RoundingMode.HALF_UP);
        BigDecimal paid = nz(allocationRepository.sumAmountBySupplierInvoiceId(inv.getId()))
                .add(nz(inv.getCloudAmountPaid()))
                .setScale(2, RoundingMode.HALF_UP);
        BigDecimal open = grand.subtract(paid).setScale(2, RoundingMode.HALF_UP);
        String status = paymentStatus(open, paid);

        String sessionId = inv.getRawPurchaseSessionId();
        String grnId = inv.getGoodsReceiptId();
        String branchId = null;
        String supplyBatchId = null;
        List<PathBSupplyExpenseDto> expenses = List.of();
        String source = isPathB(inv) ? "path_b" : "path_a";

        if (hasText(sessionId)) {
            RawPurchaseSession session = rawPurchaseSessionRepository
                    .findByIdAndBusinessId(sessionId, businessId)
                    .orElse(null);
            if (session != null) {
                branchId = session.getBranchId();
            }
            List<SupplyBatch> batches = supplyBatchRepository
                    .findAllByBusinessIdAndSourceTypeAndSourceIdOrderByCreatedAtAscIdAsc(
                            businessId, PurchasingConstants.BATCH_SOURCE_PATH_B, sessionId);
            if (!batches.isEmpty()) {
                // Prefer the oldest batch as the canonical header for extras (Path B creates one).
                SupplyBatch sb = batches.getFirst();
                supplyBatchId = sb.getId();
                expenses = mapExpenses(sb.getId());
            }
        } else if (hasText(grnId)) {
            GoodsReceipt grn = goodsReceiptRepository.findByIdAndBusinessId(grnId, businessId).orElse(null);
            if (grn != null) {
                branchId = grn.getBranchId();
            }
            List<SupplyBatch> batches = supplyBatchRepository
                    .findAllByBusinessIdAndSourceTypeAndSourceIdOrderByCreatedAtAscIdAsc(
                            businessId, PurchasingConstants.BATCH_SOURCE_PATH_A_GRN, grnId);
            if (!batches.isEmpty()) {
                SupplyBatch sb = batches.getFirst();
                supplyBatchId = sb.getId();
                expenses = mapExpenses(sb.getId());
            }
        }

        boolean pathB = isPathB(inv);
        List<SupplierInvoiceLine> dbLines = supplierInvoiceLineRepository.findByInvoiceIdOrderBySortOrderAsc(inv.getId());
        Map<String, String> catalogNames = resolveCatalogNamesForPathAPlaceholders(businessId, dbLines);
        List<PathBSupplyInvoiceLineDto> lines = new ArrayList<>(dbLines.size());
        for (SupplierInvoiceLine sil : dbLines) {
            BigDecimal usable = BigDecimal.ZERO;
            BigDecimal wastage = BigDecimal.ZERO;
            if (pathB && sil.getRawLineId() != null) {
                RawPurchaseLine rl = rawPurchaseLineRepository.findById(sil.getRawLineId()).orElse(null);
                if (rl != null && rl.getUsableQty() != null) {
                    usable = rl.getUsableQty();
                }
                if (rl != null && rl.getWastageQty() != null) {
                    wastage = rl.getWastageQty();
                }
            } else if (sil.getQty() != null) {
                // Path A GRN invoices have no wastage breakdown — treat received qty as usable.
                usable = sil.getQty();
            }
            String baseUnit = null;
            if (sil.getItemId() != null) {
                baseUnit = itemRepository.findByIdAndBusinessIdAndDeletedAtIsNull(sil.getItemId(), businessId)
                        .map(Item::getUnitType)
                        .orElse(null);
            }
            lines.add(new PathBSupplyInvoiceLineDto(
                    sil.getId(),
                    displayLineDescription(sil, catalogNames),
                    sil.getItemId(),
                    sil.getQty(),
                    sil.getUnitCost(),
                    sil.getLineTotal().setScale(2, RoundingMode.HALF_UP),
                    sil.getSortOrder(),
                    usable,
                    wastage,
                    sil.getPurchaseUnit(),
                    sil.getPurchaseQty(),
                    sil.getUnitsPerPurchaseUnit(),
                    sil.getPackPrice(),
                    baseUnit));
        }

        return new PathBSupplyInvoiceDetailDto(
                inv.getId(),
                inv.getSupplierId(),
                supName,
                inv.getInvoiceNumber(),
                inv.getInvoiceDate(),
                inv.getDueDate(),
                inv.getNotes(),
                inv.getCreatedAt(),
                grand,
                paid,
                open,
                status,
                branchId,
                supplyBatchId,
                expenses,
                lines,
                source);
    }

    private List<PathBSupplyExpenseDto> mapExpenses(String supplyBatchId) {
        List<SupplyBatchExpense> expenseRows =
                supplyBatchExpenseRepository.findBySupplyBatchIdOrderByCreatedAtAsc(supplyBatchId);
        List<PathBSupplyExpenseDto> expenses = new ArrayList<>(expenseRows.size());
        for (SupplyBatchExpense e : expenseRows) {
            expenses.add(new PathBSupplyExpenseDto(
                    e.getId(),
                    e.getCategory(),
                    e.getAmount().setScale(2, RoundingMode.HALF_UP),
                    e.getDescription()));
        }
        return expenses;
    }

    private Map<String, String> resolveCatalogNamesForPathAPlaceholders(
            String businessId,
            List<SupplierInvoiceLine> dbLines
    ) {
        Set<String> itemIds = new HashSet<>();
        for (SupplierInvoiceLine sil : dbLines) {
            if (isPathAPlaceholderDescription(sil.getDescription()) && hasText(sil.getItemId())) {
                itemIds.add(sil.getItemId());
            }
        }
        if (itemIds.isEmpty()) {
            return Map.of();
        }
        Map<String, String> names = new HashMap<>();
        for (Item item : itemRepository.findByIdInAndBusinessIdAndDeletedAtIsNull(itemIds, businessId)) {
            if (item.getName() != null && !item.getName().isBlank()) {
                names.put(item.getId(), item.getName().trim());
            }
        }
        return names;
    }

    private static String displayLineDescription(SupplierInvoiceLine sil, Map<String, String> catalogNames) {
        String desc = sil.getDescription();
        if (isPathAPlaceholderDescription(desc) && hasText(sil.getItemId())) {
            String name = catalogNames.get(sil.getItemId());
            if (name != null && !name.isBlank()) {
                return name;
            }
        }
        return desc;
    }

    /** Legacy Path A invoices stored {@code Path A — <itemId>} instead of the catalog name. */
    private static boolean isPathAPlaceholderDescription(String description) {
        return description != null && description.startsWith("Path A — ");
    }

    private static void requireSupplyBoardInvoice(SupplierInvoice inv) {
        if (!isPathB(inv) && !isPathA(inv)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Not a supply invoice");
        }
    }

    private static boolean isPathB(SupplierInvoice inv) {
        return hasText(inv.getRawPurchaseSessionId());
    }

    private static boolean isPathA(SupplierInvoice inv) {
        return hasText(inv.getGoodsReceiptId());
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
