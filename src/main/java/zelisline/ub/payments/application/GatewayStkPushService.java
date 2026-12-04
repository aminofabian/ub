package zelisline.ub.payments.application;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.web.server.ResponseStatusException;

import com.fasterxml.jackson.databind.ObjectMapper;

import lombok.RequiredArgsConstructor;
import zelisline.ub.audit.AuditEventTypes;
import zelisline.ub.audit.application.AuditEventBuilder;
import zelisline.ub.audit.application.AuditEventPublisher;
import zelisline.ub.audit.domain.AuditEventActorType;
import zelisline.ub.audit.domain.AuditEventCategory;
import zelisline.ub.audit.domain.AuditEventSeverity;
import zelisline.ub.credits.MpesaStkStatuses;
import zelisline.ub.credits.application.BusinessCreditSettingsService;
import zelisline.ub.credits.application.CreditSaleDebtService;
import zelisline.ub.credits.application.CreditsJournalService;
import zelisline.ub.credits.application.CustomerPhoneOnPaymentService;
import zelisline.ub.credits.application.MpesaPayerIdentityService;
import zelisline.ub.credits.application.WalletLedgerService;
import zelisline.ub.credits.domain.CreditAccount;
import zelisline.ub.credits.domain.MpesaStkIntent;
import zelisline.ub.credits.repository.CreditAccountRepository;
import zelisline.ub.credits.repository.MpesaStkIntentRepository;
import zelisline.ub.grocery.GroceryConstants;
import zelisline.ub.grocery.application.GroceryInvoiceService;
import zelisline.ub.grocery.domain.GroceryInvoice;
import zelisline.ub.grocery.repository.GroceryInvoiceRepository;
import zelisline.ub.notifications.application.NotificationOutboxService;
import zelisline.ub.payments.domain.GatewayStkPush;
import zelisline.ub.payments.domain.GatewayStkPushStatuses;
import zelisline.ub.payments.domain.GatewayStatus;
import zelisline.ub.payments.domain.GatewayType;
import zelisline.ub.payments.domain.PaymentGatewayConfig;
import zelisline.ub.payments.domain.PaymentWebhookEvent;
import zelisline.ub.payments.domain.PlatformDarajaSettings;
import zelisline.ub.payments.domain.PlatformKioskPaySettings;
import zelisline.ub.payments.domain.StkPushContextType;
import zelisline.ub.payments.domain.spi.StkStatusResponse;
import zelisline.ub.payments.domain.spi.WebhookResult;
import zelisline.ub.payments.infrastructure.CredentialEncryptionService;
import zelisline.ub.payments.infrastructure.DarajaPaymentGateway;
import zelisline.ub.payments.infrastructure.KopokopoPaymentGateway;
import zelisline.ub.payments.repository.GatewayStkPushRepository;
import zelisline.ub.payments.repository.PaymentGatewayConfigRepository;
import zelisline.ub.payments.repository.PaymentWebhookEventRepository;
import zelisline.ub.messaging.application.CreditTabPaymentConfirmationEvent;
import zelisline.ub.platform.realtime.RealtimeBridge;
import zelisline.ub.storefront.WebOrderCodes;
import zelisline.ub.storefront.WebOrderStatuses;
import zelisline.ub.storefront.application.WebOrderFulfillmentService;
import zelisline.ub.storefront.domain.WebOrder;
import zelisline.ub.storefront.repository.WebOrderRepository;

import org.springframework.data.domain.PageRequest;

@Service
@RequiredArgsConstructor
public class GatewayStkPushService {

    private static final Logger log = LoggerFactory.getLogger(GatewayStkPushService.class);

    private static final int RECONCILE_LOOKBACK_HOURS = 48;

    public static final String TILL_AWAIT_CHECKOUT_PREFIX = "till-await-";
    public static final String STOREFRONT_TILL_AWAIT_PREFIX = "sf-till-await-";

    /**
     * Failure reason for an await superseded by a newer one on the same till. Clients treat
     * it as "listen again", not as a payment failure — keep the wording in sync with
     * {@code isTillAwaitReplaced} in the web client.
     */
    public static final String TILL_AWAIT_REPLACED_REASON = "Replaced by a new till payment wait";

    /**
     * Safaricom answered the prompt with ResultDesc "Wrong credentials" (ResultCode 4999):
     * the STK password does not match the Go Live shortcode. No PIN prompt is sent.
     */
    public static final String WRONG_CREDENTIALS_REASON =
            "Safaricom rejected the Lipa Na M-Pesa passkey (Wrong credentials) — no prompt was sent. "
                    + "Super Admin must re-enter the passkey for the Go Live shortcode.";

    private static final String TIMED_OUT_REASON = "M-Pesa prompt timed out — you can send a new prompt";

    /** After this age, a still-pending local STK row is marked failed so cashier can retry. */
    @Value("${app.payments.stk.stale-pending-seconds:30}")
    private int stalePendingSeconds;

    private final GatewayStkPushRepository pushRepository;
    private final PaymentWebhookEventRepository webhookEventRepository;
    private final PaymentGatewayConfigRepository configRepository;
    private final WebOrderRepository webOrderRepository;
    private final GroceryInvoiceRepository groceryInvoiceRepository;
    private final MpesaStkIntentRepository mpesaStkIntentRepository;
    private final CreditAccountRepository creditAccountRepository;
    private final WalletLedgerService walletLedgerService;
    private final CreditSaleDebtService creditSaleDebtService;
    private final CreditsJournalService creditsJournalService;
    private final CustomerPhoneOnPaymentService customerPhoneOnPaymentService;
    private final MpesaPayerIdentityService mpesaPayerIdentityService;
    private final CredentialEncryptionService encryptionService;
    private final KopokopoPaymentGateway kopokopoGateway;
    private final DarajaPaymentGateway darajaGateway;
    private final ObjectMapper objectMapper;
    private final NotificationOutboxService notificationOutboxService;
    private final WebOrderFulfillmentService webOrderFulfillmentService;
    private final org.springframework.context.ApplicationEventPublisher eventPublisher;
    private final BusinessCreditSettingsService businessCreditSettingsService;
    private final ObjectProvider<GroceryInvoiceService> groceryInvoiceService;
    private final ObjectProvider<zelisline.ub.tenancy.application.DomainPurchaseService> domainPurchaseService;
    private final ObjectProvider<zelisline.ub.platform.application.PlatformDomainSettingsService> platformDomainSettingsService;
    private final ObjectProvider<PlatformKioskPaySettingsService> platformKioskPaySettingsService;
    private final ObjectProvider<PlatformDarajaSettingsService> platformDarajaSettingsService;
    private final ObjectProvider<KioskPayWalletService> kioskPayWalletService;
    private final ObjectProvider<PlatformCustodySettlementService> custodySettlementService;
    private final ObjectProvider<zelisline.ub.airtime.application.AirtimeSaleService> airtimeSaleService;
    private final InboundTillPaymentService inboundTillPaymentService;
    private final ObjectProvider<zelisline.ub.messaging.application.SmsCreditPurchaseService> smsCreditPurchaseService;
    private final ObjectProvider<zelisline.ub.billing.application.SubscriptionRenewalService> subscriptionRenewalService;
    private final ObjectProvider<zelisline.ub.desktop.license.purchase.DesktopLicensePurchaseService> desktopLicensePurchaseService;
    private final ObjectProvider<zelisline.ub.domainoffer.application.DomainOfferService> domainOfferService;
    private final ObjectProvider<zelisline.ub.finance.application.ProfitPocketService> profitPocketService;
    private final ObjectProvider<zelisline.ub.restaurant.application.DineInService> dineInService;
    /** Own proxy, so gateway polling can open a transaction only to write the result. */
    private final ObjectProvider<GatewayStkPushService> self;
    private final AuditEventPublisher auditEventPublisher;
    private final AuditEventBuilder auditEventBuilder;

    @Transactional
    public GatewayStkPush registerPush(
            String businessId,
            GatewayType gatewayType,
            String configId,
            String gatewayCheckoutId,
            String merchantReference,
            StkPushContextType contextType,
            String contextId,
            BigDecimal amount,
            String phoneNumber
    ) {
        if (gatewayCheckoutId == null || gatewayCheckoutId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Missing gateway checkout id");
        }
        Optional<GatewayStkPush> existing = pushRepository.findByGatewayTypeAndGatewayCheckoutId(
                gatewayType, gatewayCheckoutId.trim());
        if (existing.isPresent()) {
            return existing.get();
        }

        GatewayStkPush row = new GatewayStkPush();
        row.setBusinessId(businessId);
        row.setGatewayType(gatewayType);
        row.setConfigId(configId);
        row.setGatewayCheckoutId(gatewayCheckoutId.trim());
        row.setMerchantReference(merchantReference != null ? merchantReference.trim() : gatewayCheckoutId.trim());
        row.setContextType(contextType);
        row.setContextId(contextId);
        row.setAmount(amount);
        String normalizedPhone = StkPhoneNormalizer.normalize(phoneNumber);
        row.setPhoneNumber(normalizedPhone != null ? normalizedPhone : (phoneNumber != null ? phoneNumber.trim() : ""));
        row.setStatus(GatewayStkPushStatuses.PENDING);
        try {
            return pushRepository.save(row);
        } catch (DataIntegrityViolationException e) {
            return pushRepository.findByGatewayTypeAndGatewayCheckoutId(gatewayType, gatewayCheckoutId.trim())
                    .orElseThrow(() -> e);
        }
    }

    /**
     * Open a POS "waiting for buygoods till payment" slot (no STK prompt).
     * Returns empty when KopoKopo is not ACTIVE — callers must not treat that as fatal
     * (STK push remains available once the gateway is activated).
     */
    @Transactional
    public Optional<GatewayStkPush> registerTillAwait(
            String businessId,
            BigDecimal amount,
            String phoneNumber,
            String merchantReference,
            String awaitOwnerId
    ) {
        return registerTillAwait(businessId, amount, phoneNumber, merchantReference, awaitOwnerId, null, null);
    }

    /**
     * As above, with an optional {@code slot}: the cart tab on that till the await belongs to
     * (ADR 0059). With a slot, a till keeps one open await per tab, so a tab left in the
     * background still settles when its customer pays; without one, a till keeps a single
     * await as before.
     *
     * <p>{@code liveSlots} names the tabs still open on that till. When given, this till's
     * per-tab awaits for any other tab are closed: a tab that was sold or removed must not
     * go on claiming a payment nobody is watching for.
     */
    @Transactional
    public Optional<GatewayStkPush> registerTillAwait(
            String businessId,
            BigDecimal amount,
            String phoneNumber,
            String merchantReference,
            String awaitOwnerId,
            String slot,
            List<String> liveSlots
    ) {
        if (amount == null || amount.signum() <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "amount must be positive");
        }
        PaymentGatewayConfig cfg = configRepository
                .findByBusinessIdAndGatewayTypeAndStatus(businessId, GatewayType.KOPOKOPO, GatewayStatus.ACTIVE)
                .stream()
                .findFirst()
                .orElse(null);
        if (cfg == null) {
            log.info("Till await skipped — no ACTIVE KopoKopo for business={}", businessId);
            return Optional.empty();
        }

        // Replace only this till's own open await, so amount collisions stay rare without
        // silencing the other tills (a shop with two registers must keep both listening).
        Instant since = Instant.now().minus(Duration.ofMinutes(15));
        List<GatewayStkPush> open = pushRepository
                .findByBusinessIdAndContextTypeAndStatusAndCreatedAtAfterOrderByCreatedAtDesc(
                        businessId,
                        StkPushContextType.POS_PAYMENT,
                        GatewayStkPushStatuses.PENDING,
                        since);
        String till = awaitOwnerId != null && !awaitOwnerId.isBlank() ? awaitOwnerId.trim() : null;
        String owner = tillAwaitOwnerKey(till, slot);
        // `open` is newest first: the first few of this till's other tabs are kept, the rest
        // are closed, so one till can never hold more than MAX_TILL_AWAIT_SLOTS awaits.
        java.util.Set<String> liveOwners = tillAwaitLiveOwnerKeys(till, liveSlots);
        int keptForTill = 1;
        BigDecimal wanted = amount.setScale(0, RoundingMode.HALF_UP);
        boolean sameAmountStillOpen = false;
        for (GatewayStkPush prior : open) {
            if (!isTillAwaitCheckout(prior.getGatewayCheckoutId())) {
                continue;
            }
            String priorOwner = prior.getAwaitOwnerId();
            boolean replaced = tillAwaitReplaces(priorOwner, till, owner)
                    || tillAwaitOrphaned(priorOwner, till, liveOwners);
            if (!replaced && isTillAwaitOfTill(priorOwner, till)) {
                keptForTill++;
                replaced = keptForTill > MAX_TILL_AWAIT_SLOTS;
            }
            if (replaced) {
                markFailed(prior, TILL_AWAIT_REPLACED_REASON);
            } else if (amountsClose(prior.getAmount(), wanted)) {
                sameAmountStillOpen = true;
            }
        }

        String checkoutId = TILL_AWAIT_CHECKOUT_PREFIX + java.util.UUID.randomUUID();
        String ref = merchantReference != null && !merchantReference.isBlank()
                ? merchantReference.trim()
                : checkoutId;
        GatewayStkPush push = registerPush(
                businessId,
                GatewayType.KOPOKOPO,
                cfg.getId(),
                checkoutId,
                ref,
                StkPushContextType.POS_PAYMENT,
                null,
                amount.setScale(0, RoundingMode.HALF_UP),
                phoneNumber != null ? phoneNumber : "");
        if (owner != null) {
            push.setAwaitOwnerId(owner);
            pushRepository.save(push);
        }
        // A payment that arrived unmatched is only taken by this await when no other open
        // await is waiting for the same amount. With two tabs (or tills) at the same total
        // the webhook refused to choose; whichever registers next must not choose either,
        // so the payment stays for a claim.
        if (sameAmountStillOpen) {
            log.info("Till await: another open await has the same amount — not late-binding push={}",
                    push.getId());
        } else {
            settleFromPendingInboundIfPresent(push);
        }
        return Optional.of(push);
    }

    /**
     * Replacement is per till so registers stay independent. An unowned await (older row,
     * or a client that sends no till id) is still replaced by anyone, preserving the
     * previous single-till behaviour.
     */
    /** Most open awaits one till may hold at once (one per cart tab). */
    static final int MAX_TILL_AWAIT_SLOTS = 8;

    private static final char TILL_AWAIT_SLOT_SEPARATOR = '#';
    private static final int AWAIT_OWNER_MAX_LENGTH = 64;

    /**
     * The value stored in {@code await_owner_id} for a cashier till-await: the till id, or
     * {@code <till>#<digest of slot>} when the await belongs to one cart tab. The slot is
     * digested so any client string fits the 64-character column; when even that does not
     * fit (an unusually long till id) the await is per till, as if no slot was sent.
     */
    static String tillAwaitOwnerKey(String till, String slot) {
        if (till == null || till.isBlank()) {
            return null;
        }
        String t = till.trim();
        if (slot == null || slot.isBlank()) {
            return t;
        }
        String key = t + TILL_AWAIT_SLOT_SEPARATOR + slotDigest(slot.trim());
        return key.length() <= AWAIT_OWNER_MAX_LENGTH ? key : t;
    }

    private static String slotDigest(String slot) {
        try {
            byte[] hash = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(slot.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            // 16 bytes = 22 characters: a till id (36) + '#' + 22 stays under 64.
            return java.util.Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(java.util.Arrays.copyOf(hash, 16));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** True when {@code priorOwner} is an await of this till: its single one, or any tab's. */
    static boolean isTillAwaitOfTill(String priorOwner, String till) {
        if (priorOwner == null || till == null) {
            return false;
        }
        return priorOwner.equals(till) || priorOwner.startsWith(till + TILL_AWAIT_SLOT_SEPARATOR);
    }

    /**
     * Whether a new await registered as {@code owner} by {@code till} closes an open one.
     * <ul>
     *   <li>An unowned prior (older row, or a client that sends no till id), or a new await
     *       with no till id, replaces as before: anyone's.</li>
     *   <li>A per-till await ({@code owner == till}) replaces everything of that till,
     *       including its per-tab awaits, so switching the tab setting off cleans up.</li>
     *   <li>A per-tab await replaces the same tab's prior await and the till's single
     *       per-till one, and leaves the other tabs listening.</li>
     * </ul>
     * Other tills are never touched.
     */
    static boolean tillAwaitReplaces(String priorOwner, String till, String owner) {
        if (priorOwner == null || priorOwner.isBlank() || till == null || owner == null) {
            return true;
        }
        if (owner.equals(till)) {
            return isTillAwaitOfTill(priorOwner, till);
        }
        return priorOwner.equals(owner) || priorOwner.equals(till);
    }

    /** Owner keys of the tabs a till says are still open; null when it did not say. */
    static java.util.Set<String> tillAwaitLiveOwnerKeys(String till, List<String> liveSlots) {
        if (till == null || liveSlots == null) {
            return null;
        }
        java.util.Set<String> keys = new java.util.HashSet<>();
        for (String liveSlot : liveSlots) {
            if (liveSlot != null && !liveSlot.isBlank()) {
                keys.add(tillAwaitOwnerKey(till, liveSlot));
            }
        }
        return keys;
    }

    /** A per-tab await of this till whose tab is no longer among the till's open ones. */
    static boolean tillAwaitOrphaned(String priorOwner, String till, java.util.Set<String> liveOwners) {
        if (liveOwners == null || priorOwner == null || till == null) {
            return false;
        }
        return priorOwner.startsWith(till + TILL_AWAIT_SLOT_SEPARATOR) && !liveOwners.contains(priorOwner);
    }

    private static boolean isSameAwaitOwner(GatewayStkPush prior, String owner) {
        String priorOwner = prior.getAwaitOwnerId();
        if (priorOwner == null || priorOwner.isBlank() || owner == null) {
            return true;
        }
        return priorOwner.equals(owner);
    }

    /**
     * Open a storefront Buy Goods await (cart preview / checkout). Soft-empty without ACTIVE KopoKopo.
     */
    @Transactional
    public Optional<GatewayStkPush> registerStorefrontTillAwait(
            String businessId,
            BigDecimal amount,
            String phoneNumber,
            String merchantReference,
            String awaitOwnerId
    ) {
        if (amount == null || amount.signum() <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "amount must be positive");
        }
        PaymentGatewayConfig cfg = configRepository
                .findByBusinessIdAndGatewayTypeAndStatus(businessId, GatewayType.KOPOKOPO, GatewayStatus.ACTIVE)
                .stream()
                .findFirst()
                .orElse(null);
        if (cfg == null) {
            log.info("Storefront till await skipped — no ACTIVE KopoKopo for business={}", businessId);
            return Optional.empty();
        }

        Instant since = Instant.now().minus(Duration.ofMinutes(15));
        List<GatewayStkPush> open = pushRepository
                .findByBusinessIdAndContextTypeAndStatusAndCreatedAtAfterOrderByCreatedAtDesc(
                        businessId,
                        StkPushContextType.STOREFRONT_CART,
                        GatewayStkPushStatuses.PENDING,
                        since);
        String owner = awaitOwnerId != null && !awaitOwnerId.isBlank() ? awaitOwnerId.trim() : null;
        for (GatewayStkPush prior : open) {
            if (isStorefrontTillAwaitCheckout(prior.getGatewayCheckoutId())
                    && isSameAwaitOwner(prior, owner)) {
                markFailed(prior, TILL_AWAIT_REPLACED_REASON);
            }
        }

        String checkoutId = STOREFRONT_TILL_AWAIT_PREFIX + java.util.UUID.randomUUID();
        String ref = merchantReference != null && !merchantReference.isBlank()
                ? merchantReference.trim()
                : checkoutId;
        GatewayStkPush push = registerPush(
                businessId,
                GatewayType.KOPOKOPO,
                cfg.getId(),
                checkoutId,
                ref,
                StkPushContextType.STOREFRONT_CART,
                null,
                amount.setScale(2, RoundingMode.HALF_UP),
                phoneNumber != null ? phoneNumber : "");
        settleFromPendingInboundIfPresent(push);
        return Optional.of(push);
    }

    public static boolean isTillAwaitCheckout(String gatewayCheckoutId) {
        return gatewayCheckoutId != null && gatewayCheckoutId.startsWith(TILL_AWAIT_CHECKOUT_PREFIX);
    }

    public static boolean isStorefrontTillAwaitCheckout(String gatewayCheckoutId) {
        return gatewayCheckoutId != null && gatewayCheckoutId.startsWith(STOREFRONT_TILL_AWAIT_PREFIX);
    }

    @Transactional
    public boolean processKopokopoWebhook(
            String businessId,
            String configId,
            WebhookResult parsed
    ) {
        if (parsed == null) {
            return false;
        }
        String eventId = parsed.webhookEventId() != null && !parsed.webhookEventId().isBlank()
                ? parsed.webhookEventId()
                : parsed.gatewayTransactionId();
        if (eventId != null && !eventId.isBlank()
                && webhookEventRepository.existsByGatewayTypeAndGatewayEventId(GatewayType.KOPOKOPO, eventId)) {
            log.info("KopoKopo webhook duplicate ignored: eventId={}", eventId);
            return true;
        }

        Optional<GatewayStkPush> push = resolvePush(businessId, parsed);
        if (push.isEmpty()) {
            // Persist successful buygoods for late-bind (till-await race, sale, or exact claim).
            // Do not write payment_webhook_events yet — retries can still match a later await.
            log.warn("KopoKopo webhook: no matching STK push business={} checkout={} ref={} topic={} amount={}",
                    businessId, parsed.gatewayCheckoutId(), parsed.reference(),
                    parsed.topic(), parsed.amount());
            if (parsed.success()
                    && parsed.topic() != null
                    && parsed.topic().equalsIgnoreCase("buygoods_transaction_received")) {
                inboundTillPaymentService.persistUnmatchedBuygoods(businessId, parsed)
                        .ifPresent(inbound -> {
                            String receipt = inbound.getMpesaReceipt() != null
                                    ? inbound.getMpesaReceipt()
                                    : parsed.gatewayTransactionId();
                            inboundTillPaymentService.tryAutoApproveClaimByReceipt(
                                    businessId, receipt, inbound);
                        });
            }
            return true;
        }

        return settleMatchedWebhook(push.get(), businessId, eventId, parsed);
    }

    /**
     * Safaricom Daraja STK / C2B callback. Matches by CheckoutRequestID globally,
     * then by merchant reference when C2B BillRefNumber is present.
     *
     * <p>Both webhook endpoints are unauthenticated ({@code /webhooks/**} is permitAll)
     * and CheckoutRequestIDs / BillRefNumbers are known to callers, so nothing in the
     * payload alone proves money moved. Every settlement is therefore verified
     * server-side: STK successes are re-confirmed with Daraja's STK query, C2B
     * confirmations must carry a TransAmount, and a payload shortcode may never
     * settle a push bound to a different shortcode.
     */
    @Transactional
    public boolean processDarajaWebhook(WebhookResult parsed) {
        if (parsed == null) {
            return false;
        }
        String eventId = parsed.webhookEventId() != null && !parsed.webhookEventId().isBlank()
                ? parsed.webhookEventId()
                : parsed.gatewayTransactionId();
        if (eventId != null && !eventId.isBlank()
                && webhookEventRepository.existsByGatewayTypeAndGatewayEventId(GatewayType.DARAJA, eventId)) {
            log.info("Daraja webhook duplicate ignored: eventId={}", eventId);
            return true;
        }

        boolean c2bConfirmation = "c2b_confirmation".equalsIgnoreCase(parsed.topic());
        if (c2bConfirmation && parsed.success() && parsed.amount() == null) {
            // A confirmation without TransAmount can never be amount-checked — refuse to
            // settle (or record) anything derived from it.
            log.warn("Daraja C2B confirmation without TransAmount refused: ref={} receipt={}",
                    parsed.reference(), parsed.gatewayTransactionId());
            return true;
        }

        Optional<GatewayStkPush> push = Optional.empty();
        if (parsed.gatewayCheckoutId() != null && !parsed.gatewayCheckoutId().isBlank()) {
            push = pushRepository.findByGatewayTypeAndGatewayCheckoutId(
                    GatewayType.DARAJA, parsed.gatewayCheckoutId().trim());
        }
        if (push.isEmpty() && parsed.reference() != null && !parsed.reference().isBlank()) {
            String ref = parsed.reference().trim();
            push = pushRepository.findFirstByMerchantReferenceAndStatusAndGatewayType(
                    ref, GatewayStkPushStatuses.PENDING, GatewayType.DARAJA);
            if (push.isEmpty()) {
                // Truncated AccountReference may be a prefix of merchant reference.
                // Safe to keep only because settlement below still requires an exact
                // amount match and a shortcode match.
                push = pushRepository.findFirstByMerchantReferenceStartingWithAndStatusAndGatewayType(
                        ref, GatewayStkPushStatuses.PENDING, GatewayType.DARAJA);
            }
        }
        if (push.isEmpty()) {
            if (parsed.success()
                    && parsed.reference() != null
                    && !parsed.reference().isBlank()
                    && "c2b_confirmation".equalsIgnoreCase(parsed.topic())) {
                Optional<GatewayStkPush> synthetic = trySettleDarajaC2bByBillRef(parsed, eventId);
                if (synthetic.isPresent()) {
                    String mismatch = darajaShortcodeMismatch(synthetic.get(), parsed);
                    if (mismatch != null) {
                        log.warn("Daraja C2B shortcode mismatch — refusing synthetic settle push={}: {}",
                                synthetic.get().getId(), mismatch);
                        return true;
                    }
                    return settleMatchedWebhook(synthetic.get(), synthetic.get().getBusinessId(), eventId, parsed);
                }
                String businessId = resolveBusinessIdForUnmatchedDarajaC2b(parsed);
                if (businessId != null) {
                    inboundTillPaymentService.persistUnmatchedDarajaC2b(businessId, parsed);
                } else {
                    log.warn(
                            "Daraja C2B unmatched (no STK / order / invoice): ref={} amount={} receipt={} shortcode={}",
                            parsed.reference(),
                            parsed.amount(),
                            parsed.gatewayTransactionId(),
                            extractBusinessShortCode(parsed));
                }
            } else {
                log.warn("Daraja webhook: no matching STK push checkout={} ref={} success={}",
                        parsed.gatewayCheckoutId(), parsed.reference(), parsed.success());
            }
            return true;
        }
        noteWrongCredentials(push.get(), parsed);
        if (!safeToSettleDarajaPush(push.get(), parsed)) {
            return true;
        }
        return settleMatchedWebhook(push.get(), push.get().getBusinessId(), eventId, parsed);
    }

    /**
     * Server-side verification before a Daraja webhook settles a push. STK callbacks
     * are re-confirmed with Daraja's STK query (CheckoutRequestIDs are handed to
     * unauthenticated callers, so a success callback alone proves nothing); C2B
     * confirmations must not cross shortcodes. Returns false when the push must not
     * settle now — it is left pending for the poller, or marked failed.
     */
    /** Keeps the push pending; the reason replaces the generic timeout text later. */
    private void noteWrongCredentials(GatewayStkPush push, WebhookResult parsed) {
        if (parsed.success() || parsed.terminalFailure()
                || !GatewayStkPushStatuses.PENDING.equals(push.getStatus())
                || !DarajaPaymentGateway.looksLikeWrongCredentials(parsed.failureMessage())) {
            return;
        }
        push.setFailureReason(WRONG_CREDENTIALS_REASON);
        pushRepository.save(push);
    }

    private boolean safeToSettleDarajaPush(GatewayStkPush push, WebhookResult parsed) {
        String mismatch = darajaShortcodeMismatch(push, parsed);
        if (mismatch != null) {
            log.warn("Daraja webhook shortcode mismatch — refusing settle push={}: {}", push.getId(), mismatch);
            return false;
        }
        boolean stkCallback = "stk_callback".equalsIgnoreCase(parsed.topic());
        if (stkCallback && parsed.success()) {
            return verifyDarajaStkSuccess(push);
        }
        if (stkCallback && parsed.terminalFailure()) {
            // An unauthenticated failure callback must not kill a pending push on its own.
            return verifyDarajaStkFailure(push);
        }
        return true;
    }

    /** Payload shortcode must match the shortcode the push was initiated with. */
    private String darajaShortcodeMismatch(GatewayStkPush push, WebhookResult parsed) {
        String payloadShortcode = extractBusinessShortCode(parsed);
        if (payloadShortcode == null || payloadShortcode.isBlank()) {
            return null; // STK callbacks carry no shortcode — nothing to compare
        }
        Map<String, String> creds = resolveCredentialsForPush(push);
        String expected = creds == null
                ? null
                : firstNonBlank(creds.get("shortcode"), creds.get("tillNumber"), creds.get("businessShortCode"));
        if (expected == null || expected.isBlank()) {
            return null; // cannot determine the expected shortcode — skip rather than block
        }
        if (!expected.replaceAll("\\D", "").equals(payloadShortcode.replaceAll("\\D", ""))) {
            return "push config shortcode=" + expected + " payload shortcode=" + payloadShortcode;
        }
        return null;
    }

    /**
     * STK success callbacks are only a hint: confirm with Daraja's query before
     * settling. Inconclusive queries leave the push pending for the poller.
     */
    private boolean verifyDarajaStkSuccess(GatewayStkPush push) {
        Map<String, String> creds = resolveCredentialsForPush(push);
        if (creds == null || creds.isEmpty()) {
            log.warn("Daraja STK success callback cannot be verified (no credentials) — leaving pending push={}",
                    push.getId());
            return false;
        }
        try {
            StkStatusResponse status = darajaGateway.queryStkStatus(push.getGatewayCheckoutId(), creds);
            if (status != null && status.completed()) {
                return true;
            }
            if (status != null && status.failed()) {
                log.warn("Daraja STK query contradicts success callback push={} desc={} — marking failed",
                        push.getId(), status.resultDescription());
                markFailed(push, "Daraja query reports failure: " + status.resultDescription());
                return false;
            }
            log.info("Daraja STK success callback not yet confirmed by query push={} code={} — leaving pending",
                    push.getId(), status != null ? status.resultCode() : "null");
            return false;
        } catch (Exception e) {
            log.warn("Daraja STK verification query failed push={} — leaving pending: {}",
                    push.getId(), e.getMessage());
            return false;
        }
    }

    /** Trust a failure callback only when Daraja's query confirms it. */
    private boolean verifyDarajaStkFailure(GatewayStkPush push) {
        Map<String, String> creds = resolveCredentialsForPush(push);
        if (creds == null || creds.isEmpty()) {
            return false; // cannot verify — leave pending rather than trust an unauthenticated failure
        }
        try {
            StkStatusResponse status = darajaGateway.queryStkStatus(push.getGatewayCheckoutId(), creds);
            if (status != null && status.completed()) {
                return false; // query says paid — let the success path settle it instead
            }
            return status != null && status.failed();
        } catch (Exception e) {
            log.warn("Daraja STK failure verification failed push={}: {}", push.getId(), e.getMessage());
            return false;
        }
    }

    /**
     * Model C / missed-STK path: BillRefNumber → unique pending web order or remote grocery invoice.
     * Registers a synthetic push so settlement reuses {@link #confirmPush}.
     */
    private Optional<GatewayStkPush> trySettleDarajaC2bByBillRef(WebhookResult parsed, String eventId) {
        String billRef = parsed.reference().trim();
        Instant since = Instant.now().minus(Duration.ofHours(48));
        PageRequest page = PageRequest.of(0, 400);

        List<WebOrder> orderHits = webOrderRepository.findRecentPayableOrders(since, page).stream()
                .filter(o -> WebOrderCodes.matches(billRef, o.getId()))
                .filter(o -> parsed.amount() != null && amountsClose(o.getGrandTotal(), parsed.amount()))
                .toList();
        if (orderHits.size() == 1) {
            WebOrder order = orderHits.get(0);
            return Optional.of(registerSyntheticDarajaC2bPush(
                    order.getBusinessId(),
                    eventId,
                    DarajaAccountReferences.forWebOrder(order.getId()),
                    StkPushContextType.WEB_ORDER,
                    order.getId(),
                    order.getGrandTotal(),
                    parsed.phoneNumber()));
        }
        if (orderHits.size() > 1) {
            log.warn("Daraja C2B BillRef={} matched {} web orders — refusing auto-settle", billRef, orderHits.size());
            return Optional.empty();
        }

        List<GroceryInvoice> invoiceHits = groceryInvoiceRepository
                .findRecentPendingRemote(GroceryConstants.STATUS_PENDING_PAYMENT, since, page)
                .stream()
                .filter(gi -> DarajaAccountReferences.groceryBarcodeMatches(billRef, gi.getBarcodeCode()))
                .filter(gi -> parsed.amount() != null && amountsClose(gi.getGrandTotal(), parsed.amount()))
                .toList();
        if (invoiceHits.size() == 1) {
            GroceryInvoice invoice = invoiceHits.get(0);
            return Optional.of(registerSyntheticDarajaC2bPush(
                    invoice.getBusinessId(),
                    eventId,
                    DarajaAccountReferences.forGroceryBarcode(invoice.getBarcodeCode()),
                    StkPushContextType.GROCERY_INVOICE,
                    invoice.getId(),
                    invoice.getGrandTotal(),
                    parsed.phoneNumber() != null ? parsed.phoneNumber() : invoice.getCustomerPhone()));
        }
        if (invoiceHits.size() > 1) {
            log.warn("Daraja C2B BillRef={} matched {} grocery invoices — refusing auto-settle",
                    billRef, invoiceHits.size());
        }
        return Optional.empty();
    }

    private GatewayStkPush registerSyntheticDarajaC2bPush(
            String businessId,
            String eventId,
            String merchantReference,
            StkPushContextType contextType,
            String contextId,
            BigDecimal amount,
            String phone
    ) {
        String checkoutId = "c2b-" + (eventId != null && !eventId.isBlank()
                ? eventId.trim()
                : java.util.UUID.randomUUID());
        String configId = resolveDarajaConfigIdForBusiness(businessId);
        return registerPush(
                businessId,
                GatewayType.DARAJA,
                configId,
                checkoutId,
                merchantReference,
                contextType,
                contextId,
                amount != null ? amount.setScale(2, RoundingMode.HALF_UP) : BigDecimal.ZERO,
                phone != null ? phone : "");
    }

    private String resolveDarajaConfigIdForBusiness(String businessId) {
        return configRepository
                .findByBusinessIdAndGatewayTypeAndStatus(businessId, GatewayType.DARAJA, GatewayStatus.ACTIVE)
                .stream()
                .findFirst()
                .map(PaymentGatewayConfig::getId)
                .orElse(PlatformDarajaSettings.PLATFORM_DARAJA_CONFIG_ID);
    }

    private String resolveBusinessIdForUnmatchedDarajaC2b(WebhookResult parsed) {
        String shortcode = extractBusinessShortCode(parsed);
        if (shortcode == null || shortcode.isBlank()) {
            return null;
        }
        PlatformDarajaSettingsService platformDaraja = platformDarajaSettingsService.getIfAvailable();
        if (platformDaraja != null) {
            try {
                PlatformDarajaSettings settings = platformDaraja.loadSingleton();
                if (settings.getShortcode() != null
                        && settings.getShortcode().replaceAll("\\D", "").equals(shortcode.replaceAll("\\D", ""))) {
                    // Platform Paybill — no single tenant; leave for ops log unless a BillRef hit.
                    return null;
                }
            } catch (Exception ignored) {
                // fall through to tenant scan
            }
        }
        List<PaymentGatewayConfig> darajaConfigs =
                configRepository.findByGatewayTypeAndStatus(GatewayType.DARAJA, GatewayStatus.ACTIVE);
        for (PaymentGatewayConfig cfg : darajaConfigs) {
            try {
                String decrypted = encryptionService.decrypt(cfg.getCredentialsJson());
                @SuppressWarnings("unchecked")
                Map<String, String> creds = objectMapper.readValue(decrypted, Map.class);
                String cfgShort = firstNonBlank(
                        creds.get("shortcode"), creds.get("tillNumber"), creds.get("businessShortCode"));
                if (cfgShort != null
                        && cfgShort.replaceAll("\\D", "").equals(shortcode.replaceAll("\\D", ""))) {
                    return cfg.getBusinessId();
                }
            } catch (Exception e) {
                log.debug("Daraja C2B shortcode resolve skipped config={}: {}", cfg.getId(), e.getMessage());
            }
        }
        return null;
    }

    private String extractBusinessShortCode(WebhookResult parsed) {
        if (parsed == null || parsed.rawPayload() == null || parsed.rawPayload().isBlank()) {
            return null;
        }
        try {
            var root = objectMapper.readTree(parsed.rawPayload());
            String sc = textOrNull(root, "BusinessShortCode");
            if (sc == null) {
                sc = textOrNull(root, "ShortCode");
            }
            return sc != null ? sc.trim() : null;
        } catch (Exception e) {
            return null;
        }
    }

    private static String textOrNull(com.fasterxml.jackson.databind.JsonNode root, String field) {
        if (root == null || !root.has(field) || root.get(field).isNull()) {
            return null;
        }
        String v = root.get(field).asText();
        return v == null || v.isBlank() ? null : v;
    }

    private static String firstNonBlank(String... values) {
        if (values == null) {
            return null;
        }
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v.trim();
            }
        }
        return null;
    }

    /**
     * Webhook authenticated with Palmart platform KopoKopo credentials (domain-order STK).
     * Resolves the push by checkout id globally (business id comes from the push row).
     */
    @Transactional
    public boolean processPlatformKopokopoWebhook(WebhookResult parsed) {
        if (parsed == null) {
            return false;
        }
        String eventId = parsed.webhookEventId() != null && !parsed.webhookEventId().isBlank()
                ? parsed.webhookEventId()
                : parsed.gatewayTransactionId();
        if (eventId != null && !eventId.isBlank()
                && webhookEventRepository.existsByGatewayTypeAndGatewayEventId(GatewayType.KOPOKOPO, eventId)) {
            log.info("KopoKopo platform webhook duplicate ignored: eventId={}", eventId);
            return true;
        }

        Optional<GatewayStkPush> push = Optional.empty();
        if (parsed.gatewayCheckoutId() != null && !parsed.gatewayCheckoutId().isBlank()) {
            push = pushRepository.findByGatewayTypeAndGatewayCheckoutId(
                    GatewayType.KOPOKOPO, parsed.gatewayCheckoutId().trim());
        }
        if (push.isEmpty() && parsed.reference() != null && !parsed.reference().isBlank()) {
            push = pushRepository.findFirstByMerchantReferenceAndStatusAndContextType(
                    parsed.reference().trim(),
                    GatewayStkPushStatuses.PENDING,
                    StkPushContextType.DOMAIN_ORDER);
            if (push.isEmpty()) {
                push = pushRepository.findFirstByMerchantReferenceAndStatusAndContextType(
                        parsed.reference().trim(),
                        GatewayStkPushStatuses.PENDING,
                        StkPushContextType.SMS_CREDIT_PURCHASE);
            }
            if (push.isEmpty()) {
                push = pushRepository.findFirstByMerchantReferenceAndStatusAndContextType(
                        parsed.reference().trim(),
                        GatewayStkPushStatuses.PENDING,
                        StkPushContextType.SUBSCRIPTION_RENEWAL);
            }
            if (push.isEmpty()) {
                push = pushRepository.findFirstByMerchantReferenceAndStatusAndContextType(
                        parsed.reference().trim(),
                        GatewayStkPushStatuses.PENDING,
                        StkPushContextType.DOMAIN_THEME_OFFER);
            }
            if (push.isEmpty()) {
                push = pushRepository.findFirstByMerchantReferenceAndStatusAndContextType(
                        parsed.reference().trim(),
                        GatewayStkPushStatuses.PENDING,
                        StkPushContextType.DESKTOP_LICENSE_PURCHASE);
            }
        }
        if (push.isEmpty()
                || (push.get().getContextType() != StkPushContextType.DOMAIN_ORDER
                && push.get().getContextType() != StkPushContextType.SMS_CREDIT_PURCHASE
                && push.get().getContextType() != StkPushContextType.SUBSCRIPTION_RENEWAL
                && push.get().getContextType() != StkPushContextType.DOMAIN_THEME_OFFER
                && push.get().getContextType() != StkPushContextType.DESKTOP_LICENSE_PURCHASE)) {
            log.warn("KopoKopo platform webhook: no platform STK push checkout={} ref={}",
                    parsed.gatewayCheckoutId(), parsed.reference());
            return true;
        }

        return settleMatchedWebhook(push.get(), push.get().getBusinessId(), eventId, parsed);
    }

    /**
     * Webhook authenticated with platform Kiosk Pay KopoKopo credentials (POS STK + withdraw).
     */
    @Transactional
    public boolean processKioskPayKopokopoWebhook(WebhookResult parsed) {
        if (parsed == null) {
            return false;
        }
        String eventId = parsed.webhookEventId() != null && !parsed.webhookEventId().isBlank()
                ? parsed.webhookEventId()
                : parsed.gatewayTransactionId();
        if (eventId != null && !eventId.isBlank()
                && webhookEventRepository.existsByGatewayTypeAndGatewayEventId(GatewayType.KOPOKOPO, eventId)) {
            log.info("KopoKopo Kiosk Pay webhook duplicate ignored: eventId={}", eventId);
            return true;
        }

        Optional<GatewayStkPush> push = Optional.empty();
        if (parsed.gatewayCheckoutId() != null && !parsed.gatewayCheckoutId().isBlank()) {
            push = pushRepository.findByGatewayTypeAndGatewayCheckoutId(
                    GatewayType.KOPOKOPO, parsed.gatewayCheckoutId().trim());
        }
        if (push.isEmpty() || !isPlatformKopokopoCredentialPush(push.get())) {
            log.warn("KopoKopo Kiosk Pay webhook: no platform push checkout={}", parsed.gatewayCheckoutId());
            return true;
        }
        return settleMatchedWebhook(push.get(), push.get().getBusinessId(), eventId, parsed);
    }

    /**
     * A push authenticated with platform KopoKopo credentials is either the synthetic
     * Kiosk Pay config or a tenant {@code CUSTODY_MPESA} config (Model B collect).
     */
    private boolean isPlatformKopokopoCredentialPush(GatewayStkPush push) {
        String configId = push.getConfigId();
        if (configId == null || configId.isBlank()) {
            return false;
        }
        if (PlatformKioskPaySettings.PLATFORM_KOPOKOPO_CONFIG_ID.equals(configId)) {
            return true;
        }
        PaymentGatewayConfig cfg = resolveConfig(push);
        return cfg != null && cfg.getGatewayType() == GatewayType.CUSTODY_MPESA;
    }

    private boolean settleMatchedWebhook(
            GatewayStkPush push,
            String businessId,
            String eventId,
            WebhookResult parsed
    ) {
        if (eventId != null && !eventId.isBlank()) {
            try {
                PaymentWebhookEvent audit = new PaymentWebhookEvent();
                audit.setBusinessId(businessId);
                audit.setGatewayType(push.getGatewayType() != null ? push.getGatewayType() : GatewayType.KOPOKOPO);
                audit.setGatewayEventId(eventId);
                audit.setTopic(parsed.topic());
                audit.setRawPayload(parsed.rawPayload());
                webhookEventRepository.save(audit);
            } catch (DataIntegrityViolationException e) {
                log.info("KopoKopo webhook duplicate on save ignored: eventId={}", eventId);
                return true;
            }
        }

        if (parsed.success()) {
            if (parsed.topic() != null
                    && parsed.topic().equalsIgnoreCase("buygoods_transaction_received")) {
                inboundTillPaymentService.persistUnmatchedBuygoods(businessId, parsed);
            }
            confirmPush(push, parsed.gatewayTransactionId(), parsed.amount(), parsed);
            String receipt = parsed.gatewayTransactionId() != null
                    ? parsed.gatewayTransactionId()
                    : parsed.reference();
            inboundTillPaymentService.linkPendingByReceiptToPush(
                    businessId, receipt, push.getId());
            if (parsed.topic() != null
                    && parsed.topic().equalsIgnoreCase("buygoods_transaction_received")) {
                inboundTillPaymentService.tryAutoApproveClaimByReceipt(businessId, receipt, null);
            }
            return true;
        }
        if (parsed.terminalFailure()) {
            markFailed(push, "Payment declined by M-Pesa");
            return true;
        }
        return true;
    }

    /**
     * Race fix: buygoods arrived before the till-await row existed.
     */
    private void settleFromPendingInboundIfPresent(GatewayStkPush push) {
        if (push == null || !GatewayStkPushStatuses.PENDING.equals(push.getStatus())) {
            return;
        }
        inboundTillPaymentService
                .findClearPendingMatch(push.getBusinessId(), push.getAmount(), push.getPhoneNumber())
                .ifPresent(inbound -> {
                    String receipt = inbound.getMpesaReceipt();
                    if (receipt == null || receipt.isBlank()) {
                        return;
                    }
                    log.info("Late-binding till-await push={} to inbound={} receipt={}",
                            push.getId(), inbound.getId(), receipt);
                    confirmPush(push, receipt, inbound.getAmount());
                    inboundTillPaymentService.markLinkedToPush(inbound, push.getId());
                    inboundTillPaymentService.tryAutoApproveClaimByReceipt(
                            push.getBusinessId(), receipt, inbound);
                });
    }

    /**
     * Ask KopoKopo for the current state of one pending push.
     *
     * <p>Deliberately NOT transactional: the till polls this every few seconds, and the
     * gateway call must not hold a DB connection while it waits on the network. The
     * result is applied in its own short transaction via {@link #applyPollResult}.
     */
    public Optional<GatewayStkPush> pollAndUpdate(GatewayStkPush push) {
        if (!isPollableAtGateway(push)) {
            return Optional.of(push);
        }
        Map<String, String> creds = resolveCredentialsForPush(push);
        if (creds == null || creds.isEmpty()) {
            return Optional.of(push);
        }

        var status = push.getGatewayType() == GatewayType.DARAJA
                ? darajaGateway.queryStkStatus(push.getGatewayCheckoutId(), creds)
                : kopokopoGateway.queryStkStatus(push.getGatewayCheckoutId(), creds);
        return Optional.of(self.getObject().applyPollResult(push.getId(), status));
    }

    /**
     * True when this row can be resolved by asking KopoKopo. Till-awaits (cashier and
     * storefront) have no {@code incoming_payment} id — only buygoods webhooks settle
     * them, so polling would just 404 on every run.
     */
    public static boolean isPollableAtGateway(GatewayStkPush push) {
        return push != null
                && GatewayStkPushStatuses.PENDING.equals(push.getStatus())
                && (push.getGatewayType() == GatewayType.KOPOKOPO
                        || push.getGatewayType() == GatewayType.DARAJA)
                && !isTillAwaitCheckout(push.getGatewayCheckoutId())
                && !isStorefrontTillAwaitCheckout(push.getGatewayCheckoutId());
    }

    /** Write half of {@link #pollAndUpdate} — public only so the transaction proxy applies. */
    @Transactional
    public GatewayStkPush applyPollResult(String pushId, StkStatusResponse status) {
        GatewayStkPush push = pushRepository.findById(pushId).orElse(null);
        if (push == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "STK push not found");
        }
        if (!GatewayStkPushStatuses.PENDING.equals(push.getStatus())) {
            return push;
        }
        push.setLastPolledAt(Instant.now());
        push.setPollCount(push.getPollCount() + 1);
        pushRepository.save(push);

        if (status.completed()) {
            String receipt = status.mpesaReceipt();
            if (receipt == null || receipt.isBlank()) {
                // Daraja STK query returns ResultCode 0 without CallbackMetadata / receipt.
                // Settle on checkout id so POS is not stuck waiting only for the callback race.
                if (push.getGatewayType() == GatewayType.DARAJA
                        && push.getGatewayCheckoutId() != null
                        && !push.getGatewayCheckoutId().isBlank()) {
                    receipt = push.getGatewayCheckoutId();
                } else {
                    log.warn("STK poll completed without M-Pesa receipt — leaving pending pushId={}",
                            push.getId());
                    return push;
                }
            }
            confirmPush(push, receipt.trim(), push.getAmount());
            return pushRepository.findById(push.getId()).orElse(push);
        }
        if (status.failed()) {
            markFailed(push, status.resultDescription() != null ? status.resultDescription() : "STK payment failed");
            return pushRepository.findById(push.getId()).orElse(push);
        }
        return push;
    }

    /**
     * Polls KopoKopo for open STK pushes on this phone so a new prompt can be sent after
     * the previous one failed or timed out. KopoKopo rejects duplicate prompts while one is pending.
     */
    @Transactional
    public ReconcileResult reconcilePendingForPhone(String businessId, String rawPhone) {
        String phone = StkPhoneNormalizer.normalize(rawPhone);
        if (phone == null || businessId == null || businessId.isBlank()) {
            return new ReconcileResult(0, false);
        }
        Instant since = Instant.now().minus(RECONCILE_LOOKBACK_HOURS, ChronoUnit.HOURS);
        List<GatewayStkPush> pending = pushRepository
                .findByBusinessIdAndPhoneNumberAndStatusAndCreatedAtAfterOrderByCreatedAtAsc(
                        businessId, phone, GatewayStkPushStatuses.PENDING, since);
        if (pending.isEmpty()) {
            return new ReconcileResult(0, false);
        }
        int terminalUpdates = 0;
        for (GatewayStkPush push : pending) {
            Optional<GatewayStkPush> updated = pollAndUpdate(push);
            GatewayStkPush row = updated.orElse(push);
            if (!GatewayStkPushStatuses.PENDING.equals(row.getStatus())) {
                terminalUpdates++;
            }
        }
        expireStalePendingForPhone(businessId, phone);
        boolean stillOpen = pushRepository
                .findByBusinessIdAndPhoneNumberAndStatusAndCreatedAtAfterOrderByCreatedAtAsc(
                        businessId, phone, GatewayStkPushStatuses.PENDING, since)
                .stream()
                .anyMatch(p -> GatewayStkPushStatuses.PENDING.equals(p.getStatus()));
        return new ReconcileResult(terminalUpdates, stillOpen);
    }

    @Transactional
    public void expireStalePendingForPhone(String businessId, String rawPhone) {
        String phone = StkPhoneNormalizer.normalize(rawPhone);
        if (phone == null) {
            return;
        }
        Instant since = Instant.now().minus(RECONCILE_LOOKBACK_HOURS, ChronoUnit.HOURS);
        Instant staleBefore = Instant.now().minus(Math.max(stalePendingSeconds, 5), ChronoUnit.SECONDS);
        List<GatewayStkPush> pending = pushRepository
                .findByBusinessIdAndPhoneNumberAndStatusAndCreatedAtAfterOrderByCreatedAtAsc(
                        businessId, phone, GatewayStkPushStatuses.PENDING, since);
        for (GatewayStkPush push : pending) {
            if (push.getCreatedAt() != null && push.getCreatedAt().isBefore(staleBefore)) {
                markFailed(push, timedOutReason(push));
                log.info("STK push timed out locally: pushId={} phone={}", push.getId(), phone);
            }
        }
    }

    /**
     * Polls KopoKopo for recent STK pushes on this phone (including rows we already
     * marked failed locally) so we know whether Safaricom still holds a prompt lock.
     */
    @Transactional
    public PhoneClearResult settleRecentPushesForPhone(String businessId, String rawPhone) {
        String phone = StkPhoneNormalizer.normalize(rawPhone);
        if (phone == null || businessId == null || businessId.isBlank()) {
            return new PhoneClearResult(false, 0);
        }
        Instant since = Instant.now().minus(RECONCILE_LOOKBACK_HOURS, ChronoUnit.HOURS);
        Instant forcePollFailedSince = Instant.now().minus(20, ChronoUnit.MINUTES);
        // After this age, a gateway "Pending" on an already-failed local row is treated as a
        // stale status ghost — the phone UI is usually gone even if KopoKopo is slow to flip.
        Instant ghostPendingBefore = Instant.now().minus(75, ChronoUnit.SECONDS);
        List<GatewayStkPush> recent = pushRepository
                .findByBusinessIdAndPhoneNumberAndCreatedAtAfterOrderByCreatedAtDesc(
                        businessId, phone, since);
        int terminalUpdates = 0;
        boolean gatewayPending = false;
        boolean gatewayJustFailed = false;
        for (GatewayStkPush push : recent) {
            if (push.getGatewayCheckoutId() == null || push.getGatewayCheckoutId().isBlank()) {
                continue;
            }
            if (GatewayStkPushStatuses.SUCCESS.equals(push.getStatus())) {
                continue;
            }
            boolean localPending = GatewayStkPushStatuses.PENDING.equals(push.getStatus());
            boolean recentFailed = GatewayStkPushStatuses.FAILED.equals(push.getStatus())
                    && push.getCreatedAt() != null
                    && push.getCreatedAt().isAfter(forcePollFailedSince);
            if (!localPending && !recentFailed) {
                continue;
            }
            if (push.getGatewayType() != GatewayType.KOPOKOPO
                    && push.getGatewayType() != GatewayType.DARAJA) {
                if (localPending) {
                    gatewayPending = true;
                }
                continue;
            }

            Map<String, String> creds = resolveCredentialsForPush(push);
            if (creds == null) {
                if (localPending) {
                    gatewayPending = true;
                }
                continue;
            }

            var status = push.getGatewayType() == GatewayType.DARAJA
                    ? darajaGateway.queryStkStatus(push.getGatewayCheckoutId(), creds)
                    : kopokopoGateway.queryStkStatus(push.getGatewayCheckoutId(), creds);
            if (localPending) {
                push.setLastPolledAt(Instant.now());
                push.setPollCount(push.getPollCount() + 1);
                pushRepository.save(push);
            }

            if (status.completed()) {
                if (localPending) {
                    String receipt = status.mpesaReceipt();
                    if (receipt == null || receipt.isBlank()) {
                        log.warn("STK settle completed without M-Pesa receipt — leaving pending pushId={}",
                                push.getId());
                        gatewayPending = true;
                    } else {
                        confirmPush(push, receipt.trim(), push.getAmount());
                        terminalUpdates++;
                    }
                }
            } else if (status.failed()) {
                if (localPending) {
                    String reason = status.resultDescription() != null
                            ? status.resultDescription()
                            : "STK payment failed";
                    markFailed(push, reason);
                    terminalUpdates++;
                }
                gatewayJustFailed = true;
            } else {
                // Still Pending (or transient query error treated as non-terminal).
                boolean staleGhost = !localPending
                        && push.getCreatedAt() != null
                        && push.getCreatedAt().isBefore(ghostPendingBefore);
                if (staleGhost) {
                    log.info(
                            "Ignoring stale Pending gateway status for failed STK pushId={} phone={}",
                            push.getId(),
                            phone);
                } else {
                    gatewayPending = true;
                }
            }
        }
        // Always expire our local stale rows so cashiers can retry even while
        // Safaricom's MSISDN lock is still draining.
        expireStalePendingForPhone(businessId, phone);
        boolean stillLocalPending = pushRepository
                .findByBusinessIdAndPhoneNumberAndStatusAndCreatedAtAfterOrderByCreatedAtAsc(
                        businessId, phone, GatewayStkPushStatuses.PENDING, since)
                .stream()
                .anyMatch(p -> GatewayStkPushStatuses.PENDING.equals(p.getStatus()));
        if (stillLocalPending) {
            gatewayPending = true;
        }
        return new PhoneClearResult(gatewayPending, terminalUpdates, gatewayJustFailed);
    }

    /**
     * Marks every still-pending STK for this phone as failed so a cashier/customer
     * can send a new prompt after a decline, cancel, or timeout — without waiting
     * for the stale-pending window.
     */
    @Transactional
    public int cancelPendingForPhone(String businessId, String rawPhone, String reason) {
        String phone = StkPhoneNormalizer.normalize(rawPhone);
        if (phone == null || businessId == null || businessId.isBlank()) {
            return 0;
        }
        Instant since = Instant.now().minus(RECONCILE_LOOKBACK_HOURS, ChronoUnit.HOURS);
        List<GatewayStkPush> pending = pushRepository
                .findByBusinessIdAndPhoneNumberAndStatusAndCreatedAtAfterOrderByCreatedAtAsc(
                        businessId, phone, GatewayStkPushStatuses.PENDING, since);
        String failReason = reason != null && !reason.isBlank()
                ? reason.trim()
                : "Replaced by a new M-Pesa prompt";
        int cancelled = 0;
        for (GatewayStkPush push : pending) {
            if (GatewayStkPushStatuses.PENDING.equals(push.getStatus())) {
                markFailed(push, failReason);
                cancelled++;
            }
        }
        if (cancelled > 0) {
            log.info("Cancelled {} pending STK push(es) for phone={} business={}", cancelled, phone, businessId);
        }
        return cancelled;
    }

    public static boolean isKopokopoPendingPhoneError(String message) {
        if (message == null || message.isBlank()) {
            return false;
        }
        String m = message.toLowerCase(Locale.ROOT);
        boolean mentionsPhone = m.contains("phone");
        boolean mentionsPending = m.contains("pending request")
                || m.contains("pending payment")
                || m.contains("another pending")
                || m.contains("already has an active")
                || (m.contains("pending") && m.contains("request"));
        return mentionsPhone && mentionsPending;
    }

    public static String pendingPhoneUserMessage() {
        return "Safaricom is still holding a lock on this phone from the previous prompt "
                + "(the PIN screen can already be gone). Wait about a minute, then send again.";
    }

    public record ReconcileResult(int terminalUpdates, boolean hasOpenPending) {
    }

    public record PhoneClearResult(boolean hasGatewayPending, int terminalUpdates, boolean gatewayJustFailed) {
        public PhoneClearResult(boolean hasGatewayPending, int terminalUpdates) {
            this(hasGatewayPending, terminalUpdates, false);
        }
    }

    /**
     * Close a Buy Goods await that outlived the webhook match window. Nothing can settle it
     * any more, and leaving it pending would keep it in "is a prompt still open for this
     * phone" checks. The client stops listening at 10 minutes, so this never cuts a live
     * listen short.
     */
    @Transactional
    public void expireStaleTillAwait(GatewayStkPush push, Duration olderThan) {
        if (push == null
                || !GatewayStkPushStatuses.PENDING.equals(push.getStatus())
                || push.getCreatedAt() == null) {
            return;
        }
        if (!isTillAwaitCheckout(push.getGatewayCheckoutId())
                && !isStorefrontTillAwaitCheckout(push.getGatewayCheckoutId())) {
            return;
        }
        if (push.getCreatedAt().isBefore(Instant.now().minus(olderThan))) {
            markFailed(push, "Till listen window closed");
        }
    }

    @Transactional
    public void markTimedOutIfPollsExhausted(GatewayStkPush push, int maxPolls) {
        if (push == null || maxPolls <= 0) {
            return;
        }
        if (push.getPollCount() >= maxPolls
                && GatewayStkPushStatuses.PENDING.equals(push.getStatus())
                && !isTillAwaitCheckout(push.getGatewayCheckoutId())) {
            markFailed(push, timedOutReason(push));
        }
    }

    private static String timedOutReason(GatewayStkPush push) {
        return WRONG_CREDENTIALS_REASON.equals(push.getFailureReason())
                ? WRONG_CREDENTIALS_REASON
                : TIMED_OUT_REASON;
    }

    @Transactional(readOnly = true)
    public Optional<GatewayStkPush> findByCheckoutId(GatewayType type, String checkoutId) {
        if (checkoutId == null || checkoutId.isBlank()) {
            return Optional.empty();
        }
        return pushRepository.findByGatewayTypeAndGatewayCheckoutId(type, checkoutId.trim());
    }

    @Transactional(readOnly = true)
    public Optional<GatewayStkPush> findByBusinessCheckoutId(String businessId, String checkoutId) {
        if (businessId == null || businessId.isBlank() || checkoutId == null || checkoutId.isBlank()) {
            return Optional.empty();
        }
        return pushRepository.findFirstByBusinessIdAndGatewayCheckoutId(businessId.trim(), checkoutId.trim());
    }

    @Transactional(readOnly = true)
    public Optional<GatewayStkPush> findLatestForWebOrder(String orderId) {
        return pushRepository.findFirstByContextTypeAndContextIdOrderByCreatedAtDesc(
                StkPushContextType.WEB_ORDER, orderId);
    }

    private Optional<GatewayStkPush> resolvePush(String businessId, WebhookResult parsed) {
        if (parsed.gatewayCheckoutId() != null && !parsed.gatewayCheckoutId().isBlank()) {
            Optional<GatewayStkPush> byCheckout = pushRepository.findByGatewayTypeAndGatewayCheckoutId(
                    GatewayType.KOPOKOPO, parsed.gatewayCheckoutId().trim());
            if (byCheckout.isPresent() && businessId.equals(byCheckout.get().getBusinessId())) {
                return byCheckout;
            }
        }
        if (parsed.reference() != null && !parsed.reference().isBlank()) {
            Optional<GatewayStkPush> byMerchantRef = pushRepository
                    .findFirstByBusinessIdAndMerchantReferenceAndStatus(
                            businessId, parsed.reference().trim(), GatewayStkPushStatuses.PENDING);
            if (byMerchantRef.isPresent()) {
                return byMerchantRef;
            }
        }
        // Buygoods / till payments: match open POS STK by phone + amount (receipt ≠ merchant ref).
        return resolvePosBuygoodsPush(businessId, parsed);
    }

    /**
     * Match an unmatched till webhook to a pending POS STK push.
     * Prefers phone+amount; falls back to unique amount-only within the window.
     * Only runs for {@code buygoods_transaction_received} — never amount-match
     * other topics (avoids confirming POS from unrelated callbacks).
     */
    private Optional<GatewayStkPush> resolvePosBuygoodsPush(String businessId, WebhookResult parsed) {
        if (!parsed.success() || parsed.amount() == null) {
            return Optional.empty();
        }
        if (parsed.topic() == null
                || !parsed.topic().equalsIgnoreCase("buygoods_transaction_received")) {
            return Optional.empty();
        }

        // Window for matching Buy Goods to an open till-await / STK (cashier + storefront).
        Instant since = Instant.now().minus(Duration.ofMinutes(10));
        List<GatewayStkPush> pending = new java.util.ArrayList<>();
        pending.addAll(pushRepository
                .findByBusinessIdAndContextTypeAndStatusAndCreatedAtAfterOrderByCreatedAtDesc(
                        businessId,
                        StkPushContextType.POS_PAYMENT,
                        GatewayStkPushStatuses.PENDING,
                        since));
        pending.addAll(pushRepository
                .findByBusinessIdAndContextTypeAndStatusAndCreatedAtAfterOrderByCreatedAtDesc(
                        businessId,
                        StkPushContextType.STOREFRONT_CART,
                        GatewayStkPushStatuses.PENDING,
                        since));
        // Prefer most recent overall (both lists are DESC; merge by createdAt).
        pending.sort((a, b) -> b.getCreatedAt().compareTo(a.getCreatedAt()));
        if (pending.isEmpty()) {
            return Optional.empty();
        }

        BigDecimal amount = parsed.amount().setScale(2, RoundingMode.HALF_UP);
        String phone = StkPhoneNormalizer.normalize(parsed.phoneNumber());

        List<GatewayStkPush> amountMatches = pending.stream()
                .filter(p -> amountsClose(p.getAmount(), amount))
                .toList();
        if (amountMatches.isEmpty()) {
            log.info("Buygoods webhook: no pending POS amount match business={} amount={}",
                    businessId, amount);
            return Optional.empty();
        }

        if (phone != null) {
            List<GatewayStkPush> phoneMatches = amountMatches.stream()
                    .filter(p -> phone.equals(StkPhoneNormalizer.normalize(p.getPhoneNumber())))
                    .toList();
            if (phoneMatches.size() == 1) {
                return Optional.of(phoneMatches.get(0));
            }
            if (phoneMatches.size() > 1) {
                // Most recent phone+amount match (list is createdAt DESC).
                log.info("Buygoods webhook: multiple phone+amount matches — using most recent pushId={}",
                        phoneMatches.get(0).getId());
                return Optional.of(phoneMatches.get(0));
            }
        }

        if (amountMatches.size() == 1) {
            return Optional.of(amountMatches.get(0));
        }

        log.warn("Buygoods webhook: ambiguous amount match business={} amount={} candidates={} — skipping auto-confirm",
                businessId, amount, amountMatches.size());
        return Optional.empty();
    }

    private static boolean amountsClose(BigDecimal a, BigDecimal b) {
        if (a == null || b == null) {
            return false;
        }
        return a.subtract(b).abs().compareTo(new BigDecimal("1.00")) <= 0;
    }

    /**
     * Customer-facing prompts other than the till (which names its payer while capturing
     * the payment): when the callback carries the payer's name and a customer of this
     * shop holds the prompted number under a placeholder name, use the real name.
     * Platform purchases (domains, airtime, SMS credits, subscriptions) are paid by the
     * shop's own staff and are left alone.
     */
    private void nameCustomerFromPrompt(GatewayStkPush push, WebhookResult parsed) {
        if (parsed == null || push.getContextType() == null) {
            return;
        }
        switch (push.getContextType()) {
            case WEB_ORDER, STOREFRONT_CART, GROCERY_INVOICE, WALLET_INTENT, CREDIT_AR -> {
            }
            default -> {
                return;
            }
        }
        String businessId = push.getBusinessId();
        String phone = push.getPhoneNumber();
        String first = parsed.firstName();
        String last = parsed.lastName();
        Runnable rename = () -> {
            try {
                mpesaPayerIdentityService.namePhoneHolderAfterPayment(businessId, phone, first, last);
            } catch (RuntimeException ex) {
                log.warn("Could not name payer after STK confirmation push={}: {}",
                        push.getId(), ex.getClass().getSimpleName());
            }
        };
        // After commit and in its own transaction: a failed or conflicting rename must
        // never roll back the payment confirmation it follows.
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    rename.run();
                }
            });
        } else {
            rename.run();
        }
    }

    private void confirmPush(GatewayStkPush push, String gatewayTxnId, BigDecimal webhookAmount) {
        confirmPush(push, gatewayTxnId, webhookAmount, null);
    }

    private void confirmPush(
            GatewayStkPush push,
            String gatewayTxnId,
            BigDecimal webhookAmount,
            WebhookResult parsed
    ) {
        if (!GatewayStkPushStatuses.PENDING.equals(push.getStatus())) {
            return;
        }
        if (webhookAmount != null
                && webhookAmount.subtract(push.getAmount()).abs().compareTo(new BigDecimal("1.00")) > 0) {
            log.error("STK amount mismatch push={} expected={} got={} — refusing to confirm",
                    push.getId(), push.getAmount(), webhookAmount);
            markFailed(push, "Amount mismatch: expected " + push.getAmount()
                    + " got " + webhookAmount);
            return;
        }

        push.setStatus(GatewayStkPushStatuses.SUCCESS);
        push.setGatewayTransactionId(gatewayTxnId);
        push.setConfirmedAt(Instant.now());
        push.setFailureReason(null);
        pushRepository.save(push);

        switch (push.getContextType()) {
            case WEB_ORDER -> confirmWebOrder(push);
            case WALLET_INTENT -> confirmWalletIntent(push);
            case CREDIT_AR -> confirmCreditArIntent(push, parsed);
            case POS_PAYMENT -> {
                creditKioskPayIfPlatformStk(push);
                // The till prompted a real number: if a customer holds it under a
                // placeholder name (the number itself), give them the payer's name.
                String payerCustomerId = parsed == null ? null
                        : mpesaPayerIdentityService
                                .namePhoneHolder(
                                        push.getBusinessId(),
                                        push.getPhoneNumber(),
                                        parsed.firstName(),
                                        parsed.lastName())
                                .map(zelisline.ub.credits.domain.Customer::getId)
                                .orElse(null);
                inboundTillPaymentService.captureConfirmedPayer(
                        push.getBusinessId(), parsed, push.getId(), payerCustomerId);
                publishPosConfirmation(push);
            }
            case STOREFRONT_CART -> log.info(
                    "Storefront till payment confirmed push={} txn={}",
                    push.getId(), gatewayTxnId);
            case GROCERY_INVOICE -> confirmGroceryInvoice(push);
            case DOMAIN_ORDER -> confirmDomainOrder(push);
            case AIRTIME_ORDER -> confirmAirtimeOrder(push);
            case KIOSK_PAY_TOPUP -> confirmKioskPayTopUp(push);
            case SMS_CREDIT_PURCHASE -> confirmSmsCreditPurchase(push);
            case SUBSCRIPTION_RENEWAL -> confirmSubscriptionRenewal(push);
            case DESKTOP_LICENSE_PURCHASE -> confirmDesktopLicensePurchase(push);
            case DOMAIN_THEME_OFFER -> confirmDomainThemeOffer(push);
            case PROFIT_POCKET -> confirmProfitPocket(push);
            case ROOM_BOOKING_DEPOSIT -> confirmRoomBookingDeposit(push);
            case PROFIT_POCKET_TEST, ONBOARDING_RECEIVE_TEST -> log.info(
                    "Destination test STK confirmed push={} txn={}",
                    push.getId(), gatewayTxnId);
            default -> log.warn("Unknown STK context type: {}", push.getContextType());
        }
        nameCustomerFromPrompt(push, parsed);

        PlatformCustodySettlementService custody = custodySettlementService.getIfAvailable();
        if (custody != null) {
            try {
                custody.onStkConfirmed(push);
            } catch (Exception e) {
                log.error("Platform custody settle enqueue failed push={}: {}", push.getId(), e.getMessage(), e);
            }
        }
    }

    /** Shopper paid for storefront airtime — the tenant's wallet can now fund the send. */
    private void confirmAirtimeOrder(GatewayStkPush push) {
        if (push.getContextId() == null) {
            return;
        }
        var airtime = airtimeSaleService.getIfAvailable();
        if (airtime == null) {
            log.warn("Airtime order {} paid but the airtime module is unavailable", push.getContextId());
            return;
        }
        airtime.markPaidAndDispatch(push.getContextId());
    }

    /** Tenant bought SMS credits — credit the purchased balance (idempotent). */
    private void confirmSmsCreditPurchase(GatewayStkPush push) {
        if (push.getContextId() == null) {
            return;
        }
        var purchases = smsCreditPurchaseService.getIfAvailable();
        if (purchases == null) {
            log.warn("SMS credits purchase {} paid but the purchase module is unavailable", push.getContextId());
            return;
        }
        purchases.markPaid(
                push.getContextId(),
                push.getGatewayCheckoutId(),
                push.getGatewayTransactionId());
    }

    /** Paid the KES 1,000 domain + theme offer — start the 24-hour fulfilment clock. */
    private void confirmDomainThemeOffer(GatewayStkPush push) {
        if (push.getContextId() == null) {
            return;
        }
        var offers = domainOfferService.getIfAvailable();
        if (offers == null) {
            log.warn("Domain theme offer {} paid but the module is unavailable", push.getContextId());
            return;
        }
        offers.settleFromStk(
                push.getBusinessId(),
                push.getContextId(),
                push.getGatewayCheckoutId(),
                push.getGatewayTransactionId(),
                push.getPhoneNumber());
    }

    private void confirmDesktopLicensePurchase(GatewayStkPush push) {
        if (push.getContextId() == null) {
            return;
        }
        var licences = desktopLicensePurchaseService.getIfAvailable();
        if (licences == null) {
            log.warn("Desktop licence order {} paid but the licence module is unavailable", push.getContextId());
            return;
        }
        licences.markPaid(push.getContextId(), push.getId(), push.getGatewayTransactionId(), push.getAmount());
    }

    private void confirmSubscriptionRenewal(GatewayStkPush push) {
        if (push.getContextId() == null) {
            return;
        }
        var renewals = subscriptionRenewalService.getIfAvailable();
        if (renewals == null) {
            log.warn("Subscription renewal {} paid but billing module is unavailable", push.getContextId());
            return;
        }
        renewals.markPaid(
                push.getContextId(),
                push.getGatewayCheckoutId(),
                push.getGatewayTransactionId());
    }

    private void confirmProfitPocket(GatewayStkPush push) {
        if (push.getContextId() == null) {
            return;
        }
        var pocket = profitPocketService.getIfAvailable();
        if (pocket == null) {
            log.warn("Profit pocket {} STK paid but finance module is unavailable", push.getContextId());
            return;
        }
        pocket.processDarajaStkResult(push.getContextId(), true, null);
    }

    /**
     * Merchant funded their own wallet. All-or-nothing with the push confirmation,
     * the same as a collection — never confirm money in without the ledger entry.
     */
    private void confirmKioskPayTopUp(GatewayStkPush push) {
        KioskPayWalletService wallet = kioskPayWalletService.getIfAvailable();
        if (wallet == null) {
            return;
        }
        wallet.creditTopUp(
                push.getBusinessId(),
                push.getAmount(),
                "KES",
                "kp-topup-" + push.getGatewayCheckoutId(),
                push.getGatewayCheckoutId());
    }

    private void creditKioskPayIfPlatformStk(GatewayStkPush push) {
        if (!PlatformKioskPaySettings.PLATFORM_KOPOKOPO_CONFIG_ID.equals(push.getConfigId())) {
            return;
        }
        KioskPayWalletService wallet = kioskPayWalletService.getIfAvailable();
        if (wallet == null) {
            return;
        }
        // All-or-nothing with the push confirmation — a credit failure rolls the
        // transaction back so the push stays PENDING and the poller / webhook retry.
        // Never confirm a sale without crediting the merchant wallet.
        wallet.creditPaymentCapture(
                push.getBusinessId(),
                push.getAmount(),
                "KES",
                "kp-stk-" + push.getGatewayCheckoutId(),
                push.getContextType().name(),
                push.getContextId(),
                push.getGatewayCheckoutId());
    }

    private void markFailed(GatewayStkPush push, String reason) {
        if (!GatewayStkPushStatuses.PENDING.equals(push.getStatus())) {
            return;
        }
        push.setStatus(GatewayStkPushStatuses.FAILED);
        push.setFailureReason(reason);
        pushRepository.save(push);
        publishStkPushFailed(push, reason);

        if (push.getContextType() == StkPushContextType.WEB_ORDER && push.getContextId() != null) {
            webOrderRepository.findById(push.getContextId()).ifPresent(order -> {
                if (WebOrderStatuses.PENDING_PAYMENT.equals(order.getStatus())) {
                    order.setStatus(WebOrderStatuses.PAYMENT_FAILED);
                    webOrderRepository.save(order);
                }
            });
        }
        if (push.getContextType() == StkPushContextType.WALLET_INTENT
                || push.getContextType() == StkPushContextType.CREDIT_AR) {
            mpesaStkIntentRepository.findByBusinessIdAndIdempotencyKey(
                    push.getBusinessId(), push.getMerchantReference()).ifPresent(intent -> {
                if (MpesaStkStatuses.PENDING.equals(intent.getStatus())) {
                    intent.setStatus(MpesaStkStatuses.FAILED);
                    mpesaStkIntentRepository.save(intent);
                }
            });
        }
        if (push.getContextType() == StkPushContextType.GROCERY_INVOICE && push.getContextId() != null) {
            try {
                GroceryInvoiceService grocery = groceryInvoiceService.getIfAvailable();
                if (grocery != null) {
                    grocery.markRemoteStkFailed(push.getBusinessId(), push.getContextId(), reason);
                }
            } catch (Exception e) {
                log.warn("Failed to mark remote grocery invoice STK failed {}", push.getContextId(), e);
            }
        }
        if (push.getContextType() == StkPushContextType.DOMAIN_ORDER && push.getContextId() != null) {
            try {
                var purchase = domainPurchaseService.getIfAvailable();
                if (purchase != null) {
                    purchase.markStkFailed(push.getBusinessId(), push.getContextId(), reason);
                }
            } catch (Exception e) {
                log.warn("Failed to mark domain order STK failed {}", push.getContextId(), e);
            }
        }
        if (push.getContextType() == StkPushContextType.AIRTIME_ORDER && push.getContextId() != null) {
            try {
                var airtime = airtimeSaleService.getIfAvailable();
                if (airtime != null) {
                    airtime.cancelUnpaid(push.getContextId(), reason);
                }
            } catch (Exception e) {
                log.warn("Failed to cancel unpaid airtime order {}", push.getContextId(), e);
            }
        }
        if (push.getContextType() == StkPushContextType.SMS_CREDIT_PURCHASE && push.getContextId() != null) {
            try {
                var purchases = smsCreditPurchaseService.getIfAvailable();
                if (purchases != null) {
                    purchases.markFailed(push.getBusinessId(), push.getContextId(), reason);
                }
            } catch (Exception e) {
                log.warn("Failed to mark SMS credits purchase failed {}", push.getContextId(), e);
            }
        }
        if (push.getContextType() == StkPushContextType.DESKTOP_LICENSE_PURCHASE && push.getContextId() != null) {
            try {
                var licences = desktopLicensePurchaseService.getIfAvailable();
                if (licences != null) {
                    licences.markFailed(push.getContextId(), push.getId(), reason);
                }
            } catch (Exception e) {
                log.warn("Failed to mark desktop licence payment failed {}", push.getContextId(), e);
            }
        }
        if (push.getContextType() == StkPushContextType.SUBSCRIPTION_RENEWAL && push.getContextId() != null) {
            try {
                var renewals = subscriptionRenewalService.getIfAvailable();
                if (renewals != null) {
                    renewals.markFailed(push.getBusinessId(), push.getContextId(), reason);
                }
            } catch (Exception e) {
                log.warn("Failed to mark subscription renewal failed {}", push.getContextId(), e);
            }
        }
        if (push.getContextType() == StkPushContextType.DOMAIN_THEME_OFFER && push.getContextId() != null) {
            try {
                var offers = domainOfferService.getIfAvailable();
                if (offers != null) {
                    offers.markPaymentFailed(push.getBusinessId(), push.getContextId(), reason);
                }
            } catch (Exception e) {
                log.warn("Failed to mark domain theme offer failed {}", push.getContextId(), e);
            }
        }
        if (push.getContextType() == StkPushContextType.PROFIT_POCKET && push.getContextId() != null) {
            try {
                var pocket = profitPocketService.getIfAvailable();
                if (pocket != null) {
                    pocket.processDarajaStkResult(push.getContextId(), false, reason);
                }
            } catch (Exception e) {
                log.warn("Failed to mark profit pocket STK failed {}", push.getContextId(), e);
            }
        }
        publishStkRealtime(push, false, reason);
    }

    /**
     * Records a durable ERROR event so the activity-log failures view surfaces
     * failed M-Pesa pushes with their context and provider reference.
     */
    private void publishStkPushFailed(GatewayStkPush push, String reason) {
        try {
            auditEventPublisher.publishSynchronous(auditEventBuilder
                    .builder(AuditEventCategory.SALES, AuditEventTypes.STK_PUSH_FAILED, AuditEventSeverity.ERROR)
                    .businessId(push.getBusinessId())
                    .actor(null, AuditEventActorType.SYSTEM)
                    .target(push.getContextType() != null
                            ? push.getContextType().name().toLowerCase(Locale.ROOT)
                            : "stk_push", push.getContextId())
                    .targetLabel(push.getMerchantReference())
                    .source("api")
                    .reason(truncate(reason, 500))
                    .metadata(Map.of(
                            "contextType", push.getContextType() != null ? push.getContextType().name() : "UNKNOWN",
                            "gatewayCheckoutId", push.getGatewayCheckoutId() != null ? push.getGatewayCheckoutId() : "",
                            "amount", push.getAmount() != null ? push.getAmount().toPlainString() : ""
                    )).build());
        } catch (Exception ignored) {
            // Never fail payment bookkeeping because of an audit write.
        }
    }

    private static String truncate(String value, int max) {
        if (value == null || value.length() <= max) {
            return value;
        }
        return value.substring(0, max);
    }

    private void confirmWebOrder(GatewayStkPush push) {
        if (push.getContextId() == null) {
            return;
        }
        WebOrder order = webOrderRepository.findById(push.getContextId()).orElse(null);
        if (order == null || !push.getBusinessId().equals(order.getBusinessId())) {
            return;
        }
        if (!WebOrderStatuses.PENDING_PAYMENT.equals(order.getStatus())
                && !WebOrderStatuses.PAYMENT_FAILED.equals(order.getStatus())) {
            return;
        }
        order.setStatus(WebOrderStatuses.PAID);
        order.setPaymentCheckoutId(push.getGatewayCheckoutId());
        order.setPaidAt(Instant.now());
        webOrderRepository.save(order);

        try {
            webOrderFulfillmentService.onOrderPaid(order);
            notificationOutboxService.enqueueWebOrderPaid(order);
        } catch (Exception e) {
            log.warn("Failed notifications for paid web order {}", order.getId(), e);
        }

        publishStkRealtime(push, true, "Order paid");
        log.info("Web order marked paid: orderId={} checkoutId={}", order.getId(), push.getGatewayCheckoutId());
    }

    /**
     * An online room-booking deposit (ADR 0031) settled. The money is already in M-Pesa clearing; we
     * record it as a held deposit on the booked stay so the front desk sees it and release/forfeit/
     * refund work unchanged. {@code takeOnlineDeposit} is idempotent on the same amount, so a replayed
     * callback never double-holds.
     *
     * <p>A failure here is <b>re-thrown</b>, not swallowed: it propagates out of {@code confirmPush}
     * and rolls back the SUCCESS this transaction just wrote, leaving the push PENDING so the poller
     * and later webhooks reconcile it. Swallowing would commit a received payment with no deposit on
     * the folio and no retry — money the house can never see. The only expected failures here are
     * transient (lock contention), because {@code takeOnlineDeposit} no longer throws on an ambiguous
     * guest phone, and a same-amount replay is a no-op in {@code takeDeposit}.
     */
    private void confirmRoomBookingDeposit(GatewayStkPush push) {
        if (push.getContextId() == null) {
            return;
        }
        zelisline.ub.restaurant.application.DineInService desk = dineInService.getIfAvailable();
        if (desk == null) {
            // Leave the push PENDING by failing the transaction; the poller will retry once the context loads.
            throw new IllegalStateException("Front-desk service unavailable for room deposit push=" + push.getId());
        }
        desk.takeOnlineDeposit(push.getBusinessId(), push.getContextId(), push.getAmount());
        publishStkRealtime(push, true, "Deposit received");
        log.info("Room booking deposit held: stay={} push={}", push.getContextId(), push.getId());
    }

    private void confirmWalletIntent(GatewayStkPush push) {
        MpesaStkIntent intent = resolveIntent(push);
        if (intent == null) {
            log.warn("Wallet STK intent not found for push {}", push.getId());
            return;
        }
        if (MpesaStkStatuses.FULFILLED.equals(intent.getStatus())) {
            return;
        }
        try {
            CreditAccount acc = creditAccountRepository.findById(intent.getCreditAccountId()).orElseThrow();
            walletLedgerService.creditWalletFromMpesaStk(
                    intent.getBusinessId(),
                    acc.getCustomerId(),
                    intent.getAmount(),
                    intent.getId());
            intent.setStatus(MpesaStkStatuses.FULFILLED);
            intent.setGatewayConfirmationCode(
                    push.getGatewayTransactionId() != null ? push.getGatewayTransactionId() : "OK");
            intent.setFulfilledWalletTxnId(intent.getId());
            mpesaStkIntentRepository.save(intent);
            publishStkRealtime(push, true, "Wallet topped up");
        } catch (Exception e) {
            log.error("Failed to fulfill wallet STK intent {}", intent.getId(), e);
            markFailed(push, e.getMessage());
        }
    }

    private void confirmCreditArIntent(GatewayStkPush push) {
        confirmCreditArIntent(push, null);
    }

    private void confirmCreditArIntent(GatewayStkPush push, WebhookResult parsed) {
        MpesaStkIntent intent = resolveIntent(push);
        if (intent == null) {
            log.warn("Credit AR STK intent not found for push {}", push.getId());
            return;
        }
        if (MpesaStkStatuses.FULFILLED.equals(intent.getStatus())) {
            return;
        }
        try {
            BigDecimal pay = intent.getAmount();
            creditSaleDebtService.applyInboundArPayment(
                    intent.getBusinessId(), intent.getCreditAccountId(), pay, intent.getId());
            creditsJournalService.postInboundMpesaTowardAr(
                    intent.getBusinessId(),
                    pay,
                    intent.getId(),
                    "M-Pesa STK tab payment");
            intent.setStatus(MpesaStkStatuses.FULFILLED);
            intent.setGatewayConfirmationCode(
                    push.getGatewayTransactionId() != null ? push.getGatewayTransactionId() : "OK");
            mpesaStkIntentRepository.save(intent);

            CreditAccount acc = creditAccountRepository.findById(intent.getCreditAccountId()).orElse(null);
            if (acc != null) {
                String paidPhone = intent.getStkPhone();
                if (paidPhone == null || paidPhone.isBlank()) {
                    paidPhone = push.getPhoneNumber();
                }
                customerPhoneOnPaymentService.syncPrimaryPhoneAfterPayment(
                        intent.getBusinessId(), acc.getCustomerId(), paidPhone);
                if (parsed != null) {
                    mpesaPayerIdentityService.applyStkPayerNames(
                            intent.getBusinessId(),
                            acc.getCustomerId(),
                            paidPhone,
                            parsed.firstName(),
                            parsed.lastName());
                }

                String phoneDigits = StkPhoneNormalizer.normalize(paidPhone);
                eventPublisher.publishEvent(new CreditTabPaymentConfirmationEvent(
                        intent.getBusinessId(),
                        intent.getId(),
                        acc.getCustomerId(),
                        pay,
                        acc.getBalanceOwed(),
                        phoneDigits,
                        CreditTabPaymentConfirmationEvent.METHOD_MPESA));
            }

            publishStkRealtime(push, true, "Tab payment received");
        } catch (Exception e) {
            log.error("Failed to fulfill credit AR STK intent {}", intent.getId(), e);
            markFailed(push, e.getMessage());
        }
    }

    private MpesaStkIntent resolveIntent(GatewayStkPush push) {
        MpesaStkIntent intent = null;
        if (push.getContextId() != null) {
            intent = mpesaStkIntentRepository.findById(push.getContextId()).orElse(null);
        }
        if (intent == null) {
            intent = mpesaStkIntentRepository.findByBusinessIdAndIdempotencyKey(
                    push.getBusinessId(), push.getMerchantReference()).orElse(null);
        }
        return intent;
    }

    private void publishPosConfirmation(GatewayStkPush push) {
        publishStkRealtime(push, true, "M-Pesa payment received");
    }

    private void confirmGroceryInvoice(GatewayStkPush push) {
        if (push.getContextId() == null) {
            return;
        }
        GroceryInvoiceService grocery = groceryInvoiceService.getIfAvailable();
        if (grocery == null) {
            log.warn("GroceryInvoiceService unavailable for STK settle {}", push.getId());
            return;
        }
        boolean autoSettle = businessCreditSettingsService
                .resolveForBusiness(push.getBusinessId())
                .isRemoteInvoiceStkAutoSettle();
        try {
            boolean settled = grocery.settleRemoteInvoiceFromStk(
                    push.getBusinessId(),
                    push.getContextId(),
                    push.getGatewayTransactionId(),
                    autoSettle);
            publishStkRealtime(
                    push,
                    true,
                    settled && autoSettle
                            ? "Remote bill paid"
                            : "M-Pesa received — clear the bill on the till");
            log.info("Remote grocery invoice STK settled invoice={} autoSettle={} paid={}",
                    push.getContextId(), autoSettle, settled && autoSettle);
        } catch (Exception e) {
            log.error("Failed to settle remote grocery invoice {}", push.getContextId(), e);
            markFailed(push, e.getMessage());
        }
    }

    private void confirmDomainOrder(GatewayStkPush push) {
        if (push.getContextId() == null) {
            return;
        }
        try {
            var purchase = domainPurchaseService.getIfAvailable();
            if (purchase == null) {
                log.warn("DomainPurchaseService unavailable for STK settle {}", push.getId());
                return;
            }
            purchase.settleFromStk(
                    push.getBusinessId(),
                    push.getContextId(),
                    push.getGatewayCheckoutId(),
                    push.getGatewayTransactionId(),
                    push.getPhoneNumber());
            publishStkRealtime(push, true, "Domain order paid");
            log.info("Domain order STK settled order={} txn={}",
                    push.getContextId(), push.getGatewayTransactionId());
        } catch (Exception e) {
            log.error("Failed to settle domain order {}", push.getContextId(), e);
            markFailed(push, e.getMessage());
        }
    }

    private void publishStkRealtime(GatewayStkPush push, boolean success, String message) {
        eventPublisher.publishEvent(new RealtimeBridge.StkPaymentSettledEvent(
                push.getBusinessId(),
                push.getGatewayCheckoutId(),
                push.getMerchantReference(),
                push.getContextType().name(),
                push.getContextId(),
                success,
                message,
                push.getGatewayTransactionId(),
                push.getAmount()));
    }

    private PaymentGatewayConfig resolveConfig(GatewayStkPush push) {
        if (push.getConfigId() != null && !push.getConfigId().isBlank()) {
            if (zelisline.ub.platform.application.PlatformDomainSettingsService.PLATFORM_DOMAIN_STK_CONFIG_ID
                    .equals(push.getConfigId())
                    || PlatformKioskPaySettings.PLATFORM_KOPOKOPO_CONFIG_ID.equals(push.getConfigId())
                    || PlatformDarajaSettings.PLATFORM_DARAJA_CONFIG_ID.equals(push.getConfigId())) {
                return null;
            }
            PaymentGatewayConfig cfg = configRepository.findById(push.getConfigId()).orElse(null);
            if (cfg != null && push.getBusinessId().equals(cfg.getBusinessId())) {
                return cfg;
            }
        }
        return configRepository.findByBusinessIdAndGatewayTypeAndStatus(
                push.getBusinessId(), GatewayType.KOPOKOPO, GatewayStatus.ACTIVE)
                .stream()
                .findFirst()
                .orElse(null);
    }

    private Map<String, String> resolveCredentialsForPush(GatewayStkPush push) {
        if (push.getConfigId() != null
                && zelisline.ub.platform.application.PlatformDomainSettingsService.PLATFORM_DOMAIN_STK_CONFIG_ID
                        .equals(push.getConfigId())) {
            var settings = platformDomainSettingsService.getIfAvailable();
            if (settings == null) {
                return null;
            }
            Map<String, String> creds = settings.resolvePalmartStkCredentials();
            return creds.isEmpty() ? null : creds;
        }
        if (push.getConfigId() != null
                && PlatformKioskPaySettings.PLATFORM_KOPOKOPO_CONFIG_ID.equals(push.getConfigId())) {
            PlatformKioskPaySettingsService kiosk = platformKioskPaySettingsService.getIfAvailable();
            if (kiosk == null) {
                return null;
            }
            return kiosk.kopokopoCredentials().orElse(null);
        }
        if (push.getConfigId() != null
                && PlatformDarajaSettings.PLATFORM_DARAJA_CONFIG_ID.equals(push.getConfigId())) {
            PlatformDarajaSettingsService daraja = platformDarajaSettingsService.getIfAvailable();
            if (daraja == null) {
                return null;
            }
            return daraja.credentials().orElse(null);
        }
        PaymentGatewayConfig cfg = resolveConfig(push);
        if (cfg == null) {
            return null;
        }
        // CUSTODY_MPESA stores destination only — STK uses platform credentials for the
        // same rail that collected (push.gatewayType), never cross-rail.
        if (cfg.getGatewayType() == GatewayType.CUSTODY_MPESA) {
            if (push.getGatewayType() == GatewayType.KOPOKOPO) {
                PlatformKioskPaySettingsService kiosk = platformKioskPaySettingsService.getIfAvailable();
                if (kiosk == null) {
                    return null;
                }
                return kiosk.kopokopoCredentials().orElse(null);
            }
            if (push.getGatewayType() == GatewayType.DARAJA) {
                PlatformDarajaSettingsService daraja = platformDarajaSettingsService.getIfAvailable();
                if (daraja == null) {
                    return null;
                }
                return daraja.credentials().orElse(null);
            }
            return null;
        }
        return decryptCredentials(cfg);
    }

    @SuppressWarnings("unchecked")
    private Map<String, String> decryptCredentials(PaymentGatewayConfig cfg) {
        try {
            String decrypted = encryptionService.decrypt(cfg.getCredentialsJson());
            return objectMapper.readValue(decrypted, Map.class);
        } catch (Exception e) {
            log.warn("Cannot decrypt credentials for STK poll config={}", cfg.getId());
            return null;
        }
    }
}
