package zelisline.ub.sales.application;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.PersistenceContext;
import lombok.RequiredArgsConstructor;
import zelisline.ub.audit.AuditEventTypes;
import zelisline.ub.audit.application.AuditEventBuilder;
import zelisline.ub.audit.application.AuditEventPublisher;
import zelisline.ub.audit.domain.AuditEventActorType;
import zelisline.ub.audit.domain.AuditEventCategory;
import zelisline.ub.audit.domain.AuditEventSeverity;
import zelisline.ub.credits.application.BusinessCreditSettingsService;
import zelisline.ub.credits.application.CreditSaleDebtService;
import zelisline.ub.credits.application.LoyaltyPointsService;
import zelisline.ub.credits.application.WalletLedgerService;
import zelisline.ub.catalog.application.PackageVariantStockResolver;
import zelisline.ub.catalog.domain.Item;
import zelisline.ub.catalog.repository.ItemRepository;
import zelisline.ub.finance.LedgerAccountCodes;
import zelisline.ub.finance.application.LedgerAccountResolver;
import zelisline.ub.finance.application.LedgerPostingPort;
import zelisline.ub.finance.domain.JournalEntry;
import zelisline.ub.identity.application.RequestPermissionService;
import zelisline.ub.inventory.InventoryConstants;
import zelisline.ub.purchasing.domain.InventoryBatch;
import zelisline.ub.purchasing.domain.StockMovement;
import zelisline.ub.purchasing.repository.InventoryBatchRepository;
import zelisline.ub.purchasing.repository.StockMovementRepository;
import zelisline.ub.sales.SalePaymentLedger;
import zelisline.ub.sales.SalesConstants;
import zelisline.ub.sales.api.dto.PostVoidSaleRequest;
import zelisline.ub.sales.api.dto.SaleResponse;
import zelisline.ub.sales.domain.Sale;
import zelisline.ub.sales.domain.SaleItem;
import zelisline.ub.sales.domain.SalePayment;
import zelisline.ub.sales.domain.Shift;
import zelisline.ub.sales.repository.SaleItemRepository;
import zelisline.ub.sales.repository.SalePaymentRepository;
import zelisline.ub.sales.repository.SaleRepository;
import zelisline.ub.sales.repository.ShiftRepository;
import zelisline.ub.tenancy.application.BranchResolutionService;

@Service
@RequiredArgsConstructor
public class SaleVoidService {

    private static final BigDecimal TOLERANCE = new BigDecimal("0.01");
    private static final int MONEY_SCALE = 2;
    private static final int QTY_SCALE = 4;
    private static final String PERM_VOID_ANY = "sales.void.any";
    private static final String PERM_VOID_OWN = "sales.void.own";

    private final SaleRepository saleRepository;
    private final SaleItemRepository saleItemRepository;
    private final PackageVariantStockResolver packageVariantStockResolver;
    private final SalePaymentRepository salePaymentRepository;
    private final ShiftRepository shiftRepository;
    private final InventoryBatchRepository inventoryBatchRepository;
    private final StockMovementRepository stockMovementRepository;
    private final ItemRepository itemRepository;
    private final LedgerPostingPort ledgerPostingPort;
    private final LedgerAccountResolver ledgerAccountResolver;
    private final RequestPermissionService requestPermissionService;
    private final CreditSaleDebtService creditSaleDebtService;
    private final WalletLedgerService walletLedgerService;
    private final LoyaltyPointsService loyaltyPointsService;
    private final BusinessCreditSettingsService businessCreditSettingsService;
    private final SaleActorNameService saleActorNameService;
    private final AuditEventPublisher auditEventPublisher;
    private final AuditEventBuilder auditEventBuilder;
    private final CashDrawerLedgerService cashDrawerLedgerService;
    private final BranchResolutionService branchResolutionService;
    private final zelisline.ub.serviceops.application.StaffEarningsService staffEarningsService;
    private final zelisline.ub.restaurant.application.RestaurantSaleSupport restaurantSaleSupport;
    private final SaleVoidNotifier saleVoidNotifier;
    private final zelisline.ub.pharmacy.application.DispensingGate dispensingGate;

    @PersistenceContext
    private EntityManager entityManager;

    @Transactional
    public SaleResponse voidSale(
            String businessId,
            String saleId,
            String userId,
            String roleId,
            String callerBranchId,
            PostVoidSaleRequest req
    ) {
        Sale sale = saleRepository.findByIdAndBusinessId(saleId, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Sale not found"));
        if (SalesConstants.SALE_STATUS_VOIDED.equals(sale.getStatus())) {
            return responseFor(sale);
        }
        if (sale.getRefundedTotal() != null && sale.getRefundedTotal().signum() > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Cannot void a sale that has refunds");
        }
        if (!SalesConstants.SALE_STATUS_COMPLETED.equals(sale.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Only completed sales can be voided");
        }
        assertCanVoid(sale, userId, roleId);
        // Voids move the original branch's drawer/stock: a branch-locked role may only void
        // sales from its own branch. Owners/admins (unlocked) are unaffected.
        branchResolutionService.requireBranchForLockedRole(roleId, callerBranchId, sale.getBranchId());

        Shift shift = shiftRepository
                .findByIdAndBusinessIdForUpdate(sale.getShiftId(), businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "Sale shift not found"));
        TillShiftGuard.assertNotTillsSale(shift);
        if (!SalesConstants.SHIFT_STATUS_OPEN.equals(shift.getStatus())) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Sale can only be voided while its shift is still open"
            );
        }

        List<SaleItem> itemRows = saleItemRepository.findBySaleIdOrderByLineIndexAsc(saleId);
        List<SalePayment> payments = salePaymentRepository.findBySaleIdOrderBySortOrderAsc(saleId);
        restoreInventory(businessId, sale, itemRows, userId);
        // The dispensing record of a voided sale is kept and stamped, never deleted (ADR 0033).
        dispensingGate.markVoidedForSale(businessId, saleId, userId);

        BigDecimal cashBack = sumCashPayments(payments);
        if (cashBack.signum() > 0) {
            BigDecimal next = shift.getExpectedClosingCash()
                    .subtract(cashBack)
                    .setScale(MONEY_SCALE, RoundingMode.HALF_UP);
            if (next.signum() < 0) {
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT,
                        "Voiding would make expected drawer cash negative; reconcile the drawer first"
                );
            }
            shift.setExpectedClosingCash(next);
            shiftRepository.save(shift);

            // Cash handed back to the customer on void — negative ledger movement.
            cashDrawerLedgerService.recordAmount(
                    shift.getId(), CashDrawerLedgerService.EVENT_VOID_REVERSAL,
                    CashDrawerLedgerService.REF_VOID, saleId,
                    cashBack.negate(), CashDrawerLedgerService.CONFIDENCE_INFERRED, userId, null);
        }

        BigDecimal grandTotal = sale.getGrandTotal().setScale(MONEY_SCALE, RoundingMode.HALF_UP);
        BigDecimal cogs = sumItemCosts(itemRows);
        BigDecimal tenderSum = sumPaymentAmounts(payments);
        // Tips were tendered on top of the sale total; they are not overpay.
        BigDecimal tipTotal = sale.getTipTotal() == null
                ? BigDecimal.ZERO.setScale(MONEY_SCALE, RoundingMode.HALF_UP)
                : sale.getTipTotal().setScale(MONEY_SCALE, RoundingMode.HALF_UP);
        BigDecimal overpay = tenderSum.subtract(grandTotal).subtract(tipTotal)
                .setScale(MONEY_SCALE, RoundingMode.HALF_UP);
        if (overpay.signum() > 0 && (sale.getCustomerId() == null || sale.getCustomerId().isBlank())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Sale with wallet overpay missing customer linkage");
        }
        // Reverse the customer subledger first so the GL reverses the same overpay split the sale
        // posted (AR leg vs wallet leg) — the sale credits AR for overpay that pays down a tab.
        BigDecimal overpayToAr = walletLedgerService.reverseWalletEffectsForVoidedSale(
                businessId, saleId, sale.getCustomerId());
        creditSaleDebtService.reverseDebtForVoidedSale(businessId, sale, payments);
        String voidJeId = postVoidJournal(
                businessId, sale.getBranchId(), saleId, grandTotal, sale.getTaxTotal(), cogs, payments, overpayToAr, overpay,
                SaleRevenueSplit.serviceTotal(itemRows), SaleRevenueSplit.roomTotal(itemRows), tipTotal);
        // Staff give back the commission and tips they earned on this sale.
        staffEarningsService.reverseForSale(businessId, saleId, userId);
        // Tell the kitchen to stop making anything on this sale it has not finished.
        restaurantSaleSupport.onSaleVoided(businessId, sale.getBranchId(), saleId, userId);
        loyaltyPointsService.reverseLoyaltyForVoidedSale(
                businessId,
                saleId,
                sale.getCustomerId(),
                businessCreditSettingsService.resolveForBusiness(businessId));

        sale.setStatus(SalesConstants.SALE_STATUS_VOIDED);
        sale.setVoidedAt(Instant.now());
        sale.setVoidedBy(userId);
        sale.setVoidJournalEntryId(voidJeId);
        sale.setVoidNotes(blankToNull(req != null ? req.notes() : null));
        saleRepository.save(sale);
        String voidReason = req != null ? req.notes() : null;
        publishVoidEvents(businessId, sale, shift, userId, cashBack, voidReason);
        saleVoidNotifier.notifyVoided(businessId, sale, userId, voidReason);
        return responseFor(sale);
    }

    private void publishVoidEvents(String businessId, Sale sale, Shift shift, String userId, BigDecimal cashBack, String reason) {
        auditEventPublisher.publish(auditEventBuilder.builder(AuditEventCategory.SALES, AuditEventTypes.SALE_VOIDED, AuditEventSeverity.INFO)
                .businessId(businessId)
                .branchId(sale.getBranchId())
                .actor(userId, AuditEventActorType.USER)
                .target("sale", sale.getId())
                .targetLabel(sale.getReceiptNo() != null
                        ? "Sale #" + sale.getReceiptNo()
                        : "Sale " + sale.getId().substring(0, 8))
                .shiftId(shift != null ? shift.getId() : sale.getShiftId())
                .oldState(map("status", SalesConstants.SALE_STATUS_COMPLETED, "grandTotal", sale.getGrandTotal().toPlainString()))
                .newState(map("status", SalesConstants.SALE_STATUS_VOIDED))
                .metadata(map(
                        "receiptNo", sale.getReceiptNo(),
                        "grandTotal", sale.getGrandTotal().toPlainString(),
                        "cashBack", cashBack.toPlainString()))
                .source("pos_terminal")
                .reason(reason)
                .build());

        if (cashBack.signum() > 0) {
            auditEventPublisher.publish(auditEventBuilder.builder(AuditEventCategory.CASH_DRAWER, AuditEventTypes.CASH_VOID_REMOVED, AuditEventSeverity.INFO)
                    .businessId(businessId)
                    .branchId(sale.getBranchId())
                    .actor(userId, AuditEventActorType.USER)
                    .target("shift", shift.getId())
                    .targetLabel("Shift " + shift.getId().substring(0, 8))
                    .shiftId(shift.getId())
                    .newState(map("cashAmount", cashBack.toPlainString()))
                    .source("pos_terminal")
                    .reason("Sale void: " + sale.getId())
                    .build());
        }
    }

    private static Map<String, Object> map(Object... entries) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < entries.length; i += 2) {
            map.put((String) entries[i], entries[i + 1]);
        }
        return map;
    }

    private void assertCanVoid(Sale sale, String userId, String roleId) {
        boolean any = requestPermissionService.hasPermission(roleId, PERM_VOID_ANY);
        boolean own = requestPermissionService.hasPermission(roleId, PERM_VOID_OWN);
        if (!any && !own) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Missing void permission");
        }
        if (!any && own && !sale.getSoldBy().equals(userId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Can only void your own sales");
        }
    }

    private SaleResponse responseFor(Sale sale) {
        List<SaleItem> items = saleItemRepository.findBySaleIdOrderByLineIndexAsc(sale.getId());
        List<SalePayment> pays = salePaymentRepository.findBySaleIdOrderBySortOrderAsc(sale.getId());
        return SaleResponseMapper.map(
                sale,
                items,
                pays,
                saleActorNameService.resolveSoldByName(sale.getBusinessId(), sale.getSoldBy())
        );
    }

    private void restoreInventory(String businessId, Sale sale, List<SaleItem> itemRows, String userId) {
        List<SaleItem> sorted = new ArrayList<>(itemRows);
        sorted.removeIf(si -> si.isAirtime() || si.getItemId() == null || si.getBatchId() == null);
        sorted.sort(Comparator.comparing(SaleItem::getItemId).thenComparing(SaleItem::getBatchId));
        Item item = null;
        String lastStockHolderId = null;
        for (SaleItem si : sorted) {
            if (si.isAirtime() || si.getItemId() == null || si.getBatchId() == null) {
                continue;
            }
            Item sold = itemRepository.findByIdAndBusinessIdAndDeletedAtIsNull(si.getItemId(), businessId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Item not found"));
            String stockHolderId = packageVariantStockResolver.stockHolderItemId(sold);
            if (!stockHolderId.equals(lastStockHolderId)) {
                if (item != null) {
                    itemRepository.save(item);
                }
                item = itemRepository.findByIdAndBusinessIdAndDeletedAtIsNull(stockHolderId, businessId)
                        .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Item not found"));
                entityManager.lock(item, LockModeType.PESSIMISTIC_WRITE);
                lastStockHolderId = stockHolderId;
            }
            InventoryBatch b = inventoryBatchRepository
                    .findByIdAndBusinessIdForUpdate(si.getBatchId(), businessId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Batch not found"));
            if (!b.getBranchId().equals(sale.getBranchId())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Batch branch mismatch");
            }
            BigDecimal q = si.getQuantity().setScale(QTY_SCALE, RoundingMode.HALF_UP);
            BigDecimal nextQty = b.getQuantityRemaining().add(q).setScale(QTY_SCALE, RoundingMode.HALF_UP);
            b.setQuantityRemaining(nextQty);
            inventoryBatchRepository.save(b);

            StockMovement sm = new StockMovement();
            sm.setBusinessId(businessId);
            sm.setBranchId(sale.getBranchId());
            sm.setItemId(lastStockHolderId);
            sm.setBatchId(si.getBatchId());
            sm.setMovementType(InventoryConstants.MOVEMENT_SALE_VOID);
            sm.setReferenceType(SalesConstants.STOCK_REFERENCE_TYPE_SALE_VOID);
            sm.setReferenceId(sale.getId());
            sm.setQuantityDelta(q);
            sm.setUnitCost(si.getUnitCost());
            sm.setNotes("Sale void");
            sm.setCreatedBy(userId);
            stockMovementRepository.save(sm);
            if (InventoryConstants.BATCH_STATUS_QUARANTINED.equals(b.getStatus())) {
                // The batch was pulled off sale after this sale: the voided units rejoin it but
                // stay off sale, so sellable on-hand (current_stock) must not grow.
                StockMovement hold = new StockMovement();
                hold.setBusinessId(businessId);
                hold.setBranchId(sale.getBranchId());
                hold.setItemId(lastStockHolderId);
                hold.setBatchId(si.getBatchId());
                hold.setMovementType(InventoryConstants.MOVEMENT_QUARANTINE);
                hold.setReferenceType(InventoryConstants.STOCK_REF_BATCH_QUARANTINE);
                hold.setReferenceId(si.getBatchId());
                hold.setQuantityDelta(q.negate());
                hold.setUnitCost(si.getUnitCost());
                hold.setNotes("Voided sale returned to a quarantined batch");
                hold.setCreatedBy(userId);
                stockMovementRepository.save(hold);
            } else {
                applyStockDelta(item, q);
            }
        }
        if (item != null) {
            itemRepository.save(item);
        }
    }

    private static void applyStockDelta(Item item, BigDecimal delta) {
        BigDecimal base = item.getCurrentStock() == null ? BigDecimal.ZERO : item.getCurrentStock();
        BigDecimal next = base.add(delta).setScale(QTY_SCALE, RoundingMode.HALF_UP);
        item.setCurrentStock(next);
    }

    private static BigDecimal sumPaymentAmounts(List<SalePayment> payments) {
        BigDecimal s = BigDecimal.ZERO;
        for (SalePayment p : payments) {
            s = s.add(p.getAmount());
        }
        return s.setScale(MONEY_SCALE, RoundingMode.HALF_UP);
    }

    private static BigDecimal sumCashPayments(List<SalePayment> payments) {
        BigDecimal s = BigDecimal.ZERO;
        for (SalePayment p : payments) {
            if (SalesConstants.PAYMENT_METHOD_CASH.equals(p.getMethod())) {
                s = s.add(p.getAmount());
            }
        }
        return s.setScale(MONEY_SCALE, RoundingMode.HALF_UP);
    }

    private static BigDecimal sumItemCosts(List<SaleItem> items) {
        BigDecimal t = BigDecimal.ZERO;
        for (SaleItem si : items) {
            t = t.add(si.getCostTotal());
        }
        return t.setScale(MONEY_SCALE, RoundingMode.HALF_UP);
    }

    private String postVoidJournal(
            String businessId,
            String branchId,
            String saleId,
            BigDecimal grandTotal,
            BigDecimal taxTotal,
            BigDecimal cogs,
            List<SalePayment> payments,
            BigDecimal overpayToAr,
            BigDecimal overpayTotal,
            BigDecimal serviceRevenue,
            BigDecimal roomRevenue,
            BigDecimal tipTotal
    ) {
        Map<String, BigDecimal> tenderCr = new LinkedHashMap<>();
        for (SalePayment p : payments) {
            String code = SalePaymentLedger.ledgerCodeForPaymentMethod(p.getMethod());
            tenderCr.merge(code, p.getAmount(), BigDecimal::add);
        }

        JournalEntry entry = new JournalEntry();
        entry.setBusinessId(businessId);
        entry.setBranchId(blankToNull(branchId));
        entry.setEntryDate(LocalDate.now(ZoneOffset.UTC));
        entry.setSourceType(SalesConstants.JOURNAL_SOURCE_SALE_VOID);
        entry.setSourceId(saleId);
        entry.setMemo("Void sale " + saleId);

        for (Map.Entry<String, BigDecimal> e : tenderCr.entrySet()) {
            BigDecimal amt = e.getValue().setScale(MONEY_SCALE, RoundingMode.HALF_UP);
            entry.credit(ledgerAccountResolver.resolveId(businessId, e.getKey()), amt);
        }
        SaleTaxLedgerSplit.Split revenue = SaleTaxLedgerSplit.of(grandTotal, taxTotal);
        // Mirror the sale: goods back out of SALES_REVENUE, services out of SERVICE_REVENUE, room
        // nights out of ROOM_REVENUE.
        SaleRevenueSplit.Split split = SaleRevenueSplit.of(revenue.net(), serviceRevenue, roomRevenue);
        if (split.creditGoods()) {
            entry.debit(
                    ledgerAccountResolver.resolveId(businessId, LedgerAccountCodes.SALES_REVENUE),
                    split.goods());
        }
        if (split.services().signum() > 0) {
            entry.debit(
                    ledgerAccountResolver.resolveId(businessId, LedgerAccountCodes.SERVICE_REVENUE),
                    split.services());
        }
        if (split.rooms().signum() > 0) {
            entry.debit(
                    ledgerAccountResolver.resolveId(businessId, LedgerAccountCodes.ROOM_REVENUE),
                    split.rooms());
        }
        if (tipTotal != null && tipTotal.signum() > 0) {
            entry.debit(
                    ledgerAccountResolver.resolveId(businessId, LedgerAccountCodes.TIPS_PAYABLE),
                    tipTotal);
        }
        if (revenue.tax().signum() > 0) {
            entry.debit(
                    ledgerAccountResolver.resolveId(businessId, LedgerAccountCodes.VAT_PAYABLE),
                    revenue.tax());
        }
        // Reverse the overpay exactly where the sale posted it: AR for the tab-paying portion,
        // wallet liability for the rest. Debiting it all to wallet left AR credited and the GL
        // out of step with the subledger.
        BigDecimal overpayToArScaled = overpayToAr.setScale(MONEY_SCALE, RoundingMode.HALF_UP);
        BigDecimal overpayToWallet = overpayTotal.subtract(overpayToArScaled)
                .setScale(MONEY_SCALE, RoundingMode.HALF_UP);
        if (overpayToArScaled.signum() > 0) {
            entry.debit(ledgerAccountResolver.resolveId(
                    businessId, LedgerAccountCodes.ACCOUNTS_RECEIVABLE_CUSTOMERS), overpayToArScaled);
        }
        if (overpayToWallet.signum() > 0) {
            entry.debit(ledgerAccountResolver.resolveId(
                    businessId, LedgerAccountCodes.CUSTOMER_WALLET_LIABILITY), overpayToWallet);
        }
        entry.credit(ledgerAccountResolver.resolveId(businessId, LedgerAccountCodes.COST_OF_GOODS_SOLD), cogs);
        entry.debit(ledgerAccountResolver.resolveId(businessId, LedgerAccountCodes.INVENTORY), cogs);

        return ledgerPostingPort.post(entry);
    }

    private static String blankToNull(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return raw.trim();
    }
}
