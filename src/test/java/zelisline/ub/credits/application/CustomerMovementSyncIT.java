package zelisline.ub.credits.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.server.ResponseStatusException;

import zelisline.ub.credits.CreditTxnTypes;
import zelisline.ub.credits.MovementOrigins;
import zelisline.ub.credits.WalletTxnTypes;
import zelisline.ub.credits.application.CustomerMovementApplyService.ReceivedMovement;
import zelisline.ub.credits.application.CustomerMovementApplyService.Result;
import zelisline.ub.credits.domain.BusinessCreditSettings;
import zelisline.ub.credits.domain.CreditAccount;
import zelisline.ub.credits.domain.CreditTransaction;
import zelisline.ub.credits.domain.Customer;
import zelisline.ub.credits.domain.CustomerMovementCutoverLine;
import zelisline.ub.credits.domain.CustomerMovementSync;
import zelisline.ub.credits.repository.BusinessCreditSettingsRepository;
import zelisline.ub.credits.repository.CreditAccountRepository;
import zelisline.ub.credits.repository.CreditTransactionRepository;
import zelisline.ub.credits.repository.CustomerMovementCutoverLineRepository;
import zelisline.ub.credits.repository.CustomerMovementSyncRepository;
import zelisline.ub.credits.repository.CustomerRepository;
import zelisline.ub.credits.repository.LoyaltyTransactionRepository;
import zelisline.ub.credits.repository.WalletTransactionRepository;
import zelisline.ub.finance.application.LedgerBootstrapService;
import zelisline.ub.finance.repository.JournalEntryRepository;
import zelisline.ub.finance.repository.JournalLineRepository;
import zelisline.ub.finance.repository.LedgerAccountRepository;
import zelisline.ub.sales.domain.Sale;
import zelisline.ub.sales.repository.SaleRepository;
import zelisline.ub.tenancy.domain.Business;
import zelisline.ub.tenancy.repository.BusinessRepository;
import zelisline.ub.tenancy.repository.DomainMappingRepository;

/**
 * Customer tabs, wallets and points as movements between till and cloud (ADR 0078 §2, §3): what the
 * writers record, applying received rows once, and the cut-over. Both sides run the same services, so
 * one database stands for either side; a second business stands for "another shop".
 */
@SpringBootTest
@ActiveProfiles("test")
@TestPropertySource(properties = "spring.jpa.hibernate.ddl-auto=create-drop")
class CustomerMovementSyncIT {

    private static final String SHOP = "22228888-aaaa-bbbb-cccc-000000000001";
    private static final String OTHER = "22228888-aaaa-bbbb-cccc-000000000002";
    private static final String TILL = "local-business-of-the-pc";

    @Autowired private CustomerMovementApplyService applyService;
    @Autowired private CustomerMovementCutoverService cutoverService;
    @Autowired private CustomerMovementExchangeService exchangeService;
    @Autowired private CreditSaleDebtService creditSaleDebtService;
    @Autowired private WalletLedgerService walletLedgerService;
    @Autowired private LoyaltyPointsService loyaltyPointsService;
    @Autowired private BusinessCreditSettingsService businessCreditSettingsService;
    @Autowired private BusinessRepository businessRepository;
    @Autowired private CustomerRepository customerRepository;
    @Autowired private CreditAccountRepository creditAccountRepository;
    @Autowired private CreditTransactionRepository creditTransactionRepository;
    @Autowired private WalletTransactionRepository walletTransactionRepository;
    @Autowired private LoyaltyTransactionRepository loyaltyTransactionRepository;
    @Autowired private CustomerMovementSyncRepository syncRepository;
    @Autowired private CustomerMovementCutoverLineRepository lineRepository;
    @Autowired private BusinessCreditSettingsRepository businessCreditSettingsRepository;
    @Autowired private JournalEntryRepository journalEntryRepository;
    @Autowired private JournalLineRepository journalLineRepository;
    @Autowired private LedgerAccountRepository ledgerAccountRepository;
    @Autowired private LedgerBootstrapService ledgerBootstrapService;
    @Autowired private CustomerMergeService customerMergeService;

    @MockitoBean
    @SuppressWarnings("unused")
    private DomainMappingRepository domainMappingRepository;

    @MockitoBean
    private SaleRepository saleRepository;

    private Customer ann;
    private Customer otherShopCustomer;

    @BeforeEach
    void seed() {
        lineRepository.deleteAll();
        syncRepository.deleteAll();
        loyaltyTransactionRepository.deleteAll();
        walletTransactionRepository.deleteAll();
        creditTransactionRepository.deleteAll();
        creditAccountRepository.deleteAll();
        customerRepository.deleteAll();
        journalLineRepository.deleteAll();
        journalEntryRepository.deleteAll();
        ledgerAccountRepository.deleteAll();
        businessCreditSettingsRepository.deleteAll();
        businessRepository.deleteAll();
        when(saleRepository.findByIdAndBusinessId(anyString(), anyString())).thenReturn(Optional.empty());

        business(SHOP, "movement-shop");
        business(OTHER, "movement-other");
        ledgerBootstrapService.ensureStandardAccounts(SHOP);
        ann = customer(SHOP, "Ann");
        otherShopCustomer = customer(OTHER, "Bo");
    }

    // ---- writers ----------------------------------------------------------------------------

    @Test
    void everyWriterRecordsTheCustomerItsOriginAndTheSignedChange() {
        creditSaleDebtService.applyDebtForNewSale(SHOP, UUID.randomUUID().toString(), ann.getId(), new BigDecimal("100"));
        creditSaleDebtService.applyInboundArPayment(SHOP, account(ann).getId(), new BigDecimal("40"), null);
        walletLedgerService.topUpCashAtCounter(SHOP, ann.getId(), new BigDecimal("50"));
        walletLedgerService.applyWalletForCompletedSale(SHOP, UUID.randomUUID().toString(), ann.getId(),
                new BigDecimal("20"), BigDecimal.ZERO);
        BusinessCreditSettings s = businessCreditSettingsService.resolveForBusiness(SHOP);
        s.setLoyaltyPointsPerKes(BigDecimal.ONE);
        businessCreditSettingsRepository.save(s);
        loyaltyPointsService.applyAfterCompletedSale(SHOP, ann.getId(), UUID.randomUUID().toString(),
                new BigDecimal("30"), BigDecimal.ZERO, businessCreditSettingsService.resolveForBusiness(SHOP));

        List<CreditTransaction> credit = creditTransactionRepository.findAll();
        assertThat(credit).allSatisfy(t -> {
            assertThat(t.getCustomerId()).isEqualTo(ann.getId());
            assertThat(t.getOrigin()).isEqualTo(MovementOrigins.LOCAL);
        });
        assertThat(credit).extracting(t -> t.getDelta().toPlainString())
                .containsExactlyInAnyOrder("100.00", "-40.00");
        assertThat(walletTransactionRepository.findAll()).extracting(t -> t.getDelta().toPlainString())
                .containsExactlyInAnyOrder("50.00", "-20.00");
        assertThat(loyaltyTransactionRepository.findAll()).singleElement().satisfies(t -> {
            assertThat(t.getDelta()).isEqualTo(30);
            assertThat(t.getOrigin()).isEqualTo(MovementOrigins.LOCAL);
            assertThat(t.getCustomerId()).isEqualTo(ann.getId());
        });
        // The deltas add up to the stored totals.
        CreditAccount acc = account(ann);
        assertThat(acc.getBalanceOwed()).isEqualByComparingTo("60");
        assertThat(acc.getWalletBalance()).isEqualByComparingTo("30");
        assertThat(acc.getLoyaltyPoints()).isEqualTo(30);
    }

    @Test
    void aVoidRestoringATabPaidByOverpayRecordsAnIncrease() {
        // The one 'adjustment' that raises the tab: why the delta has to travel.
        String saleId = UUID.randomUUID().toString();
        creditSaleDebtService.applyDebtForNewSale(SHOP, UUID.randomUUID().toString(), ann.getId(), new BigDecimal("30"));
        walletLedgerService.applyWalletForCompletedSale(SHOP, saleId, ann.getId(), BigDecimal.ZERO, new BigDecimal("50"));
        walletLedgerService.reverseWalletEffectsForVoidedSale(SHOP, saleId, ann.getId());

        CreditTransaction restore = creditTransactionRepository.findAll().stream()
                .filter(t -> CreditTxnTypes.ADJUSTMENT.equals(t.getTxnType())).findFirst().orElseThrow();
        assertThat(restore.getAmount()).isEqualByComparingTo("30");
        assertThat(restore.getDelta()).isEqualByComparingTo("30");
        assertThat(account(ann).getBalanceOwed()).isEqualByComparingTo("30");
    }

    // ---- applying received rows -------------------------------------------------------------

    @Test
    void aReceivedRowIsAppliedOnceAndPostsNoJournal() {
        long journals = journalEntryRepository.count();
        ReceivedMovement debt = credit("debt", "100");

        assertThat(applyService.apply(SHOP, debt).result()).isEqualTo(Result.APPLIED);
        assertThat(applyService.apply(SHOP, debt).result()).isEqualTo(Result.ALREADY_HAD);

        assertThat(account(ann).getBalanceOwed()).isEqualByComparingTo("100");
        CreditTransaction row = creditTransactionRepository.findById(debt.id()).orElseThrow();
        assertThat(row.getOrigin()).isEqualTo(MovementOrigins.REMOTE);
        assertThat(row.getCreditAccountId()).isEqualTo(account(ann).getId());
        assertThat(journalEntryRepository.count()).isEqualTo(journals);
    }

    @Test
    void rowsArrivingOutOfOrderEndAtTheSameTotal() {
        assertThat(applyService.apply(SHOP, credit("payment", "-30")).result()).isEqualTo(Result.APPLIED);
        assertThat(account(ann).getBalanceOwed()).isEqualByComparingTo("-30");
        assertThat(applyService.apply(SHOP, credit("debt", "100")).result()).isEqualTo(Result.APPLIED);
        assertThat(account(ann).getBalanceOwed()).isEqualByComparingTo("70");
    }

    @Test
    void storeCreditSpentOnBothSidesGoesNegativeAndIsFlagged() {
        walletLedgerService.topUpCashAtCounter(SHOP, ann.getId(), new BigDecimal("50"));
        walletLedgerService.applyWalletForCompletedSale(SHOP, null, ann.getId(), new BigDecimal("50"), BigDecimal.ZERO);
        // The other side spent the same 50 while offline (D2): it really happened.
        assertThat(applyService.apply(SHOP, wallet(WalletTxnTypes.DEBIT_SALE, "-50", null)).result())
                .isEqualTo(Result.APPLIED);

        assertThat(account(ann).getWalletBalance()).isEqualByComparingTo("-50");
        assertThat(cutoverService.flagged(SHOP)).extracting(CreditAccount::getCustomerId).containsExactly(ann.getId());
        // Locally, spending below zero is still refused.
        assertThatThrownBy(() -> walletLedgerService.applyWalletForCompletedSale(
                SHOP, null, ann.getId(), new BigDecimal("1"), BigDecimal.ZERO))
                .isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void pointsSpentOnBothSidesGoNegative() {
        assertThat(applyService.apply(SHOP, loyalty("redeem", -40)).result()).isEqualTo(Result.APPLIED);
        assertThat(account(ann).getLoyaltyPoints()).isEqualTo(-40);
        assertThat(cutoverService.flagged(SHOP)).hasSize(1);
    }

    @Test
    void aTabPushedOverItsLimitByTheOtherSideIsAllowedAndFlagged() {
        CreditAccount acc = account(ann);
        acc.setCreditLimit(new BigDecimal("100"));
        creditAccountRepository.save(acc);

        assertThat(applyService.apply(SHOP, credit("debt", "150")).result()).isEqualTo(Result.APPLIED);

        assertThat(account(ann).getBalanceOwed()).isEqualByComparingTo("150");
        assertThat(cutoverService.flagged(SHOP)).hasSize(1);
    }

    @Test
    void aWalletRowWaitsForItsSaleThenApplies() {
        String saleId = UUID.randomUUID().toString();
        ReceivedMovement spend = wallet(WalletTxnTypes.DEBIT_SALE, "-20", saleId);

        assertThat(applyService.apply(SHOP, spend).result()).isEqualTo(Result.WAIT);
        assertThat(walletTransactionRepository.findById(spend.id())).isEmpty();
        assertThat(account(ann).getWalletBalance()).isEqualByComparingTo("0");

        when(saleRepository.findByIdAndBusinessId(eq(saleId), eq(SHOP))).thenReturn(Optional.of(new Sale()));
        assertThat(applyService.apply(SHOP, spend).result()).isEqualTo(Result.APPLIED);
        assertThat(account(ann).getWalletBalance()).isEqualByComparingTo("-20");
    }

    @Test
    void aRowForACustomerNotHereYetWaits() {
        ReceivedMovement m = new ReceivedMovement(UUID.randomUUID().toString(), "credit",
                UUID.randomUUID().toString(), null, "debt", new BigDecimal("5"), new BigDecimal("5"), Instant.now());
        assertThat(applyService.apply(SHOP, m).result()).isEqualTo(Result.WAIT);
        assertThat(creditTransactionRepository.findById(m.id())).isEmpty();
    }

    @Test
    void anotherShopCannotReachThisShopsCustomerOrRows() {
        ReceivedMovement intoAnn = credit("debt", "100");
        // Another business sending a row for this shop's customer: it is not their customer.
        assertThat(applyService.apply(OTHER, intoAnn).result()).isEqualTo(Result.WAIT);
        assertThat(account(ann).getBalanceOwed()).isEqualByComparingTo("0");

        assertThat(applyService.apply(SHOP, intoAnn).result()).isEqualTo(Result.APPLIED);
        // Same row id under the other shop's own customer: refused, and nothing changes.
        ReceivedMovement clash = new ReceivedMovement(intoAnn.id(), "credit", otherShopCustomer.getId(), null,
                "debt", new BigDecimal("1"), new BigDecimal("1"), Instant.now());
        assertThat(applyService.apply(OTHER, clash).result()).isEqualTo(Result.REFUSED);
        assertThat(creditAccountRepository.findByCustomerIdAndBusinessId(otherShopCustomer.getId(), OTHER)
                .map(CreditAccount::getBalanceOwed).orElse(BigDecimal.ZERO)).isEqualByComparingTo("0");
        assertThat(creditTransactionRepository.findById(intoAnn.id()).orElseThrow().getBusinessId()).isEqualTo(SHOP);
    }

    @Test
    void malformedRowsAreRefused() {
        assertThat(applyService.apply(SHOP, new ReceivedMovement(UUID.randomUUID().toString(), "gift", ann.getId(),
                null, "x", null, BigDecimal.ONE, Instant.now())).result()).isEqualTo(Result.REFUSED);
        assertThat(applyService.apply(SHOP, new ReceivedMovement(UUID.randomUUID().toString(), "loyalty", ann.getId(),
                null, "earn", null, new BigDecimal("1.5"), Instant.now())).result()).isEqualTo(Result.REFUSED);
        assertThat(applyService.apply(SHOP, new ReceivedMovement(UUID.randomUUID().toString(), "credit", ann.getId(),
                null, "debt", null, null, Instant.now())).result()).isEqualTo(Result.REFUSED);
    }

    // ---- cut-over ---------------------------------------------------------------------------

    @Test
    void cutOverComparesSettlesAndStartsMovementSync() {
        Customer cy = customer(SHOP, "Cy");
        // Online: Ann owes 100 (changed long ago); Cy has 30 wallet (changed now).
        CreditAccount a = account(ann);
        a.setBalanceOwed(new BigDecimal("100"));
        a.setLastActivityAt(Instant.parse("2026-01-01T00:00:00Z"));
        creditAccountRepository.save(a);
        CreditAccount c = account(cy);
        c.setWalletBalance(new BigDecimal("30"));
        c.setLastActivityAt(Instant.now());
        creditAccountRepository.save(c);

        cutoverService.start(SHOP, "owner");
        assertThatThrownBy(() -> cutoverService.tillApplied(SHOP, TILL)).isInstanceOf(ResponseStatusException.class);

        // Till: Ann owes 160 (a tab sale offline yesterday), Cy has no wallet.
        cutoverService.receiveSnapshot(SHOP, TILL, Instant.now(), List.of(
                new CustomerMovementCutoverService.TillTotals(ann.getId(), new BigDecimal("160"), BigDecimal.ZERO, 0,
                        Instant.parse("2026-12-03T10:00:00Z")),
                new CustomerMovementCutoverService.TillTotals(cy.getId(), BigDecimal.ZERO, BigDecimal.ZERO, 0, null)));

        List<CustomerMovementCutoverLine> lines = cutoverService.lines(SHOP);
        assertThat(lines).hasSize(2);
        assertThat(line(lines, ann).getSuggestedSide()).isEqualTo("till");
        assertThat(line(lines, cy).getSuggestedSide()).isEqualTo("cloud");

        // A cloud movement after the cut stands through the adjustment.
        creditSaleDebtService.applyInboundArPayment(SHOP, a.getId(), new BigDecimal("10"), null);

        assertThatThrownBy(() -> cutoverService.resolve(SHOP, "owner",
                List.of(new CustomerMovementCutoverService.Choice(ann.getId(), "till"))))
                .isInstanceOf(ResponseStatusException.class);
        cutoverService.resolve(SHOP, "owner", List.of(
                new CustomerMovementCutoverService.Choice(ann.getId(), "till"),
                new CustomerMovementCutoverService.Choice(cy.getId(), "cloud")));

        // Online now holds the till's 160, less the 10 paid online after the cut.
        assertThat(account(ann).getBalanceOwed()).isEqualByComparingTo("150");
        CreditTransaction adj = creditTransactionRepository.findAll().stream()
                .filter(t -> CreditTxnTypes.CUTOVER.equals(t.getTxnType())).findFirst().orElseThrow();
        assertThat(adj.getOrigin()).isEqualTo(MovementOrigins.CUTOVER);
        assertThat(adj.getDelta()).isEqualByComparingTo("60");

        // The till must raise Cy's wallet to the online 30.
        assertThat(cutoverService.tillAdjustments(SHOP)).singleElement().satisfies(t -> {
            assertThat(t.customerId()).isEqualTo(cy.getId());
            assertThat(t.walletDelta()).isEqualByComparingTo("30");
            assertThat(t.owedDelta()).isEqualByComparingTo("0");
        });

        assertThatThrownBy(() -> cutoverService.requireActive(SHOP, TILL)).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> cutoverService.tillApplied(SHOP, "another-pc")).isInstanceOf(ResponseStatusException.class);
        cutoverService.tillApplied(SHOP, TILL);
        cutoverService.tillApplied(SHOP, TILL); // repeated confirmation is fine
        CustomerMovementSync s = cutoverService.requireActive(SHOP, TILL);
        assertThatThrownBy(() -> cutoverService.requireActive(SHOP, "another-pc")).isInstanceOf(ResponseStatusException.class);

        // What travels online -> till: rows made online since the cut, not the cut-over adjustment.
        List<ReceivedMovement> out = exchangeService.localAfter(SHOP, s.getCloudFloorAt(), null, null, 100);
        assertThat(out).singleElement().satisfies(m -> {
            assertThat(m.txnType()).isEqualTo(CreditTxnTypes.PAYMENT);
            assertThat(m.delta()).isEqualByComparingTo("-10");
            assertThat(m.customerId()).isEqualTo(ann.getId());
        });
        // A cursor past it returns nothing.
        assertThat(exchangeService.localAfter(SHOP, s.getCloudFloorAt(), out.get(0).createdAt(), out.get(0).id(), 100))
                .isEmpty();
    }

    @Test
    void comparingAgainWithNothingDifferentSettlesAtOnce() {
        cutoverService.start(SHOP, "owner");
        CustomerMovementSync s = cutoverService.receiveSnapshot(SHOP, TILL, Instant.now(), List.of());
        assertThat(s.getStatus()).isEqualTo(CustomerMovementSync.RESOLVED);
        assertThat(cutoverService.tillApplied(SHOP, TILL).getStatus()).isEqualTo(CustomerMovementSync.ACTIVE);
    }

    @Test
    void aSnapshotNobodyAskedForIsRefused() {
        assertThatThrownBy(() -> cutoverService.receiveSnapshot(SHOP, TILL, Instant.now(), List.of()))
                .isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void theTillsSideOfTheCutOverIsWrittenOnce() {
        creditSaleDebtService.applyDebtForNewSale(SHOP, UUID.randomUUID().toString(), ann.getId(), new BigDecimal("40"));
        CustomerMovementExchangeService.TillSnapshot snap = exchangeService.takeTillSnapshot(SHOP);
        assertThat(snap.customers()).singleElement().satisfies(t -> assertThat(t.owed()).isEqualByComparingTo("40"));
        assertThat(exchangeService.movementMode(SHOP)).isTrue();
        // A sale after the cut travels; the one before it does not.
        creditSaleDebtService.applyDebtForNewSale(SHOP, UUID.randomUUID().toString(), ann.getId(), new BigDecimal("5"));
        assertThat(exchangeService.unsyncedLocal(SHOP, snap.takenAt(), 100))
                .singleElement().satisfies(m -> assertThat(m.delta()).isEqualByComparingTo("5"));

        CustomerMovementCutoverService.TillAdjustment adj = new CustomerMovementCutoverService.TillAdjustment(
                "line-1", ann.getId(), new BigDecimal("-15"), new BigDecimal("8"), 3,
                UUID.randomUUID().toString(), UUID.randomUUID().toString(), UUID.randomUUID().toString());
        Instant cloudFloor = Instant.now();
        assertThat(exchangeService.applyTillCutover(SHOP, snap.takenAt(), cloudFloor, List.of(adj))).isTrue();
        assertThat(exchangeService.applyTillCutover(SHOP, snap.takenAt(), cloudFloor, List.of(adj))).isFalse();

        CreditAccount acc = account(ann);
        assertThat(acc.getBalanceOwed()).isEqualByComparingTo("30");
        assertThat(acc.getWalletBalance()).isEqualByComparingTo("8");
        assertThat(acc.getLoyaltyPoints()).isEqualTo(3);
        assertThat(syncRepository.findById(SHOP).orElseThrow().getStatus()).isEqualTo(CustomerMovementSync.ACTIVE);
        // The adjustment never travels.
        assertThat(exchangeService.unsyncedLocal(SHOP, snap.takenAt(), 100)).hasSize(1);
    }

    @Test
    void theTillWaitsForACustomerItHasNotReceivedYet() {
        CustomerMovementExchangeService.TillSnapshot snap = exchangeService.takeTillSnapshot(SHOP);
        CustomerMovementCutoverService.TillAdjustment adj = new CustomerMovementCutoverService.TillAdjustment(
                "line-1", UUID.randomUUID().toString(), BigDecimal.ONE, BigDecimal.ZERO, 0,
                UUID.randomUUID().toString(), UUID.randomUUID().toString(), UUID.randomUUID().toString());
        assertThat(exchangeService.applyTillCutover(SHOP, snap.takenAt(), Instant.now(), List.of(adj))).isFalse();
        assertThat(syncRepository.findById(SHOP).orElseThrow().getStatus()).isEqualTo(CustomerMovementSync.COMPARED);
    }

    @Test
    void theSyncedMarkIsKeptToTheTillsOwnBusiness() {
        creditSaleDebtService.applyDebtForNewSale(SHOP, UUID.randomUUID().toString(), ann.getId(), new BigDecimal("5"));
        CreditTransaction row = creditTransactionRepository.findAll().get(0);
        exchangeService.markSynced(OTHER, "credit", row.getId(), Instant.now());
        assertThat(creditTransactionRepository.findById(row.getId()).orElseThrow().getSyncedAt()).isNull();
        exchangeService.markSynced(SHOP, "credit", row.getId(), Instant.now());
        assertThat(creditTransactionRepository.findById(row.getId()).orElseThrow().getSyncedAt()).isNotNull();
    }

    @Test
    void theTillWillNotFinishAgainstAnotherSnapshot() {
        CustomerMovementExchangeService.TillSnapshot snap = exchangeService.takeTillSnapshot(SHOP);
        assertThat(exchangeService.applyTillCutover(SHOP, snap.takenAt().minusSeconds(5), Instant.now(), List.of()))
                .isFalse();
        assertThat(syncRepository.findById(SHOP).orElseThrow().getStatus()).isEqualTo(CustomerMovementSync.COMPARED);
    }

    @Test
    void comparingAgainWhileActiveStillLetsThePcDrainItsMovements() {
        cutoverService.start(SHOP, "owner");
        cutoverService.receiveSnapshot(SHOP, TILL, Instant.now(), List.of());
        cutoverService.tillApplied(SHOP, TILL);

        cutoverService.start(SHOP, "owner");

        CustomerMovementSync s = cutoverService.requireActive(SHOP, TILL);
        assertThat(s.getStatus()).isEqualTo(CustomerMovementSync.REQUESTED);
        assertThatThrownBy(() -> cutoverService.requireActive(SHOP, "another-pc")).isInstanceOf(ResponseStatusException.class);
        // Once its new snapshot is in, movements wait for the owner's choice again.
        cutoverService.receiveSnapshot(SHOP, TILL, Instant.now(), List.of(
                new CustomerMovementCutoverService.TillTotals(ann.getId(), BigDecimal.TEN, BigDecimal.ZERO, 0, null)));
        assertThatThrownBy(() -> cutoverService.requireActive(SHOP, TILL)).isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void moneyLeftOnAMergedAwayCustomerIsListedForTheOwner() {
        assertThat(applyService.apply(SHOP, credit("debt", "12")).result()).isEqualTo(Result.APPLIED);
        ann.setDeletedAt(Instant.now());
        customerRepository.save(ann);
        assertThat(cutoverService.flagged(SHOP)).extracting(CreditAccount::getCustomerId).containsExactly(ann.getId());
    }

    // ---- merge (D5) -------------------------------------------------------------------------

    @Test
    void anOnlineMergeIsRecordedAsMovementsSoTheTillFollows() {
        Customer dup = customer(SHOP, "Ann (dup)");
        creditSaleDebtService.applyDebtForNewSale(SHOP, UUID.randomUUID().toString(), ann.getId(), new BigDecimal("10"));
        creditSaleDebtService.applyDebtForNewSale(SHOP, UUID.randomUUID().toString(), dup.getId(), new BigDecimal("25"));
        walletLedgerService.topUpCashAtCounter(SHOP, dup.getId(), new BigDecimal("7"));

        customerMergeService.merge(SHOP, ann.getId(), List.of(dup.getId()), "owner");

        assertThat(account(ann).getBalanceOwed()).isEqualByComparingTo("35");
        List<CreditTransaction> merge = creditTransactionRepository.findAll().stream()
                .filter(t -> CreditTxnTypes.MERGE.equals(t.getTxnType())).toList();
        assertThat(merge).extracting(t -> t.getCustomerId() + " " + t.getDelta().toPlainString())
                .containsExactlyInAnyOrder(dup.getId() + " -25.00", ann.getId() + " 25.00");
        assertThat(merge).allSatisfy(t -> assertThat(t.getOrigin()).isEqualTo(MovementOrigins.LOCAL));
        assertThat(walletTransactionRepository.findAll().stream()
                .filter(t -> WalletTxnTypes.MERGE.equals(t.getTxnType()))
                .map(t -> t.getDelta().toPlainString()).toList())
                .containsExactlyInAnyOrder("-7.00", "7.00");

        // A merge row's id cannot be replayed into another shop.
        CustomerMovementApplyService.Outcome o = applyService.apply(OTHER, new ReceivedMovement(
                merge.get(0).getId(), "credit", otherShopCustomer.getId(), null, "merge", BigDecimal.ONE,
                BigDecimal.ONE, Instant.now()));
        assertThat(o.result()).isEqualTo(Result.REFUSED);
    }

    // ---- helpers ----------------------------------------------------------------------------

    private ReceivedMovement credit(String type, String delta) {
        BigDecimal d = new BigDecimal(delta);
        return new ReceivedMovement(UUID.randomUUID().toString(), "credit", ann.getId(), null, type, d.abs(), d,
                Instant.now());
    }

    private ReceivedMovement wallet(String type, String delta, String saleId) {
        BigDecimal d = new BigDecimal(delta);
        return new ReceivedMovement(UUID.randomUUID().toString(), "wallet", ann.getId(), saleId, type, d.abs(), d,
                Instant.now());
    }

    private ReceivedMovement loyalty(String type, int delta) {
        return new ReceivedMovement(UUID.randomUUID().toString(), "loyalty", ann.getId(), null, type,
                BigDecimal.valueOf(delta), BigDecimal.valueOf(delta), Instant.now());
    }

    private static CustomerMovementCutoverLine line(List<CustomerMovementCutoverLine> lines, Customer c) {
        return lines.stream().filter(l -> l.getCustomerId().equals(c.getId())).findFirst().orElseThrow();
    }

    private CreditAccount account(Customer c) {
        return creditAccountRepository.findByCustomerIdAndBusinessId(c.getId(), c.getBusinessId()).orElseThrow();
    }

    private void business(String id, String slug) {
        Business b = new Business();
        b.setId(id);
        b.setName(slug);
        b.setSlug(slug);
        businessRepository.save(b);
    }

    private Customer customer(String businessId, String name) {
        Customer c = new Customer();
        c.setBusinessId(businessId);
        c.setName(name);
        customerRepository.save(c);
        CreditAccount acc = new CreditAccount();
        acc.setBusinessId(businessId);
        acc.setCustomerId(c.getId());
        creditAccountRepository.save(acc);
        return c;
    }
}
