package zelisline.ub.sales.application;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import lombok.RequiredArgsConstructor;
import zelisline.ub.audit.AuditEventTypes;
import zelisline.ub.identity.application.RequestPermissionService;
import zelisline.ub.discounts.application.DiscountResolutionService;
import zelisline.ub.audit.application.AuditEventBuilder;
import zelisline.ub.audit.application.AuditEventPublisher;
import zelisline.ub.audit.domain.AuditEventActorType;
import zelisline.ub.audit.domain.AuditEventCategory;
import zelisline.ub.audit.domain.AuditEventSeverity;
import zelisline.ub.finance.LedgerAccountCodes;
import zelisline.ub.finance.application.LedgerAccountResolver;
import zelisline.ub.finance.application.LedgerPostingPort;
import zelisline.ub.finance.domain.JournalEntry;
import zelisline.ub.inventory.InventoryConstants;
import zelisline.ub.inventory.api.dto.BatchAllocationLine;
import zelisline.ub.inventory.application.InventoryBatchPickerService;
import zelisline.ub.catalog.application.ItemSellability;
import zelisline.ub.catalog.application.ItemWeightValidation;
import zelisline.ub.catalog.application.PackageVariantStockResolver;
import zelisline.ub.catalog.application.ProductDisplayName;
import zelisline.ub.catalog.domain.Item;
import zelisline.ub.catalog.repository.ItemRepository;
import zelisline.ub.credits.application.BusinessCreditSettingsService;
import zelisline.ub.credits.application.CreditSaleDebtService;
import zelisline.ub.credits.application.LoyaltyPointsService;
import zelisline.ub.credits.application.WalletLedgerService;
import zelisline.ub.credits.domain.CreditAccount;
import zelisline.ub.credits.repository.CreditAccountRepository;
import zelisline.ub.integrations.webhook.WebhookEventTypes;
import zelisline.ub.integrations.webhook.application.WebhookEnqueueService;
import zelisline.ub.messaging.application.CreditSaleReminderEvent;
import zelisline.ub.messaging.application.CreditSaleReminderLineItem;
import zelisline.ub.messaging.application.WalletCreditNotificationEvent;
import zelisline.ub.payments.application.InboundTillPaymentService;
import zelisline.ub.payments.application.ProfitPocketSettingsService;
import zelisline.ub.payments.domain.GatewayStkPushStatuses;
import zelisline.ub.payments.domain.ProfitPocketSettings;
import zelisline.ub.payments.repository.GatewayStkPushRepository;
import zelisline.ub.sales.SalePaymentLedger;
import zelisline.ub.sales.SalesConstants;
import zelisline.ub.sales.api.dto.PostSaleLineRequest;
import zelisline.ub.sales.api.dto.PostSalePaymentRequest;
import zelisline.ub.sales.api.dto.PostSaleRequest;
import zelisline.ub.sales.api.dto.SaleResponse;
import zelisline.ub.sales.domain.Sale;
import zelisline.ub.sales.domain.SaleItem;
import zelisline.ub.sales.domain.SaleLineKinds;
import zelisline.ub.sales.domain.SalePayment;
import zelisline.ub.sales.domain.Shift;
import zelisline.ub.payroll.application.StaffProfileService;
import zelisline.ub.sales.repository.SaleItemRepository;
import zelisline.ub.sales.api.dto.PostSaleTipRequest;
import zelisline.ub.serviceops.application.ServiceSaleSupport;
import zelisline.ub.serviceops.application.StaffEarningsService;
import zelisline.ub.sales.repository.SalePaymentRepository;
import zelisline.ub.sales.repository.SaleRepository;
import zelisline.ub.sales.repository.ShiftRepository;
import zelisline.ub.tenancy.application.FeatureFlagService;
import zelisline.ub.tenancy.application.PosReceiptSequenceSettingsService;
import zelisline.ub.tenancy.repository.BranchRepository;
import zelisline.ub.tenancy.repository.BusinessRepository;

@Service
@RequiredArgsConstructor
public class SaleService {

    private static final BigDecimal TOLERANCE = new BigDecimal("0.01");
    private static final BigDecimal MPESA_AMOUNT_TOLERANCE = new BigDecimal("1.00");
    private static final int MONEY_SCALE = 2;
    private static final int QTY_SCALE = 4;
    private static final long MAX_CLIENT_SOLD_AT_SKEW_SECONDS = 3600;
    /** How old a sale's own time must be before it is treated as made offline and replayed. */
    private static final long SOLD_OFFLINE_AFTER_SECONDS = 120;
    private static final String PRICE_OVERRIDE_PERMISSION = "pricing.sell_price.set";

    /** Supported weight units for weighed sale items (v1 = kg only). */
    private static final Set<String> WEIGHT_UNITS = Set.of("kg", "g", "lb");
    /** Maximum decimal scale for kg/lb weight entry at the POS. */
    private static final int WEIGHTED_QTY_SCALE = 3;

    private final SaleRepository saleRepository;
    private final SaleItemRepository saleItemRepository;
    private final SalePaymentRepository salePaymentRepository;
    private final SaleTaxService saleTaxService;
    private final ShiftRepository shiftRepository;
    private final OpenShiftResolver openShiftResolver;
    private final AutoShiftService autoShiftService;
    private final BranchRepository branchRepository;
    private final InventoryBatchPickerService inventoryBatchPickerService;
    private final PackageVariantStockResolver packageVariantStockResolver;
    private final LedgerPostingPort ledgerPostingPort;
    private final GatewayStkPushRepository gatewayStkPushRepository;
    private final InboundTillPaymentService inboundTillPaymentService;
    private final LedgerAccountResolver ledgerAccountResolver;
    private final CreditSaleDebtService creditSaleDebtService;
    private final WalletLedgerService walletLedgerService;
    private final LoyaltyPointsService loyaltyPointsService;
    private final BusinessCreditSettingsService businessCreditSettingsService;
    private final WebhookEnqueueService webhookEnqueueService;
    private final ApplicationEventPublisher eventPublisher;
    private final SaleActorNameService saleActorNameService;
    private final ItemRepository itemRepository;
    private final zelisline.ub.pharmacy.application.MedicineRegistry medicineRegistry;
    private final CreditAccountRepository creditAccountRepository;
    private final AuditEventPublisher auditEventPublisher;
    private final AuditEventBuilder auditEventBuilder;
    private final DiscountResolutionService discountResolutionService;
    private final RequestPermissionService requestPermissionService;
    private final FeatureFlagService featureFlagService;
    private final CashDrawerLedgerService cashDrawerLedgerService;
    private final BusinessRepository businessRepository;
    private final PosReceiptSequenceSettingsService posReceiptSequenceSettingsService;
    private final ProfitPocketSettingsService profitPocketSettingsService;
    private final ServiceSaleSupport serviceSaleSupport;
    private final zelisline.ub.restaurant.application.RestaurantSaleSupport restaurantSaleSupport;
    private final StaffProfileService staffProfileService;
    private final StaffEarningsService staffEarningsService;
    private final zelisline.ub.pharmacy.application.DispensingGate dispensingGate;

    @Transactional
    public SaleCreationOutcome createSale(String businessId, String rawIdempotencyKey, PostSaleRequest req, String userId) {
        return createSale(businessId, rawIdempotencyKey, req, userId, null, null);
    }

    public SaleCreationOutcome createSale(String businessId, String rawIdempotencyKey, PostSaleRequest req, String userId, String roleId) {
        return createSale(businessId, rawIdempotencyKey, req, userId, roleId, null);
    }

    @Transactional
    public SaleCreationOutcome createSale(
            String businessId,
            String rawIdempotencyKey,
            PostSaleRequest req,
            String userId,
            String roleId,
            String tillDeviceKey
    ) {
        String idempotencyKey = normalizeIdempotencyKey(rawIdempotencyKey);
        var existing = saleRepository.findByBusinessIdAndIdempotencyKey(businessId, idempotencyKey);
        if (existing.isPresent()) {
            return new SaleCreationOutcome(toResponse(existing.get()), false);
        }
        return new SaleCreationOutcome(completeNewSale(businessId, idempotencyKey, req, userId, roleId, tillDeviceKey), true);
    }

    @Transactional(readOnly = true)
    public SaleResponse requireSale(String businessId, String saleId) {
        Sale sale = saleRepository.findByIdAndBusinessId(saleId, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Sale not found"));
        return toResponse(sale);
    }

    @Transactional(readOnly = true)
    public SaleResponse requireSaleByReceiptNo(String businessId, long receiptNo) {
        if (receiptNo <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Receipt number must be positive");
        }
        Sale sale = saleRepository.findByBusinessIdAndReceiptNo(businessId, receiptNo)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Sale not found"));
        return toResponse(sale);
    }

    @Transactional(readOnly = true)
    public SaleResponse requireSaleByMpesaCode(String businessId, String rawCode) {
        String code = rawCode == null ? "" : rawCode.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", "");
        if (code.length() < 6 || code.length() > 20) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Enter an M-Pesa transaction code");
        }
        String saleId = salePaymentRepository
                .findSaleIdsByBusinessAndCode(businessId, code, PageRequest.of(0, 1))
                .stream()
                .findFirst()
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "No sale for that M-Pesa code"));
        return requireSale(businessId, saleId);
    }

    private SaleResponse completeNewSale(
            String businessId,
            String idempotencyKey,
            PostSaleRequest req,
            String userId,
            String roleId,
            String tillDeviceKey
    ) {
        var creditSettingsResolved = businessCreditSettingsService.resolveForBusiness(businessId);
        requireBranch(businessId, req.branchId());
        // Medicines: refuse the sale before any stock or money moves when a line needs a
        // dispensing record, a pharmacist's approval or a dispensing class (ADR 0033).
        zelisline.ub.pharmacy.application.DispensingGate.Plan dispensingPlan =
                dispensingGate.evaluate(businessId, req.lines(), req.dispensing(), userId, roleId);
        Map<Integer, EffectiveLinePricing> linePricing =
                resolveAndValidateSaleLines(
                        businessId, req.branchId(), req.lines(), roleId, wasSoldOffline(req.clientSoldAt()));
        BigDecimal grandTotal = computeCartTotal(req.lines(), linePricing);
        validatePositiveMoney(grandTotal);
        // Tips are collected with the sale but are not part of its total: the customer owes
        // grandTotal + tips, and only grandTotal is revenue.
        Map<String, BigDecimal> tips = resolveTips(req);
        BigDecimal tipTotal = sumTips(tips);
        BigDecimal amountDue = grandTotal.add(tipTotal).setScale(MONEY_SCALE, RoundingMode.HALF_UP);
        ResolvedPayments resolved = normalizeAndResolvePayments(req.payments(), amountDue);
        String customerId = blankToNull(req.customerId());
        // Anonymous overpay is physical change, not wallet credit — do not require a customer.
        BigDecimal anonymousOverpayCash = null;
        if (customerId == null && resolved.overpay().signum() > 0) {
            BigDecimal cashBeforeClamp = sumCashTender(resolved.normalized());
            if (cashBeforeClamp.signum() > 0) {
                anonymousOverpayCash = cashBeforeClamp;
            }
            resolved = clampPaymentsToGrandTotal(resolved.normalized(), amountDue);
        }
        BigDecimal creditTenderTotal = sumPaymentMethod(resolved.normalized(), SalesConstants.PAYMENT_METHOD_CUSTOMER_CREDIT);
        BigDecimal walletTenderTotal = sumPaymentMethod(resolved.normalized(), SalesConstants.PAYMENT_METHOD_CUSTOMER_WALLET);
        BigDecimal redeemTenderTotal = sumPaymentMethod(resolved.normalized(), SalesConstants.PAYMENT_METHOD_LOYALTY_REDEEM);

        validateCustomerForCreditSale(businessId, customerId, creditTenderTotal);
        if (customerId != null) {
            // Optional linkage (e.g. M-Pesa STK) still requires a live customer + credit account.
            creditSaleDebtService.assertCustomerExists(businessId, customerId);
        }
        loyaltyPointsService.validateRedeemTender(businessId, customerId, grandTotal, redeemTenderTotal,
                creditSettingsResolved);

        // A sale this till queued offline before its shift was moved to another device
        // (ShiftService.transferShiftToThisTill) goes on that shift, not on this till's.
        String movedShiftId = openShiftResolver
                .findMovedAwayAt(businessId, req.branchId(), tillDeviceKey, req.clientSoldAt())
                .map(Shift::getId)
                .orElse(null);

        // A business that turned shifts off never asks the cashier to open one: the first sale
        // on a till opens a hidden shift (see AutoShiftService) and later sales reuse it.
        if (movedShiftId == null
                && openShiftResolver.findOpen(businessId, req.branchId(), tillDeviceKey).isEmpty()
                && autoShiftService
                        .openIfShiftsDisabled(businessId, req.branchId(), tillDeviceKey, userId)
                        .isEmpty()) {
            throw openShiftResolver.noOpenShift(businessId, req.branchId(), tillDeviceKey, "No open shift");
        }

        String saleId = UUID.randomUUID().toString();
        List<SaleItem> saleItems = pickAndBuildSaleItems(businessId, req, saleId, userId, linePricing);
        BigDecimal taxTotal = saleTaxService.applyTax(businessId, saleItems);

        Shift shift = (movedShiftId != null
                        ? openShiftResolver.lockIfStillOpen(businessId, movedShiftId)
                        : openShiftResolver.findOpenForUpdate(businessId, req.branchId(), tillDeviceKey))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "Shift closed before sale completed"));

        BigDecimal cogsTotal = sumCost(saleItems);
        Instant effectiveSoldAt = resolveEffectiveSoldAt(req.clientSoldAt());

        BigDecimal cashReceivedHint = req.cashReceived() != null
                ? req.cashReceived()
                : anonymousOverpayCash;
        BigDecimal cashReceived = resolveCashReceived(cashReceivedHint, amountDue, resolved.normalized());
        saveNewSaleAndPayments(
                businessId,
                req.branchId(),
                shift.getId(),
                idempotencyKey,
                saleId,
                grandTotal,
                userId,
                resolved.normalized(),
                effectiveSoldAt,
                customerId,
                cashReceived,
                taxTotal,
                tipTotal
        );
        saleItemRepository.saveAll(saleItems);
        dispensingGate.record(businessId, dispensingPlan, saleId, req.branchId(), saleItems);

        creditSaleDebtService.applyDebtForNewSale(businessId, saleId, customerId, creditTenderTotal);
        if (creditTenderTotal.signum() > 0 && customerId != null && !customerId.isBlank()) {
            eventPublisher.publishEvent(buildCreditSaleReminderEvent(
                    businessId, saleId, customerId, creditTenderTotal, saleItems));
        }
        WalletLedgerService.OverpayAllocation overpayAlloc = walletLedgerService.applyWalletForCompletedSale(
                businessId, saleId, customerId, walletTenderTotal, resolved.overpay());
        String journalId = postSaleJournal(
                businessId,
                req.branchId(),
                saleId,
                grandTotal,
                taxTotal,
                cogsTotal,
                resolved.normalized(),
                overpayAlloc.towardWallet(),
                overpayAlloc.towardAr(),
                SaleRevenueSplit.serviceTotal(saleItems),
                SaleRevenueSplit.roomTotal(saleItems),
                tipTotal);
        attachJournalToSale(saleId, businessId, journalId);
        // Commission and tips for the staff involved, in this same transaction: either the sale
        // and its earnings both exist or neither does.
        staffEarningsService.recordForSale(
                businessId, req.branchId(), saleId, userId, earningLines(saleItems), tips, effectiveSoldAt);
        // A restaurant sale tells the kitchen what to make, in this same transaction: the order
        // and its kitchen tickets exist exactly when the sale does (ADR 0020).
        // Settling a bill of an order that already exists (and is already in the kitchen) writes none.
        if (!OrderSettlement.isActive()) {
            restaurantSaleSupport.recordOrderForSale(
                    businessId, req.branchId(), userId, shift.getId(), saleId, customerId, req.customerName(),
                    req.lines(), effectiveSoldAt, wasSoldOffline(req.clientSoldAt()));
        }
        if ((overpayAlloc.towardWallet().signum() > 0 || overpayAlloc.towardAr().signum() > 0)
                && customerId != null
                && !customerId.isBlank()) {
            eventPublisher.publishEvent(buildWalletCreditNotificationEvent(
                    businessId, saleId, customerId, overpayAlloc, saleItems));
        }
        loyaltyPointsService.applyAfterCompletedSale(
                businessId, customerId, saleId, grandTotal, redeemTenderTotal, creditSettingsResolved);

        BigDecimal cashIn = sumCashTender(resolved.normalized());
        if (cashIn.signum() > 0) {
            applyDrawerCash(shift, cashIn);
        }
        shiftRepository.save(shift);

        // Record the per-denomination ledger movement for this cash sale.
        cashDrawerLedgerService.recordSale(shift.getId(), saleId, cashReceived, cashIn, userId);

        SaleResponse completed = toResponse(loadSaleOrThrow(saleId, businessId));
        publishSaleEvents(businessId, req.branchId(), shift.getId(), saleId, userId, grandTotal, resolved.normalized(), cashIn);
        enqueueSaleCompletedWebhook(businessId, completed, effectiveSoldAt);

        eventPublisher.publishEvent(
                new zelisline.ub.platform.realtime.RealtimeBridge.SaleCompletedEvent(
                        businessId, req.branchId(), saleId, grandTotal));

        // Publish real-time payment.confirmed for each payment method
        for (NormalizedPayment p : resolved.normalized()) {
            eventPublisher.publishEvent(
                    new zelisline.ub.platform.realtime.RealtimeBridge.PaymentConfirmedEvent(
                            businessId, req.branchId(), saleId, p.amount(),
                            p.method(), userId));
        }

        return completed;
    }

    private void enqueueSaleCompletedWebhook(String businessId, SaleResponse sale, Instant soldAt) {
        var data = new LinkedHashMap<String, Object>();
        data.put("saleId", sale.id());
        data.put("branchId", sale.branchId());
        data.put("customerId", sale.customerId());
        data.put("grandTotal", sale.grandTotal().toPlainString());
        if (soldAt != null) {
            data.put("soldAt", soldAt.toString());
        }
        webhookEnqueueService.enqueue(
                businessId,
                WebhookEventTypes.SALE_COMPLETED,
                data,
                "sale.completed:" + sale.id());
    }

    private record ResolvedPayments(List<NormalizedPayment> normalized, BigDecimal overpay) {
    }

    /**
     * Drop excess tender when there is no customer to credit. Prefer reducing cash so the
     * remainder can be shown as physical change via {@code cashReceived}.
     */
    private static ResolvedPayments clampPaymentsToGrandTotal(
            List<NormalizedPayment> payments,
            BigDecimal grandTotal
    ) {
        BigDecimal gp = grandTotal.setScale(MONEY_SCALE, RoundingMode.HALF_UP);
        BigDecimal sum = BigDecimal.ZERO;
        for (NormalizedPayment p : payments) {
            sum = sum.add(p.amount());
        }
        sum = sum.setScale(MONEY_SCALE, RoundingMode.HALF_UP);
        BigDecimal excess = sum.subtract(gp);
        if (excess.signum() <= 0) {
            return new ResolvedPayments(payments, BigDecimal.ZERO.setScale(MONEY_SCALE, RoundingMode.HALF_UP));
        }

        List<NormalizedPayment> out = new ArrayList<>(payments.size());
        BigDecimal remaining = excess;
        for (NormalizedPayment p : payments) {
            if (remaining.signum() <= 0) {
                out.add(p);
                continue;
            }
            if (!SalesConstants.PAYMENT_METHOD_CASH.equals(p.method())) {
                out.add(p);
                continue;
            }
            BigDecimal amt = p.amount().setScale(MONEY_SCALE, RoundingMode.HALF_UP);
            BigDecimal cut = amt.min(remaining);
            BigDecimal next = amt.subtract(cut).setScale(MONEY_SCALE, RoundingMode.HALF_UP);
            remaining = remaining.subtract(cut).setScale(MONEY_SCALE, RoundingMode.HALF_UP);
            if (next.signum() > 0) {
                out.add(new NormalizedPayment(p.method(), next, p.reference()));
            }
        }
        if (remaining.signum() > 0) {
            List<NormalizedPayment> trimmed = new ArrayList<>(out.size());
            for (NormalizedPayment p : out) {
                if (remaining.signum() <= 0) {
                    trimmed.add(p);
                    continue;
                }
                BigDecimal amt = p.amount().setScale(MONEY_SCALE, RoundingMode.HALF_UP);
                BigDecimal cut = amt.min(remaining);
                BigDecimal next = amt.subtract(cut).setScale(MONEY_SCALE, RoundingMode.HALF_UP);
                remaining = remaining.subtract(cut).setScale(MONEY_SCALE, RoundingMode.HALF_UP);
                if (next.signum() > 0) {
                    trimmed.add(new NormalizedPayment(p.method(), next, p.reference()));
                }
            }
            out = trimmed;
        }
        return new ResolvedPayments(out, BigDecimal.ZERO.setScale(MONEY_SCALE, RoundingMode.HALF_UP));
    }

    private void saveNewSaleAndPayments(
            String businessId,
            String branchId,
            String shiftId,
            String idempotencyKey,
            String saleId,
            BigDecimal grandTotal,
            String userId,
            List<NormalizedPayment> paymentsNorm,
            Instant soldAt,
            String customerIdOrNull,
            BigDecimal cashReceivedOrNull,
            BigDecimal taxTotal,
            BigDecimal tipTotal
    ) {
        Sale sale = new Sale();
        sale.setId(saleId);
        sale.setBusinessId(businessId);
        sale.setReceiptNo(allocateReceiptNo(businessId));
        sale.setBranchId(branchId);
        sale.setShiftId(shiftId);
        sale.setStatus(SalesConstants.SALE_STATUS_COMPLETED);
        sale.setIdempotencyKey(idempotencyKey);
        sale.setGrandTotal(grandTotal);
        sale.setTaxTotal(taxTotal);
        sale.setTipTotal(tipTotal);
        sale.setCashReceived(cashReceivedOrNull);
        sale.setJournalEntryId(null);
        sale.setSoldBy(userId);
        sale.setSoldAt(soldAt);
        if (customerIdOrNull != null) {
            sale.setCustomerId(customerIdOrNull);
        }
        saleRepository.save(sale);

        int order = 0;
        for (NormalizedPayment p : paymentsNorm) {
            SalePayment row = new SalePayment();
            row.setBusinessId(sale.getBusinessId());
            row.setSaleId(saleId);
            row.setMethod(p.method());
            row.setAmount(p.amount());
            row.setReference(p.reference());
            if (SalesConstants.PAYMENT_METHOD_MPESA_MANUAL.equals(p.method())
                    && p.reference() != null
                    && !p.reference().isBlank()) {
                String ref = p.reference().trim();
                assertMpesaReceiptAmountMatches(businessId, ref, p.amount());
                gatewayStkPushRepository
                        .findFirstByBusinessIdAndGatewayTransactionIdIgnoreCaseAndStatus(
                                businessId,
                                ref,
                                GatewayStkPushStatuses.SUCCESS)
                        .ifPresent(push -> row.setGatewayTxnId(push.getGatewayTransactionId()));
                inboundTillPaymentService.linkToSaleByReceipt(businessId, saleId, ref, p.amount())
                        .ifPresent(txn -> {
                            if (row.getGatewayTxnId() == null || row.getGatewayTxnId().isBlank()) {
                                row.setGatewayTxnId(txn);
                            }
                        });
            }
            row.setSortOrder(order++);
            salePaymentRepository.save(row);
        }
    }

    private void assertMpesaReceiptAmountMatches(String businessId, String receipt, BigDecimal paymentAmount) {
        if (paymentAmount == null) {
            return;
        }
        gatewayStkPushRepository
                .findFirstByBusinessIdAndGatewayTransactionIdIgnoreCaseAndStatus(
                        businessId,
                        receipt,
                        GatewayStkPushStatuses.SUCCESS)
                .ifPresent(push -> {
                    if (push.getAmount() != null
                            && push.getAmount().subtract(paymentAmount).abs()
                                    .compareTo(MPESA_AMOUNT_TOLERANCE) > 0) {
                        throw new ResponseStatusException(
                                HttpStatus.BAD_REQUEST,
                                "Sale total does not match verified M-Pesa amount of "
                                        + push.getAmount().toPlainString());
                    }
                });
        inboundTillPaymentService.requireAmountMatchesIfKnown(businessId, receipt, paymentAmount);
    }

    private long allocateReceiptNo(String businessId) {
        long fromMax = saleRepository.nextReceiptNo(businessId).map(n -> n + 1).orElse(1L);
        Long floor = businessRepository
                .findSettingsJsonById(businessId)
                .map(posReceiptSequenceSettingsService::readNextReceiptNo)
                .orElse(null);
        if (floor != null && floor > fromMax) {
            return floor;
        }
        return fromMax;
    }

    /**
     * Persist the notes the customer handed over so the receipt can show
     * "Received" / "Change". On a split the notes only have to cover the cash
     * share. When the cash payment itself exceeds the amount due, the excess
     * is wallet credit — do not store cashReceived.
     */
    private static BigDecimal resolveCashReceived(
            BigDecimal requested,
            BigDecimal amountDue,
            List<NormalizedPayment> paymentsNorm
    ) {
        return CashTender.toStore(requested, amountDue, sumCashTender(paymentsNorm));
    }

    private void attachJournalToSale(String saleId, String businessId, String journalId) {
        Sale sale = loadSaleOrThrow(saleId, businessId);
        sale.setJournalEntryId(journalId);
        saleRepository.save(sale);
    }

    private void validateCustomerForCreditSale(String businessId, String customerId, BigDecimal creditTenderTotal) {
        if (creditTenderTotal.signum() <= 0) {
            return;
        }
        if (customerId == null || customerId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Customer required for tab tender");
        }
        creditSaleDebtService.assertCustomerExists(businessId, customerId);
    }

    private Sale loadSaleOrThrow(String saleId, String businessId) {
        return saleRepository.findByIdAndBusinessId(saleId, businessId)
                .orElseThrow(() -> new IllegalStateException("Sale not found after insert"));
    }

    /** The dish behind a line when a restaurant bill is being settled; null for any other sale. */
    private static OrderSettlement.FrozenDish frozenDish(int lineIndex) {
        OrderSettlement.Context context = OrderSettlement.current();
        return context == null || context.dishesByLineIndex() == null
                ? null : context.dishesByLineIndex().get(lineIndex);
    }

    /**
     * True when the till says the sale was completed a while ago: it sat in the offline outbox
     * and is being replayed. A sale sent straight away arrives within seconds of its own time.
     */
    private static boolean wasSoldOffline(Instant clientSoldAt) {
        return clientSoldAt != null
                && Duration.between(clientSoldAt, Instant.now()).getSeconds() > SOLD_OFFLINE_AFTER_SECONDS;
    }

    private static Instant resolveEffectiveSoldAt(Instant clientSoldAt) {
        Instant serverNow = Instant.now();
        if (clientSoldAt == null) {
            return serverNow;
        }
        long skewSeconds = Math.abs(Duration.between(clientSoldAt, serverNow).getSeconds());
        if (skewSeconds > MAX_CLIENT_SOLD_AT_SKEW_SECONDS) {
            return serverNow;
        }
        return clientSoldAt;
    }

    private static void applyDrawerCash(Shift shift, BigDecimal cashIn) {
        BigDecimal next = shift.getExpectedClosingCash().add(cashIn).setScale(MONEY_SCALE, RoundingMode.HALF_UP);
        shift.setExpectedClosingCash(next);
    }

    private void publishSaleEvents(String businessId, String branchId, String shiftId, String saleId, String userId,
                                   BigDecimal grandTotal, List<NormalizedPayment> payments, BigDecimal cashIn) {
        auditEventPublisher.publish(auditEventBuilder.builder(AuditEventCategory.SALES, AuditEventTypes.SALE_COMPLETED, AuditEventSeverity.INFO)
                .businessId(businessId)
                .branchId(branchId)
                .actor(userId, AuditEventActorType.USER)
                .target("sale", saleId)
                .targetLabel("Sale " + saleId.substring(0, 8))
                .shiftId(shiftId)
                .newState(map("grandTotal", grandTotal.toPlainString(), "paymentMethods", paymentMethodSummary(payments)))
                .source("pos_terminal")
                .build());

        if (cashIn.signum() > 0) {
            auditEventPublisher.publish(auditEventBuilder.builder(AuditEventCategory.CASH_DRAWER, AuditEventTypes.CASH_SALE_ADDED, AuditEventSeverity.INFO)
                    .businessId(businessId)
                    .branchId(branchId)
                    .actor(userId, AuditEventActorType.USER)
                    .target("shift", shiftId)
                    .targetLabel("Shift " + shiftId.substring(0, 8))
                    .shiftId(shiftId)
                    .newState(map("cashAmount", cashIn.toPlainString()))
                    .source("pos_terminal")
                    .build());
        }

        for (NormalizedPayment p : payments) {
            auditEventPublisher.publish(auditEventBuilder.builder(AuditEventCategory.SALES, AuditEventTypes.PAYMENT_TENDERED, AuditEventSeverity.INFO)
                    .businessId(businessId)
                    .branchId(branchId)
                    .actor(userId, AuditEventActorType.USER)
                    .target("sale", saleId)
                    .targetLabel("Sale " + saleId.substring(0, 8))
                    .shiftId(shiftId)
                    .newState(map("method", p.method(), "amount", p.amount().toPlainString(), "reference", p.reference()))
                    .source("pos_terminal")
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

    private static Map<String, BigDecimal> paymentMethodSummary(List<NormalizedPayment> payments) {
        Map<String, BigDecimal> summary = new LinkedHashMap<>();
        for (NormalizedPayment p : payments) {
            summary.merge(p.method(), p.amount(), BigDecimal::add);
        }
        return summary;
    }

    private List<SaleItem> pickAndBuildSaleItems(
            String businessId,
            PostSaleRequest req,
            String saleId,
            String userId,
            Map<Integer, EffectiveLinePricing> linePricing
    ) {
        List<SaleItem> all = new ArrayList<>();
        int lineIndex = 0;
        for (PostSaleLineRequest line : req.lines()) {
            if (line.isAirtime()) {
                all.add(buildAirtimeSaleItem(saleId, lineIndex, line));
                lineIndex++;
                continue;
            }
            if (line.isService()) {
                all.add(buildServiceSaleItem(businessId, saleId, lineIndex, line));
                lineIndex++;
                continue;
            }
            if (line.isCharge()) {
                all.add(buildChargeSaleItem(saleId, lineIndex, line));
                lineIndex++;
                continue;
            }
            if (line.isRoom()) {
                all.add(buildRoomSaleItem(saleId, lineIndex, line));
                lineIndex++;
                continue;
            }
            if (line.isDish()) {
                all.add(buildDishSaleItem(businessId, req.branchId(), userId, saleId, lineIndex, line,
                        wasSoldOffline(req.clientSoldAt())));
                lineIndex++;
                continue;
            }
            BigDecimal qty = line.quantity().setScale(QTY_SCALE, RoundingMode.HALF_UP);
            List<BatchAllocationLine> allocations = inventoryBatchPickerService.pickAndApplyPhysicalDecrement(
                    businessId,
                    line.itemId(),
                    req.branchId(),
                    qty,
                    SalesConstants.STOCK_REFERENCE_TYPE_SALE,
                    saleId,
                    InventoryConstants.MOVEMENT_SALE,
                    userId,
                    Boolean.TRUE.equals(req.allowOutOfStock())
            );
            EffectiveLinePricing pricing = linePricing.get(lineIndex);
            Item sold = itemRepository.findByIdAndBusinessIdAndDeletedAtIsNull(line.itemId(), businessId)
                    .orElse(null);
            String soldDisplayName = resolveSoldDisplayName(businessId, sold);
            all.addAll(buildItemsForCartLine(
                    saleId, lineIndex, line, allocations, pricing, sold, soldDisplayName));
            lineIndex++;
        }
        for (SaleItem item : all) {
            item.setBusinessId(businessId);
        }
        return all;
    }

    private static SaleItem buildAirtimeSaleItem(String saleId, int lineIndex, PostSaleLineRequest line) {
        BigDecimal qty = line.quantity().setScale(QTY_SCALE, RoundingMode.HALF_UP);
        BigDecimal lineTotal = qty.multiply(line.unitPrice()).setScale(MONEY_SCALE, RoundingMode.HALF_UP);
        String phone = line.airtimePhone() != null ? line.airtimePhone().trim() : "";
        String network = line.airtimeNetwork() != null ? line.airtimeNetwork().trim() : "";
        String label = line.label() != null && !line.label().isBlank()
                ? line.label().trim()
                : ((network.isBlank() ? "Airtime" : network + " airtime")
                        + (phone.isBlank() ? "" : " · " + phone));
        SaleItem row = new SaleItem();
        row.setSaleId(saleId);
        row.setLineIndex(lineIndex);
        row.setLineKind(SaleLineKinds.AIRTIME);
        row.setLineLabel(label);
        row.setAirtimePhone(phone.isBlank() ? null : phone);
        row.setAirtimeNetwork(network.isBlank() ? null : network);
        row.setQuantity(qty);
        row.setUnitPrice(line.unitPrice().setScale(QTY_SCALE, RoundingMode.HALF_UP));
        row.setLineTotal(lineTotal);
        row.setUnitCost(BigDecimal.ZERO.setScale(QTY_SCALE, RoundingMode.HALF_UP));
        row.setCostTotal(BigDecimal.ZERO.setScale(MONEY_SCALE, RoundingMode.HALF_UP));
        row.setProfit(lineTotal);
        return row;
    }

    /**
     * A service line (ADR 0014): no item, no batch, no stock movement and no cost of goods. The
     * service name, the performer and the planned duration are snapshotted so a later rename or
     * a change of staff cannot rewrite history. Already validated by
     * {@link #validateServiceSaleLine}.
     */
    private SaleItem buildServiceSaleItem(String businessId, String saleId, int lineIndex, PostSaleLineRequest line) {
        ServiceSaleSupport.ServiceLine service =
                serviceSaleSupport.resolve(businessId, line.serviceId(), line.performerStaffProfileId());
        BigDecimal qty = line.quantity().setScale(QTY_SCALE, RoundingMode.HALF_UP);
        BigDecimal unitPrice = line.unitPrice().setScale(QTY_SCALE, RoundingMode.HALF_UP);
        BigDecimal lineTotal = qty.multiply(unitPrice).setScale(MONEY_SCALE, RoundingMode.HALF_UP);
        // What was chosen on it (length, extras) is copied onto the line and named on the receipt.
        List<zelisline.ub.serviceops.domain.ServiceOptions.Chosen> chosen =
                zelisline.ub.serviceops.domain.ServiceOptions.chooseStillOffered(service.options(), line.modifierOptionIds());
        // The name stays the service's own, so reports still group by service; the label is what
        // the customer reads on the receipt: "Braids (Long, Extra packs)".
        String labelled = zelisline.ub.serviceops.domain.ServiceOptions.label(service.name(), chosen);
        String name = service.name().length() > 500 ? service.name().substring(0, 500) : service.name();
        SaleItem row = new SaleItem();
        row.setSaleId(saleId);
        row.setLineIndex(lineIndex);
        row.setLineKind(SaleLineKinds.SERVICE);
        row.setModifiers(zelisline.ub.serviceops.domain.ServiceOptions.encodeChosen(chosen));
        row.setLineLabel(labelled.length() > 255 ? labelled.substring(0, 255) : labelled);
        row.setDisplayName(name);
        row.setServiceId(service.serviceId());
        row.setPerformerStaffProfileId(line.performerStaffProfileId().trim());
        row.setServiceHelpers(zelisline.ub.serviceops.domain.ServiceHelpers.encode(helpersOf(line)));
        row.setPerformerAmount(line.performerAmount() == null
                ? null : line.performerAmount().setScale(MONEY_SCALE, RoundingMode.HALF_UP));
        row.setServiceMinutes(service.durationMinutes()
                + zelisline.ub.serviceops.domain.ServiceOptions.extraMinutes(chosen));
        row.setQuantity(qty);
        row.setUnitPrice(unitPrice);
        row.setLineTotal(lineTotal);
        row.setUnitCost(BigDecimal.ZERO.setScale(QTY_SCALE, RoundingMode.HALF_UP));
        row.setCostTotal(BigDecimal.ZERO.setScale(MONEY_SCALE, RoundingMode.HALF_UP));
        row.setProfit(lineTotal);
        return row;
    }

    /**
     * A charge on a restaurant bill (service charge, packaging, delivery fee): no item, no stock,
     * no cost. Its label is what the customer reads on the receipt. Already validated by
     * {@link #validateChargeSaleLine}.
     */
    private static SaleItem buildChargeSaleItem(String saleId, int lineIndex, PostSaleLineRequest line) {
        BigDecimal qty = line.quantity().setScale(QTY_SCALE, RoundingMode.HALF_UP);
        BigDecimal unitPrice = line.unitPrice().setScale(QTY_SCALE, RoundingMode.HALF_UP);
        BigDecimal lineTotal = qty.multiply(unitPrice).setScale(MONEY_SCALE, RoundingMode.HALF_UP);
        String label = line.label().trim();
        SaleItem row = new SaleItem();
        row.setSaleId(saleId);
        row.setLineIndex(lineIndex);
        row.setLineKind(SaleLineKinds.CHARGE);
        row.setLineLabel(label.length() > 255 ? label.substring(0, 255) : label);
        row.setDisplayName(label);
        row.setQuantity(qty);
        row.setUnitPrice(unitPrice);
        row.setLineTotal(lineTotal);
        row.setUnitCost(BigDecimal.ZERO.setScale(QTY_SCALE, RoundingMode.HALF_UP));
        row.setCostTotal(BigDecimal.ZERO.setScale(MONEY_SCALE, RoundingMode.HALF_UP));
        row.setProfit(lineTotal);
        return row;
    }

    /**
     * A night (or nights) in a lodging room (ADR 0028): no item, no stock, no cost. Its label is
     * the room, its unit price the nightly rate frozen at check-in, its quantity the nights.
     * Already validated by {@link #validateRoomSaleLine}.
     */
    private static SaleItem buildRoomSaleItem(String saleId, int lineIndex, PostSaleLineRequest line) {
        BigDecimal qty = line.quantity().setScale(QTY_SCALE, RoundingMode.HALF_UP);
        BigDecimal unitPrice = line.unitPrice().setScale(QTY_SCALE, RoundingMode.HALF_UP);
        BigDecimal lineTotal = qty.multiply(unitPrice).setScale(MONEY_SCALE, RoundingMode.HALF_UP);
        String label = line.label().trim();
        SaleItem row = new SaleItem();
        row.setSaleId(saleId);
        row.setLineIndex(lineIndex);
        row.setLineKind(SaleLineKinds.ROOM);
        row.setLineLabel(label.length() > 255 ? label.substring(0, 255) : label);
        row.setDisplayName(label);
        row.setQuantity(qty);
        row.setUnitPrice(unitPrice);
        row.setLineTotal(lineTotal);
        row.setUnitCost(BigDecimal.ZERO.setScale(QTY_SCALE, RoundingMode.HALF_UP));
        row.setCostTotal(BigDecimal.ZERO.setScale(MONEY_SCALE, RoundingMode.HALF_UP));
        row.setProfit(lineTotal);
        return row;
    }

    /**
     * A room night, like a charge, is never taken from a client: the price is the room's rate,
     * which the server froze onto the stay at check-in. It is accepted only while a bill is being
     * settled.
     */
    private static void validateRoomSaleLine(int i, PostSaleLineRequest line) {
        String prefix = "Line " + (i + 1) + ": ";
        if (!OrderSettlement.isActive()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, prefix + "a room night can only be added by a stay's bill");
        }
        if (line.itemId() != null && !line.itemId().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, prefix + "a room night cannot name a product");
        }
        if (line.label() == null || line.label().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, prefix + "a room night needs the room's name");
        }
        if (line.quantity() == null || line.quantity().signum() <= 0
                || line.unitPrice() == null || line.unitPrice().signum() <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, prefix + "a room night must be more than zero");
        }
    }

    /**
     * A charge is never taken from a client: anyone who can sell could otherwise add any amount
     * under any name. It is accepted only while a restaurant bill is being settled, when the
     * server itself built the line.
     */
    private static void validateChargeSaleLine(int i, PostSaleLineRequest line) {
        String prefix = "Line " + (i + 1) + ": ";
        if (!OrderSettlement.isActive()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, prefix + "a charge can only be added by a restaurant bill");
        }
        if (line.itemId() != null && !line.itemId().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, prefix + "a charge cannot name a product");
        }
        if (line.label() == null || line.label().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, prefix + "a charge needs a name");
        }
        if (line.quantity() == null || line.quantity().signum() <= 0
                || line.unitPrice() == null || line.unitPrice().signum() <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, prefix + "a charge must be more than zero");
        }
    }

    /**
     * A restaurant dish (ADR 0020): no item and no batch of its own. Its name, price and chosen
     * modifiers are snapshotted from the menu. If the dish has a recipe its ingredients leave the
     * stock count here and their cost is the line's cost of goods; without one the cost is zero and
     * the line's profit equals its total, which reports must not read as a real margin.
     * Already validated by {@link #validateDishSaleLine}.
     */
    private SaleItem buildDishSaleItem(
            String businessId, String branchId, String userId, String saleId, int lineIndex,
            PostSaleLineRequest line, boolean soldOffline) {
        OrderSettlement.FrozenDish frozen = frozenDish(lineIndex);
        // A line of an order being settled is sold as it was ordered: its name, choices and price
        // were fixed when it went to the kitchen, whatever the menu says today.
        zelisline.ub.restaurant.application.RestaurantSaleSupport.DishLine dish = frozen != null
                ? new zelisline.ub.restaurant.application.RestaurantSaleSupport.DishLine(
                        frozen.menuItemId(), frozen.name(), frozen.unitPrice(), frozen.modifiersJson(),
                        frozen.taxRateId(), frozen.label())
                : restaurantSaleSupport.priceDish(businessId, line.menuItemId(), line.modifierOptionIds(), soldOffline);
        BigDecimal qty = line.quantity().setScale(QTY_SCALE, RoundingMode.HALF_UP);
        // A sale made offline keeps the price the customer actually paid (see validateDishSaleLine).
        BigDecimal unitPrice = (soldOffline && frozen == null ? line.unitPrice() : dish.unitPrice())
                .setScale(QTY_SCALE, RoundingMode.HALF_UP);
        BigDecimal lineTotal = qty.multiply(unitPrice).setScale(MONEY_SCALE, RoundingMode.HALF_UP);
        SaleItem row = new SaleItem();
        row.setSaleId(saleId);
        row.setLineIndex(lineIndex);
        row.setLineKind(SaleLineKinds.DISH);
        row.setLineLabel(dish.label());
        row.setDisplayName(dish.name());
        row.setMenuItemId(dish.menuItemId());
        row.setModifiers(dish.modifiersJson());
        String note = frozen != null ? frozen.note() : line.note();
        row.setLineNote(zelisline.ub.posdraft.application.OrderTicketService.cleanNote(note));
        // The dish's own tax rate; SaleTaxService works the amount out from it.
        row.setTaxRateId(dish.taxRateId());
        row.setQuantity(qty);
        row.setUnitPrice(unitPrice);
        row.setLineTotal(lineTotal);
        // A dish with a recipe uses up its ingredients here and costs what they cost; one without
        // costs nothing, and its profit is then only its price (reports say cost is not tracked).
        BigDecimal costTotal = restaurantSaleSupport.useIngredients(businessId, branchId, saleId, userId, dish, qty)
                .setScale(MONEY_SCALE, RoundingMode.HALF_UP);
        row.setCostTotal(costTotal);
        row.setUnitCost(costTotal.divide(qty, QTY_SCALE, RoundingMode.HALF_UP));
        row.setProfit(lineTotal.subtract(costTotal).setScale(MONEY_SCALE, RoundingMode.HALF_UP));
        return row;
    }

    /**
     * A dish line names a menu item, not a product. The price a client sends must be the price
     * the menu gives for what was chosen: a stale or tampered price is refused rather than
     * silently corrected, because the payments were worked out from it.
     *
     * <p>The exception is a sale made while the till was offline ({@link #wasSoldOffline}): the
     * customer has already paid the price the till showed, so that price stands even if the menu
     * has changed since, and a dish that has since run out is still accepted. Refusing it would
     * lose a sale that really happened and hold up every queued sale behind it. The line then
     * differs from the menu price, which is how it can be found afterwards.
     */
    private void validateDishSaleLine(String businessId, int i, PostSaleLineRequest line, boolean soldOffline) {
        String prefix = "Line " + (i + 1) + ": ";
        if (line.itemId() != null && !line.itemId().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, prefix + "a dish line cannot name a product");
        }
        if ((line.serviceId() != null && !line.serviceId().isBlank())
                || (line.performerStaffProfileId() != null && !line.performerStaffProfileId().isBlank())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    prefix + "only a service line names a service or who performed it");
        }
        if (line.quantity() == null || line.quantity().compareTo(BigDecimal.ZERO) <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, prefix + "quantity must be positive");
        }
        if (line.quantity().stripTrailingZeros().scale() > 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, prefix + "a dish is sold in whole numbers");
        }
        OrderSettlement.FrozenDish frozen = frozenDish(i);
        if (frozen != null) {
            // Priced when it was sent to the kitchen; only the arithmetic is checked here.
            if (line.unitPrice() == null
                    || line.unitPrice().setScale(MONEY_SCALE, RoundingMode.HALF_UP)
                            .compareTo(frozen.unitPrice().setScale(MONEY_SCALE, RoundingMode.HALF_UP)) != 0) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, prefix + "the bill no longer matches the order");
            }
            return;
        }
        if (OrderSettlement.isActive()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, prefix + "that dish is not on the order");
        }
        zelisline.ub.restaurant.application.RestaurantSaleSupport.DishLine dish;
        try {
            dish = restaurantSaleSupport.priceDish(
                    businessId, line.menuItemId(), line.modifierOptionIds(), soldOffline);
        } catch (ResponseStatusException ex) {
            throw new ResponseStatusException(ex.getStatusCode(), prefix + ex.getReason());
        }
        if (line.unitPrice() == null || line.unitPrice().signum() <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, prefix + "unit price must be positive");
        }
        if (!soldOffline
                && line.unitPrice().setScale(MONEY_SCALE, RoundingMode.HALF_UP).compareTo(dish.unitPrice()) != 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    prefix + dish.name() + " is now " + dish.unitPrice().toPlainString() + " — refresh the menu");
        }
    }

    /**
     * Canonical title at sale time. Mirrors what the receipt/POS show right now so a
     * later rename or parent detach cannot rewrite history.
     */
    private String resolveSoldDisplayName(String businessId, Item sold) {
        if (sold == null) {
            return null;
        }
        String parentName = null;
        String parentId = sold.getVariantOfItemId();
        if (parentId != null && !parentId.isBlank()) {
            parentName = itemRepository
                    .findByIdAndBusinessIdAndDeletedAtIsNull(parentId, businessId)
                    .map(Item::getName)
                    .orElse(null);
        }
        String display = ProductDisplayName.forVariant(sold, parentName);
        if (display.isBlank()) {
            return null;
        }
        // sale_items.display_name mirrors items.name's 500-char ceiling.
        return display.length() > 500 ? display.substring(0, 500) : display;
    }

    /**
     * Builds sale_items for one cart line. Pack/shared-stock SKUs sell in packs but pick
     * base units from the parent shelf — revenue and (when set) pack cost are split across
     * those base units so {@code quantity × unit_price} is not required to equal
     * {@code line_total}, but multi-batch rows still net to pack price − pack cost.
     */
    private List<SaleItem> buildItemsForCartLine(
            String saleId,
            int lineIndex,
            PostSaleLineRequest line,
            List<BatchAllocationLine> allocations,
            EffectiveLinePricing pricing,
            Item sold,
            String soldDisplayName
    ) {
        BigDecimal chargedUnitPrice = pricing != null
                ? pricing.chargedUnitPrice()
                : line.unitPrice().setScale(QTY_SCALE, RoundingMode.HALF_UP);
        BigDecimal packsSold = line.quantity().setScale(QTY_SCALE, RoundingMode.HALF_UP);
        BigDecimal lineTotal = packsSold.multiply(chargedUnitPrice).setScale(MONEY_SCALE, RoundingMode.HALF_UP);
        BigDecimal totalAllocQty = BigDecimal.ZERO;
        for (BatchAllocationLine a : allocations) {
            totalAllocQty = totalAllocQty.add(a.quantity());
        }
        // Pack SKU "Cost of 1 pack" drives COGS when set — otherwise batch WAC on the shelf.
        BigDecimal packCostTotal = null;
        if (sold != null
                && packageVariantStockResolver.sharesParentStock(sold)
                && sold.getBuyingPrice() != null
                && sold.getBuyingPrice().signum() > 0) {
            packCostTotal = packsSold.multiply(sold.getBuyingPrice()).setScale(MONEY_SCALE, RoundingMode.HALF_UP);
        }
        BigDecimal revenueAllocated = BigDecimal.ZERO;
        BigDecimal costAllocated = BigDecimal.ZERO;
        List<SaleItem> rows = new ArrayList<>();
        for (int i = 0; i < allocations.size(); i++) {
            BatchAllocationLine a = allocations.get(i);
            BigDecimal portion = moneyPortion(
                    lineTotal, totalAllocQty, revenueAllocated, i, allocations.size(), a.quantity());
            revenueAllocated = revenueAllocated.add(portion);
            BigDecimal costTotal;
            BigDecimal unitCost;
            if (packCostTotal != null) {
                costTotal = moneyPortion(
                        packCostTotal, totalAllocQty, costAllocated, i, allocations.size(), a.quantity());
                costAllocated = costAllocated.add(costTotal);
                unitCost = a.quantity().signum() == 0
                        ? BigDecimal.ZERO
                        : costTotal.divide(a.quantity(), QTY_SCALE, RoundingMode.HALF_UP);
            } else {
                unitCost = a.unitCost().setScale(QTY_SCALE, RoundingMode.HALF_UP);
                costTotal = a.quantity().multiply(unitCost).setScale(MONEY_SCALE, RoundingMode.HALF_UP);
            }
            BigDecimal profit = portion.subtract(costTotal);
            SaleItem row = new SaleItem();
            row.setSaleId(saleId);
            row.setLineIndex(lineIndex);
            row.setLineKind(SaleLineKinds.ITEM);
            row.setItemId(line.itemId());
            row.setDisplayName(soldDisplayName);
            row.setBatchId(a.batchId());
            row.setQuantity(a.quantity().setScale(QTY_SCALE, RoundingMode.HALF_UP));
            row.setUnitPrice(chargedUnitPrice);
            row.setLineTotal(portion);
            row.setUnitCost(unitCost);
            row.setCostTotal(costTotal);
            row.setProfit(profit);
            if (pricing != null) {
                row.setRegularUnitPrice(pricing.regularUnitPrice());
                row.setDiscountAmount(pricing.discountAmount());
                row.setDiscountId(pricing.discountId());
                row.setDiscountName(pricing.discountName());
            }
            rows.add(row);
        }
        return rows;
    }

    /**
     * Splits a money total across allocation rows by physical quantity (base units for packs).
     * Last row takes the remainder so cents never drift.
     */
    private static BigDecimal moneyPortion(
            BigDecimal total,
            BigDecimal totalQty,
            BigDecimal allocatedSoFar,
            int index,
            int n,
            BigDecimal allocQty
    ) {
        if (index == n - 1) {
            return total.subtract(allocatedSoFar);
        }
        if (totalQty == null || totalQty.signum() == 0) {
            return BigDecimal.ZERO.setScale(MONEY_SCALE, RoundingMode.HALF_UP);
        }
        return total.multiply(allocQty).divide(totalQty, MONEY_SCALE, RoundingMode.HALF_UP);
    }

    private static BigDecimal sumCost(List<SaleItem> saleItems) {
        BigDecimal t = BigDecimal.ZERO;
        for (SaleItem si : saleItems) {
            t = t.add(si.getCostTotal());
        }
        return t.setScale(MONEY_SCALE, RoundingMode.HALF_UP);
    }

    private String postSaleJournal(
            String businessId,
            String branchId,
            String saleId,
            BigDecimal grandTotal,
            BigDecimal taxTotal,
            BigDecimal cogs,
            List<NormalizedPayment> paymentsNorm,
            BigDecimal overpayToWallet,
            BigDecimal overpayToAr,
            BigDecimal serviceRevenue,
            BigDecimal roomRevenue,
            BigDecimal tipTotal
    ) {
        Map<String, BigDecimal> tenderDr = new LinkedHashMap<>();
        for (NormalizedPayment p : paymentsNorm) {
            String code = SalePaymentLedger.ledgerCodeForPaymentMethod(p.method());
            tenderDr.merge(code, p.amount(), BigDecimal::add);
        }

        JournalEntry entry = new JournalEntry();
        entry.setBusinessId(businessId);
        entry.setBranchId(blankToNull(branchId));
        entry.setEntryDate(LocalDate.now(ZoneOffset.UTC));
        entry.setSourceType(SalesConstants.JOURNAL_SOURCE_SALE);
        entry.setSourceId(saleId);
        entry.setMemo("POS sale " + saleId);

        for (Map.Entry<String, BigDecimal> e : tenderDr.entrySet()) {
            BigDecimal amt = e.getValue().setScale(MONEY_SCALE, RoundingMode.HALF_UP);
            entry.debit(ledgerAccountResolver.resolveId(businessId, e.getKey()), amt);
        }
        SaleTaxLedgerSplit.Split revenue = SaleTaxLedgerSplit.of(grandTotal, taxTotal);
        // Service and room lines carry no tax today, so their totals are already net. A sale with
        // no service and no room lines posts exactly as before.
        SaleRevenueSplit.Split split = SaleRevenueSplit.of(revenue.net(), serviceRevenue, roomRevenue);
        if (split.creditGoods()) {
            entry.credit(
                    ledgerAccountResolver.resolveId(businessId, LedgerAccountCodes.SALES_REVENUE),
                    split.goods());
        }
        if (split.services().signum() > 0) {
            entry.credit(
                    ledgerAccountResolver.resolveId(businessId, LedgerAccountCodes.SERVICE_REVENUE),
                    split.services());
        }
        if (split.rooms().signum() > 0) {
            entry.credit(
                    ledgerAccountResolver.resolveId(businessId, LedgerAccountCodes.ROOM_REVENUE),
                    split.rooms());
        }
        if (revenue.tax().signum() > 0) {
            entry.credit(
                    ledgerAccountResolver.resolveId(businessId, LedgerAccountCodes.VAT_PAYABLE),
                    revenue.tax());
        }
        if (tipTotal != null && tipTotal.signum() > 0) {
            // Money held for staff, not income.
            entry.credit(
                    ledgerAccountResolver.resolveId(businessId, LedgerAccountCodes.TIPS_PAYABLE),
                    tipTotal.setScale(MONEY_SCALE, RoundingMode.HALF_UP));
        }
        if (overpayToAr != null && overpayToAr.signum() > 0) {
            entry.credit(
                    ledgerAccountResolver.resolveId(businessId, LedgerAccountCodes.ACCOUNTS_RECEIVABLE_CUSTOMERS),
                    overpayToAr.setScale(MONEY_SCALE, RoundingMode.HALF_UP));
        }
        if (overpayToWallet != null && overpayToWallet.signum() > 0) {
            entry.credit(
                    ledgerAccountResolver.resolveId(businessId, LedgerAccountCodes.CUSTOMER_WALLET_LIABILITY),
                    overpayToWallet.setScale(MONEY_SCALE, RoundingMode.HALF_UP));
        }
        entry.debit(ledgerAccountResolver.resolveId(businessId, LedgerAccountCodes.COST_OF_GOODS_SOLD), cogs);
        entry.credit(ledgerAccountResolver.resolveId(businessId, LedgerAccountCodes.INVENTORY), cogs);

        return ledgerPostingPort.post(entry);
    }

    private SaleResponse toResponse(Sale sale) {
        List<SaleItem> items = saleItemRepository.findBySaleIdOrderByLineIndexAsc(sale.getId());
        List<SalePayment> pays = salePaymentRepository.findBySaleIdOrderBySortOrderAsc(sale.getId());
        return SaleResponseMapper.map(
                sale,
                items,
                pays,
                saleActorNameService.resolveSoldByName(sale.getBusinessId(), sale.getSoldBy()),
                performerNames(sale.getBusinessId(), items)
        );
    }

    /**
     * Tips by staff profile. Each tip must be for someone who performed a service on this sale;
     * two tips for the same person are added together.
     */
    private static Map<String, BigDecimal> resolveTips(PostSaleRequest req) {
        Map<String, BigDecimal> out = new LinkedHashMap<>();
        if (req.tips() == null || req.tips().isEmpty()) {
            return out;
        }
        java.util.Set<String> performers = new java.util.HashSet<>();
        for (PostSaleLineRequest line : req.lines()) {
            if (line.isService() && line.performerStaffProfileId() != null) {
                performers.add(line.performerStaffProfileId().trim());
            }
            // Whoever helped on a service worked on it too, and a customer may tip them.
            if (line.isService() && line.helpers() != null) {
                for (var helper : line.helpers()) {
                    performers.add(helper.staffProfileId().trim());
                }
            }
        }
        // On a restaurant bill the tip is for whoever served the order: nobody "performed" a dish.
        OrderSettlement.Context settlement = OrderSettlement.current();
        if (settlement != null && settlement.tipRecipients() != null) {
            performers.addAll(settlement.tipRecipients());
        }
        for (PostSaleTipRequest tip : req.tips()) {
            String staffId = tip.staffProfileId() == null ? "" : tip.staffProfileId().trim();
            if (!performers.contains(staffId)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "A tip must be for someone who performed a service on this sale");
            }
            if (tip.amount() == null || tip.amount().signum() <= 0) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A tip must be more than zero");
            }
            out.merge(staffId, tip.amount().setScale(MONEY_SCALE, RoundingMode.HALF_UP), BigDecimal::add);
        }
        return out;
    }

    private static BigDecimal sumTips(Map<String, BigDecimal> tips) {
        BigDecimal total = BigDecimal.ZERO;
        for (BigDecimal amount : tips.values()) {
            total = total.add(amount);
        }
        return total.setScale(MONEY_SCALE, RoundingMode.HALF_UP);
    }

    private static List<StaffEarningsService.SaleLine> earningLines(List<SaleItem> saleItems) {
        List<StaffEarningsService.SaleLine> out = new ArrayList<>(saleItems.size());
        for (SaleItem item : saleItems) {
            // Nobody earns commission on airtime, on a service charge or delivery fee, or on a room night.
            if (item.isAirtime() || item.isCharge() || item.isRoom()) {
                continue;
            }
            out.add(new StaffEarningsService.SaleLine(
                    item.getId(),
                    item.isService(),
                    item.getServiceId(),
                    item.getPerformerStaffProfileId(),
                    item.getLineTotal(),
                    item.getTaxAmount(),
                    item.getQuantity(),
                    zelisline.ub.serviceops.domain.ServiceHelpers.decode(item.getServiceHelpers()),
                    item.getPerformerAmount()));
        }
        return out;
    }

    /** Display names of the staff who performed the service lines; empty for a sale with none. */
    private Map<String, String> performerNames(String businessId, List<SaleItem> items) {
        List<String> ids = items.stream()
                .map(SaleItem::getPerformerStaffProfileId)
                .filter(id -> id != null && !id.isBlank())
                .distinct()
                .toList();
        return ids.isEmpty() ? Map.of() : staffProfileService.displayNamesByIds(businessId, ids);
    }

    private static BigDecimal computeCartTotal(
            List<PostSaleLineRequest> lines,
            Map<Integer, EffectiveLinePricing> linePricing
    ) {
        BigDecimal total = BigDecimal.ZERO;
        for (int i = 0; i < lines.size(); i++) {
            PostSaleLineRequest l = lines.get(i);
            BigDecimal unit = linePricing != null && linePricing.containsKey(i)
                    ? linePricing.get(i).chargedUnitPrice()
                    : l.unitPrice();
            BigDecimal line = l.quantity()
                    .multiply(unit)
                    .setScale(MONEY_SCALE, RoundingMode.HALF_UP);
            total = total.add(line);
        }
        return total.setScale(MONEY_SCALE, RoundingMode.HALF_UP);
    }

    private static void validatePositiveMoney(BigDecimal grandTotal) {
        if (grandTotal.signum() <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Grand total must be positive");
        }
    }

    private Map<Integer, EffectiveLinePricing> resolveAndValidateSaleLines(
            String businessId,
            String branchId,
            List<PostSaleLineRequest> lines,
            String roleId,
            boolean soldOffline
    ) {
        if (lines == null || lines.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Sale must contain at least one line");
        }
        for (int i = 0; i < lines.size(); i++) {
            if (!SaleLineKinds.isKnown(lines.get(i).kind())) {
                // Never coerce an unknown kind to ITEM: it would be run through the stock path.
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "Line " + (i + 1) + ": unknown line kind");
            }
        }
        List<String> itemIds = lines.stream()
                .filter(l -> !l.isAirtime() && !l.isService() && !l.isDish() && !l.isCharge() && !l.isRoom())
                .map(PostSaleLineRequest::itemId)
                .filter(id -> id != null && !id.isBlank())
                .distinct()
                .toList();
        Map<String, zelisline.ub.catalog.domain.Item> itemsById = itemIds.isEmpty()
                ? Map.of()
                : itemRepository
                .findByIdInAndBusinessIdAndDeletedAtIsNull(itemIds, businessId)
                .stream()
                .collect(java.util.stream.Collectors.toMap(
                        zelisline.ub.catalog.domain.Item::getId,
                        item -> item,
                        (a, b) -> a));

        Map<String, zelisline.ub.discounts.api.dto.ResolvedPriceResponse> resolvedPrices = itemIds.isEmpty()
                ? Map.of()
                : discountResolutionService.resolveForItems(businessId, branchId, itemIds);

        Map<Integer, EffectiveLinePricing> out = new LinkedHashMap<>();
        for (int i = 0; i < lines.size(); i++) {
            PostSaleLineRequest line = lines.get(i);
            if (line.isAirtime()) {
                validateAirtimeSaleLine(i, line);
                continue;
            }
            if (line.isService()) {
                validateServiceSaleLine(businessId, i, line, roleId);
                continue;
            }
            if (line.isDish()) {
                validateDishSaleLine(businessId, i, line, soldOffline);
                continue;
            }
            if (line.isCharge()) {
                validateChargeSaleLine(i, line);
                continue;
            }
            if (line.isRoom()) {
                validateRoomSaleLine(i, line);
                continue;
            }
            if (line.modifierOptionIds() != null && !line.modifierOptionIds().isEmpty()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "Line " + (i + 1) + ": only a dish has modifiers");
            }
            if ((line.serviceId() != null && !line.serviceId().isBlank())
                    || (line.performerStaffProfileId() != null && !line.performerStaffProfileId().isBlank())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "Line " + (i + 1) + ": only a service line names a service or who performed it");
            }
            zelisline.ub.catalog.domain.Item item = itemsById.get(line.itemId());
            if (item == null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "Line " + (i + 1) + ": item not found");
            }
            String sellabilityViolation = ItemSellability.sellabilityViolation(item);
            if (sellabilityViolation != null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        ItemSellability.linePrefixed(i + 1, sellabilityViolation));
            }
            if (line.quantity() == null || line.quantity().compareTo(BigDecimal.ZERO) <= 0) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "Line " + (i + 1) + ": quantity must be positive");
            }
            if (line.unitPrice() == null || line.unitPrice().compareTo(BigDecimal.ZERO) <= 0) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "Line " + (i + 1) + ": unit price must be positive");
            }

            if (item.isWeighed()) {
                // Packs and weighed items are mutually exclusive: a weighed sale of a
                // shared-stock/pack SKU would resolve pick quantity as (kg × unitsPerSale)
                // base units while revenue stays per-kg — a spurious, large loss.
                if (ItemWeightValidation.isPackSellSku(item)
                        || packageVariantStockResolver.sharesParentStock(item)) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                            "Line " + (i + 1) + ": " + item.getName()
                                    + " sells as a pack, not by weight. Sell the packed unit, or use a separate weighed SKU.");
                }
                String unit = item.getUnitType() == null ? "each" : item.getUnitType().trim().toLowerCase(Locale.ROOT);
                if (!WEIGHT_UNITS.contains(unit)) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                            "Line " + (i + 1) + ": weighed item must use a weight unit (kg, g, lb)");
                }
                if (!"kg".equals(unit)) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                            "Line " + (i + 1) + ": weighed items currently sell in kg only");
                }
                BigDecimal weightScale = line.quantity().stripTrailingZeros();
                if (weightScale.scale() > WEIGHTED_QTY_SCALE) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                            "Line " + (i + 1) + ": weight may have at most " + WEIGHTED_QTY_SCALE + " decimal places");
                }
            } else {
                BigDecimal stripped = line.quantity().stripTrailingZeros();
                if (stripped.scale() > 0) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                            "Line " + (i + 1) + ": non-weighed items must have a whole-number quantity");
                }
            }

            zelisline.ub.discounts.api.dto.ResolvedPriceResponse resolved =
                    resolvedPrices.getOrDefault(line.itemId(), discountResolutionService.resolveForItem(
                            businessId, line.itemId(), branchId));
            EffectiveLinePricing pricing = resolveLinePricing(i, line, resolved, roleId, businessId);
            enforceMarginGuard(businessId, roleId, i, pricing.chargedUnitPrice(), item);
            out.put(i, pricing);
        }
        return out;
    }

    private void enforceMarginGuard(
            String businessId,
            String roleId,
            int lineIndex,
            BigDecimal chargedUnitPrice,
            Item item
    ) {
        BigDecimal cost = item.getBuyingPrice();
        if (cost == null || cost.compareTo(BigDecimal.ZERO) <= 0 || chargedUnitPrice == null) {
            return;
        }
        if (chargedUnitPrice.compareTo(cost) >= 0) {
            return;
        }
        if (item.isClearance()) {
            return;
        }
        String mode = resolveEffectiveMarginGuardMode(businessId);
        if (ProfitPocketSettings.GUARD_WARN.equals(mode)) {
            return;
        }
        if (ProfitPocketSettings.GUARD_HARD.equals(mode)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "Line " + (lineIndex + 1) + ": selling below cost is blocked");
        }
        // approve — require explicit sell-price permission (not the cashier price-edit flag)
        boolean canApprove = roleId != null
                && requestPermissionService.hasPermission(roleId, PRICE_OVERRIDE_PERMISSION);
        if (!canApprove) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "Line " + (lineIndex + 1) + ": below-cost sale needs manager approval");
        }
    }

    /**
     * Warn mode + daily margin budget: once today's below-cost loss reaches the budget,
     * flip to approve for the rest of the day.
     */
    private String resolveEffectiveMarginGuardMode(String businessId) {
        String mode = profitPocketSettingsService.marginGuardMode(businessId);
        if (!ProfitPocketSettings.GUARD_WARN.equals(mode)) {
            return mode;
        }
        BigDecimal budget = profitPocketSettingsService.marginBudgetDaily(businessId);
        if (budget == null || budget.signum() <= 0) {
            return mode;
        }
        ZoneId zone = ZoneId.of("Africa/Nairobi");
        LocalDate today = LocalDate.now(zone);
        Instant from = today.atStartOfDay(zone).toInstant();
        Instant to = today.plusDays(1).atStartOfDay(zone).toInstant();
        BigDecimal spent = saleItemRepository.sumBelowCostLossBetween(businessId, from, to);
        if (spent != null && spent.compareTo(budget) >= 0) {
            return ProfitPocketSettings.GUARD_APPROVE;
        }
        return mode;
    }

    private EffectiveLinePricing resolveLinePricing(
            int lineIndex,
            PostSaleLineRequest line,
            zelisline.ub.discounts.api.dto.ResolvedPriceResponse resolved,
            String roleId,
            String businessId
    ) {
        BigDecimal regular = resolved.regularPrice();
        BigDecimal finalPrice = resolved.finalPrice();
        BigDecimal sent = line.unitPrice();

        if (regular == null || finalPrice == null) {
            return EffectiveLinePricing.noDiscount(sent.setScale(QTY_SCALE, RoundingMode.HALF_UP));
        }

        if (DiscountResolutionService.pricesMatch(sent, finalPrice)) {
            return EffectiveLinePricing.fromDiscount(finalPrice, regular, resolved.discount());
        }
        if (DiscountResolutionService.pricesMatch(sent, regular) && !line.sellAtRegularFlag()) {
            return EffectiveLinePricing.fromDiscount(finalPrice, regular, resolved.discount());
        }
        if (DiscountResolutionService.pricesMatch(sent, regular) && line.sellAtRegularFlag()) {
            requirePriceOverridePermission(businessId, roleId, lineIndex);
            return EffectiveLinePricing.noDiscount(regular.setScale(QTY_SCALE, RoundingMode.HALF_UP));
        }
        requirePriceOverridePermission(businessId, roleId, lineIndex);
        return EffectiveLinePricing.noDiscount(sent.setScale(QTY_SCALE, RoundingMode.HALF_UP));
    }

    private void requirePriceOverridePermission(String businessId, String roleId, int lineIndex) {
        if (!hasPriceOverridePermission(businessId, roleId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "Line " + (lineIndex + 1) + ": price override requires manager approval");
        }
    }

    private record EffectiveLinePricing(
            BigDecimal chargedUnitPrice,
            BigDecimal regularUnitPrice,
            BigDecimal discountAmount,
            String discountId,
            String discountName
    ) {
        static EffectiveLinePricing noDiscount(BigDecimal charged) {
            return new EffectiveLinePricing(charged, charged, BigDecimal.ZERO.setScale(MONEY_SCALE, RoundingMode.UNNECESSARY), null, null);
        }

        static EffectiveLinePricing fromDiscount(
                BigDecimal charged,
                BigDecimal regular,
                zelisline.ub.discounts.api.dto.ResolvedDiscountRef discount
        ) {
            BigDecimal saved = regular.subtract(charged).max(BigDecimal.ZERO).setScale(MONEY_SCALE, RoundingMode.HALF_UP);
            if (discount == null || saved.signum() == 0) {
                return noDiscount(charged.setScale(QTY_SCALE, RoundingMode.HALF_UP));
            }
            return new EffectiveLinePricing(
                    charged.setScale(QTY_SCALE, RoundingMode.HALF_UP),
                    regular.setScale(QTY_SCALE, RoundingMode.HALF_UP),
                    saved,
                    discount.id(),
                    discount.name());
        }
    }

    private void validateServiceSaleLine(String businessId, int i, PostSaleLineRequest line, String roleId) {
        String prefix = "Line " + (i + 1) + ": ";
        if (line.itemId() != null && !line.itemId().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, prefix + "a service line cannot name a product");
        }
        if (line.quantity() == null || line.quantity().compareTo(BigDecimal.ZERO) <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, prefix + "quantity must be positive");
        }
        if (line.quantity().stripTrailingZeros().scale() > 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, prefix + "service quantity must be a whole number");
        }
        if (line.unitPrice() == null || line.unitPrice().compareTo(BigDecimal.ZERO) <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, prefix + "service price must be positive");
        }
        ServiceSaleSupport.ServiceLine service;
        try {
            service = serviceSaleSupport.resolve(businessId, line.serviceId(), line.performerStaffProfileId());
        } catch (ResponseStatusException ex) {
            throw new ResponseStatusException(ex.getStatusCode(), prefix + ex.getReason());
        }
        java.util.Set<String> sharing = new java.util.HashSet<>();
        sharing.add(line.performerStaffProfileId().trim());
        List<zelisline.ub.serviceops.domain.ServiceHelpers.Helper> helpers;
        try {
            helpers = helpersOf(line);
        } catch (ResponseStatusException ex) {
            throw new ResponseStatusException(ex.getStatusCode(), prefix + ex.getReason());
        }
        for (zelisline.ub.serviceops.domain.ServiceHelpers.Helper helper : helpers) {
            if (!sharing.add(helper.staffProfileId())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        prefix + "each person sharing a service must be named once");
            }
            try {
                // Same rule as the performer: a current, customer-serving member who does this service.
                serviceSaleSupport.resolve(businessId, line.serviceId(), helper.staffProfileId());
            } catch (ResponseStatusException ex) {
                throw new ResponseStatusException(ex.getStatusCode(), prefix + ex.getReason());
            }
        }
        // Amounts typed for this service replace what each person's plan would give. They must be
        // whole shillings, together no more than the service costs, and set by someone allowed to
        // decide commission (or already authorised on the visit they come from).
        List<BigDecimal> setAmounts = new ArrayList<>();
        if (line.performerAmount() != null) {
            setAmounts.add(line.performerAmount());
        }
        for (zelisline.ub.serviceops.domain.ServiceHelpers.Helper helper : helpers) {
            if (helper.amount() != null) {
                setAmounts.add(helper.amount());
            }
        }
        if (!setAmounts.isEmpty()) {
            BigDecimal sumSet = BigDecimal.ZERO;
            for (BigDecimal amount : setAmounts) {
                if (amount.signum() < 0 || amount.stripTrailingZeros().scale() > 0) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                            prefix + "an amount paid to staff must be whole shillings, zero or more");
                }
                sumSet = sumSet.add(amount);
            }
            if (sumSet.compareTo(line.quantity().multiply(line.unitPrice())) > 0) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        prefix + "the amounts paid to staff come to more than the service costs");
            }
            boolean allowed = zelisline.ub.serviceops.application.EarningsApproval.isApproved()
                    || (roleId != null && (requestPermissionService.hasPermission(roleId, "commissions.plans.manage")
                            || requestPermissionService.hasPermission(roleId, "commissions.adjust")));
            if (!allowed) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                        prefix + "you are not allowed to set what staff are paid for a service");
            }
        }
        // A fixed-price service sells at its listed price. Only a variable-price service (braids
        // priced by length) or someone allowed to set sell prices may charge something else.
        // What the customer chose on it adds to that price; the options are read from the
        // service, never taken from the client.
        BigDecimal listed;
        try {
            // An option the shop has stopped offering is left out rather than refused, so a sale
            // queued offline is judged on its price like any other, and the line is built the same way.
            List<zelisline.ub.serviceops.domain.ServiceOptions.Chosen> chosen =
                    zelisline.ub.serviceops.domain.ServiceOptions.chooseStillOffered(service.options(), line.modifierOptionIds());
            zelisline.ub.serviceops.domain.ServiceOptions.encodeChosen(chosen);
            listed = service.price().add(zelisline.ub.serviceops.domain.ServiceOptions.extraPrice(chosen));
        } catch (IllegalArgumentException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, prefix + ex.getMessage());
        }
        if (!service.priceIsVariable() && line.unitPrice().compareTo(listed) != 0) {
            boolean mayOverride = roleId != null
                    && requestPermissionService.hasPermission(roleId, PRICE_OVERRIDE_PERMISSION);
            if (!mayOverride) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        prefix + service.name() + " is " + listed.toPlainString()
                                + "; refresh the till or ask a manager to change the price");
            }
        }
    }

    /**
     * Everyone sharing a service line with its performer. With no shares given the line is split
     * equally between all of them, performer included. The performer always keeps at least 1%.
     */
    private static List<zelisline.ub.serviceops.domain.ServiceHelpers.Helper> helpersOf(PostSaleLineRequest line) {
        List<zelisline.ub.sales.api.dto.PostSaleLineHelper> asked = new ArrayList<>();
        if (line.helpers() != null) {
            asked.addAll(line.helpers());
        }
        if (line.assistantStaffProfileId() != null && !line.assistantStaffProfileId().isBlank()) {
            asked.add(new zelisline.ub.sales.api.dto.PostSaleLineHelper(
                    line.assistantStaffProfileId(),
                    line.assistantSharePercent() == null ? new BigDecimal("50") : line.assistantSharePercent()));
        } else if (line.assistantSharePercent() != null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "a share needs someone to give it to");
        }
        if (asked.size() > zelisline.ub.serviceops.domain.ServiceHelpers.MAX_HELPERS) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "at most "
                    + (zelisline.ub.serviceops.domain.ServiceHelpers.MAX_HELPERS + 1) + " people can share one service");
        }
        BigDecimal equal = new BigDecimal("100").divide(BigDecimal.valueOf(asked.size() + 1L), 2, RoundingMode.DOWN);
        List<zelisline.ub.serviceops.domain.ServiceHelpers.Helper> out = new ArrayList<>();
        BigDecimal total = BigDecimal.ZERO;
        for (zelisline.ub.sales.api.dto.PostSaleLineHelper helper : asked) {
            if (helper.staffProfileId() == null || helper.staffProfileId().isBlank()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "choose who shared the service");
            }
            BigDecimal share = (helper.sharePercent() == null ? equal : helper.sharePercent())
                    .setScale(2, RoundingMode.HALF_UP);
            if (share.compareTo(BigDecimal.ONE) < 0) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "each share must be at least 1 percent");
            }
            total = total.add(share);
            out.add(new zelisline.ub.serviceops.domain.ServiceHelpers.Helper(
                    helper.staffProfileId().trim(), share, helper.amount()));
        }
        if (total.compareTo(new BigDecimal("99")) > 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "the shares must leave at least 1 percent for the person who led the service");
        }
        return out;
    }

    private void validateAirtimeSaleLine(int i, PostSaleLineRequest line) {
        if (line.airtimePhone() == null || line.airtimePhone().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Line " + (i + 1) + ": airtime needs a Kenyan mobile number");
        }
        if (zelisline.ub.payments.application.StkPhoneNormalizer.normalize(line.airtimePhone()) == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Line " + (i + 1) + ": enter a valid Kenyan mobile number");
        }
        if (line.quantity() == null || line.quantity().compareTo(BigDecimal.ZERO) <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Line " + (i + 1) + ": quantity must be positive");
        }
        BigDecimal stripped = line.quantity().stripTrailingZeros();
        if (stripped.scale() > 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Line " + (i + 1) + ": airtime quantity must be a whole number");
        }
        if (line.unitPrice() == null || line.unitPrice().compareTo(BigDecimal.ZERO) <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Line " + (i + 1) + ": airtime amount must be positive");
        }
        BigDecimal priceScale = line.unitPrice().stripTrailingZeros();
        if (priceScale.scale() > 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Line " + (i + 1) + ": airtime amount must be a whole number");
        }
    }

    private boolean hasPriceOverridePermission(String businessId, String roleId) {
        if (roleId != null && requestPermissionService.hasPermission(roleId, PRICE_OVERRIDE_PERMISSION)) {
            return true;
        }
        return businessId != null
                && featureFlagService.isEnabled(businessId, FeatureFlagService.FLAG_POS_CASHIER_PRICE_EDIT);
    }

    private ResolvedPayments normalizeAndResolvePayments(
            List<PostSalePaymentRequest> payments,
            BigDecimal grandTotal
    ) {
        List<NormalizedPayment> out = new ArrayList<>();
        BigDecimal sum = BigDecimal.ZERO;
        BigDecimal gp = grandTotal.setScale(MONEY_SCALE, RoundingMode.HALF_UP);
        for (PostSalePaymentRequest p : payments) {
            String m = normalizePaymentMethod(p.method());
            BigDecimal amt = p.amount().setScale(MONEY_SCALE, RoundingMode.HALF_UP);
            String ref = blankToNull(p.reference());
            if (SalesConstants.PAYMENT_METHOD_MPESA_MANUAL.equals(m) && ref == null) {
                // Reference is optional for mpesa_manual — STK Push auto-sets it
            }
            forbidReferenceOnNonReferenceTender(m, ref);
            sum = sum.add(amt);
            out.add(new NormalizedPayment(m, amt, ref));
        }
        sum = sum.setScale(MONEY_SCALE, RoundingMode.HALF_UP);
        if (sum.compareTo(gp) < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Payments must cover line totals");
        }
        BigDecimal overpay = sum.subtract(gp).setScale(MONEY_SCALE, RoundingMode.HALF_UP);
        return new ResolvedPayments(out, overpay);
    }

    private static void forbidReferenceOnNonReferenceTender(String method, String ref) {
        if (ref == null) {
            return;
        }
        if (SalesConstants.PAYMENT_METHOD_CUSTOMER_CREDIT.equals(method)
                || SalesConstants.PAYMENT_METHOD_CUSTOMER_WALLET.equals(method)
                || SalesConstants.PAYMENT_METHOD_LOYALTY_REDEEM.equals(method)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "This tender does not use a payment reference");
        }
    }

    private static BigDecimal sumPaymentMethod(List<NormalizedPayment> paymentsNorm, String method) {
        BigDecimal s = BigDecimal.ZERO;
        for (NormalizedPayment p : paymentsNorm) {
            if (method.equals(p.method())) {
                s = s.add(p.amount());
            }
        }
        return s.setScale(MONEY_SCALE, RoundingMode.HALF_UP);
    }

    private static BigDecimal sumCashTender(List<NormalizedPayment> paymentsNorm) {
        BigDecimal s = BigDecimal.ZERO;
        for (NormalizedPayment p : paymentsNorm) {
            if (SalesConstants.PAYMENT_METHOD_CASH.equals(p.method())) {
                s = s.add(p.amount());
            }
        }
        return s.setScale(MONEY_SCALE, RoundingMode.HALF_UP);
    }

    private record NormalizedPayment(String method, BigDecimal amount, String reference) {
    }

    private static String normalizePaymentMethod(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Payment method required");
        }
        String m = raw.trim().toLowerCase(Locale.ROOT);
        if (!SalesConstants.PAYMENT_METHOD_CASH.equals(m)
                && !SalesConstants.PAYMENT_METHOD_MPESA_MANUAL.equals(m)
                && !SalesConstants.PAYMENT_METHOD_CARD.equals(m)
                && !SalesConstants.PAYMENT_METHOD_CUSTOMER_CREDIT.equals(m)
                && !SalesConstants.PAYMENT_METHOD_CUSTOMER_WALLET.equals(m)
                && !SalesConstants.PAYMENT_METHOD_LOYALTY_REDEEM.equals(m)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unsupported payment method");
        }
        return m;
    }

    private static String normalizeIdempotencyKey(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Idempotency-Key header required");
        }
        return raw.trim();
    }

    private void requireBranch(String businessId, String branchId) {
        branchRepository.findByIdAndBusinessIdAndDeletedAtIsNull(branchId, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Branch not found"));
    }

    private static String blankToNull(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return raw.trim();
    }

    private CreditSaleReminderEvent buildCreditSaleReminderEvent(
            String businessId,
            String saleId,
            String customerId,
            BigDecimal creditTenderTotal,
            List<SaleItem> saleItems
    ) {
        List<CreditSaleReminderLineItem> items = buildReminderLineItems(businessId, saleItems);
        BigDecimal balanceOwed = creditAccountRepository
                .findByCustomerIdAndBusinessId(customerId, businessId)
                .map(acc -> acc.getBalanceOwed())
                .orElse(BigDecimal.ZERO);
        return new CreditSaleReminderEvent(
                businessId,
                saleId,
                customerId,
                creditTenderTotal,
                countCreditSaleItems(saleItems),
                items,
                balanceOwed);
    }

    private WalletCreditNotificationEvent buildWalletCreditNotificationEvent(
            String businessId,
            String saleId,
            String customerId,
            WalletLedgerService.OverpayAllocation allocation,
            List<SaleItem> saleItems
    ) {
        List<CreditSaleReminderLineItem> items = buildReminderLineItems(businessId, saleItems);
        CreditAccount acc = creditAccountRepository
                .findByCustomerIdAndBusinessId(customerId, businessId)
                .orElse(null);
        BigDecimal walletBalance = acc != null && acc.getWalletBalance() != null
                ? acc.getWalletBalance()
                : BigDecimal.ZERO;
        BigDecimal balanceOwed = acc != null && acc.getBalanceOwed() != null
                ? acc.getBalanceOwed()
                : BigDecimal.ZERO;
        return new WalletCreditNotificationEvent(
                businessId,
                saleId,
                customerId,
                allocation.towardWallet(),
                allocation.towardAr(),
                countCreditSaleItems(saleItems),
                items,
                walletBalance,
                balanceOwed);
    }

    /** What a credit reminder calls a medicine line, so the message does not say what was bought. */
    static final String REMINDER_MEDICINE_NAME = "Pharmacy item";

    private List<CreditSaleReminderLineItem> buildReminderLineItems(String businessId, List<SaleItem> saleItems) {
        if (saleItems == null || saleItems.isEmpty()) {
            return List.of();
        }
        List<String> itemIds = saleItems.stream()
                .map(SaleItem::getItemId)
                .filter(id -> id != null && !id.isBlank())
                .distinct()
                .toList();
        final java.util.Set<String> medicineIds = new java.util.HashSet<>();
        final Map<String, String> itemNames;
        if (itemIds.isEmpty()) {
            itemNames = Map.of();
        } else {
            List<Item> catalogItems = itemRepository
                    .findByIdInAndBusinessIdAndDeletedAtIsNull(itemIds, businessId);
            // A message to a customer never names a medicine (ADR 0033, ADR 0034 Phase 0).
            medicineIds.addAll(medicineRegistry.medicineItemIds(businessId, catalogItems));
            java.util.LinkedHashSet<String> parentIds = new java.util.LinkedHashSet<>();
            for (Item item : catalogItems) {
                if (item.getVariantOfItemId() != null && !item.getVariantOfItemId().isBlank()) {
                    parentIds.add(item.getVariantOfItemId());
                }
            }
            Map<String, String> parentNames = parentIds.isEmpty()
                    ? Map.of()
                    : itemRepository.findByIdInAndBusinessIdAndDeletedAtIsNull(parentIds, businessId)
                    .stream()
                    .collect(java.util.stream.Collectors.toMap(
                            Item::getId,
                            item -> item.getName() != null ? item.getName() : "",
                            (a, b) -> a));
            itemNames = catalogItems.stream()
                    .collect(java.util.stream.Collectors.toMap(
                            Item::getId,
                            item -> {
                                String parent = item.getVariantOfItemId() != null
                                        ? parentNames.get(item.getVariantOfItemId())
                                        : null;
                                String composed = ProductDisplayName.forVariant(item, parent);
                                if (composed != null && !composed.isBlank()) {
                                    return composed;
                                }
                                return item.getName() != null ? item.getName() : "Item";
                            },
                            (a, b) -> a));
        }
        return saleItems.stream()
                .collect(java.util.stream.Collectors.groupingBy(
                        SaleItem::getLineIndex,
                        java.util.LinkedHashMap::new,
                        java.util.stream.Collectors.toList()))
                .values()
                .stream()
                .map(group -> {
                    SaleItem first = group.get(0);
                    BigDecimal qty = BigDecimal.ZERO;
                    BigDecimal total = BigDecimal.ZERO;
                    for (SaleItem line : group) {
                        if (line.getQuantity() != null) {
                            qty = qty.add(line.getQuantity());
                        }
                        if (line.getLineTotal() != null) {
                            total = total.add(line.getLineTotal());
                        }
                    }
                    String name = first.isAirtime()
                            ? (first.getLineLabel() != null && !first.getLineLabel().isBlank()
                                    ? first.getLineLabel()
                                    : "Airtime")
                            : first.getItemId() != null && medicineIds.contains(first.getItemId())
                                    ? REMINDER_MEDICINE_NAME
                                    : lineName(first, itemNames);
                    return new CreditSaleReminderLineItem(name, qty, total);
                })
                .toList();
    }

    /**
     * A line with no item (a service) is named from its own snapshot. Never look a null item id
     * up in {@code itemNames}: it is an immutable empty map when the sale has no products.
     */
    private static String lineName(SaleItem line, Map<String, String> itemNames) {
        if (line.getItemId() == null || line.getItemId().isBlank()) {
            String snapshot = line.getDisplayName() != null && !line.getDisplayName().isBlank()
                    ? line.getDisplayName()
                    : line.getLineLabel();
            return snapshot == null || snapshot.isBlank() ? "Item" : snapshot.trim();
        }
        return itemNames.getOrDefault(line.getItemId(), "Item");
    }

    private static int countCreditSaleItems(List<SaleItem> items) {
        int total = 0;
        for (SaleItem line : items) {
            BigDecimal q = line.getQuantity();
            if (q != null && q.signum() > 0) {
                total += q.setScale(0, RoundingMode.HALF_UP).intValue();
            }
        }
        if (total > 0) {
            return total;
        }
        return Math.max(1, items.size());
    }
}
