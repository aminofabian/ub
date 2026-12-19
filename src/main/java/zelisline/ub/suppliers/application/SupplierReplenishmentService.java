package zelisline.ub.suppliers.application;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import lombok.RequiredArgsConstructor;
import zelisline.ub.catalog.application.PackageVariantStockResolver;
import zelisline.ub.catalog.domain.Item;
import zelisline.ub.catalog.repository.ItemRepository;
import zelisline.ub.identity.repository.UserRepository;
import zelisline.ub.inventory.InventoryConstants;
import zelisline.ub.purchasing.PurchasingConstants;
import zelisline.ub.purchasing.api.dto.AddPathAPurchaseOrderLineRequest;
import zelisline.ub.purchasing.api.dto.CreatePathAPurchaseOrderRequest;
import zelisline.ub.purchasing.api.dto.TillPrintDtos.DispatchTillPrintRequest;
import zelisline.ub.purchasing.api.dto.TillPrintDtos.DispatchTillPrintResponse;
import zelisline.ub.purchasing.api.dto.TillPrintDtos.TillPrintSlip;
import zelisline.ub.purchasing.api.dto.TillPrintDtos.TillPrintSlipLine;
import zelisline.ub.purchasing.api.dto.UpdatePathAPurchaseOrderLineRequest;
import zelisline.ub.purchasing.application.PathAPurchaseService;
import zelisline.ub.purchasing.application.TillPrintService;
import zelisline.ub.purchasing.domain.PurchaseOrder;
import zelisline.ub.purchasing.domain.PurchaseOrderLine;
import zelisline.ub.purchasing.repository.InventoryBatchRepository;
import zelisline.ub.purchasing.repository.PurchaseOrderLineRepository;
import zelisline.ub.purchasing.repository.PurchaseOrderLineRepository.SupplierPurchaseHistoryRow;
import zelisline.ub.purchasing.repository.PurchaseOrderRepository;
import zelisline.ub.purchasing.repository.SupplierInvoiceLineRepository;
import zelisline.ub.purchasing.repository.SupplierInvoiceLineRepository.SupplierInvoiceHistoryRow;
import zelisline.ub.sales.repository.SaleItemRepository;
import zelisline.ub.suppliers.SupplierCodes;
import zelisline.ub.suppliers.api.dto.SupplierReplenishmentDtos.AddSupplierReplenishmentOrderLineRequest;
import zelisline.ub.suppliers.api.dto.SupplierReplenishmentDtos.RecordSupplierOrderActivityRequest;
import zelisline.ub.suppliers.api.dto.SupplierReplenishmentDtos.SupplierOrderActivityResponse;
import zelisline.ub.suppliers.api.dto.SupplierReplenishmentDtos.SupplierReplenishmentGenerateResponse;
import zelisline.ub.suppliers.api.dto.SupplierReplenishmentDtos.SupplierReplenishmentHistoryRow;
import zelisline.ub.suppliers.api.dto.SupplierReplenishmentDtos.SupplierReplenishmentLineResponse;
import zelisline.ub.suppliers.api.dto.SupplierReplenishmentDtos.SupplierReplenishmentOrderResponse;
import zelisline.ub.suppliers.api.dto.SupplierReplenishmentDtos.SupplierReplenishmentSkipped;
import zelisline.ub.suppliers.api.dto.SupplierReplenishmentDtos.UpdateSupplierReplenishmentOrderLineRequest;
import zelisline.ub.suppliers.domain.Supplier;
import zelisline.ub.suppliers.domain.SupplierOrderActivity;
import zelisline.ub.suppliers.domain.SupplierProduct;
import zelisline.ub.suppliers.repository.SupplierOrderActivityRepository;
import zelisline.ub.suppliers.repository.SupplierProductRepository;
import zelisline.ub.suppliers.repository.SupplierRepository;
import zelisline.ub.tenancy.domain.Branch;
import zelisline.ub.tenancy.domain.Business;
import zelisline.ub.tenancy.repository.BranchRepository;
import zelisline.ub.tenancy.repository.BusinessRepository;

/**
 * "Generate Order" for one supplier.
 *
 * <p>Builds a DRAFT Path A purchase order from what this supplier actually supplies
 * (active supplier links and recorded purchase / invoice history) and the branch
 * stock of those items. Only items at or below their reorder / minimum level are
 * included; open purchase orders count as inbound so the same need is not ordered
 * twice. Nothing is sent: the draft waits for review and editing.</p>
 */
@Service
@RequiredArgsConstructor
public class SupplierReplenishmentService {

    public static final String NOTES =
            "Generated from supplier history and current stock. Review before sending.";

    private static final int RECENT_PURCHASE_WINDOW = 5;
    private static final BigDecimal ZERO = BigDecimal.ZERO;
    private static final int QTY_SCALE = 4;
    private static final Set<String> PURCHASE_BATCH_SOURCES = Set.of(
            PurchasingConstants.BATCH_SOURCE_PATH_A_GRN,
            PurchasingConstants.BATCH_SOURCE_PATH_B);

    private final SupplierRepository supplierRepository;
    private final BranchRepository branchRepository;
    private final PurchaseOrderRepository purchaseOrderRepository;
    private final PurchaseOrderLineRepository purchaseOrderLineRepository;
    private final ItemRepository itemRepository;
    private final InventoryBatchRepository inventoryBatchRepository;
    private final PackageVariantStockResolver packageVariantStockResolver;
    private final SupplierProductRepository supplierProductRepository;
    private final SupplierInvoiceLineRepository supplierInvoiceLineRepository;
    private final SupplierOrderActivityRepository activityRepository;
    private final PathAPurchaseService pathAPurchaseService;
    private final TillPrintService tillPrintService;
    private final BusinessRepository businessRepository;
    private final UserRepository userRepository;
    private final SaleItemRepository saleItemRepository;

    // ── Generate ─────────────────────────────────────────────────────────────

    @Transactional
    public SupplierReplenishmentGenerateResponse generateDraft(
            String businessId,
            String supplierId,
            String branchId,
            String userId,
            Integer activityWindowDays
    ) {
        Integer window = normaliseActivityWindow(activityWindowDays);
        // Lock the supplier row first so a double press cannot create two drafts.
        Supplier supplier = supplierRepository.findForUpdate(supplierId, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Supplier not found"));
        requireBranch(businessId, branchId);

        if (SupplierCodes.SYSTEM_UNASSIGNED.equals(supplier.getCode())) {
            return new SupplierReplenishmentGenerateResponse(
                    null, false,
                    "These products are not linked to a real supplier yet. Link them to a supplier first.",
                    0, 0, List.of(), window, 0);
        }
        if (!"active".equalsIgnoreCase(supplier.getStatus())) {
            return new SupplierReplenishmentGenerateResponse(
                    null, false, "This supplier is not active. Reactivate the supplier before ordering.",
                    0, 0, List.of(), window, 0);
        }

        // One waiting draft is enough: pressing Generate again never piles up a
        // second order. It does re-run the analysis, though. An untouched draft is
        // refreshed in place so new low-stock / newly estimated products appear as a
        // full list instead of the old single-line suggestion hiding them.
        PurchaseOrder existing = purchaseOrderRepository
                .findFirstByBusinessIdAndSupplierIdAndBranchIdAndSourceAndStatusOrderByCreatedAtDesc(
                        businessId, supplierId, branchId,
                        PurchasingConstants.PO_SOURCE_REPLENISHMENT, PurchasingConstants.PO_DRAFT)
                .orElse(null);
        boolean edited = existing != null && hasUserEdits(businessId, existing.getId());
        // Without an explicit filter, keeping an edited draft untouched stays the
        // rule. A chosen filter is an explicit instruction, so it is applied below
        // while preserving every line the reviewer has already edited.
        if (existing != null && edited && window == null) {
            return new SupplierReplenishmentGenerateResponse(
                    toOrderView(existing), true,
                    "Draft " + existing.getPoNumber()
                            + " already has your edits. Review it, or discard it and generate again for a fresh list.",
                    0, 0, List.of(), window, 0);
        }

        // When refreshing, the waiting draft must not count as inbound cover for itself.
        Analysis analysis = analyse(
                businessId, supplierId, branchId, existing == null ? null : existing.getId(), window);

        if (existing != null) {
            if (window != null) {
                return applyExplicitActivityWindow(
                        businessId, supplierId, existing, userId, analysis, window, edited);
            }
            if (analysis.suggestions().isEmpty()) {
                return new SupplierReplenishmentGenerateResponse(
                        toOrderView(existing), true,
                        "Nothing needs replenishing right now. The earlier draft "
                                + existing.getPoNumber()
                                + " is still waiting; discard it if you no longer need it.",
                        analysis.consideredCount(), analysis.lowStockCount(), analysis.skipped(),
                        window, analysis.activityFilteredCount());
            }
            replaceLinesWithSuggestions(businessId, existing.getId(), analysis.suggestions());
            recordActivity(businessId, supplierId, existing.getId(),
                    SupplierOrderActivity.EVENT_REFRESHED, userId,
                    "Refreshed the draft from stock and history: " + analysis.suggestions().size()
                            + " product" + (analysis.suggestions().size() == 1 ? "" : "s")
                            + " need replenishing");
            return new SupplierReplenishmentGenerateResponse(
                    toOrderView(existing), true,
                    "Draft " + existing.getPoNumber()
                            + " refreshed from the latest stock and history: "
                            + analysis.suggestions().size()
                            + " product" + (analysis.suggestions().size() == 1 ? "" : "s")
                            + " need replenishing. Review it before sending.",
                    analysis.consideredCount(), analysis.lowStockCount(), analysis.skipped(),
                    window, analysis.activityFilteredCount());
        }

        if (analysis.suggestions().isEmpty()) {
            return new SupplierReplenishmentGenerateResponse(
                    null, false, nothingToOrderMessage(analysis, window),
                    analysis.consideredCount(), analysis.lowStockCount(), analysis.skipped(),
                    window, analysis.activityFilteredCount());
        }

        CreatePathAPurchaseOrderRequest createReq = new CreatePathAPurchaseOrderRequest(
                supplierId, branchId, null, null, notesFor(window));
        String poId = pathAPurchaseService.createPurchaseOrder(businessId, createReq).id();
        PurchaseOrder po = purchaseOrderRepository.findByIdAndBusinessId(poId, businessId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.INTERNAL_SERVER_ERROR, "Purchase order was not created"));
        po.setSource(PurchasingConstants.PO_SOURCE_REPLENISHMENT);
        purchaseOrderRepository.save(po);

        for (Suggestion suggestion : analysis.suggestions()) {
            pathAPurchaseService.addPurchaseOrderLine(
                    businessId,
                    po.getId(),
                    new AddPathAPurchaseOrderLineRequest(
                            suggestion.itemId(), suggestion.qty(), suggestion.unitCost()));
        }
        recordActivity(businessId, supplierId, po.getId(),
                SupplierOrderActivity.EVENT_GENERATED, userId,
                "Generated " + analysis.suggestions().size()
                        + " line" + (analysis.suggestions().size() == 1 ? "" : "s")
                        + " from supplier history and current stock");

        return new SupplierReplenishmentGenerateResponse(
                toOrderView(po), false,
                analysis.suggestions().size()
                        + " product" + (analysis.suggestions().size() == 1 ? "" : "s")
                        + " need replenishing. Review the draft before sending.",
                analysis.consideredCount(), analysis.lowStockCount(), analysis.skipped(),
                window, analysis.activityFilteredCount());
    }

    /**
     * Applies an explicitly chosen activity window to a waiting draft. An
     * untouched draft is rebuilt like a normal refresh. A draft with reviewer
     * edits is never rebuilt: only products with no recent movement are removed,
     * and qualifying suggestions missing from the draft are added alongside the
     * edits the reviewer already made.
     */
    private SupplierReplenishmentGenerateResponse applyExplicitActivityWindow(
            String businessId,
            String supplierId,
            PurchaseOrder existing,
            String userId,
            Analysis analysis,
            Integer window,
            boolean edited
    ) {
        String windowLabel = window == 0 ? "all time" : "the last " + window + " days";

        if (!edited && !analysis.suggestions().isEmpty()) {
            replaceLinesWithSuggestions(businessId, existing.getId(), analysis.suggestions());
            boolean noteChanged = applyActivityNote(existing, window);
            recordActivity(businessId, supplierId, existing.getId(),
                    SupplierOrderActivity.EVENT_REFRESHED, userId,
                    "Refreshed the draft for " + windowLabel + ": "
                            + analysis.suggestions().size()
                            + " product" + (analysis.suggestions().size() == 1 ? "" : "s")
                            + " need replenishing"
                            + (noteChanged ? " · activity filter updated" : ""));
            return new SupplierReplenishmentGenerateResponse(
                    toOrderView(existing), true,
                    "Draft " + existing.getPoNumber() + " refreshed for " + windowLabel + ": "
                            + analysis.suggestions().size()
                            + " product" + (analysis.suggestions().size() == 1 ? "" : "s")
                            + " need replenishing. Review it before sending.",
                    analysis.consideredCount(), analysis.lowStockCount(), analysis.skipped(),
                    window, analysis.activityFilteredCount());
        }

        List<PurchaseOrderLine> lines = purchaseOrderLineRepository
                .findByPurchaseOrderIdOrderBySortOrderAscIdAsc(existing.getId());
        int removed = 0;
        if (window > 0 && !lines.isEmpty()) {
            Set<String> lineItemIds = new HashSet<>();
            for (PurchaseOrderLine line : lines) {
                lineItemIds.add(line.getItemId());
            }
            Map<String, Item> lineItems = loadItems(businessId, lineItemIds);
            Map<String, MovementActivity> movement = loadMovementActivity(
                    businessId, existing.getBranchId(), lineItems.values());
            Instant since = Instant.now().minus(Duration.ofDays(window));
            for (PurchaseOrderLine line : lines) {
                if (!MovementActivity.movedSince(movement.get(line.getItemId()), since)) {
                    pathAPurchaseService.deletePurchaseOrderLine(
                            businessId, existing.getId(), line.getId());
                    removed++;
                }
            }
        }

        int added = 0;
        if (edited) {
            Set<String> present = new HashSet<>();
            for (PurchaseOrderLine line : purchaseOrderLineRepository
                    .findByPurchaseOrderIdOrderBySortOrderAscIdAsc(existing.getId())) {
                present.add(line.getItemId());
            }
            for (Suggestion suggestion : analysis.suggestions()) {
                if (present.add(suggestion.itemId())) {
                    pathAPurchaseService.addPurchaseOrderLine(
                            businessId, existing.getId(),
                            new AddPathAPurchaseOrderLineRequest(
                                    suggestion.itemId(), suggestion.qty(), suggestion.unitCost()));
                    added++;
                }
            }
        }

        boolean noteChanged = applyActivityNote(existing, window);
        if (removed > 0 || added > 0 || noteChanged) {
            StringBuilder detail = new StringBuilder("Applied ").append(windowLabel)
                    .append(" activity filter");
            if (removed > 0) {
                detail.append(" · removed ").append(removed)
                        .append(" quiet product").append(removed == 1 ? "" : "s");
            }
            if (added > 0) {
                detail.append(" · added ").append(added)
                        .append(" suggestion").append(added == 1 ? "" : "s");
            }
            if (edited) {
                detail.append(" · reviewer edits kept");
            }
            recordActivity(businessId, supplierId, existing.getId(),
                    window > 0 ? SupplierOrderActivity.EVENT_FILTERED
                            : SupplierOrderActivity.EVENT_REFRESHED,
                    userId, detail.toString());
        }

        String message;
        if (edited) {
            if (removed == 0 && added == 0) {
                message = "Draft " + existing.getPoNumber() + " already matches " + windowLabel
                        + ". Your edits were kept.";
            } else {
                List<String> changes = new ArrayList<>();
                if (removed > 0) {
                    changes.add(removed + " quiet product" + (removed == 1 ? "" : "s") + " removed");
                }
                if (added > 0) {
                    changes.add(added + " suggestion" + (added == 1 ? "" : "s") + " added");
                }
                message = "Draft " + existing.getPoNumber() + " updated for " + windowLabel + ": "
                        + String.join(", ", changes) + ". Your edits were kept.";
            }
        } else if (removed > 0) {
            message = "Draft " + existing.getPoNumber() + " updated for " + windowLabel + ": "
                    + removed + " quiet product" + (removed == 1 ? "" : "s") + " removed.";
        } else if (window == 0) {
            message = "Nothing needs replenishing right now. The earlier draft "
                    + existing.getPoNumber() + " is still waiting; discard it if you no longer need it.";
        } else {
            message = nothingToOrderMessage(analysis, window);
        }

        return new SupplierReplenishmentGenerateResponse(
                toOrderView(existing), true, message,
                analysis.consideredCount(), analysis.lowStockCount(), analysis.skipped(),
                window, analysis.activityFilteredCount());
    }

    private void replaceLinesWithSuggestions(
            String businessId, String purchaseOrderId, List<Suggestion> suggestions
    ) {
        for (PurchaseOrderLine line : purchaseOrderLineRepository
                .findByPurchaseOrderIdOrderBySortOrderAscIdAsc(purchaseOrderId)) {
            pathAPurchaseService.deletePurchaseOrderLine(businessId, purchaseOrderId, line.getId());
        }
        for (Suggestion suggestion : suggestions) {
            pathAPurchaseService.addPurchaseOrderLine(
                    businessId,
                    purchaseOrderId,
                    new AddPathAPurchaseOrderLineRequest(
                            suggestion.itemId(), suggestion.qty(), suggestion.unitCost()));
        }
    }

    private static Integer normaliseActivityWindow(Integer activityWindowDays) {
        if (activityWindowDays == null
                || activityWindowDays == 0
                || activityWindowDays == 7
                || activityWindowDays == 30) {
            return activityWindowDays;
        }
        throw new ResponseStatusException(
                HttpStatus.BAD_REQUEST, "activityWindowDays must be 0, 7 or 30");
    }

    private static String notesFor(Integer window) {
        if (window == null || window == 0) {
            return NOTES;
        }
        return NOTES + " Only products sold or bought in the last " + window + " days were included.";
    }

    /** Keeps the generated-by note in step without overwriting a reviewer's own note. */
    private boolean applyActivityNote(PurchaseOrder po, Integer window) {
        String current = po.getNotes();
        String next = notesFor(window);
        if (next.equals(current)) {
            return false;
        }
        if (current == null || current.isBlank() || current.equals(NOTES)
                || current.startsWith(NOTES + " ")) {
            po.setNotes(next);
            purchaseOrderRepository.save(po);
            return true;
        }
        return false;
    }

    // ── Read ─────────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public SupplierReplenishmentOrderResponse getOrder(
            String businessId,
            String supplierId,
            String purchaseOrderId,
            String branchScope
    ) {
        return toOrderView(requireGeneratedOrder(businessId, supplierId, purchaseOrderId, branchScope));
    }

    @Transactional(readOnly = true)
    public List<SupplierReplenishmentHistoryRow> history(
            String businessId,
            String supplierId,
            String branchScope
    ) {
        requireSupplier(businessId, supplierId);
        List<PurchaseOrder> orders = purchaseOrderRepository
                .findByBusinessIdAndSupplierIdAndSourceOrderByCreatedAtDesc(
                        businessId, supplierId, PurchasingConstants.PO_SOURCE_REPLENISHMENT)
                .stream()
                .filter(po -> branchScope == null || branchScope.equals(po.getBranchId()))
                .limit(50)
                .toList();
        List<SupplierReplenishmentHistoryRow> out = new ArrayList<>();
        for (PurchaseOrder po : orders) {
            List<PurchaseOrderLine> lines = purchaseOrderLineRepository
                    .findByPurchaseOrderIdOrderBySortOrderAscIdAsc(po.getId());
            List<SupplierOrderActivityResponse> activities = activityRepository
                    .findByBusinessIdAndPurchaseOrderIdOrderByCreatedAtAscIdAsc(businessId, po.getId())
                    .stream()
                    .map(a -> new SupplierOrderActivityResponse(
                            a.getEvent(), a.getCreatedAt(), a.getActorUserId(), a.getDetail()))
                    .toList();
            out.add(new SupplierReplenishmentHistoryRow(
                    po.getId(), po.getPoNumber(), po.getStatus(), po.getCreatedAt(),
                    totalOf(lines), lines.size(), activities));
        }
        return out;
    }

    // ── Review edits ─────────────────────────────────────────────────────────

    @Transactional
    public SupplierReplenishmentOrderResponse addLine(
            String businessId,
            String supplierId,
            String purchaseOrderId,
            AddSupplierReplenishmentOrderLineRequest body,
            String userId,
            String branchScope
    ) {
        PurchaseOrder po = requireGeneratedOrder(businessId, supplierId, purchaseOrderId, branchScope);
        Item item = itemRepository.findByIdAndBusinessIdAndDeletedAtIsNull(body.itemId(), businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Product not found"));
        if (!suppliedBySupplier(businessId, supplierId, item.getId())) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "This supplier does not supply that product");
        }
        List<PurchaseOrderLine> lines = purchaseOrderLineRepository
                .findByPurchaseOrderIdOrderBySortOrderAscIdAsc(po.getId());
        if (lines.stream().anyMatch(l -> item.getId().equals(l.getItemId()))) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT, "That product is already on this order");
        }
        pathAPurchaseService.addPurchaseOrderLine(
                businessId,
                po.getId(),
                new AddPathAPurchaseOrderLineRequest(
                        item.getId(), body.qtyOrdered(), body.unitEstimatedCost()));
        recordActivity(businessId, supplierId, po.getId(),
                SupplierOrderActivity.EVENT_EDITED, userId, "Added " + item.getName());
        return toOrderView(po);
    }

    @Transactional
    public SupplierReplenishmentOrderResponse updateLine(
            String businessId,
            String supplierId,
            String purchaseOrderId,
            String lineId,
            UpdateSupplierReplenishmentOrderLineRequest body,
            String userId,
            String branchScope
    ) {
        PurchaseOrder po = requireGeneratedOrder(businessId, supplierId, purchaseOrderId, branchScope);
        if (body.qtyOrdered() == null && body.unitEstimatedCost() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Nothing to update");
        }
        pathAPurchaseService.updatePurchaseOrderLine(
                businessId,
                po.getId(),
                lineId,
                new UpdatePathAPurchaseOrderLineRequest(
                        body.qtyOrdered(), body.unitEstimatedCost(), null, null, null, null, null));
        PurchaseOrderLine line = purchaseOrderLineRepository.findById(lineId)
                .filter(l -> po.getId().equals(l.getPurchaseOrderId()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Line not found"));
        recordActivity(businessId, supplierId, po.getId(),
                SupplierOrderActivity.EVENT_EDITED, userId,
                "Changed " + itemName(businessId, line.getItemId()) + " to "
                        + plain(line.getQtyOrdered()) + " @ " + plain(line.getUnitEstimatedCost()));
        return toOrderView(po);
    }

    @Transactional
    public SupplierReplenishmentOrderResponse deleteLine(
            String businessId,
            String supplierId,
            String purchaseOrderId,
            String lineId,
            String userId,
            String branchScope
    ) {
        PurchaseOrder po = requireGeneratedOrder(businessId, supplierId, purchaseOrderId, branchScope);
        PurchaseOrderLine line = purchaseOrderLineRepository.findById(lineId)
                .filter(l -> po.getId().equals(l.getPurchaseOrderId()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Line not found"));
        String name = itemName(businessId, line.getItemId());
        pathAPurchaseService.deletePurchaseOrderLine(businessId, po.getId(), lineId);
        recordActivity(businessId, supplierId, po.getId(),
                SupplierOrderActivity.EVENT_EDITED, userId, "Removed " + name);
        return toOrderView(po);
    }

    @Transactional
    public SupplierReplenishmentOrderResponse discardDraft(
            String businessId,
            String supplierId,
            String purchaseOrderId,
            String userId,
            String branchScope
    ) {
        PurchaseOrder po = requireGeneratedOrder(businessId, supplierId, purchaseOrderId, branchScope);
        if (!PurchasingConstants.PO_DRAFT.equals(po.getStatus())) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT, "Only a draft supplier order can be discarded");
        }
        pathAPurchaseService.cancelPurchaseOrder(businessId, po.getId());
        recordActivity(businessId, supplierId, po.getId(),
                SupplierOrderActivity.EVENT_DISCARDED, userId, "Draft discarded");
        return toOrderView(po);
    }

    @Transactional
    public SupplierOrderActivityResponse recordClientActivity(
            String businessId,
            String supplierId,
            String purchaseOrderId,
            RecordSupplierOrderActivityRequest body,
            String userId,
            String branchScope
    ) {
        PurchaseOrder po = requireGeneratedOrder(businessId, supplierId, purchaseOrderId, branchScope);
        String event = body.event().trim().toLowerCase();
        if (!SupplierOrderActivity.EVENT_DOWNLOADED.equals(event)
                && !SupplierOrderActivity.EVENT_SHARED.equals(event)
                && !SupplierOrderActivity.EVENT_SENT.equals(event)
                && !SupplierOrderActivity.EVENT_PRINTED.equals(event)) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "Unsupported order activity");
        }
        if (SupplierOrderActivity.EVENT_SENT.equals(event)
                && PurchasingConstants.PO_DRAFT.equals(po.getStatus())) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT, "The order is still a draft");
        }
        SupplierOrderActivity saved = recordActivity(
                businessId, supplierId, po.getId(), event, userId, body.detail());
        return new SupplierOrderActivityResponse(
                saved.getEvent(), saved.getCreatedAt(), saved.getActorUserId(), saved.getDetail());
    }

    /**
     * Sends a receipt-style order slip to one cashier till's printer. The slip is
     * built from the saved draft lines (supplier, PO number, each product with
     * quantity, unit price and line total, and the total); the till then prints
     * it through the same path as an order sent from the order desk.
     */
    @Transactional
    public DispatchTillPrintResponse printOrder(
            String businessId,
            String supplierId,
            String purchaseOrderId,
            List<String> targetUserIds,
            String userId,
            String branchScope
    ) {
        PurchaseOrder po = requireGeneratedOrder(businessId, supplierId, purchaseOrderId, branchScope);
        List<PurchaseOrderLine> lines = purchaseOrderLineRepository
                .findByPurchaseOrderIdOrderBySortOrderAscIdAsc(po.getId());
        if (lines.isEmpty()) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "Add a product to the order before printing");
        }
        Supplier supplier = requireSupplier(businessId, supplierId);
        Branch branch = requireBranch(businessId, po.getBranchId());
        Business business = businessRepository.findById(businessId).orElse(null);

        Set<String> itemIds = new LinkedHashSet<>();
        for (PurchaseOrderLine line : lines) {
            itemIds.add(line.getItemId());
        }
        Map<String, Item> items = loadItems(businessId, itemIds);
        List<TillPrintSlipLine> slipLines = new ArrayList<>(lines.size());
        for (PurchaseOrderLine line : lines) {
            Item item = items.get(line.getItemId());
            slipLines.add(new TillPrintSlipLine(
                    item != null ? item.getName() : "Product",
                    line.getQtyOrdered(),
                    line.getUnitEstimatedCost(),
                    money(line.getQtyOrdered(), line.getUnitEstimatedCost())));
        }

        boolean draft = PurchasingConstants.PO_DRAFT.equals(po.getStatus());
        String placedBy = userRepository.findById(userId).map(user -> user.getName()).orElse(null);
        TillPrintSlip slip = new TillPrintSlip(
                draft ? po.getPoNumber() + " \u00b7 DRAFT" : po.getPoNumber(),
                supplier.getName(),
                business != null ? business.getName() : null,
                branch.getName(),
                placedBy,
                business != null ? business.getCurrency() : null,
                slipLines,
                null,
                null);

        DispatchTillPrintResponse result = tillPrintService.dispatch(
                businessId,
                new DispatchTillPrintRequest(
                        TillPrintService.KIND_ORDER, po.getBranchId(), targetUserIds, slip));

        String tills = result.tills().stream()
                .map(target -> target.name())
                .filter(name -> name != null && !name.isBlank())
                .reduce((a, b) -> a + ", " + b)
                .orElse("the till");
        recordActivity(businessId, supplierId, po.getId(),
                SupplierOrderActivity.EVENT_PRINTED, userId,
                "Printed " + slipLines.size() + " line" + (slipLines.size() == 1 ? "" : "s")
                        + " to " + tills);
        return result;
    }

    // ── Analysis ─────────────────────────────────────────────────────────────

    private Analysis analyse(
            String businessId,
            String supplierId,
            String branchId,
            String excludePurchaseOrderId,
            Integer window
    ) {
        List<SupplierProduct> links = supplierProductRepository.listForSupplier(businessId, supplierId)
                .stream()
                .filter(sp -> sp.getDeletedAt() == null && sp.isActive())
                .toList();
        Map<String, SupplierProduct> linkByItem = new LinkedHashMap<>();
        for (SupplierProduct link : links) {
            linkByItem.putIfAbsent(link.getItemId(), link);
        }

        Map<String, List<HistoryEntry>> poHistory = purchaseHistory(businessId, supplierId);
        Map<String, List<HistoryEntry>> invoiceHistory = invoiceHistory(businessId, supplierId);

        Set<String> candidateIds = new LinkedHashSet<>(linkByItem.keySet());
        candidateIds.addAll(poHistory.keySet());
        candidateIds.addAll(invoiceHistory.keySet());
        if (candidateIds.isEmpty()) {
            return new Analysis(0, 0, 0, List.of(), List.of());
        }

        Map<String, Item> items = loadItems(businessId, candidateIds);
        Map<String, BigDecimal> onHand = loadOnHand(businessId, branchId, items);
        Map<String, BigDecimal> inbound = loadInbound(businessId, branchId, excludePurchaseOrderId);
        Map<String, HistoryStats> history = historyStats(poHistory, invoiceHistory, candidateIds);
        Map<String, MovementActivity> movement = window != null && window > 0
                ? loadMovementActivity(businessId, branchId, items.values())
                : Map.of();
        Instant movementSince = window != null && window > 0
                ? Instant.now().minus(Duration.ofDays(window))
                : null;

        List<Suggestion> suggestions = new ArrayList<>();
        List<SupplierReplenishmentSkipped> skipped = new ArrayList<>();
        int considered = 0;
        int lowStock = 0;
        int activityFiltered = 0;

        for (String itemId : candidateIds) {
            Item item = items.get(itemId);
            if (item == null) {
                continue;
            }
            considered++;
            if (!item.isActive()) {
                skipped.add(new SupplierReplenishmentSkipped(itemId, item.getName(), "Product is not active"));
                continue;
            }
            if (!item.isStocked() && !packageVariantStockResolver.sharesParentStock(item)) {
                skipped.add(new SupplierReplenishmentSkipped(itemId, item.getName(), "Product is not stocked"));
                continue;
            }

            HistoryStats stats = history.get(itemId);
            BigDecimal usualQty = stats != null && stats.avgQty().signum() > 0
                    ? stats.avgQty().setScale(0, RoundingMode.CEILING)
                    : null;
            BigDecimal configuredThreshold = item.getReorderLevel() != null
                    ? item.getReorderLevel()
                    : item.getMinStockLevel();

            // No configured reorder level: estimate one from what the shop usually
            // orders from this supplier (average of the recent purchase quantities).
            // Reorder only once the remaining stock (plus what is on its way) is
            // strictly below half of that usual purchase; the usual purchase size
            // stays the level to bring stock back to.
            boolean estimated = false;
            BigDecimal threshold = configuredThreshold;
            if (threshold == null) {
                if (usualQty == null) {
                    skipped.add(new SupplierReplenishmentSkipped(
                            itemId, item.getName(), "No reorder level or purchase history"));
                    continue;
                }
                threshold = usualQty.divide(BigDecimal.valueOf(2), 0, RoundingMode.CEILING);
                estimated = true;
            }

            BigDecimal stock = onHand.getOrDefault(itemId, ZERO);
            BigDecimal ordered = inbound.getOrDefault(itemId, ZERO);
            int comparedToThreshold = stock.add(ordered).compareTo(threshold);
            boolean low = estimated ? comparedToThreshold < 0 : comparedToThreshold <= 0;
            if (low) {
                lowStock++;
            }
            if (!low) {
                skipped.add(new SupplierReplenishmentSkipped(
                        itemId, item.getName(),
                        estimated
                                ? "Stock is not below half the usual purchase"
                                : "Stock is above the reorder level"));
                continue;
            }

            SupplierProduct link = linkByItem.get(itemId);
            BigDecimal targetQty = item.getReorderQty();
            if (estimated && (targetQty == null || targetQty.signum() <= 0)) {
                targetQty = usualQty;
            }
            Optional<SupplierReplenishmentMath.Result> computed = SupplierReplenishmentMath.compute(
                    stock,
                    ordered,
                    threshold,
                    targetQty,
                    usualQty,
                    link == null ? null : link.getPackSize(),
                    link == null ? null : link.getMinOrderQty());
            if (computed.isEmpty()) {
                skipped.add(new SupplierReplenishmentSkipped(
                        itemId, item.getName(),
                        ordered.signum() > 0
                                ? "Already covered by an open purchase order"
                                : "Stock already at the order target"));
                continue;
            }
            if (movementSince != null
                    && !MovementActivity.movedSince(movement.get(itemId), movementSince)) {
                skipped.add(new SupplierReplenishmentSkipped(
                        itemId, item.getName(),
                        "No sale or purchase in the last " + window + " days"));
                activityFiltered++;
                continue;
            }

            BigDecimal unitCost = unitCost(link, stats);
            String evidence = estimated
                    ? "Estimated reorder level " + plain(threshold)
                            + " = half the usual purchase " + plain(usualQty)
                            + " · " + computed.get().evidence()
                    : computed.get().evidence();
            BigDecimal suggestedQty = computed.get().suggestedQty();
            if (estimated) {
                // An estimate is a planning number: round the order up to whole units.
                suggestedQty = suggestedQty.setScale(0, RoundingMode.CEILING);
            }
            suggestions.add(new Suggestion(
                    itemId, item.getName(), suggestedQty,
                    unitCost, evidence));
        }

        suggestions.sort(Comparator.comparing(Suggestion::itemName, String.CASE_INSENSITIVE_ORDER));
        return new Analysis(considered, lowStock, activityFiltered, suggestions, skipped);
    }

    private static String nothingToOrderMessage(Analysis analysis, Integer window) {
        if (analysis.consideredCount() == 0) {
            return "No supply history for this supplier yet. Link products to this supplier "
                    + "or record a purchase first.";
        }
        if (analysis.lowStockCount() == 0) {
            return "No products need replenishing right now. Stock is above the reorder level "
                    + "for this supplier's products.";
        }
        if (window != null && window > 0 && analysis.activityFilteredCount() > 0) {
            return "No low-stock products were sold or bought in the last " + window
                    + " days. Try Any time or a longer window.";
        }
        return "Every low-stock product is already covered by an open purchase order.";
    }

    // ── Order view ───────────────────────────────────────────────────────────

    private SupplierReplenishmentOrderResponse toOrderView(PurchaseOrder po) {
        List<PurchaseOrderLine> lines = purchaseOrderLineRepository
                .findByPurchaseOrderIdOrderBySortOrderAscIdAsc(po.getId());
        Supplier supplier = supplierRepository
                .findByIdAndBusinessIdAndDeletedAtIsNull(po.getSupplierId(), po.getBusinessId())
                .orElse(null);
        Branch branch = branchRepository
                .findByIdAndBusinessIdAndDeletedAtIsNull(po.getBranchId(), po.getBusinessId())
                .orElse(null);

        Set<String> itemIds = new LinkedHashSet<>();
        for (PurchaseOrderLine line : lines) {
            itemIds.add(line.getItemId());
        }
        Map<String, Item> items = loadItems(po.getBusinessId(), itemIds);
        Map<String, BigDecimal> onHand = loadOnHand(po.getBusinessId(), po.getBranchId(), items);
        Map<String, BigDecimal> inbound = loadInbound(po.getBusinessId(), po.getBranchId(), null);
        Map<String, HistoryStats> history = historyStats(
                purchaseHistory(po.getBusinessId(), po.getSupplierId()),
                invoiceHistory(po.getBusinessId(), po.getSupplierId()),
                itemIds);
        Map<String, MovementActivity> movement = loadMovementActivity(
                po.getBusinessId(), po.getBranchId(), items.values());

        List<SupplierReplenishmentLineResponse> lineViews = new ArrayList<>(lines.size());
        BigDecimal total = ZERO;
        for (PurchaseOrderLine line : lines) {
            Item item = items.get(line.getItemId());
            BigDecimal lineTotal = money(line.getQtyOrdered(), line.getUnitEstimatedCost());
            total = total.add(lineTotal);
            BigDecimal stock = onHand.getOrDefault(line.getItemId(), ZERO);
            BigDecimal ordered = inbound.getOrDefault(line.getItemId(), ZERO);
            HistoryStats stats = history.get(line.getItemId());
            BigDecimal usualQty = stats != null && stats.avgQty().signum() > 0
                    ? stats.avgQty().setScale(0, RoundingMode.CEILING)
                    : null;
            BigDecimal configuredThreshold = item == null
                    ? null
                    : (item.getReorderLevel() != null ? item.getReorderLevel() : item.getMinStockLevel());
            boolean estimated = configuredThreshold == null && usualQty != null;
            BigDecimal threshold = configuredThreshold != null
                    ? configuredThreshold
                    : (estimated
                            ? usualQty.divide(BigDecimal.valueOf(2), 0, RoundingMode.CEILING)
                            : null);
            lineViews.add(new SupplierReplenishmentLineResponse(
                    line.getId(),
                    line.getItemId(),
                    item != null ? item.getName() : "Product",
                    item != null ? item.getSku() : null,
                    item != null ? item.getBarcode() : null,
                    item != null ? item.getUnitType() : null,
                    line.getQtyOrdered(),
                    line.getQtyReceived(),
                    line.getUnitEstimatedCost(),
                    lineTotal,
                    stock,
                    threshold,
                    estimated,
                    ordered,
                    stats == null ? ZERO : stats.avgQty(),
                    stats == null ? 0 : stats.count(),
                    movement.getOrDefault(line.getItemId(), MovementActivity.NONE).lastSoldAt(),
                    movement.getOrDefault(line.getItemId(), MovementActivity.NONE).lastBoughtAt(),
                    evidence(stock, ordered, threshold, usualQty, estimated)));
        }

        return new SupplierReplenishmentOrderResponse(
                po.getId(),
                po.getPoNumber(),
                po.getSupplierId(),
                supplier != null ? supplier.getName() : "Supplier",
                po.getBranchId(),
                branch != null ? branch.getName() : null,
                po.getStatus(),
                po.getSource(),
                po.getNotes(),
                po.getExpectedDate(),
                po.getCreatedAt(),
                PurchasingConstants.PO_DRAFT.equals(po.getStatus()),
                total.setScale(2, RoundingMode.HALF_UP),
                lines.size(),
                lineViews);
    }

    private static String evidence(
            BigDecimal stock,
            BigDecimal inbound,
            BigDecimal threshold,
            BigDecimal usualQty,
            boolean estimated
    ) {
        if (threshold == null) {
            return "No reorder level or purchase history";
        }
        int compared = stock.add(inbound).compareTo(threshold);
        if (estimated) {
            if (compared < 0) {
                return "Below half the usual purchase " + plain(usualQty)
                        + " · estimated reorder level " + plain(threshold)
                        + " · " + plain(stock) + " on hand + "
                        + plain(inbound) + " on open orders";
            }
            return "Stock is not below half the usual purchase " + plain(usualQty)
                    + " (estimated reorder level " + plain(threshold) + ")";
        }
        if (compared <= 0) {
            return "At or below reorder level " + plain(threshold)
                    + " · " + plain(stock) + " on hand + " + plain(inbound) + " on open orders";
        }
        return "Stock is above the reorder level";
    }

    private static BigDecimal totalOf(List<PurchaseOrderLine> lines) {
        BigDecimal total = ZERO;
        for (PurchaseOrderLine line : lines) {
            total = total.add(money(line.getQtyOrdered(), line.getUnitEstimatedCost()));
        }
        return total.setScale(2, RoundingMode.HALF_UP);
    }

    private static BigDecimal money(BigDecimal qty, BigDecimal unitCost) {
        return (qty == null ? ZERO : qty)
                .multiply(unitCost == null ? ZERO : unitCost)
                .setScale(2, RoundingMode.HALF_UP);
    }

    // ── Loading helpers ──────────────────────────────────────────────────────

    private Supplier requireSupplier(String businessId, String supplierId) {
        return supplierRepository.findByIdAndBusinessIdAndDeletedAtIsNull(supplierId, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Supplier not found"));
    }

    private Branch requireBranch(String businessId, String branchId) {
        return branchRepository.findByIdAndBusinessIdAndDeletedAtIsNull(branchId, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Branch not found"));
    }

    private PurchaseOrder requireGeneratedOrder(
            String businessId,
            String supplierId,
            String purchaseOrderId,
            String branchScope
    ) {
        PurchaseOrder po = purchaseOrderRepository.findByIdAndBusinessId(purchaseOrderId, businessId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Supplier order not found"));
        if (!supplierId.equals(po.getSupplierId())
                || !PurchasingConstants.PO_SOURCE_REPLENISHMENT.equals(po.getSource())
                || (branchScope != null && !branchScope.equals(po.getBranchId()))) {
            // Do not reveal that an order exists for another supplier / branch / is a manual order.
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Supplier order not found");
        }
        return po;
    }

    private boolean suppliedBySupplier(String businessId, String supplierId, String itemId) {
        boolean linked = supplierProductRepository.listForSupplier(businessId, supplierId).stream()
                .anyMatch(sp -> itemId.equals(sp.getItemId())
                        && sp.getDeletedAt() == null && sp.isActive());
        if (linked) {
            return true;
        }
        return purchaseOrderLineRepository.findSupplierPurchaseHistory(businessId, supplierId).stream()
                .anyMatch(row -> itemId.equals(row.getItemId()))
                || supplierInvoiceLineRepository.findSupplierInvoiceHistory(businessId, supplierId).stream()
                .anyMatch(row -> itemId.equals(row.getItemId()));
    }

    /**
     * Latest completed sale and latest purchase receipt for each item at the
     * branch. Package variants that draw from the same stock pool share their
     * movement, so selling a tray counts for its parent product and vice versa.
     */
    private Map<String, MovementActivity> loadMovementActivity(
            String businessId, String branchId, Collection<Item> items
    ) {
        if (items == null || items.isEmpty()) {
            return Map.of();
        }
        Map<String, Set<String>> poolByItem = new HashMap<>();
        Set<String> poolIds = new HashSet<>();
        for (Item item : items) {
            Set<String> pool = packageVariantStockResolver.branchStockPoolItemIds(businessId, item);
            poolByItem.put(item.getId(), pool);
            poolIds.addAll(pool);
        }
        if (poolIds.isEmpty()) {
            return Map.of();
        }

        Map<String, Instant> lastSold = new HashMap<>();
        for (Object[] row : saleItemRepository.findLastSoldAtByItemAtBranch(
                businessId, branchId, poolIds)) {
            lastSold.put((String) row[0], (Instant) row[1]);
        }
        Map<String, Instant> lastBought = new HashMap<>();
        for (Object[] row : inventoryBatchRepository.findLastPurchaseAtByItemAtBranch(
                businessId, branchId, poolIds, PURCHASE_BATCH_SOURCES)) {
            lastBought.put((String) row[0], (Instant) row[1]);
        }

        Map<String, MovementActivity> out = new HashMap<>();
        for (Map.Entry<String, Set<String>> entry : poolByItem.entrySet()) {
            Instant sold = null;
            Instant bought = null;
            for (String id : entry.getValue()) {
                sold = latest(sold, lastSold.get(id));
                bought = latest(bought, lastBought.get(id));
            }
            out.put(entry.getKey(), new MovementActivity(sold, bought));
        }
        return out;
    }

    private static Instant latest(Instant left, Instant right) {
        if (left == null) {
            return right;
        }
        if (right == null) {
            return left;
        }
        return left.isAfter(right) ? left : right;
    }

    private Map<String, Item> loadItems(String businessId, Set<String> itemIds) {
        if (itemIds.isEmpty()) {
            return Map.of();
        }
        Map<String, Item> out = new HashMap<>();
        for (Item item : itemRepository.findAllById(itemIds)) {
            if (businessId.equals(item.getBusinessId()) && item.getDeletedAt() == null) {
                out.put(item.getId(), item);
            }
        }
        return out;
    }

    /**
     * Active branch stock in stock / base units, summed over the shared stock pool
     * of package variants (the same on-hand the supplier link screen shows).
     */
    private Map<String, BigDecimal> loadOnHand(
            String businessId,
            String branchId,
            Map<String, Item> items
    ) {
        if (items.isEmpty()) {
            return Map.of();
        }
        Set<String> poolIds = new HashSet<>();
        for (Item item : items.values()) {
            poolIds.addAll(packageVariantStockResolver.branchStockPoolItemIds(businessId, item));
        }
        Map<String, BigDecimal> raw = new HashMap<>();
        if (!poolIds.isEmpty()) {
            for (Object[] row : inventoryBatchRepository.sumQuantityRemainingForItemsAtBranch(
                    businessId, branchId, InventoryConstants.BATCH_STATUS_ACTIVE, poolIds)) {
                raw.put((String) row[0], (BigDecimal) row[1]);
            }
        }
        Map<String, BigDecimal> out = new HashMap<>();
        for (Item item : items.values()) {
            out.put(item.getId(), packageVariantStockResolver.sumPoolStock(item, raw));
        }
        return out;
    }

    private Map<String, BigDecimal> loadInbound(
            String businessId,
            String branchId,
            String excludePurchaseOrderId
    ) {
        Map<String, BigDecimal> out = new HashMap<>();
        for (PurchaseOrderLineRepository.OpenInboundRow row
                : purchaseOrderLineRepository.sumOpenInboundByItem(businessId, branchId)) {
            out.put(row.getItemId(), row.getQty() == null ? ZERO : row.getQty());
        }
        if (excludePurchaseOrderId != null) {
            // Re-analysing a waiting draft: its own lines are the suggestion being
            // replaced, not stock already on order from somewhere else.
            for (PurchaseOrderLine line : purchaseOrderLineRepository
                    .findByPurchaseOrderIdOrderBySortOrderAscIdAsc(excludePurchaseOrderId)) {
                BigDecimal open = line.getQtyOrdered().subtract(line.getQtyReceived()).max(ZERO);
                out.computeIfPresent(line.getItemId(),
                        (itemId, qty) -> qty.subtract(open).max(ZERO));
            }
        }
        return out;
    }

    private boolean hasUserEdits(String businessId, String purchaseOrderId) {
        return activityRepository.existsByBusinessIdAndPurchaseOrderIdAndEvent(
                businessId, purchaseOrderId, SupplierOrderActivity.EVENT_EDITED);
    }

    private Map<String, List<HistoryEntry>> purchaseHistory(String businessId, String supplierId) {
        Map<String, List<HistoryEntry>> out = new HashMap<>();
        for (SupplierPurchaseHistoryRow row
                : purchaseOrderLineRepository.findSupplierPurchaseHistory(businessId, supplierId)) {
            Instant at = row.getOrderedAt() == null ? Instant.EPOCH : row.getOrderedAt();
            out.computeIfAbsent(row.getItemId(), k -> new ArrayList<>())
                    .add(new HistoryEntry(row.getQty(), row.getUnitCost(), at));
        }
        return out;
    }

    private Map<String, List<HistoryEntry>> invoiceHistory(String businessId, String supplierId) {
        Map<String, List<HistoryEntry>> out = new HashMap<>();
        for (SupplierInvoiceHistoryRow row
                : supplierInvoiceLineRepository.findSupplierInvoiceHistory(businessId, supplierId)) {
            LocalDate date = row.getInvoicedOn();
            Instant at = date == null ? Instant.EPOCH : date.atStartOfDay().toInstant(ZoneOffset.UTC);
            out.computeIfAbsent(row.getItemId(), k -> new ArrayList<>())
                    .add(new HistoryEntry(row.getQty(), row.getUnitCost(), at));
        }
        return out;
    }

    /**
     * The usual purchase size per item. Purchase orders are the preferred record;
     * where an item only ever came in through a recorded supply invoice (a direct
     * supply, no order), the invoice lines stand in.
     */
    private Map<String, HistoryStats> historyStats(
            Map<String, List<HistoryEntry>> poHistory,
            Map<String, List<HistoryEntry>> invoiceHistory,
            Set<String> itemIds
    ) {
        Map<String, HistoryStats> out = new HashMap<>();
        for (String itemId : itemIds) {
            List<HistoryEntry> po = poHistory.get(itemId);
            List<HistoryEntry> chosen = po != null && !po.isEmpty()
                    ? po
                    : invoiceHistory.getOrDefault(itemId, List.of());
            if (chosen.isEmpty()) {
                continue;
            }
            List<HistoryEntry> recent = chosen.stream()
                    .sorted(Comparator.comparing(HistoryEntry::at).reversed())
                    .limit(RECENT_PURCHASE_WINDOW)
                    .toList();
            BigDecimal sum = ZERO;
            BigDecimal lastCost = null;
            for (HistoryEntry entry : recent) {
                if (entry.qty() != null) {
                    sum = sum.add(entry.qty());
                }
                if (lastCost == null && entry.unitCost() != null && entry.unitCost().signum() > 0) {
                    lastCost = entry.unitCost();
                }
            }
            BigDecimal avg = sum.divide(BigDecimal.valueOf(recent.size()), QTY_SCALE, RoundingMode.HALF_UP);
            out.put(itemId, new HistoryStats(avg, lastCost, recent.size()));
        }
        return out;
    }

    private static BigDecimal unitCost(SupplierProduct link, HistoryStats stats) {
        if (link != null && link.getLastCostPrice() != null && link.getLastCostPrice().signum() > 0) {
            return link.getLastCostPrice().setScale(QTY_SCALE, RoundingMode.HALF_UP);
        }
        if (link != null && link.getDefaultCostPrice() != null && link.getDefaultCostPrice().signum() > 0) {
            return link.getDefaultCostPrice().setScale(QTY_SCALE, RoundingMode.HALF_UP);
        }
        if (stats != null && stats.lastCost() != null && stats.lastCost().signum() > 0) {
            return stats.lastCost().setScale(QTY_SCALE, RoundingMode.HALF_UP);
        }
        return ZERO.setScale(QTY_SCALE, RoundingMode.HALF_UP);
    }

    private String itemName(String businessId, String itemId) {
        return itemRepository.findByIdAndBusinessIdAndDeletedAtIsNull(itemId, businessId)
                .map(Item::getName)
                .orElse("Product");
    }

    private SupplierOrderActivity recordActivity(
            String businessId,
            String supplierId,
            String purchaseOrderId,
            String event,
            String actorUserId,
            String detail
    ) {
        SupplierOrderActivity activity = new SupplierOrderActivity();
        activity.setBusinessId(businessId);
        activity.setSupplierId(supplierId);
        activity.setPurchaseOrderId(purchaseOrderId);
        activity.setEvent(event);
        activity.setActorUserId(actorUserId);
        activity.setDetail(detail == null ? null : detail.trim().substring(0, Math.min(500, detail.trim().length())));
        return activityRepository.save(activity);
    }

    private static String plain(BigDecimal value) {
        return value == null ? "0" : value.stripTrailingZeros().toPlainString();
    }

    private record HistoryEntry(BigDecimal qty, BigDecimal unitCost, Instant at) {
    }

    private record HistoryStats(BigDecimal avgQty, BigDecimal lastCost, int count) {
    }

    private record MovementActivity(Instant lastSoldAt, Instant lastBoughtAt) {
        private static final MovementActivity NONE = new MovementActivity(null, null);

        private static boolean movedSince(MovementActivity activity, Instant since) {
            if (activity == null || since == null) {
                return false;
            }
            return (activity.lastSoldAt != null && !activity.lastSoldAt.isBefore(since))
                    || (activity.lastBoughtAt != null && !activity.lastBoughtAt.isBefore(since));
        }
    }

    private record Suggestion(
            String itemId,
            String itemName,
            BigDecimal qty,
            BigDecimal unitCost,
            String evidence
    ) {
    }

    private record Analysis(
            int consideredCount,
            int lowStockCount,
            int activityFilteredCount,
            List<Suggestion> suggestions,
            List<SupplierReplenishmentSkipped> skipped
    ) {
    }
}
