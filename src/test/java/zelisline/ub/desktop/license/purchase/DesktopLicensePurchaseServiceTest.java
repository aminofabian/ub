package zelisline.ub.desktop.license.purchase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import zelisline.ub.desktop.license.DesktopLicenseIssuanceService;
import zelisline.ub.desktop.license.DesktopLicenseIssue;
import zelisline.ub.desktop.license.DesktopLicenseIssueRepository;
import zelisline.ub.identity.application.FrontendAuthLinkBuilder;
import zelisline.ub.payments.application.GatewayStkPushService;
import zelisline.ub.payments.application.PaymentGatewayStkService;
import zelisline.ub.payments.domain.GatewayStkPush;
import zelisline.ub.payments.domain.GatewayType;
import zelisline.ub.payments.domain.StkPushContextType;
import zelisline.ub.tenancy.domain.Business;
import zelisline.ub.tenancy.repository.BusinessRepository;

/** Self-serve desktop licence purchase, cloud side (ADR 0073). */
class DesktopLicensePurchaseServiceTest {

    private static final String BIZ = "biz-1";
    private static final String BIZ_NAME = "Palmart Ruiru";
    private static final String FP = "ab12cd34" + "0".repeat(56);
    private static final String ORIGIN = "https://palmart.kiosk.ke";
    private static final BigDecimal PRICE = new BigDecimal("600.00");

    private final DesktopLicensePriceRepository priceRepository = mock(DesktopLicensePriceRepository.class);
    private final DesktopLicenseOrderRepository orderRepository = mock(DesktopLicenseOrderRepository.class);
    private final DesktopLicenseIssuanceService issuanceService = mock(DesktopLicenseIssuanceService.class);
    private final DesktopLicenseIssueRepository issueRepository = mock(DesktopLicenseIssueRepository.class);
    private final BusinessRepository businessRepository = mock(BusinessRepository.class);
    private final FrontendAuthLinkBuilder linkBuilder = mock(FrontendAuthLinkBuilder.class);
    private final PaymentGatewayStkService stkService = mock(PaymentGatewayStkService.class);
    private final GatewayStkPushService pushService = mock(GatewayStkPushService.class);

    private DesktopLicensePurchaseService service;

    @BeforeEach
    void setUp() {
        service = new DesktopLicensePurchaseService(priceRepository, orderRepository, issuanceService,
            issueRepository, businessRepository, linkBuilder, stkService, pushService,
            // Real template over a mock manager: callbacks run inline.
            new TransactionTemplate(mock(PlatformTransactionManager.class)));
        Business business = new Business();
        business.setId(BIZ);
        business.setName(BIZ_NAME);
        when(businessRepository.findByIdAndDeletedAtIsNull(BIZ)).thenReturn(Optional.of(business));
        when(linkBuilder.tenantOrigin(BIZ)).thenReturn(ORIGIN + "/");
        when(orderRepository.save(any())).thenAnswer(inv -> {
            DesktopLicenseOrder o = inv.getArgument(0);
            if (o.getId() == null) {
                o.setId("11111111-2222-3333-4444-555555555555");
            }
            return o;
        });
        when(issueRepository.findActiveForMachineAndBusiness(anyString(), anyString(), any()))
            .thenReturn(List.of());
    }

    // ── currentForMachine ───────────────────────────────────────────────

    @Test
    void currentForMachineReturnsTheBestLicenceIssuedToThisShop() {
        DesktopLicenseIssue issue = new DesktopLicenseIssue();
        issue.setToken("paid.token");
        issue.setExpiresAt(java.time.Instant.parse("2027-12-04T00:00:00Z"));
        when(issueRepository.findActiveForMachineAndBusiness(eq(FP), eq(BIZ_NAME), any()))
            .thenReturn(List.of(issue));

        DesktopLicensePurchaseService.CurrentLicenceView view = service.currentForMachine(BIZ, FP);

        assertThat(view.licenseToken()).isEqualTo("paid.token");
        assertThat(view.licenseExpiresAt()).isEqualTo(java.time.Instant.parse("2027-12-04T00:00:00Z"));
    }

    @Test
    void currentForMachineGivesAnotherShopNothing() {
        DesktopLicenseIssue issue = new DesktopLicenseIssue();
        issue.setToken("paid.token");
        when(issueRepository.findActiveForMachineAndBusiness(eq(FP), eq(BIZ_NAME), any()))
            .thenReturn(List.of(issue));
        Business other = new Business();
        other.setId("other-biz");
        other.setName("Another Shop");
        when(businessRepository.findByIdAndDeletedAtIsNull("other-biz")).thenReturn(Optional.of(other));

        DesktopLicensePurchaseService.CurrentLicenceView view = service.currentForMachine("other-biz", FP);

        assertThat(view.licenseToken()).isNull();
    }

    @Test
    void currentForMachineRejectsAMachineIdThatIsNot64Hex() {
        assertStatus(() -> service.currentForMachine(BIZ, "abc"), HttpStatus.BAD_REQUEST);
    }

    // ── createOrder ─────────────────────────────────────────────────────

    @Test
    void createOrderRejectsAMachineIdThatIsNot64Hex() {
        for (String bad : new String[] {null, "", "abc", "g".repeat(64), "a".repeat(63), "a".repeat(65)}) {
            assertStatus(() -> service.createOrder(BIZ, bad, "month"), HttpStatus.BAD_REQUEST);
        }
        verify(orderRepository, never()).save(any());
    }

    @Test
    void createOrderRejectsUnknownOrInactivePlan() {
        when(priceRepository.findById("nope")).thenReturn(Optional.empty());
        assertStatus(() -> service.createOrder(BIZ, FP, "nope"), HttpStatus.BAD_REQUEST);

        DesktopLicensePrice inactive = price("month", 30, "600");
        inactive.setActive(false);
        when(priceRepository.findById("month")).thenReturn(Optional.of(inactive));
        assertStatus(() -> service.createOrder(BIZ, FP, "month"), HttpStatus.BAD_REQUEST);
        verify(orderRepository, never()).save(any());
    }

    @Test
    void createOrderRejectsAPlanWithoutAPositivePrice() {
        when(priceRepository.findById("month")).thenReturn(Optional.of(price("month", 30, "0")));
        assertStatus(() -> service.createOrder(BIZ, FP, "month"), HttpStatus.CONFLICT);
        verify(orderRepository, never()).save(any());
    }

    @Test
    void createOrderRefusesAMachineThatAlreadyHasAnAllTimeLicence() {
        when(priceRepository.findById("year")).thenReturn(Optional.of(price("year", 365, "6000")));
        when(issueRepository.findActiveForMachineAndBusiness(eq(FP), eq(BIZ_NAME), any()))
            .thenReturn(List.of(issue("lic-1", null)));
        assertStatus(() -> service.createOrder(BIZ, FP, "year"), HttpStatus.CONFLICT);
        verify(orderRepository, never()).save(any());
    }

    @Test
    void createOrderStoresOnlyTheTokenHashAndReturnsThePayLink() {
        when(priceRepository.findById("month")).thenReturn(Optional.of(price("month", 30, "600")));
        Instant before = Instant.now();

        DesktopLicensePurchaseService.CreatedOrder created =
            service.createOrder(BIZ, "  " + FP.toUpperCase() + " ", "month");

        ArgumentCaptor<DesktopLicenseOrder> saved = ArgumentCaptor.forClass(DesktopLicenseOrder.class);
        verify(orderRepository).save(saved.capture());
        DesktopLicenseOrder order = saved.getValue();
        assertThat(order.getBusinessId()).isEqualTo(BIZ);
        assertThat(order.getMachineFingerprint()).isEqualTo(FP);
        assertThat(order.getStatus()).isEqualTo(DesktopLicenseOrderStatus.AWAITING_PAYMENT);
        assertThat(order.getAmountKes()).isEqualByComparingTo("600");
        assertThat(order.getDurationDays()).isEqualTo(30);
        assertThat(Duration.between(before, order.getPayTokenExpiresAt()).toHours()).isBetween(23L, 24L);

        String prefix = ORIGIN + "/desktop-licence/pay#t=";
        assertThat(created.payUrl()).startsWith(prefix);
        String token = created.payUrl().substring(prefix.length());
        assertThat(token).isNotBlank();
        // In the fragment: the token never reaches a server log.
        assertThat(URI.create(created.payUrl()).getQuery()).isNull();
        assertThat(URI.create(created.payUrl()).getRawFragment()).isEqualTo("t=" + token);
        assertThat(order.getPayTokenHash()).hasSize(64).isNotEqualTo(token)
            .isEqualTo(DesktopLicensePurchaseService.sha256(token));
        assertThat(order.getPayTokenHash()).doesNotContain(token);
        assertThat(created.amountKes()).isEqualByComparingTo("600");
        assertThat(created.orderId()).isEqualTo(order.getId());
        assertThat(created.linkExpiresAt()).isEqualTo(order.getPayTokenExpiresAt());
    }

    // ── tillOrder ───────────────────────────────────────────────────────

    @Test
    void tillOrderIs404ForAnotherBusinesssOrder() {
        when(orderRepository.findByIdAndBusinessId("o-1", "other-biz")).thenReturn(Optional.empty());
        assertStatus(() -> service.tillOrder("other-biz", "o-1"), HttpStatus.NOT_FOUND);
    }

    @Test
    void tillOrderCarriesTheLicenceTokenOnlyOnceIssued() {
        DesktopLicenseOrder order = order(DesktopLicenseOrderStatus.PAYING);
        order.setPaymentStartedAt(Instant.now());
        order.setLicenseIssueId("lic-1");
        when(orderRepository.findByIdAndBusinessId(order.getId(), BIZ)).thenReturn(Optional.of(order));
        DesktopLicenseIssue issue = issue("lic-1", Instant.now().plus(30, ChronoUnit.DAYS));
        issue.setToken("signed.token");
        when(issueRepository.findById("lic-1")).thenReturn(Optional.of(issue));

        assertThat(service.tillOrder(BIZ, order.getId()).licenseToken()).isNull();

        order.setStatus(DesktopLicenseOrderStatus.ISSUED);
        DesktopLicensePurchaseService.TillOrderView view = service.tillOrder(BIZ, order.getId());
        assertThat(view.licenseToken()).isEqualTo("signed.token");
        assertThat(view.status()).isEqualTo("ISSUED");
        assertThat(view.licenseExpiresAt()).isEqualTo(issue.getExpiresAt());
    }

    // ── publicView ──────────────────────────────────────────────────────

    @Test
    void publicViewIs404ForAnUnknownToken() {
        when(orderRepository.findByPayTokenHash(anyString())).thenReturn(Optional.empty());
        assertStatus(() -> service.publicView("unknown"), HttpStatus.NOT_FOUND);
        assertStatus(() -> service.publicView(" "), HttpStatus.NOT_FOUND);
        assertStatus(() -> service.publicView("x".repeat(129)), HttpStatus.NOT_FOUND);
    }

    @Test
    void publicViewShowsAShortMachineIdAndAMaskedPhone() {
        DesktopLicenseOrder order = order(DesktopLicenseOrderStatus.AWAITING_PAYMENT);
        order.setPhoneNumber("254712345678");
        byToken("tok", order, false);

        DesktopLicensePurchaseService.PublicOrderView view = service.publicView("tok");

        assertThat(view.businessName()).isEqualTo(BIZ_NAME);
        assertThat(view.machineIdShort()).isEqualTo("AB12-CD34");
        assertThat(view.toString()).doesNotContain(FP).doesNotContain(FP.toUpperCase());
        assertThat(view.maskedPhone()).endsWith("678").doesNotContain("254712");
        assertThat(view.amountKes()).isEqualByComparingTo("600");
    }

    @Test
    void publicViewExpiresAnUnpaidLinkAfter24Hours() {
        DesktopLicenseOrder order = order(DesktopLicenseOrderStatus.AWAITING_PAYMENT);
        order.setPayTokenExpiresAt(Instant.now().minusSeconds(1));
        byToken("tok", order, false);

        assertThat(service.publicView("tok").status()).isEqualTo("EXPIRED");
        assertThat(order.getStatus()).isEqualTo(DesktopLicenseOrderStatus.EXPIRED);
        verify(orderRepository).save(order);
    }

    @Test
    void publicViewFreesAPromptNobodyAnsweredFor15Minutes() {
        DesktopLicenseOrder order = order(DesktopLicenseOrderStatus.PAYING);
        order.setPaymentStartedAt(Instant.now().minus(16, ChronoUnit.MINUTES));
        byToken("tok", order, false);

        assertThat(service.publicView("tok").status()).isEqualTo("AWAITING_PAYMENT");

        DesktopLicenseOrder fresh = order(DesktopLicenseOrderStatus.PAYING);
        fresh.setPaymentStartedAt(Instant.now().minus(5, ChronoUnit.MINUTES));
        byToken("tok2", fresh, false);
        assertThat(service.publicView("tok2").status()).isEqualTo("PAYING");
    }

    // ── payByToken ──────────────────────────────────────────────────────

    @Test
    void payByTokenRejectsAnInvalidPhone() {
        byToken("tok", order(DesktopLicenseOrderStatus.AWAITING_PAYMENT), false);
        assertStatus(() -> service.payByToken("tok", "  "), HttpStatus.BAD_REQUEST);
        verifyNoInteractions(stkService);
    }

    @Test
    void payByTokenIsGoneForAnExpiredLink() {
        byToken("tok", order(DesktopLicenseOrderStatus.EXPIRED), false);
        assertStatus(() -> service.payByToken("tok", "0712345678"), HttpStatus.GONE);

        DesktopLicenseOrder lapsed = order(DesktopLicenseOrderStatus.AWAITING_PAYMENT);
        lapsed.setPayTokenExpiresAt(Instant.now().minusSeconds(5));
        byToken("tok2", lapsed, false);
        assertStatus(() -> service.payByToken("tok2", "0712345678"), HttpStatus.GONE);
        verifyNoInteractions(stkService);
    }

    @Test
    void payByTokenIsConflictWhileAPromptIsOpen() {
        DesktopLicenseOrder order = order(DesktopLicenseOrderStatus.PAYING);
        order.setPaymentStartedAt(Instant.now());
        byToken("tok", order, false);
        assertStatus(() -> service.payByToken("tok", "0712345678"), HttpStatus.CONFLICT);
        verifyNoInteractions(stkService);
    }

    @Test
    void payByTokenSendsNoPromptForAnIssuedOrder() {
        byToken("tok", order(DesktopLicenseOrderStatus.ISSUED), false);
        assertThat(service.payByToken("tok", "0712345678").status()).isEqualTo("ISSUED");
        verifyNoInteractions(stkService);
        verify(pushService, never()).registerPush(any(), any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void acceptedPromptRegistersAPlatformPushAndMarksThePayment() {
        DesktopLicenseOrder order = order(DesktopLicenseOrderStatus.AWAITING_PAYMENT);
        byToken("tok", order, false);
        when(stkService.initiateToPlatformDestination(eq(BIZ), eq("254712345678"), any(), anyString(), anyString()))
            .thenReturn(new PaymentGatewayStkService.StkPushOutcome(
                true, "DARAJA", "platform-daraja", "ws_CO_1", "0", "ok"));
        when(orderRepository.claimForPayment(eq(order.getId()), eq("254712345678"), any(), anyInt()))
            .thenAnswer(inv -> {
                order.setStatus(DesktopLicenseOrderStatus.PAYING);
                order.setPaymentStartedAt(Instant.now());
                order.setPhoneNumber("254712345678");
                return 1;
            });
        when(orderRepository.findByIdForUpdate(order.getId())).thenReturn(Optional.of(order));
        GatewayStkPush push = new GatewayStkPush();
        push.setId("push-1");
        when(pushService.registerPush(any(), any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(push);

        DesktopLicensePurchaseService.PayResponse res = service.payByToken("tok", "0712 345 678");

        ArgumentCaptor<BigDecimal> amount = ArgumentCaptor.forClass(BigDecimal.class);
        verify(stkService).initiateToPlatformDestination(eq(BIZ), eq("254712345678"), amount.capture(),
            anyString(), anyString());
        assertThat(amount.getValue()).isEqualByComparingTo("600");
        verify(pushService).registerPush(eq(BIZ), eq(GatewayType.DARAJA), eq("platform-daraja"), eq("ws_CO_1"),
            anyString(), eq(StkPushContextType.DESKTOP_LICENSE_PURCHASE), eq(order.getId()),
            eq(order.getAmountKes()), eq("254712345678"));
        assertThat(res.status()).isEqualTo("PAYING");
        assertThat(order.getStatus()).isEqualTo(DesktopLicenseOrderStatus.PAYING);
        assertThat(order.getStkPushId()).isEqualTo("push-1");
        assertThat(order.getPaymentStartedAt()).isNotNull();
        assertThat(order.getPhoneNumber()).isEqualTo("254712345678");
        // Public endpoint: must never cancel the shop's own pending till prompts.
        verify(pushService, never()).cancelPendingForPhone(any(), any(), any());
    }

    @Test
    void declinedPromptLeavesTheOrderPayable() {
        DesktopLicenseOrder order = order(DesktopLicenseOrderStatus.AWAITING_PAYMENT);
        byToken("tok", order, false);
        when(orderRepository.claimForPayment(eq(order.getId()), any(), any(), anyInt())).thenAnswer(inv -> {
            order.setStatus(DesktopLicenseOrderStatus.PAYING);
            return 1;
        });
        when(orderRepository.findByIdForUpdate(order.getId())).thenReturn(Optional.of(order));
        when(stkService.initiateToPlatformDestination(any(), any(), any(), any(), any()))
            .thenReturn(new PaymentGatewayStkService.StkPushOutcome(false, null, null, null, "1", "Declined"));

        DesktopLicensePurchaseService.PayResponse res = service.payByToken("tok", "0712345678");

        assertThat(res.status()).isEqualTo("AWAITING_PAYMENT");
        assertThat(res.message()).isEqualTo("Declined");
        assertThat(order.getStatus()).isEqualTo(DesktopLicenseOrderStatus.AWAITING_PAYMENT);
        assertThat(order.getStkPushId()).isNull();
        verify(pushService, never()).registerPush(any(), any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void aGatewayErrorFreesTheLink() {
        DesktopLicenseOrder order = order(DesktopLicenseOrderStatus.AWAITING_PAYMENT);
        byToken("tok", order, false);
        when(orderRepository.claimForPayment(eq(order.getId()), any(), any(), anyInt())).thenAnswer(inv -> {
            order.setStatus(DesktopLicenseOrderStatus.PAYING);
            return 1;
        });
        when(orderRepository.findByIdForUpdate(order.getId())).thenReturn(Optional.of(order));
        when(stkService.initiateToPlatformDestination(any(), any(), any(), any(), any()))
            .thenThrow(new IllegalStateException("Daraja down"));

        assertThatThrownBy(() -> service.payByToken("tok", "0712345678")).isInstanceOf(IllegalStateException.class);
        assertThat(order.getStatus()).isEqualTo(DesktopLicenseOrderStatus.AWAITING_PAYMENT);
    }

    @Test
    void aLinkStopsSendingPromptsAfterTheAttemptCap() {
        DesktopLicenseOrder order = order(DesktopLicenseOrderStatus.AWAITING_PAYMENT);
        order.setPayAttempts(DesktopLicensePurchaseService.MAX_PAY_ATTEMPTS);
        byToken("tok", order, false);
        when(orderRepository.claimForPayment(any(), any(), any(), anyInt())).thenReturn(0);

        assertStatus(() -> service.payByToken("tok", "0712345678"), HttpStatus.TOO_MANY_REQUESTS);
        verifyNoInteractions(stkService);
    }

    @Test
    void aLostClaimRaceIsAConflictAndSendsNoPrompt() {
        byToken("tok", order(DesktopLicenseOrderStatus.AWAITING_PAYMENT), false);
        when(orderRepository.claimForPayment(any(), any(), any(), anyInt())).thenReturn(0);

        assertStatus(() -> service.payByToken("tok", "0712345678"), HttpStatus.CONFLICT);
        verifyNoInteractions(stkService);
    }

    // ── markPaid ────────────────────────────────────────────────────────

    @Test
    void markPaidForAnUnknownOrderDoesNothing() {
        when(orderRepository.findByIdForUpdate("missing")).thenReturn(Optional.empty());
        service.markPaid("missing", "push-1", "QAB1", PRICE);
        verifyNoInteractions(issuanceService);
    }

    @Test
    void markPaidBelowThePriceIssuesNothing() {
        DesktopLicenseOrder order = order(DesktopLicenseOrderStatus.PAYING);
        when(orderRepository.findByIdForUpdate(order.getId())).thenReturn(Optional.of(order));
        service.markPaid(order.getId(), "push-1", "QAB1", new BigDecimal("599"));
        service.markPaid(order.getId(), "push-1", "QAB1", null);
        verifyNoInteractions(issuanceService);
        assertThat(order.getStatus()).isEqualTo(DesktopLicenseOrderStatus.PAYING);
    }

    @Test
    void markPaidIsIdempotent() {
        DesktopLicenseOrder order = order(DesktopLicenseOrderStatus.PAYING);
        order.setDurationDays(null);
        when(orderRepository.findByIdForUpdate(order.getId())).thenReturn(Optional.of(order));
        when(orderRepository.findByMpesaReceipt("QAB1")).thenReturn(Optional.of(order));
        when(issuanceService.issue(any(), any(), any(), any(), any(), any(), any()))
            .thenReturn(issue("lic-1", null));

        service.markPaid(order.getId(), "push-1", "QAB1", PRICE);
        service.markPaid(order.getId(), "push-1", "QAB1", PRICE);

        verify(issuanceService, times(1)).issue(any(), any(), any(), any(), any(), any(), any());
        assertThat(order.getStatus()).isEqualTo(DesktopLicenseOrderStatus.ISSUED);
    }

    @Test
    void aSecondPaymentAfterIssueDoesNotIssueAgain() {
        DesktopLicenseOrder order = order(DesktopLicenseOrderStatus.ISSUED);
        order.setStkPushId("push-1");
        when(orderRepository.findByIdForUpdate(order.getId())).thenReturn(Optional.of(order));

        service.markPaid(order.getId(), "push-2", "QAB9", PRICE);

        verifyNoInteractions(issuanceService);
        assertThat(order.getStkPushId()).isEqualTo("push-1");
    }

    @Test
    void aPaymentFromAnEarlierPromptStillIssuesAndRecordsThatPush() {
        DesktopLicenseOrder order = order(DesktopLicenseOrderStatus.PAYING);
        order.setStkPushId("push-2");
        when(orderRepository.findByIdForUpdate(order.getId())).thenReturn(Optional.of(order));
        when(orderRepository.findByMpesaReceipt(anyString())).thenReturn(Optional.empty());
        when(issuanceService.issue(any(), any(), any(), any(), any(), any(), any()))
            .thenReturn(issue("lic-5", null));

        service.markPaid(order.getId(), "push-1", "QAB5", PRICE);

        assertThat(order.getStatus()).isEqualTo(DesktopLicenseOrderStatus.ISSUED);
        assertThat(order.getStkPushId()).isEqualTo("push-1");
        assertThat(order.getLicenseIssueId()).isEqualTo("lic-5");
    }

    @Test
    void markPaidRefusesAReceiptAlreadyUsedByAnotherOrder() {
        DesktopLicenseOrder order = order(DesktopLicenseOrderStatus.PAYING);
        DesktopLicenseOrder other = order(DesktopLicenseOrderStatus.ISSUED);
        other.setId("other-order");
        when(orderRepository.findByIdForUpdate(order.getId())).thenReturn(Optional.of(order));
        when(orderRepository.findByMpesaReceipt("QAB1")).thenReturn(Optional.of(other));

        assertThatThrownBy(() -> service.markPaid(order.getId(), "push-1", "QAB1", PRICE))
            .isInstanceOf(IllegalStateException.class);
        verifyNoInteractions(issuanceService);
        assertThat(order.getStatus()).isEqualTo(DesktopLicenseOrderStatus.PAYING);
    }

    @Test
    void markPaidIssuesAPerpetualLicenceForAllTime() {
        DesktopLicenseOrder order = order(DesktopLicenseOrderStatus.PAYING);
        order.setDurationDays(null);
        when(orderRepository.findByIdForUpdate(order.getId())).thenReturn(Optional.of(order));
        when(orderRepository.findByMpesaReceipt(anyString())).thenReturn(Optional.empty());
        when(issuanceService.issue(any(), any(), any(), any(), any(), any(), any()))
            .thenReturn(issue("lic-9", null));
        Instant before = Instant.now();

        service.markPaid(order.getId(), "push-1", " QAB1 ", PRICE);

        verify(issuanceService).issue(eq(BIZ_NAME), isNull(), isNull(), isNull(), eq(true), eq(FP), isNull());
        assertThat(order.getStatus()).isEqualTo(DesktopLicenseOrderStatus.ISSUED);
        assertThat(order.getLicenseIssueId()).isEqualTo("lic-9");
        assertThat(order.getMpesaReceipt()).isEqualTo("QAB1");
        assertThat(order.getPaidAt()).isAfterOrEqualTo(before);
        verify(orderRepository).save(order);
    }

    @Test
    void markPaidExtendsAMonthFromTheEndOfTheCurrentLicence() {
        DesktopLicenseOrder order = order(DesktopLicenseOrderStatus.PAYING);
        when(orderRepository.findByIdForUpdate(order.getId())).thenReturn(Optional.of(order));
        when(orderRepository.findByMpesaReceipt(anyString())).thenReturn(Optional.empty());
        Instant current = Instant.now().plus(10, ChronoUnit.DAYS);
        when(issueRepository.findActiveForMachineAndBusiness(eq(FP), eq(BIZ_NAME), any()))
            .thenReturn(List.of(issue("old", current)));
        when(issuanceService.issue(any(), any(), any(), any(), any(), any(), any()))
            .thenReturn(issue("lic-2", current.plus(30, ChronoUnit.DAYS)));

        service.markPaid(order.getId(), "push-1", "QAB2", PRICE);

        ArgumentCaptor<String> end = ArgumentCaptor.forClass(String.class);
        verify(issuanceService).issue(eq(BIZ_NAME), isNull(), isNull(), end.capture(), eq(false), eq(FP), isNull());
        assertThat(Instant.parse(end.getValue())).isEqualTo(current.plus(30, ChronoUnit.DAYS));
        assertThat(order.getLicenseIssueId()).isEqualTo("lic-2");
        assertThat(order.getStatus()).isEqualTo(DesktopLicenseOrderStatus.ISSUED);
    }

    @Test
    void markPaidStartsAMonthFromNowWithoutACurrentLicence() {
        DesktopLicenseOrder order = order(DesktopLicenseOrderStatus.PAYING);
        when(orderRepository.findByIdForUpdate(order.getId())).thenReturn(Optional.of(order));
        when(orderRepository.findByMpesaReceipt(anyString())).thenReturn(Optional.empty());
        when(issuanceService.issue(any(), any(), any(), any(), any(), any(), any()))
            .thenReturn(issue("lic-3", null));
        Instant before = Instant.now();

        service.markPaid(order.getId(), "push-1", "QAB3", PRICE);

        ArgumentCaptor<String> end = ArgumentCaptor.forClass(String.class);
        verify(issuanceService).issue(eq(BIZ_NAME), isNull(), isNull(), end.capture(), eq(false), eq(FP), isNull());
        Instant expected = before.plus(30, ChronoUnit.DAYS);
        assertThat(Instant.parse(end.getValue())).isBetween(expected, expected.plusSeconds(5));
    }

    // ── markFailed ──────────────────────────────────────────────────────

    @Test
    void markFailedFreesAPayingOrder() {
        DesktopLicenseOrder order = order(DesktopLicenseOrderStatus.PAYING);
        order.setStkPushId("push-1");
        when(orderRepository.findByIdForUpdate(order.getId())).thenReturn(Optional.of(order));

        service.markFailed(order.getId(), "push-1", "cancelled");

        assertThat(order.getStatus()).isEqualTo(DesktopLicenseOrderStatus.AWAITING_PAYMENT);
        assertThat(order.getStkPushId()).isNull();
    }

    @Test
    void aLateFailureForAnOlderPromptDoesNotReopenTheLiveOne() {
        DesktopLicenseOrder order = order(DesktopLicenseOrderStatus.PAYING);
        order.setStkPushId("push-2");
        when(orderRepository.findByIdForUpdate(order.getId())).thenReturn(Optional.of(order));

        service.markFailed(order.getId(), "push-1", "cancelled");

        assertThat(order.getStatus()).isEqualTo(DesktopLicenseOrderStatus.PAYING);
        assertThat(order.getStkPushId()).isEqualTo("push-2");
    }

    @Test
    void markFailedLeavesOtherStatesAlone() {
        for (DesktopLicenseOrderStatus s : new DesktopLicenseOrderStatus[] {
                DesktopLicenseOrderStatus.ISSUED, DesktopLicenseOrderStatus.EXPIRED,
                DesktopLicenseOrderStatus.AWAITING_PAYMENT}) {
            DesktopLicenseOrder order = order(s);
            when(orderRepository.findByIdForUpdate(order.getId())).thenReturn(Optional.of(order));
            service.markFailed(order.getId(), "push-1", "cancelled");
            assertThat(order.getStatus()).isEqualTo(s);
        }
        when(orderRepository.findByIdForUpdate("missing")).thenReturn(Optional.empty());
        service.markFailed("missing", "push-1", "x");
        verify(orderRepository, never()).save(any());
    }

    // ── helpers ─────────────────────────────────────────────────────────

    private void byToken(String token, DesktopLicenseOrder order, boolean forUpdate) {
        String hash = DesktopLicensePurchaseService.sha256(token);
        order.setPayTokenHash(hash);
        if (forUpdate) {
            when(orderRepository.findByPayTokenHashForUpdate(hash)).thenReturn(Optional.of(order));
        } else {
            when(orderRepository.findByPayTokenHash(hash)).thenReturn(Optional.of(order));
        }
    }

    private static DesktopLicenseOrder order(DesktopLicenseOrderStatus status) {
        DesktopLicenseOrder o = new DesktopLicenseOrder();
        o.setId("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee");
        o.setBusinessId(BIZ);
        o.setMachineFingerprint(FP);
        o.setPlanCode("month");
        o.setPlanLabel("1 month");
        o.setDurationDays(30);
        o.setAmountKes(new BigDecimal("600.00"));
        o.setStatus(status);
        o.setPayTokenExpiresAt(Instant.now().plus(20, ChronoUnit.HOURS));
        return o;
    }

    private static DesktopLicensePrice price(String code, Integer days, String kes) {
        DesktopLicensePrice p = new DesktopLicensePrice();
        p.setPlanCode(code);
        p.setDisplayName(code);
        p.setDurationDays(days);
        p.setPriceKes(new BigDecimal(kes));
        p.setActive(true);
        return p;
    }

    private static DesktopLicenseIssue issue(String id, Instant expiresAt) {
        DesktopLicenseIssue i = new DesktopLicenseIssue();
        i.setId(id);
        i.setBusinessName(BIZ_NAME);
        i.setMachineFingerprint(FP);
        i.setExpiresAt(expiresAt);
        return i;
    }

    private static void assertStatus(Runnable call, HttpStatus expected) {
        assertThatThrownBy(call::run)
            .isInstanceOfSatisfying(ResponseStatusException.class,
                e -> assertThat(e.getStatusCode()).isEqualTo(expected));
    }
}
