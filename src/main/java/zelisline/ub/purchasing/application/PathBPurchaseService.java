package zelisline.ub.purchasing.application;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import lombok.RequiredArgsConstructor;
import zelisline.ub.inventory.application.BatchNumberGenerator;
import zelisline.ub.catalog.application.PackageVariantStockResolver;
import zelisline.ub.catalog.domain.Item;
import zelisline.ub.catalog.domain.IdempotencyKey;
import zelisline.ub.catalog.domain.ItemPackOption;
import zelisline.ub.catalog.repository.IdempotencyKeyRepository;
import zelisline.ub.catalog.repository.ItemPackOptionRepository;
import zelisline.ub.catalog.repository.ItemRepository;
import zelisline.ub.finance.LedgerAccountCodes;
import zelisline.ub.finance.application.LedgerAccountResolver;
import zelisline.ub.finance.application.LedgerPostingPort;
import zelisline.ub.finance.domain.JournalEntry;
import zelisline.ub.identity.application.TokenHasher;
import zelisline.ub.inventory.WastageReason;
import zelisline.ub.inventory.domain.SupplyBatch;
import zelisline.ub.inventory.domain.SupplyBatchExpense;
import zelisline.ub.inventory.repository.SupplyBatchExpenseRepository;
import zelisline.ub.inventory.repository.SupplyBatchRepository;
import zelisline.ub.purchasing.PurchasingConstants;
import zelisline.ub.purchasing.api.dto.AddPathBLineRequest;
import zelisline.ub.purchasing.api.dto.CreatePathBSessionRequest;
import zelisline.ub.purchasing.api.dto.PathBLineResponse;
import zelisline.ub.purchasing.api.dto.PathBSessionDetailResponse;
import zelisline.ub.purchasing.api.dto.PathBSessionListRow;
import zelisline.ub.purchasing.api.dto.PostPathBLineBreakdown;
import zelisline.ub.purchasing.api.dto.PostPathBRequest;
import zelisline.ub.purchasing.api.dto.PostPathBResponse;
import zelisline.ub.purchasing.api.dto.PatchPathBSessionRequest;
import zelisline.ub.purchasing.api.dto.PatchPathBSupplyInvoiceLineRequest;
import zelisline.ub.purchasing.domain.InventoryBatch;
import zelisline.ub.purchasing.domain.RawPurchaseLine;
import zelisline.ub.purchasing.domain.RawPurchaseSession;
import zelisline.ub.purchasing.domain.StockMovement;
import zelisline.ub.purchasing.domain.SupplierInvoice;
import zelisline.ub.purchasing.domain.SupplierInvoiceLine;
import zelisline.ub.purchasing.repository.InventoryBatchRepository;
import zelisline.ub.purchasing.repository.RawPurchaseLineRepository;
import zelisline.ub.purchasing.repository.RawPurchaseSessionRepository;
import zelisline.ub.purchasing.repository.StockMovementRepository;
import zelisline.ub.purchasing.repository.SupplierInvoiceLineRepository;
import zelisline.ub.purchasing.repository.SupplierInvoiceRepository;
import zelisline.ub.purchasing.repository.SupplierPaymentAllocationRepository;
import zelisline.ub.sales.repository.SaleItemRepository;
import zelisline.ub.suppliers.repository.SupplierRepository;
import zelisline.ub.suppliers.application.SupplierPortalNotifyService;
import zelisline.ub.tenancy.repository.BranchRepository;

@Service
@RequiredArgsConstructor
public class PathBPurchaseService {

    private static final BigDecimal MONEY_SCALE = new BigDecimal("0.01");
    private static final int UNIT_SCALE = 4;
    private static final int MAX_SEQUENCE_DIGITS = 6;

    private final BatchNumberGenerator batchNumberGenerator;
    private final zelisline.ub.pharmacy.application.MedicineInboundCheck medicineInboundCheck;

    private final RawPurchaseSessionRepository sessionRepository;
    private final RawPurchaseLineRepository lineRepository;
    private final InventoryBatchRepository inventoryBatchRepository;
    private final StockMovementRepository stockMovementRepository;
    private final SupplierInvoiceRepository supplierInvoiceRepository;
    private final SupplierInvoiceLineRepository supplierInvoiceLineRepository;
    private final LedgerPostingPort ledgerPostingPort;
    private final LedgerAccountResolver ledgerAccountResolver;
    private final ItemRepository itemRepository;
    private final ItemPackOptionRepository itemPackOptionRepository;
    private final SupplierRepository supplierRepository;
    private final SupplyCostDefaultsService supplyCostDefaultsService;
    private final BranchRepository branchRepository;
    private final IdempotencyKeyRepository idempotencyKeyRepository;
    private final ObjectMapper objectMapper;
    private final PackageVariantStockResolver packageVariantStockResolver;
    private final PurchaseUnitConversionService purchaseUnitConversionService;
    private final SupplierPaymentAllocationRepository allocationRepository;
    private final SupplyBatchRepository supplyBatchRepository;
    private final SupplyBatchExpenseRepository supplyBatchExpenseRepository;
    private final SaleItemRepository saleItemRepository;
    private final SupplierPortalNotifyService supplierPortalNotifyService;
    private final ApplicationEventPublisher eventPublisher;
    private final SupplierPaymentService supplierPaymentService;

    public static String postRoute(String sessionId) {
        return "POST /api/v1/purchasing/path-b/sessions/%s/post".formatted(sessionId);
    }

    @Transactional
    public PathBSessionDetailResponse createSession(String businessId, CreatePathBSessionRequest req) {
        assertSupplierInBusiness(businessId, req.supplierId());
        assertBranchInBusiness(businessId, req.branchId());
        RawPurchaseSession s = new RawPurchaseSession();
        s.setBusinessId(businessId);
        s.setSupplierId(req.supplierId());
        s.setBranchId(req.branchId());
        s.setReceivedAt(req.receivedAt());
        s.setNotes(blankToNull(req.notes()));
        s.setClientDraftJson(blankToNull(req.clientDraftJson()));
        s.setStatus(PurchasingConstants.SESSION_DRAFT);
        sessionRepository.save(s);
        return detailOf(s);
    }

    @Transactional
    public PathBSessionDetailResponse patchSession(
            String businessId,
            String sessionId,
            PatchPathBSessionRequest req
    ) {
        RawPurchaseSession s = loadSession(businessId, sessionId);
        assertDraft(s);
        if (req.receivedAt() != null) {
            s.setReceivedAt(req.receivedAt());
        }
        if (req.notes() != null) {
            s.setNotes(blankToNull(req.notes()));
        }
        if (req.clientDraftJson() != null) {
            s.setClientDraftJson(blankToNull(req.clientDraftJson()));
        }
        sessionRepository.save(s);
        return detailOf(s);
    }

    @Transactional(readOnly = true)
    public PathBSessionDetailResponse getSession(String businessId, String sessionId) {
        RawPurchaseSession s = loadSession(businessId, sessionId);
        return detailOf(s);
    }

    @Transactional(readOnly = true)
    public List<PathBSessionListRow> listSessions(String businessId, String supplierId, String status) {
        String effectiveStatus = status != null && !status.isBlank() ? status.trim() : PurchasingConstants.SESSION_DRAFT;
        List<RawPurchaseSession> sessions = supplierId != null && !supplierId.isBlank()
                ? sessionRepository.findByBusinessIdAndSupplierIdAndStatusOrderByCreatedAtDesc(
                        businessId, supplierId.trim(), effectiveStatus)
                : sessionRepository.findByBusinessIdAndStatusOrderByCreatedAtDesc(businessId, effectiveStatus);
        return sessions.stream().map(this::toListRow).toList();
    }

    private PathBSessionListRow toListRow(RawPurchaseSession s) {
        List<RawPurchaseLine> lines = lineRepository.findBySessionIdOrderBySortOrderAscIdAsc(s.getId());
        BigDecimal total = lines.stream()
                .map(RawPurchaseLine::getAmountMoney)
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .setScale(2, RoundingMode.HALF_UP);
        return new PathBSessionListRow(
                s.getId(),
                s.getSupplierId(),
                s.getBranchId(),
                s.getReceivedAt(),
                s.getStatus(),
                lines.size(),
                total
        );
    }

    @Transactional
    public PathBLineResponse addLine(String businessId, String sessionId, AddPathBLineRequest req) {
        RawPurchaseSession s = loadSession(businessId, sessionId);
        assertDraft(s);
        RawPurchaseLine line = new RawPurchaseLine();
        line.setBusinessId(s.getBusinessId());
        line.setSessionId(s.getId());
        line.setSortOrder(lineRepository.maxSortOrder(sessionId) + 1);
        line.setDescriptionText(req.description().trim());
        line.setAmountMoney(req.amountMoney().setScale(2, RoundingMode.HALF_UP));
        line.setSuggestedItemId(blankToNull(req.suggestedItemId()));
        line.setPackOptionId(blankToNull(req.packOptionId()));
        applyDraftLineFields(line, req);
        applyPurchasePackaging(businessId, line, req);
        line.setLineStatus(PurchasingConstants.LINE_PENDING);
        lineRepository.save(line);
        return toLineResponse(line);
    }

    @Transactional
    public PathBLineResponse patchLine(
            String businessId,
            String sessionId,
            String lineId,
            AddPathBLineRequest req
    ) {
        RawPurchaseSession s = loadSession(businessId, sessionId);
        assertDraft(s);
        RawPurchaseLine line = lineRepository.findById(lineId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Line not found"));
        if (!sessionId.equals(line.getSessionId())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Line does not belong to session");
        }
        if (!PurchasingConstants.LINE_PENDING.equals(line.getLineStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Line cannot be edited");
        }
        line.setDescriptionText(req.description().trim());
        line.setAmountMoney(req.amountMoney().setScale(2, RoundingMode.HALF_UP));
        line.setSuggestedItemId(blankToNull(req.suggestedItemId()));
        line.setPackOptionId(blankToNull(req.packOptionId()));
        applyDraftLineFields(line, req);
        applyPurchasePackaging(businessId, line, req);
        lineRepository.save(line);
        return toLineResponse(line);
    }

    @Transactional
    public void deleteLine(String businessId, String sessionId, String lineId) {
        RawPurchaseSession s = loadSession(businessId, sessionId);
        assertDraft(s);
        RawPurchaseLine line = lineRepository.findById(lineId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Line not found"));
        if (!sessionId.equals(line.getSessionId())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Line does not belong to session");
        }
        if (!PurchasingConstants.LINE_PENDING.equals(line.getLineStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Line cannot be deleted");
        }
        lineRepository.delete(line);
    }

    @Transactional
    public PostPathBResponse postSession(String businessId, String sessionId, PostPathBRequest req, String idemKey) {
        if (idemKey != null && !idemKey.isBlank()) {
            return postWithIdempotency(businessId, sessionId, req, idemKey.trim());
        }
        return executePost(businessId, sessionId, req);
    }

    private PostPathBResponse postWithIdempotency(String businessId, String sessionId, PostPathBRequest req, String keyRaw) {
        String route = postRoute(sessionId);
        String keyHash = TokenHasher.sha256Hex(keyRaw);
        synchronized ((businessId + "|" + route + "|" + keyHash).intern()) {
            String bodyJson;
            try {
                bodyJson = objectMapper.writeValueAsString(req);
            } catch (JsonProcessingException e) {
                throw new IllegalStateException(e);
            }
            String bodyHash = TokenHasher.sha256Hex(bodyJson);
            Optional<IdempotencyKey> existing = idempotencyKeyRepository.findByBusinessIdAndKeyHashAndRoute(
                    businessId, keyHash, route);
            if (existing.isPresent()) {
                IdempotencyKey row = existing.get();
                if (!row.getBodyHash().equals(bodyHash)) {
                    throw new ResponseStatusException(
                            HttpStatus.CONFLICT, "Idempotency key already used with a different request body");
                }
                try {
                    return objectMapper.readValue(row.getResponseJson(), PostPathBResponse.class);
                } catch (JsonProcessingException e) {
                    throw new IllegalStateException(e);
                }
            }
            PostPathBResponse response = executePost(businessId, sessionId, req);
            persistIdempotency(businessId, keyHash, bodyHash, route, response);
            return response;
        }
    }

    private void persistIdempotency(
            String businessId,
            String keyHash,
            String bodyHash,
            String route,
            PostPathBResponse response
    ) {
        String json;
        try {
            json = objectMapper.writeValueAsString(response);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
        IdempotencyKey row = new IdempotencyKey();
        row.setBusinessId(businessId);
        row.setKeyHash(keyHash);
        row.setRoute(route);
        row.setBodyHash(bodyHash);
        row.setHttpStatus(HttpStatus.OK.value());
        row.setResponseJson(json);
            try {
                idempotencyKeyRepository.save(row);
            } catch (DataIntegrityViolationException e) {
                IdempotencyKey replay = idempotencyKeyRepository
                        .findByBusinessIdAndKeyHashAndRoute(businessId, keyHash, route)
                        .orElseThrow(() -> e);
                if (!replay.getBodyHash().equals(bodyHash)) {
                    throw new ResponseStatusException(
                            HttpStatus.CONFLICT, "Idempotency key already used with a different request body");
                }
            }
    }

    private PostPathBResponse executePost(String businessId, String sessionId, PostPathBRequest req) {
        RawPurchaseSession session = sessionRepository
                .findByIdAndBusinessIdForUpdate(sessionId, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Session not found"));
        assertDraft(session);
        List<RawPurchaseLine> dbLines = lineRepository.findBySessionIdOrderBySortOrderAscIdAsc(sessionId);
        if (dbLines.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Session has no lines");
        }
        validateBreakdown(dbLines, req);
        LedgerAccountResolver lar = ledgerAccountResolver; // local alias for brevity

        Map<String, PostPathBLineBreakdown> breakdownByLineId = req.lines().stream()
                .collect(Collectors.toMap(PostPathBLineBreakdown::lineId, b -> b));
        List<RawPurchaseLine> postedLines = new ArrayList<>();
        BigDecimal sumInv = BigDecimal.ZERO;
        BigDecimal sumWaste = BigDecimal.ZERO;
        BigDecimal apTotal = BigDecimal.ZERO;
        List<LinePostPlan> plans = new ArrayList<>();
        for (RawPurchaseLine line : dbLines) {
            PostPathBLineBreakdown br = breakdownByLineId.get(line.getId());
            if (br == null) {
                continue;
            }
            postedLines.add(line);
            Item item = itemRepository.findByIdAndBusinessIdAndDeletedAtIsNull(br.itemId(), businessId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Item not found"));
            validatePackagingAgainstDraft(line, br);
            // The posted item can differ from the draft's suggested item: check the one that gets the stock.
            packageVariantStockResolver.rejectBuyingPackOnPackSku(
                    item,
                    br.unitsPerPurchaseUnit() != null ? br.unitsPerPurchaseUnit() : line.getUnitsPerPurchaseUnit());
            if (line.getUnitsPerPurchaseUnit() == null
                    || line.getUnitsPerPurchaseUnit().compareTo(BigDecimal.ONE) <= 0) {
                purchaseUnitConversionService.assertMatchesPosted(
                        businessId,
                        session.getSupplierId(),
                        br.itemId(),
                        br.usableQty(),
                        br.purchaseQty(),
                        br.purchaseUnit()
                );
            }
            CostSplit split = splitLine(line.getAmountMoney(), br.usableQty(), br.wastageQty());
            String lot = zelisline.ub.pharmacy.application.MedicineReceivingGuard.normalizeLot(
                    br.lotNumber() != null && !br.lotNumber().isBlank() ? br.lotNumber() : line.getDraftLotNumber());
            LocalDate lineExpiry = br.expiryDate();
            if (br.usableQty().signum() > 0) {
                medicineInboundCheck.requireLotAndExpiry(businessId, item, lot, lineExpiry);
            }
            line.setDraftLotNumber(lot);
            plans.add(new LinePostPlan(line, item, br.itemId(), br.usableQty(), br.wastageQty(), split, lineExpiry));
            sumInv = sumInv.add(split.inventoryMoney());
            sumWaste = sumWaste.add(split.wastageMoney());
            apTotal = apTotal.add(line.getAmountMoney());
        }
        if (postedLines.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "No lines selected to receive");
        }
        if (sumInv.add(sumWaste).compareTo(apTotal) != 0) {
            throw new IllegalStateException("Journal allocation rounding drift");
        }

        SupplyBatch sb = new SupplyBatch();
        sb.setBusinessId(businessId);
        sb.setBranchId(session.getBranchId());
        sb.setSupplierId(session.getSupplierId());
        sb.setBatchNumber(batchNumberGenerator.next(session.getSupplierId(), supplierRepository.findByIdAndBusinessIdAndDeletedAtIsNull(session.getSupplierId(), businessId).map(zelisline.ub.suppliers.domain.Supplier::getName).orElse(null), session.getReceivedAt(), businessId));
        sb.setBatchName(null);
        sb.setSourceType(PurchasingConstants.BATCH_SOURCE_PATH_B);
        sb.setSourceId(session.getId());
        sb.setItemCount(0);
        sb.setTotalInitialQuantity(BigDecimal.ZERO);
        sb.setTotalRemainingQuantity(BigDecimal.ZERO);
        sb.setReceivedAt(session.getReceivedAt());
        sb.setStatus("active");
        supplyBatchRepository.save(sb);

        int itemCount = 0;
        BigDecimal totalInitial = BigDecimal.ZERO;
        BigDecimal totalRemaining = BigDecimal.ZERO;
        for (LinePostPlan plan : plans) {
            applyLinePost(businessId, session, plan, sb);
            if (plan.usableQty().signum() > 0) {
                itemCount++;
                totalInitial = totalInitial.add(plan.usableQty());
                totalRemaining = totalRemaining.add(plan.usableQty());
            }
        }
        sb.setItemCount(itemCount);
        sb.setTotalInitialQuantity(totalInitial);
        sb.setTotalRemainingQuantity(totalRemaining);
        supplyBatchRepository.save(sb);

        LocalDate invoiceDate = LocalDate.ofInstant(session.getReceivedAt(), ZoneOffset.UTC);
        String invoiceNumber = nextPathBInvoiceNumber(businessId);
        SupplierInvoice inv = new SupplierInvoice();
        inv.setBusinessId(businessId);
        inv.setSupplierId(session.getSupplierId());
        inv.setRawPurchaseSessionId(session.getId());
        inv.setInvoiceNumber(invoiceNumber);
        inv.setInvoiceDate(invoiceDate);
        inv.setDueDate(invoiceDate.plusDays(30));
        inv.setSubtotal(apTotal.setScale(2, RoundingMode.HALF_UP));
        inv.setTaxTotal(BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP));
        inv.setGrandTotal(apTotal.setScale(2, RoundingMode.HALF_UP));
        inv.setStatus(PurchasingConstants.INVOICE_POSTED);
        supplierInvoiceRepository.save(inv);

        Map<String, Item> itemByLineId = plans.stream()
                .collect(Collectors.toMap(p -> p.line().getId(), LinePostPlan::item));
        int sort = 0;
        for (RawPurchaseLine line : postedLines) {
            BigDecimal qty = line.getUsableQty().add(line.getWastageQty());
            BigDecimal unit = line.getAmountMoney().divide(qty, UNIT_SCALE, RoundingMode.HALF_UP);
            SupplierInvoiceLine sil = new SupplierInvoiceLine();
            sil.setBusinessId(inv.getBusinessId());
            sil.setInvoiceId(inv.getId());
            sil.setDescription(line.getDescriptionText());
            sil.setItemId(line.getPostedItemId());
            sil.setQty(qty);
            sil.setUnitCost(unit);
            sil.setLineTotal(line.getAmountMoney().setScale(2, RoundingMode.HALF_UP));
            sil.setSortOrder(sort++);
            sil.setRawLineId(line.getId());
            snapshotInvoiceLinePackaging(sil, line, breakdownByLineId.get(line.getId()),
                    itemByLineId.get(line.getId()));
            supplierInvoiceLineRepository.save(sil);
        }

        JournalEntry entry = new JournalEntry();
        entry.setBusinessId(businessId);
        entry.setEntryDate(invoiceDate);
        entry.setSourceType(PurchasingConstants.JOURNAL_SOURCE_PATH_B);
        entry.setSourceId(session.getId());
        entry.setMemo("Path B purchase " + invoiceNumber);
        BigDecimal sumInv2 = sumInv.setScale(2, RoundingMode.HALF_UP);
        BigDecimal sumWaste2 = sumWaste.setScale(2, RoundingMode.HALF_UP);
        BigDecimal ap2 = apTotal.setScale(2, RoundingMode.HALF_UP);
        if (sumInv2.signum() > 0) {
            entry.debit(lar.resolveId(businessId, LedgerAccountCodes.INVENTORY), sumInv2);
        }
        if (sumWaste2.signum() > 0) {
            entry.debit(lar.resolveId(businessId, LedgerAccountCodes.INVENTORY_SHRINKAGE), sumWaste2);
        }
        entry.credit(lar.resolveId(businessId, LedgerAccountCodes.ACCOUNTS_PAYABLE), ap2);
        String jeId = ledgerPostingPort.post(entry);

        int pendingRemaining = lineRepository.countBySessionIdAndLineStatus(sessionId, PurchasingConstants.LINE_PENDING);
        String sessionStatus = pendingRemaining == 0 ? PurchasingConstants.SESSION_POSTED : PurchasingConstants.SESSION_DRAFT;
        session.setStatus(sessionStatus);
        sessionRepository.save(session);

        supplierPortalNotifyService.notifySupplyPostedAfterCommit(
                businessId,
                session.getSupplierId(),
                invoiceNumber,
                ap2);

        supplierPaymentService.applyAvailablePrepaymentToInvoice(businessId, inv.getId());

        eventPublisher.publishEvent(
                new zelisline.ub.platform.realtime.RealtimeBridge.SupplyPostedEvent(
                        businessId, session.getBranchId(), inv.getId(), invoiceNumber, ap2));

        return new PostPathBResponse(session.getId(), sessionStatus, inv.getId(), invoiceNumber, jeId, ap2, postedLines.size(), sb.getId());
    }



    private void applyLinePost(String businessId, RawPurchaseSession session, LinePostPlan p, SupplyBatch sb) {
        RawPurchaseLine line = p.line();
        CostSplit s = p.split();
        if (p.usableQty().signum() > 0) {
            PackageVariantStockResolver.StockPickResolution inbound = packageVariantStockResolver.resolveInbound(
                    businessId, p.itemId(), p.usableQty());
            Item holder = packageVariantStockResolver.requireInventoryHolder(businessId, inbound.stockItemId());
            BigDecimal unitCost = s.inventoryMoney().divide(inbound.stockQuantity(), UNIT_SCALE, RoundingMode.HALF_UP);
            InventoryBatch b = new InventoryBatch();
            b.setBusinessId(businessId);
            b.setBranchId(session.getBranchId());
            b.setItemId(inbound.stockItemId());
            b.setSupplyBatchId(sb.getId());
            b.setSupplierId(session.getSupplierId());
            b.setBatchNumber("B-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase());
            b.setSourceType(PurchasingConstants.BATCH_SOURCE_PATH_B);
            b.setSourceId(line.getId());
            b.setInitialQuantity(inbound.stockQuantity());
            b.setQuantityRemaining(inbound.stockQuantity());
            b.setUnitCost(unitCost);
            b.setReceivedAt(session.getReceivedAt());
            if (p.expiryDate() != null) {
                b.setExpiryDate(p.expiryDate());
            }
            b.setLotNumber(zelisline.ub.pharmacy.application.MedicineReceivingGuard.normalizeLot(
                    line.getDraftLotNumber()));
            inventoryBatchRepository.save(b);

            StockMovement sm = new StockMovement();
            sm.setBusinessId(businessId);
            sm.setBranchId(session.getBranchId());
            sm.setItemId(inbound.stockItemId());
            sm.setBatchId(b.getId());
            sm.setMovementType(PurchasingConstants.MOVEMENT_RECEIPT);
            sm.setReferenceType(PurchasingConstants.STOCK_REF_RAW_LINE);
            sm.setReferenceId(line.getId());
            sm.setQuantityDelta(inbound.stockQuantity());
            sm.setUnitCost(unitCost);
            stockMovementRepository.save(sm);

            BigDecimal base = holder.getCurrentStock() == null ? BigDecimal.ZERO : holder.getCurrentStock();
            holder.setCurrentStock(base.add(inbound.stockQuantity()));
            itemRepository.save(holder);

            line.setInventoryBatchId(b.getId());
            // The supply's price becomes the product's default buying price. It is quoted per catalog unit of the
            // purchased item (a tray, not an egg); `unitCost` above is per base stock unit, for the batch only.
            BigDecimal catalogUnitCost = s.inventoryMoney().divide(p.usableQty(), UNIT_SCALE, RoundingMode.HALF_UP);
            supplyCostDefaultsService.recordSupplyCost(
                    businessId, session.getSupplierId(), p.itemId(), catalogUnitCost);
        }
        if (p.wastageQty().signum() > 0) {
            BigDecimal wUnit = s.wastageMoney().divide(p.wastageQty(), UNIT_SCALE, RoundingMode.HALF_UP);

            // ── Create a wastage batch to hold the "wasted" stock record ──
            InventoryBatch wasteBatch = new InventoryBatch();
            wasteBatch.setBusinessId(businessId);
            wasteBatch.setBranchId(session.getBranchId());
            wasteBatch.setItemId(p.itemId());
            wasteBatch.setSupplierId(session.getSupplierId());
            wasteBatch.setBatchNumber("W-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase());
            wasteBatch.setSourceType("path_b_wastage");
            wasteBatch.setSourceId(line.getId());
            wasteBatch.setInitialQuantity(p.wastageQty());
            wasteBatch.setQuantityRemaining(BigDecimal.ZERO);  // fully depleted
            wasteBatch.setUnitCost(wUnit);
            wasteBatch.setReceivedAt(session.getReceivedAt());
            wasteBatch.setStatus("depleted");                  // not pickable
            inventoryBatchRepository.save(wasteBatch);

            // ── Record movement linked to the wastage batch ───────────────
            StockMovement wm = new StockMovement();
            wm.setBusinessId(businessId);
            wm.setBranchId(session.getBranchId());
            wm.setItemId(p.itemId());
            wm.setBatchId(wasteBatch.getId());
            wm.setMovementType(PurchasingConstants.MOVEMENT_WASTAGE);
            wm.setReferenceType(PurchasingConstants.STOCK_REF_RAW_LINE);
            wm.setReferenceId(line.getId());
            wm.setQuantityDelta(p.wastageQty().negate());
            wm.setUnitCost(wUnit);
            wm.setReason(WastageReason.SPOILAGE.name() + " — Path B breakdown");
            wm.setWastageReason(WastageReason.SPOILAGE.name());
            stockMovementRepository.save(wm);
        }
        line.setPostedItemId(p.itemId());
        line.setUsableQty(p.usableQty());
        line.setWastageQty(p.wastageQty());
        line.setLineStatus(PurchasingConstants.LINE_POSTED);
        lineRepository.save(line);
    }

    private static void validateBreakdown(List<RawPurchaseLine> dbLines, PostPathBRequest req) {
        if (req.lines().isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Breakdown must include at least one line");
        }
        Map<String, RawPurchaseLine> dbById = dbLines.stream()
                .collect(Collectors.toMap(RawPurchaseLine::getId, l -> l));
        Set<String> seenLineIds = new HashSet<>();
        Set<String> seenItemIds = new HashSet<>();
        for (PostPathBLineBreakdown b : req.lines()) {
            RawPurchaseLine dbLine = dbById.get(b.lineId());
            if (dbLine == null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown line id");
            }
            if (PurchasingConstants.LINE_POSTED.equals(dbLine.getLineStatus())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "Line " + b.lineId() + " has already been received");
            }
            if (!seenLineIds.add(b.lineId())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Duplicate line in breakdown");
            }
            if (b.usableQty().signum() <= 0 && b.wastageQty().signum() <= 0) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Each line needs usable or wastage quantity");
            }
            if (!seenItemIds.add(b.itemId())) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "Duplicate item on multiple lines — combine quantities or use a separate receipt");
            }
        }
    }

    /** Allocates the next short sequential supply code for the shop: {@code PB-1}, {@code PB-2}, … */
    private String nextPathBInvoiceNumber(String businessId) {
        long seq = nextSequence(supplierInvoiceRepository.findPbPrefixedInvoiceNumbers(businessId));
        String candidate = "PB-" + seq;
        int guard = 0;
        while (supplierInvoiceRepository.existsByBusinessIdAndInvoiceNumber(businessId, candidate)
                && guard < 50) {
            seq++;
            candidate = "PB-" + seq;
            guard++;
        }
        if (supplierInvoiceRepository.existsByBusinessIdAndInvoiceNumber(businessId, candidate)) {
            candidate = "PB-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        }
        return candidate;
    }

    static long nextSequence(List<String> existingPbNumbers) {
        long seq = 1L;
        for (String existing : existingPbNumbers) {
            long value = sequenceValue(existing);
            if (value >= seq) {
                seq = value + 1L;
            }
        }
        return seq;
    }

    /**
     * Sequence value of a {@code PB-<n>} code, or 0 for anything else. Legacy codes carried a slice of the
     * session UUID (e.g. {@code PB-ED29096EE823}, or all-digit ones like {@code PB-64974384}), so only short
     * suffixes count — otherwise one legacy code would push the whole shop's numbering into the millions.
     */
    private static long sequenceValue(String invoiceNumber) {
        if (invoiceNumber == null || !invoiceNumber.startsWith("PB-")) {
            return 0L;
        }
        String suffix = invoiceNumber.substring(3);
        if (suffix.isEmpty() || suffix.length() > MAX_SEQUENCE_DIGITS || suffix.charAt(0) == '0') {
            return 0L;
        }
        if (!suffix.chars().allMatch(Character::isDigit)) {
            return 0L;
        }
        return Long.parseLong(suffix);
    }

    private record CostSplit(BigDecimal inventoryMoney, BigDecimal wastageMoney) {
    }

    private static CostSplit splitLine(BigDecimal lineAmount, BigDecimal usable, BigDecimal wastage) {
        BigDecimal q = usable.add(wastage);
        BigDecimal unit = lineAmount.divide(q, 6, RoundingMode.HALF_UP);
        BigDecimal invMoney = unit.multiply(usable).setScale(2, RoundingMode.HALF_UP);
        BigDecimal wasteMoney = lineAmount.subtract(invMoney);
        return new CostSplit(invMoney, wasteMoney);
    }

    private record LinePostPlan(
            RawPurchaseLine line,
            Item item,
            String itemId,
            BigDecimal usableQty,
            BigDecimal wastageQty,
            CostSplit split,
            LocalDate expiryDate
    ) {
    }

    private RawPurchaseSession loadSession(String businessId, String sessionId) {
        return sessionRepository.findByIdAndBusinessId(sessionId, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Session not found"));
    }

    private static void assertDraft(RawPurchaseSession s) {
        if (!PurchasingConstants.SESSION_DRAFT.equals(s.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Session is not editable");
        }
    }

    private void assertSupplierInBusiness(String businessId, String supplierId) {
        supplierRepository.findByIdAndBusinessIdAndDeletedAtIsNull(supplierId, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Supplier not found"));
    }

    private void assertBranchInBusiness(String businessId, String branchId) {
        branchRepository.findByIdAndBusinessIdAndDeletedAtIsNull(branchId, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Branch not found"));
    }

    private PathBSessionDetailResponse detailOf(RawPurchaseSession s) {
        List<PathBLineResponse> lines = lineRepository.findBySessionIdOrderBySortOrderAscIdAsc(s.getId()).stream()
                .map(PathBPurchaseService::toLineResponse)
                .toList();
        return new PathBSessionDetailResponse(
                s.getId(),
                s.getSupplierId(),
                s.getBranchId(),
                s.getReceivedAt(),
                s.getNotes(),
                s.getStatus(),
                s.getClientDraftJson(),
                lines
        );
    }

    private static void applyDraftLineFields(RawPurchaseLine line, AddPathBLineRequest req) {
        line.setDraftQty(scaleNullable(req.draftQty(), UNIT_SCALE));
        line.setDraftUnitCost(scaleNullable(req.draftUnitCost(), UNIT_SCALE));
        line.setDraftSellPrice(scaleNullable(req.draftSellPrice(), 2));
        line.setDraftExpiryDate(req.draftExpiryDate());
        line.setDraftLotNumber(zelisline.ub.pharmacy.application.MedicineReceivingGuard.normalizeLot(
                req.draftLotNumber()));
    }

    /**
     * Resolves the packaging the buyer entered and expands it to base stock units.
     *
     * <p>Priority: a saved item pack option (authoritative size) → an inline custom pack
     * ({@code unitsPerPurchaseUnit} + {@code purchaseQty}) → legacy unit mode. The expanded
     * {@code draftQty} is what reaches the shelf; the pack values are snapshotted on the line
     * so a reloaded draft still shows "5 cartons × 24" instead of 120 pieces.
     */
    private void applyPurchasePackaging(String businessId, RawPurchaseLine line, AddPathBLineRequest req) {
        String itemId = line.getSuggestedItemId();
        Item item = itemId == null ? null : itemRepository
                .findByIdAndBusinessIdAndDeletedAtIsNull(itemId, businessId).orElse(null);
        if (itemId != null && item == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Item not found");
        }

        BigDecimal unitsPerPurchaseUnit = null;
        String purchaseUnit = blankToNull(req.purchaseUnit());
        BigDecimal packPrice = req.packPrice();
        String packOptionId = blankToNull(req.packOptionId());

        if (packOptionId != null) {
            if (itemId == null) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST, "packOptionId requires suggestedItemId");
            }
            ItemPackOption option = itemPackOptionRepository
                    .findByIdAndBusinessIdAndItemId(packOptionId, businessId, itemId)
                    .orElseThrow(() -> new ResponseStatusException(
                            HttpStatus.BAD_REQUEST, "Pack option does not belong to this item"));
            if (!option.isActive()) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST, "Pack option is no longer available");
            }
            if (req.unitsPerPurchaseUnit() != null
                    && req.unitsPerPurchaseUnit().compareTo(option.getUnitsPerPack()) != 0) {
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT,
                        "The saved pack size changed; pick the pack again or enter a custom size");
            }
            unitsPerPurchaseUnit = option.getUnitsPerPack();
            if (purchaseUnit == null) {
                purchaseUnit = option.getPackUnit();
            }
            if (packPrice == null) {
                packPrice = option.getDefaultPackPrice();
            }
        } else if (req.unitsPerPurchaseUnit() != null
                && req.unitsPerPurchaseUnit().compareTo(BigDecimal.ONE) > 0) {
            unitsPerPurchaseUnit = req.unitsPerPurchaseUnit();
            if (purchaseUnit == null) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "A custom pack needs a purchase unit (carton, bale, sack…)");
            }
        }

        packageVariantStockResolver.rejectBuyingPackOnPackSku(item, unitsPerPurchaseUnit);

        // Old clients send only the expanded qty; when a pack is present that qty is the pack count.
        BigDecimal purchaseQty = req.purchaseQty() != null ? req.purchaseQty() : req.draftQty();

        if (unitsPerPurchaseUnit != null && purchaseQty != null) {
            BigDecimal baseQty = purchaseQty.multiply(unitsPerPurchaseUnit)
                    .setScale(UNIT_SCALE, RoundingMode.HALF_UP);
            if (baseQty.signum() > 0) {
                line.setDraftQty(baseQty);
                line.setDraftUnitCost(line.getAmountMoney()
                        .divide(baseQty, UNIT_SCALE, RoundingMode.HALF_UP));
            }
            if (packPrice == null) {
                packPrice = line.getAmountMoney()
                        .divide(purchaseQty, UNIT_SCALE, RoundingMode.HALF_UP);
            }
            line.setPurchaseUnit(purchaseUnit);
            line.setPurchaseQty(purchaseQty);
            line.setUnitsPerPurchaseUnit(unitsPerPurchaseUnit);
            line.setPackPrice(packPrice);
            return;
        }

        // Unit mode: one purchase unit is one base unit.
        if (purchaseQty != null) {
            line.setPurchaseQty(purchaseQty);
            line.setUnitsPerPurchaseUnit(BigDecimal.ONE);
        } else {
            line.setUnitsPerPurchaseUnit(null);
        }
        line.setPurchaseUnit(purchaseUnit != null ? purchaseUnit : unitTypeOf(item));
        line.setPackPrice(packPrice);
    }

    /**
     * The stored draft line is the source of truth for a packaged line. A post whose
     * {@code usableQty + wastageQty} disagrees with {@code purchaseQty × unitsPerPurchaseUnit}
     * is rejected rather than silently inflating or losing stock.
     */
    private static void validatePackagingAgainstDraft(RawPurchaseLine line, PostPathBLineBreakdown br) {
        BigDecimal storedUnits = line.getUnitsPerPurchaseUnit();
        if (storedUnits != null && br.unitsPerPurchaseUnit() != null
                && storedUnits.compareTo(br.unitsPerPurchaseUnit()) != 0) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "The pack size changed after this line was added; remove and re-add the line");
        }
        BigDecimal units = br.unitsPerPurchaseUnit() != null ? br.unitsPerPurchaseUnit() : storedUnits;
        if (units == null || units.compareTo(BigDecimal.ONE) <= 0) {
            return;
        }
        BigDecimal packs = br.purchaseQty() != null ? br.purchaseQty() : line.getPurchaseQty();
        if (packs == null) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Purchase quantity is required for a packaged line");
        }
        BigDecimal expected = packs.multiply(units).setScale(UNIT_SCALE, RoundingMode.HALF_UP);
        BigDecimal posted = br.usableQty().add(br.wastageQty())
                .setScale(UNIT_SCALE, RoundingMode.HALF_UP);
        if (posted.compareTo(expected) != 0) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Received quantity does not match the packaging: " + packs.toPlainString()
                            + " × " + units.toPlainString() + " = " + expected.toPlainString()
                            + " base units, but " + posted.toPlainString() + " were posted");
        }
    }

    private static String unitTypeOf(Item item) {
        return item == null ? null : blankToNull(item.getUnitType());
    }

    /**
     * Copies the packaging used on a receipt onto its posted invoice line. History keeps the
     * numbers as they were at post time; later pack-option edits never touch these columns.
     */
    private static void snapshotInvoiceLinePackaging(
            SupplierInvoiceLine sil,
            RawPurchaseLine line,
            PostPathBLineBreakdown br,
            Item item
    ) {
        String purchaseUnit = line.getPurchaseUnit();
        if (purchaseUnit == null && br != null) {
            purchaseUnit = blankToNull(br.purchaseUnit());
        }
        BigDecimal purchaseQty = line.getPurchaseQty() != null
                ? line.getPurchaseQty()
                : (br != null ? br.purchaseQty() : null);
        BigDecimal units = line.getUnitsPerPurchaseUnit() != null
                ? line.getUnitsPerPurchaseUnit()
                : (br != null ? br.unitsPerPurchaseUnit() : null);
        BigDecimal packPrice = line.getPackPrice() != null
                ? line.getPackPrice()
                : (br != null ? br.packPrice() : null);
        String packOptionId = line.getPackOptionId() != null
                ? line.getPackOptionId()
                : (br != null ? blankToNull(br.packOptionId()) : null);
        sil.setPackOptionId(packOptionId);
        sil.setPurchaseUnit(purchaseUnit);
        sil.setPurchaseQty(purchaseQty);
        sil.setUnitsPerPurchaseUnit(units);
        sil.setPackPrice(packPrice);
        sil.setBaseUnit(item == null ? null : blankToNull(item.getUnitType()));

        // Older drafts carried no packaging snapshot; fill it so a reversed line reopens with packs.
        if (line.getPurchaseUnit() == null) {
            line.setPurchaseUnit(purchaseUnit);
            line.setPurchaseQty(purchaseQty);
            line.setUnitsPerPurchaseUnit(units);
            line.setPackPrice(packPrice);
        }
    }

    /**
     * Keeps an edited invoice line honest: a quantity that is still a whole number of packs
     * refreshes the pack count and pack price; anything else drops the pack view instead of
     * pretending the edit was made in packs.
     */
    private static void resyncInvoiceLinePackaging(
            SupplierInvoiceLine sil,
            BigDecimal qty,
            BigDecimal lineTotal
    ) {
        BigDecimal units = sil.getUnitsPerPurchaseUnit();
        if (units == null || units.compareTo(BigDecimal.ONE) <= 0) {
            sil.setPurchaseQty(qty);
            sil.setPackPrice(qty.signum() > 0
                    ? lineTotal.divide(qty, UNIT_SCALE, RoundingMode.HALF_UP)
                    : null);
            return;
        }
        BigDecimal packs = qty.divide(units, UNIT_SCALE, RoundingMode.HALF_UP);
        BigDecimal whole = packs.setScale(0, RoundingMode.HALF_UP);
        if (whole.signum() > 0 && whole.multiply(units).compareTo(qty) == 0) {
            sil.setPurchaseQty(whole);
            sil.setPackPrice(lineTotal.divide(whole, UNIT_SCALE, RoundingMode.HALF_UP));
        } else {
            sil.setPurchaseUnit(null);
            sil.setPurchaseQty(null);
            sil.setUnitsPerPurchaseUnit(null);
            sil.setPackPrice(null);
        }
    }

    private static BigDecimal scaleNullable(BigDecimal value, int scale) {
        if (value == null) {
            return null;
        }
        return value.setScale(scale, RoundingMode.HALF_UP);
    }

    private static PathBLineResponse toLineResponse(RawPurchaseLine l) {
        return new PathBLineResponse(
                l.getId(),
                l.getSortOrder(),
                l.getDescriptionText(),
                l.getAmountMoney(),
                l.getSuggestedItemId(),
                l.getLineStatus(),
                l.getDraftQty(),
                l.getDraftUnitCost(),
                l.getDraftSellPrice(),
                l.getDraftExpiryDate(),
                l.getPackOptionId(),
                l.getDraftLotNumber(),
                l.getPurchaseUnit(),
                l.getPurchaseQty(),
                l.getUnitsPerPurchaseUnit(),
                l.getPackPrice()
        );
    }

    /**
     * Reverse inventory effect for a posted Path B line (becomes {@link PurchasingConstants#LINE_PENDING}).
     * Fails when usable stock from the receipt has already been sold or otherwise consumed.
     */
    public void reversePostedPathBLine(String businessId, RawPurchaseLine line) {
        if (!PurchasingConstants.LINE_POSTED.equals(line.getLineStatus())) {
            return;
        }
        String usableBatchId = line.getInventoryBatchId();
        if (usableBatchId != null) {
            InventoryBatch batch = inventoryBatchRepository
                    .findByIdAndBusinessId(usableBatchId, businessId)
                    .orElse(null);
            if (batch != null) {
                BigDecimal initial = batch.getInitialQuantity() == null ? BigDecimal.ZERO : batch.getInitialQuantity();
                BigDecimal remaining = batch.getQuantityRemaining() == null ? BigDecimal.ZERO : batch.getQuantityRemaining();
                if (remaining.compareTo(initial) < 0) {
                    throw new ResponseStatusException(
                            HttpStatus.CONFLICT,
                            "Stock from this supply has already been used; cannot reverse or delete");
                }
            }
            if (!saleItemRepository.findByBatchId(usableBatchId).isEmpty()) {
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT,
                        "Stock from this supply has already been sold; cannot reverse or delete");
            }
        }

        List<StockMovement> moves = stockMovementRepository.findByBusinessIdAndReferenceTypeAndReferenceId(
                businessId,
                PurchasingConstants.STOCK_REF_RAW_LINE,
                line.getId()
        );
        for (StockMovement sm : moves) {
            Item item = itemRepository.findByIdAndBusinessIdAndDeletedAtIsNull(sm.getItemId(), businessId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Item not found"));
            if (PurchasingConstants.MOVEMENT_RECEIPT.equals(sm.getMovementType())) {
                BigDecimal delta = sm.getQuantityDelta();
                BigDecimal base = item.getCurrentStock() == null ? BigDecimal.ZERO : item.getCurrentStock();
                item.setCurrentStock(base.subtract(delta));
                itemRepository.save(item);
            }
            // Append-only ledger: never delete history. Detach the original movement from the
            // batch we are about to remove and book a compensating movement so the two net to zero.
            sm.setBatchId(null);
            stockMovementRepository.save(sm);
            StockMovement reversal = new StockMovement();
            reversal.setBusinessId(businessId);
            reversal.setBranchId(sm.getBranchId());
            reversal.setItemId(sm.getItemId());
            reversal.setBatchId(null);
            reversal.setMovementType(PurchasingConstants.MOVEMENT_PURCHASE_REVERSAL);
            reversal.setReferenceType(PurchasingConstants.STOCK_REF_RAW_LINE);
            reversal.setReferenceId(line.getId());
            reversal.setQuantityDelta(sm.getQuantityDelta() == null
                    ? BigDecimal.ZERO
                    : sm.getQuantityDelta().negate());
            reversal.setUnitCost(sm.getUnitCost());
            reversal.setNotes("Reversed: Path B supply line deleted");
            stockMovementRepository.save(reversal);
        }

        // Clear FK on the line before deleting inventory batches (fk_rpl_inventory_batch).
        line.setInventoryBatchId(null);
        line.setPostedItemId(null);
        line.setUsableQty(null);
        line.setWastageQty(null);
        line.setLineStatus(PurchasingConstants.LINE_PENDING);
        lineRepository.save(line);
        lineRepository.flush();

        if (usableBatchId != null) {
            deleteInventoryBatchIfUnused(usableBatchId, businessId);
        }
        List<InventoryBatch> wastageBatches = inventoryBatchRepository.findBySourceTypeAndSourceId(
                "path_b_wastage", line.getId());
        for (InventoryBatch waste : wastageBatches) {
            deleteInventoryBatchIfUnused(waste.getId(), businessId);
        }
    }

    private void deleteInventoryBatchIfUnused(String batchId, String businessId) {
        // Clear raw-line FKs that still point at this batch (orphan/double-post leftovers).
        List<RawPurchaseLine> stillLinked = lineRepository.findByInventoryBatchId(batchId);
        if (!stillLinked.isEmpty()) {
            for (RawPurchaseLine rl : stillLinked) {
                rl.setInventoryBatchId(null);
            }
            lineRepository.saveAll(stillLinked);
            lineRepository.flush();
        }
        List<StockMovement> leftover = stockMovementRepository.findByBatchId(batchId);
        if (!leftover.isEmpty()) {
            // Append-only ledger: detach history from the batch being removed instead of deleting it.
            for (StockMovement m : leftover) {
                m.setBatchId(null);
            }
            stockMovementRepository.saveAll(leftover);
            stockMovementRepository.flush();
        }
        if (!saleItemRepository.findByBatchId(batchId).isEmpty()) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Stock from this supply has already been sold; cannot reverse or delete");
        }
        inventoryBatchRepository.findByIdAndBusinessId(batchId, businessId)
                .ifPresent(b -> {
                    inventoryBatchRepository.delete(b);
                    inventoryBatchRepository.flush();
                });
    }

    /**
     * Permanently remove a posted Path B supply invoice: reverses stock, voids the journal,
     * and deletes the invoice, session lines, and supply batch. Only unpaid invoices with
     * unused receipt stock can be deleted.
     */
    @Transactional
    public void deletePostedPathBSupplyInvoice(String businessId, String invoiceId) {
        SupplierInvoice inv = supplierInvoiceRepository.findByIdAndBusinessId(invoiceId, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Invoice not found"));
        if (inv.getRawPurchaseSessionId() == null || inv.getRawPurchaseSessionId().isBlank()) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    inv.getGoodsReceiptId() != null && !inv.getGoodsReceiptId().isBlank()
                            ? "Order delivery invoices cannot be deleted from Supplies"
                            : "Not a direct supply (Path B) invoice");
        }
        if (!PurchasingConstants.INVOICE_POSTED.equals(inv.getStatus())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Only posted invoices can be deleted");
        }
        BigDecimal paid = allocationRepository.sumAmountBySupplierInvoiceId(invoiceId);
        BigDecimal cloudPaid = inv.getCloudAmountPaid();
        BigDecimal totalPaid = (paid != null ? paid : BigDecimal.ZERO)
                .add(cloudPaid != null ? cloudPaid : BigDecimal.ZERO);
        if (totalPaid.compareTo(MONEY_SCALE) >= 0) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Remove payments from this invoice before deleting it");
        }
        if (!allocationRepository.findBySupplierInvoiceIdOrderByCreatedAtAsc(invoiceId).isEmpty()) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Remove payments from this invoice before deleting it");
        }
        String sessionId = inv.getRawPurchaseSessionId();
        RawPurchaseSession session = sessionRepository.findByIdAndBusinessId(sessionId, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Purchase session not found"));

        // Double-posts can leave more than one invoice on the same session.
        boolean soleInvoiceForSession = supplierInvoiceRepository.countByRawPurchaseSessionId(sessionId) <= 1;

        List<SupplierInvoiceLine> sils = supplierInvoiceLineRepository.findByInvoiceIdOrderBySortOrderAsc(invoiceId);
        for (SupplierInvoiceLine sil : sils) {
            if (sil.getRawLineId() == null || sil.getRawLineId().isBlank()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invoice line is not linked to a receipt");
            }
            RawPurchaseLine rl = lineRepository.findById(sil.getRawLineId())
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Raw line not found"));
            reversePostedPathBLine(businessId, rl);
        }

        if (soleInvoiceForSession) {
            // Reverse orphan posted lines (partial receive / double-post leftovers) before batch cleanup.
            for (RawPurchaseLine rl : lineRepository.findBySessionIdOrderBySortOrderAscIdAsc(sessionId)) {
                reversePostedPathBLine(businessId, rl);
            }
            ledgerPostingPort.deleteBySource(businessId, PurchasingConstants.JOURNAL_SOURCE_PATH_B, sessionId);
        }

        // Drop invoice lines (FK to raw lines) before deleting raw lines / session.
        for (SupplierInvoiceLine sil : sils) {
            sil.setRawLineId(null);
        }
        supplierInvoiceLineRepository.saveAll(sils);
        supplierInvoiceLineRepository.flush();
        supplierInvoiceLineRepository.deleteAll(sils);
        supplierInvoiceLineRepository.flush();
        // Detach session FK before session delete so a race/sibling cannot trip fk_si_rps mid-cleanup.
        inv.setRawPurchaseSessionId(null);
        supplierInvoiceRepository.save(inv);
        supplierInvoiceRepository.flush();
        supplierInvoiceRepository.delete(inv);
        supplierInvoiceRepository.flush();

        if (!soleInvoiceForSession) {
            // Another invoice still owns this receipt session — leave session/batches/journal alone.
            return;
        }

        // Duplicate Path B posts can leave more than one supply batch per session.
        List<SupplyBatch> supplyBatches = supplyBatchRepository
                .findAllByBusinessIdAndSourceTypeAndSourceIdOrderByCreatedAtAscIdAsc(
                        businessId, PurchasingConstants.BATCH_SOURCE_PATH_B, sessionId);
        for (SupplyBatch sb : supplyBatches) {
            deleteSupplyBatchHeader(businessId, sb);
        }

        List<RawPurchaseLine> sessionLines = lineRepository.findBySessionIdOrderBySortOrderAscIdAsc(sessionId);
        if (!sessionLines.isEmpty()) {
            for (RawPurchaseLine rl : sessionLines) {
                rl.setInventoryBatchId(null);
            }
            lineRepository.saveAll(sessionLines);
            lineRepository.flush();
            lineRepository.deleteAll(sessionLines);
            lineRepository.flush();
        }
        sessionRepository.delete(session);
    }

    public void reapplyPostedPathBLine(
            String businessId,
            RawPurchaseSession session,
            RawPurchaseLine line,
            String itemId,
            BigDecimal usableQty,
            BigDecimal wastageQty,
            LocalDate expiryDate
    ) {
        Item item = itemRepository.findByIdAndBusinessIdAndDeletedAtIsNull(itemId, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Item not found"));
        if (usableQty.signum() <= 0 && wastageQty.signum() <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Each line needs usable or wastage quantity");
        }
        CostSplit split = splitLine(line.getAmountMoney(), usableQty, wastageQty);
        LinePostPlan p = new LinePostPlan(line, item, itemId, usableQty, wastageQty, split, expiryDate);
        List<SupplyBatch> existingBatches = supplyBatchRepository
                .findAllByBusinessIdAndSourceTypeAndSourceIdOrderByCreatedAtAscIdAsc(
                        businessId, PurchasingConstants.BATCH_SOURCE_PATH_B, session.getId());
        SupplyBatch sb;
        if (existingBatches.isEmpty()) {
            SupplyBatch fresh = new SupplyBatch();
            fresh.setBusinessId(businessId);
            fresh.setBranchId(session.getBranchId());
            fresh.setSupplierId(session.getSupplierId());
            fresh.setBatchNumber(batchNumberGenerator.next(session.getSupplierId(), supplierRepository.findByIdAndBusinessIdAndDeletedAtIsNull(session.getSupplierId(), businessId).map(zelisline.ub.suppliers.domain.Supplier::getName).orElse(null), session.getReceivedAt(), businessId));
            fresh.setBatchName(null);
            fresh.setSourceType(PurchasingConstants.BATCH_SOURCE_PATH_B);
            fresh.setSourceId(session.getId());
            fresh.setItemCount(0);
            fresh.setTotalInitialQuantity(BigDecimal.ZERO);
            fresh.setTotalRemainingQuantity(BigDecimal.ZERO);
            fresh.setReceivedAt(session.getReceivedAt());
            fresh.setStatus("active");
            sb = supplyBatchRepository.save(fresh);
        } else {
            // Prefer the oldest header; orphan duplicate headers from double-posts stay until delete.
            sb = existingBatches.getFirst();
        }
        applyLinePost(businessId, session, p, sb);
    }

    private void deleteSupplyBatchHeader(String businessId, SupplyBatch sb) {
        List<SupplyBatchExpense> expenses =
                supplyBatchExpenseRepository.findBySupplyBatchIdOrderByCreatedAtAsc(sb.getId());
        if (!expenses.isEmpty()) {
            supplyBatchExpenseRepository.deleteAll(expenses);
            supplyBatchExpenseRepository.flush();
        }
        List<InventoryBatch> linked = inventoryBatchRepository.findBySupplyBatchId(sb.getId());
        for (InventoryBatch b : linked) {
            // Detach from supply batch header so header delete cannot trip fk_ib_supply_batch.
            b.setSupplyBatchId(null);
            inventoryBatchRepository.save(b);
        }
        inventoryBatchRepository.flush();
        for (InventoryBatch b : linked) {
            deleteInventoryBatchIfUnused(b.getId(), businessId);
        }
        supplyBatchRepository.delete(sb);
        supplyBatchRepository.flush();
    }

    @Transactional
    public void rebalancePostedSupplyInvoiceLines(
            String businessId,
            String invoiceId,
            List<PatchPathBSupplyInvoiceLineRequest> lineInputs
    ) {
        SupplierInvoice inv = supplierInvoiceRepository.findByIdAndBusinessId(invoiceId, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Invoice not found"));
        if (inv.getRawPurchaseSessionId() == null || inv.getRawPurchaseSessionId().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Not a Path B invoice");
        }
        BigDecimal paid = allocationRepository.sumAmountBySupplierInvoiceId(invoiceId);
        BigDecimal cloudPaid = inv.getCloudAmountPaid();
        BigDecimal totalPaid = (paid != null ? paid : BigDecimal.ZERO)
                .add(cloudPaid != null ? cloudPaid : BigDecimal.ZERO);
        if (totalPaid.compareTo(MONEY_SCALE) >= 0) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Cannot edit line quantities or amounts while the invoice has payments");
        }
        String sessionId = inv.getRawPurchaseSessionId();
        RawPurchaseSession session = sessionRepository.findByIdAndBusinessId(sessionId, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Purchase session not found"));
        if (!PurchasingConstants.SESSION_POSTED.equals(session.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Session is not posted");
        }
        List<SupplierInvoiceLine> sils = supplierInvoiceLineRepository.findByInvoiceIdOrderBySortOrderAsc(invoiceId);
        if (lineInputs.size() != sils.size()) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Provide exactly one entry per invoice line (expected " + sils.size() + ")");
        }
        Map<String, PatchPathBSupplyInvoiceLineRequest> byId = new HashMap<>();
        for (PatchPathBSupplyInvoiceLineRequest in : lineInputs) {
            if (byId.put(in.supplierInvoiceLineId(), in) != null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Duplicate supplier invoice line id");
            }
        }
        for (SupplierInvoiceLine sil : sils) {
            if (!byId.containsKey(sil.getId())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Missing line " + sil.getId());
            }
            if (sil.getRawLineId() == null || sil.getRawLineId().isBlank()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invoice line is not linked to a receipt");
            }
        }
        Map<String, LocalDate> expiryByRawLine = new HashMap<>();
        for (SupplierInvoiceLine sil : sils) {
            RawPurchaseLine rl = lineRepository.findById(sil.getRawLineId())
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Raw line not found"));
            if (rl.getInventoryBatchId() != null) {
                inventoryBatchRepository.findByIdAndBusinessId(rl.getInventoryBatchId(), businessId)
                        .ifPresent(b -> expiryByRawLine.put(rl.getId(), b.getExpiryDate()));
            }
        }
        for (SupplierInvoiceLine sil : sils) {
            RawPurchaseLine rl = lineRepository.findById(sil.getRawLineId()).orElseThrow();
            reversePostedPathBLine(businessId, rl);
        }
        BigDecimal sumTotals = BigDecimal.ZERO;
        for (SupplierInvoiceLine sil : sils) {
            PatchPathBSupplyInvoiceLineRequest in = byId.get(sil.getId());
            RawPurchaseLine rl = lineRepository.findById(sil.getRawLineId()).orElseThrow();
            BigDecimal lineTotal = in.lineTotal().setScale(2, RoundingMode.HALF_UP);
            BigDecimal usable = in.usableQty().setScale(4, RoundingMode.HALF_UP);
            BigDecimal wastage = in.wastageQty().setScale(4, RoundingMode.HALF_UP);
            if (usable.signum() <= 0 && wastage.signum() <= 0) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Each line needs usable or wastage quantity");
            }
            rl.setAmountMoney(lineTotal);
            if (in.description() != null && !in.description().isBlank()) {
                rl.setDescriptionText(in.description().trim());
            }
            lineRepository.save(rl);
            BigDecimal qty = usable.add(wastage);
            BigDecimal unit = lineTotal.divide(qty, UNIT_SCALE, RoundingMode.HALF_UP);
            sil.setQty(qty);
            sil.setUnitCost(unit);
            sil.setLineTotal(lineTotal);
            resyncInvoiceLinePackaging(sil, qty, lineTotal);
            if (in.description() != null && !in.description().isBlank()) {
                sil.setDescription(in.description().trim());
            }
            supplierInvoiceLineRepository.save(sil);
            sumTotals = sumTotals.add(lineTotal);
        }
        inv.setSubtotal(sumTotals.setScale(2, RoundingMode.HALF_UP));
        inv.setGrandTotal(sumTotals.setScale(2, RoundingMode.HALF_UP));
        inv.setTaxTotal(BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP));
        supplierInvoiceRepository.save(inv);

        BigDecimal sumInv = BigDecimal.ZERO;
        BigDecimal sumWaste = BigDecimal.ZERO;
        BigDecimal apTotal = BigDecimal.ZERO;
        for (SupplierInvoiceLine sil : sils) {
            PatchPathBSupplyInvoiceLineRequest in = byId.get(sil.getId());
            RawPurchaseLine rl = lineRepository.findById(sil.getRawLineId()).orElseThrow();
            LocalDate exp = expiryByRawLine.get(rl.getId());
            reapplyPostedPathBLine(businessId, session, rl, sil.getItemId(), in.usableQty(), in.wastageQty(), exp);
            rl = lineRepository.findById(sil.getRawLineId()).orElseThrow();
            CostSplit sp = splitLine(rl.getAmountMoney(), in.usableQty(), in.wastageQty());
            sumInv = sumInv.add(sp.inventoryMoney());
            sumWaste = sumWaste.add(sp.wastageMoney());
            apTotal = apTotal.add(rl.getAmountMoney());
        }
        if (sumInv.add(sumWaste).setScale(2, RoundingMode.HALF_UP).compareTo(apTotal.setScale(2, RoundingMode.HALF_UP))
                != 0) {
            throw new IllegalStateException("Journal allocation rounding drift");
        }
        replacePathBJournalForSession(businessId, session, sumInv, sumWaste, apTotal);
    }

    private void replacePathBJournalForSession(
            String businessId,
            RawPurchaseSession session,
            BigDecimal sumInv,
            BigDecimal sumWaste,
            BigDecimal apTotal
    ) {
        JournalEntry entry = new JournalEntry();
        LocalDate invoiceDate = LocalDate.ofInstant(session.getReceivedAt(), ZoneOffset.UTC);
        entry.setBusinessId(businessId);
        entry.setEntryDate(invoiceDate);
        entry.setSourceType(PurchasingConstants.JOURNAL_SOURCE_PATH_B);
        entry.setSourceId(session.getId());
        entry.setMemo("Path B purchase rebalance " + session.getId());
        BigDecimal sumInv2 = sumInv.setScale(2, RoundingMode.HALF_UP);
        BigDecimal sumWaste2 = sumWaste.setScale(2, RoundingMode.HALF_UP);
        BigDecimal ap2 = apTotal.setScale(2, RoundingMode.HALF_UP);
        if (sumInv2.signum() > 0) {
            entry.debit(ledgerAccountResolver.resolveId(businessId, LedgerAccountCodes.INVENTORY), sumInv2);
        }
        if (sumWaste2.signum() > 0) {
            entry.debit(ledgerAccountResolver.resolveId(businessId, LedgerAccountCodes.INVENTORY_SHRINKAGE), sumWaste2);
        }
        entry.credit(ledgerAccountResolver.resolveId(businessId, LedgerAccountCodes.ACCOUNTS_PAYABLE), ap2);
        ledgerPostingPort.replace(businessId, PurchasingConstants.JOURNAL_SOURCE_PATH_B, session.getId(), entry);
    }

    private static String blankToNull(String s) {
        if (s == null || s.isBlank()) {
            return null;
        }
        return s.trim();
    }
}
