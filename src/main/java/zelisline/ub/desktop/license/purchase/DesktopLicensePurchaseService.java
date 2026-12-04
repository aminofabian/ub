package zelisline.ub.desktop.license.purchase;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import lombok.RequiredArgsConstructor;
import zelisline.ub.desktop.license.DesktopLicenseIssuanceService;
import zelisline.ub.desktop.license.DesktopLicenseIssue;
import zelisline.ub.desktop.license.DesktopLicenseIssueRepository;
import zelisline.ub.identity.application.FrontendAuthLinkBuilder;
import zelisline.ub.payments.application.GatewayStkPushService;
import zelisline.ub.payments.application.PaymentGatewayStkService;
import zelisline.ub.payments.application.StkPhoneNormalizer;
import zelisline.ub.payments.domain.GatewayType;
import zelisline.ub.payments.domain.StkPushContextType;
import zelisline.ub.tenancy.domain.Business;
import zelisline.ub.tenancy.repository.BusinessRepository;

/**
 * Self-serve desktop licence purchase, cloud side (ADR 0073).
 *
 * <ol>
 *   <li>A connected till asks for an order ({@link #createOrder}) for its own
 *       machine id and a plan. The business comes from the till's sign-in,
 *       never from the request body. The till gets a pay link with a random,
 *       24-hour token.</li>
 *   <li>Whoever holds the link pays by M-Pesa Express to Kiosk's own Daraja
 *       destination ({@link #payByToken}) — the same platform STK flow as
 *       subscription renewals and SMS credits.</li>
 *   <li>The STK confirmation calls {@link #markPaid}, which issues the
 *       licence with the existing signer; the till fetches it with
 *       {@link #tillOrder} and installs it.</li>
 * </ol>
 */
@Service
@RequiredArgsConstructor
public class DesktopLicensePurchaseService {

    private static final Logger log = LoggerFactory.getLogger(DesktopLicensePurchaseService.class);

    /** Machine ids are SHA-256 hex (MachineFingerprint). */
    private static final Pattern FINGERPRINT = Pattern.compile("^[0-9a-f]{64}$");
    static final long LINK_HOURS = 24;
    static final long PAYMENT_TIMEOUT_MINUTES = 15;
    /** M-Pesa prompts one link may send. */
    static final int MAX_PAY_ATTEMPTS = 5;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final DesktopLicensePriceRepository priceRepository;
    private final DesktopLicenseOrderRepository orderRepository;
    private final DesktopLicenseIssuanceService issuanceService;
    private final DesktopLicenseIssueRepository issueRepository;
    private final BusinessRepository businessRepository;
    private final FrontendAuthLinkBuilder linkBuilder;
    private final PaymentGatewayStkService paymentGatewayStkService;
    private final GatewayStkPushService gatewayStkPushService;
    private final org.springframework.transaction.support.TransactionTemplate tx;

    // ── DTOs ────────────────────────────────────────────────────────────

    public record PriceView(String planCode, String label, Integer durationDays, BigDecimal priceKes) {}

    public record CreatedOrder(
            String orderId, String planCode, String planLabel, BigDecimal amountKes,
            String payUrl, Instant linkExpiresAt) {}

    /** What the till sees. {@code licenseToken} only once issued. */
    public record TillOrderView(
            String orderId, String status, String planLabel, BigDecimal amountKes,
            String licenseToken, Instant licenseExpiresAt, Instant linkExpiresAt) {}

    /** What the public pay page sees: nothing secret, machine id shortened. */
    public record PublicOrderView(
            String businessName, String planLabel, Integer durationDays, BigDecimal amountKes,
            String machineIdShort, String status, String maskedPhone, Instant linkExpiresAt) {}

    public record PayResponse(String status, String message) {}

    /** The best licence issued to this shop for this machine, if any is still valid. */
    public record CurrentLicenceView(String licenseToken, Instant licenseExpiresAt) {}

    // ── Prices ──────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<PriceView> prices() {
        return priceRepository.findByActiveTrueOrderBySortOrderAsc().stream()
            .map(p -> new PriceView(p.getPlanCode(), p.getDisplayName(), p.getDurationDays(), p.getPriceKes()))
            .toList();
    }

    // ── Till: create and follow an order ────────────────────────────────

    @Transactional
    public CreatedOrder createOrder(String businessId, String machineFingerprint, String planCode) {
        String fingerprint = machineFingerprint == null ? "" : machineFingerprint.trim().toLowerCase(Locale.ROOT);
        if (!FINGERPRINT.matcher(fingerprint).matches()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unrecognised machine id");
        }
        DesktopLicensePrice price = priceRepository.findById(planCode == null ? "" : planCode.trim())
            .filter(DesktopLicensePrice::isActive)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "That licence option is not on sale"));
        if (price.getPriceKes() == null || price.getPriceKes().signum() <= 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "That licence option has no price yet");
        }
        Business business = businessRepository.findByIdAndDeletedAtIsNull(businessId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Business not found"));
        if (hasLifetimeLicence(fingerprint, business.getName())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                "This computer already has an all-time licence.");
        }

        String token = newToken();
        DesktopLicenseOrder order = new DesktopLicenseOrder();
        order.setBusinessId(businessId);
        order.setMachineFingerprint(fingerprint);
        order.setPlanCode(price.getPlanCode());
        order.setPlanLabel(price.getDisplayName());
        order.setDurationDays(price.getDurationDays());
        order.setAmountKes(price.getPriceKes());
        order.setStatus(DesktopLicenseOrderStatus.AWAITING_PAYMENT);
        order.setPayTokenHash(sha256(token));
        order.setPayTokenExpiresAt(Instant.now().plus(LINK_HOURS, ChronoUnit.HOURS));
        DesktopLicenseOrder saved = orderRepository.save(order);

        String origin = linkBuilder.tenantOrigin(businessId);
        String payUrl = (origin == null ? "" : origin.replaceAll("/+$", ""))
            // After "#": the token never reaches a server log or analytics.
            + "/desktop-licence/pay#t=" + token;
        log.info("[DesktopLicence] order {} created business={} plan={}", saved.getId(), businessId, saved.getPlanCode());
        return new CreatedOrder(saved.getId(), saved.getPlanCode(), saved.getPlanLabel(),
            saved.getAmountKes(), payUrl, saved.getPayTokenExpiresAt());
    }

    @Transactional
    public TillOrderView tillOrder(String businessId, String orderId) {
        DesktopLicenseOrder order = orderRepository.findByIdAndBusinessId(orderId, businessId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Licence order not found"));
        expireIfStale(order);
        String token = null;
        Instant licenceExpires = null;
        if (order.getStatus() == DesktopLicenseOrderStatus.ISSUED && order.getLicenseIssueId() != null) {
            DesktopLicenseIssue issue = issueRepository.findById(order.getLicenseIssueId()).orElse(null);
            if (issue != null) {
                token = issue.getToken();
                licenceExpires = issue.getExpiresAt();
            }
        }
        return new TillOrderView(order.getId(), order.getStatus().name(), order.getPlanLabel(),
            order.getAmountKes(), token, licenceExpires, order.getPayTokenExpiresAt());
    }

    /**
     * Lets a till that lost its key (a backup restore, a reinstall) take back the licence it paid
     * for, without anyone resending it. Scoped to the caller's own shop, and the token only
     * verifies on the machine it names.
     */
    @Transactional(readOnly = true)
    public CurrentLicenceView currentForMachine(String businessId, String machineFingerprint) {
        String fp = machineFingerprint == null ? "" : machineFingerprint.trim().toLowerCase(java.util.Locale.ROOT);
        if (!FINGERPRINT.matcher(fp).matches()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown machine id");
        }
        Business business = businessRepository.findByIdAndDeletedAtIsNull(businessId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Business not found"));
        return issueRepository.findActiveForMachineAndBusiness(fp, business.getName(), Instant.now())
            .stream()
            .findFirst()
            .map(i -> new CurrentLicenceView(i.getToken(), i.getExpiresAt()))
            .orElse(new CurrentLicenceView(null, null));
    }

    // ── Public pay page ────────────────────────────────────────────────

    @Transactional
    public PublicOrderView publicView(String token) {
        DesktopLicenseOrder order = requireByToken(token, false);
        expireIfStale(order);
        String businessName = businessRepository.findByIdAndDeletedAtIsNull(order.getBusinessId())
            .map(Business::getName).orElse("");
        String fp = order.getMachineFingerprint();
        return new PublicOrderView(businessName, order.getPlanLabel(), order.getDurationDays(),
            order.getAmountKes(), fp.substring(0, 4).toUpperCase(Locale.ROOT) + "-"
                + fp.substring(4, 8).toUpperCase(Locale.ROOT),
            order.getStatus().name(), maskPhone(order.getPhoneNumber()), order.getPayTokenExpiresAt());
    }

    /**
     * Send the M-Pesa prompt for a link. Not one transaction: the order is
     * claimed (status → PAYING, attempt counted) and committed first, so no
     * row lock is held while Safaricom answers; a declined prompt frees it.
     * Never cancels other prompts — this is a public endpoint and must not
     * touch the shop's own pending till prompts.
     */
    public PayResponse payByToken(String token, String rawPhone) {
        DesktopLicenseOrder order = tx.execute(status -> {
            DesktopLicenseOrder o = requireByToken(token, false);
            expireIfStale(o);
            return o;
        });
        switch (order.getStatus()) {
            case ISSUED -> {
                return new PayResponse(order.getStatus().name(), "Already paid. The licence is on its way to the till.");
            }
            case EXPIRED -> throw new ResponseStatusException(HttpStatus.GONE,
                "This payment link has expired. Ask for a new one from the till.");
            case PAYING -> throw new ResponseStatusException(HttpStatus.CONFLICT,
                "A payment prompt was just sent. Check your phone, or try again in a few minutes.");
            default -> { }
        }
        String phone = StkPhoneNormalizer.normalize(rawPhone);
        if (phone == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Enter a valid M-Pesa phone number");
        }
        Integer claimed = tx.execute(status ->
            orderRepository.claimForPayment(order.getId(), phone, Instant.now(), MAX_PAY_ATTEMPTS));
        if (claimed == null || claimed == 0) {
            if (order.getPayAttempts() >= MAX_PAY_ATTEMPTS) {
                throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,
                    "Too many payment attempts on this link. Ask the till for a new one.");
            }
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                "A payment prompt was just sent. Check your phone, or try again in a few minutes.");
        }

        String reference = "dlic-" + order.getId().replace("-", "").substring(0, 12)
            + "-" + UUID.randomUUID().toString().substring(0, 6);
        String description = "Kiosk desktop licence " + order.getPlanLabel();
        PaymentGatewayStkService.StkPushOutcome outcome;
        try {
            // Platform Daraja, paid to Kiosk's own destination — never the shop's till.
            outcome = paymentGatewayStkService.initiateToPlatformDestination(
                order.getBusinessId(), phone, order.getAmountKes(), reference, description);
        } catch (RuntimeException e) {
            release(order.getId());
            throw e;
        }
        if (outcome.accepted() && outcome.checkoutRequestId() != null && outcome.gatewayType() != null) {
            tx.executeWithoutResult(status -> {
                var push = gatewayStkPushService.registerPush(
                    order.getBusinessId(),
                    GatewayType.valueOf(outcome.gatewayType()),
                    outcome.configId(),
                    outcome.checkoutRequestId(),
                    reference,
                    StkPushContextType.DESKTOP_LICENSE_PURCHASE,
                    order.getId(),
                    order.getAmountKes(),
                    phone);
                orderRepository.findByIdForUpdate(order.getId()).ifPresent(o -> {
                    if (o.getStatus() == DesktopLicenseOrderStatus.PAYING) {
                        o.setStkPushId(push.getId());
                        orderRepository.save(o);
                    }
                });
            });
            return new PayResponse(DesktopLicenseOrderStatus.PAYING.name(), "Check your phone and enter your M-Pesa PIN.");
        }
        release(order.getId());
        return new PayResponse(DesktopLicenseOrderStatus.AWAITING_PAYMENT.name(),
            outcome.message() != null ? outcome.message() : "The payment request was declined. Try again.");
    }

    /** A prompt that never went out: the link can be paid again. */
    private void release(String orderId) {
        tx.executeWithoutResult(status -> orderRepository.findByIdForUpdate(orderId).ifPresent(o -> {
            if (o.getStatus() == DesktopLicenseOrderStatus.PAYING && o.getStkPushId() == null) {
                o.setStatus(DesktopLicenseOrderStatus.AWAITING_PAYMENT);
                orderRepository.save(o);
            }
        }));
    }

    @Transactional
    public PublicOrderView publicStatus(String token) {
        return publicView(token);
    }

    // ── Payment confirmation (STK callback / poller) ───────────────────

    /**
     * A confirmed M-Pesa payment for an order. Idempotent: the licence is
     * issued once. A payment from an earlier prompt, or a second payment
     * after the licence was issued, is logged for a refund (it was money
     * received). A payment below the order amount issues nothing.
     */
    @Transactional
    public void markPaid(String orderId, String pushId, String txnId, BigDecimal paidAmount) {
        DesktopLicenseOrder order = orderRepository.findByIdForUpdate(orderId).orElse(null);
        if (order == null) {
            log.warn("[DesktopLicence] paid order {} not found (push {})", orderId, pushId);
            return;
        }
        if (paidAmount == null || paidAmount.compareTo(order.getAmountKes()) < 0) {
            log.error("[DesktopLicence] REFUND CHECK: order {} push {} paid {} < price {}; no licence issued",
                orderId, pushId, paidAmount, order.getAmountKes());
            return;
        }
        if (order.getStatus() == DesktopLicenseOrderStatus.ISSUED) {
            if (pushId != null && !pushId.equals(order.getStkPushId())) {
                log.error("[DesktopLicence] REFUND CHECK: order {} already issued; extra payment push {} receipt {}",
                    orderId, pushId, txnId);
            }
            return;
        }
        if (pushId != null && order.getStkPushId() != null && !pushId.equals(order.getStkPushId())) {
            log.warn("[DesktopLicence] order {} paid by an earlier prompt {} (current {}); issuing",
                orderId, pushId, order.getStkPushId());
        }
        String receipt = txnId == null || txnId.isBlank() ? null : txnId.trim();
        if (receipt != null) {
            orderRepository.findByMpesaReceipt(receipt).ifPresent(other -> {
                if (!other.getId().equals(order.getId())) {
                    throw new IllegalStateException("M-Pesa receipt already used for licence order " + other.getId());
                }
            });
        }
        Business business = businessRepository.findByIdAndDeletedAtIsNull(order.getBusinessId())
            .orElseThrow(() -> new IllegalStateException("Business gone for licence order " + order.getId()));

        if (hasLifetimeLicence(order.getMachineFingerprint(), business.getName())) {
            log.error("[DesktopLicence] REFUND CHECK: order {} paid but machine already has an all-time licence",
                orderId);
        }
        DesktopLicenseIssue issue;
        if (order.getDurationDays() == null) {
            issue = issuanceService.issue(business.getName(), null, null, null, true,
                order.getMachineFingerprint(), null);
        } else {
            // Buying again while a licence is still running extends it from its end.
            Instant start = issueRepository
                .findActiveForMachineAndBusiness(order.getMachineFingerprint(), business.getName(), Instant.now())
                .stream()
                .map(DesktopLicenseIssue::getExpiresAt)
                .filter(java.util.Objects::nonNull)
                .findFirst()
                .orElse(Instant.now());
            Instant end = start.plus(order.getDurationDays(), ChronoUnit.DAYS);
            issue = issuanceService.issue(business.getName(), null, null, end.toString(), false,
                order.getMachineFingerprint(), null);
        }
        order.setStatus(DesktopLicenseOrderStatus.ISSUED);
        order.setStkPushId(pushId != null ? pushId : order.getStkPushId());
        order.setMpesaReceipt(receipt);
        order.setPaidAt(Instant.now());
        order.setLicenseIssueId(issue.getId());
        orderRepository.save(order);
        log.info("[DesktopLicence] order {} paid, licence {} issued (expires {})",
            order.getId(), issue.getId(), issue.getExpiresAt());
    }

    /** The prompt failed or was cancelled: the same link can be paid again. */
    @Transactional
    public void markFailed(String orderId, String pushId, String reason) {
        DesktopLicenseOrder order = orderRepository.findByIdForUpdate(orderId).orElse(null);
        if (order == null || order.getStatus() != DesktopLicenseOrderStatus.PAYING) {
            return;
        }
        // A late failure for an older prompt must not reopen a live one.
        if (pushId != null && order.getStkPushId() != null && !pushId.equals(order.getStkPushId())) {
            return;
        }
        order.setStatus(DesktopLicenseOrderStatus.AWAITING_PAYMENT);
        order.setStkPushId(null);
        orderRepository.save(order);
        log.info("[DesktopLicence] payment for order {} did not complete: {}", orderId, reason);
    }

    // ── internal ────────────────────────────────────────────────────────

    private boolean hasLifetimeLicence(String fingerprint, String businessName) {
        return issueRepository.findActiveForMachineAndBusiness(fingerprint, businessName, Instant.now())
            .stream().anyMatch(i -> i.getExpiresAt() == null);
    }

    private DesktopLicenseOrder requireByToken(String token, boolean forUpdate) {
        if (token == null || token.isBlank() || token.length() > 128) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Payment link not found");
        }
        String hash = sha256(token.trim());
        return (forUpdate ? orderRepository.findByPayTokenHashForUpdate(hash) : orderRepository.findByPayTokenHash(hash))
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Payment link not found"));
    }

    /** Unpaid link past its 24 h, or a prompt nobody answered for 15 min. */
    private void expireIfStale(DesktopLicenseOrder order) {
        Instant now = Instant.now();
        if (order.getStatus() == DesktopLicenseOrderStatus.PAYING
                && order.getPaymentStartedAt() != null
                && order.getPaymentStartedAt().plus(PAYMENT_TIMEOUT_MINUTES, ChronoUnit.MINUTES).isBefore(now)) {
            order.setStatus(DesktopLicenseOrderStatus.AWAITING_PAYMENT);
            orderRepository.save(order);
        }
        if (order.getStatus() == DesktopLicenseOrderStatus.AWAITING_PAYMENT
                && order.getPayTokenExpiresAt().isBefore(now)) {
            order.setStatus(DesktopLicenseOrderStatus.EXPIRED);
            orderRepository.save(order);
        }
    }

    private static String newToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    static String sha256(String s) {
        try {
            return HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String maskPhone(String phone) {
        if (phone == null || phone.length() < 4) {
            return null;
        }
        return "•••• " + phone.substring(phone.length() - 3);
    }
}
