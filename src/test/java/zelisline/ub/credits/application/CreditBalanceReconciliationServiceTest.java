package zelisline.ub.credits.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import zelisline.ub.credits.domain.CreditAccount;
import zelisline.ub.credits.repository.CreditAccountRepository;
import zelisline.ub.credits.repository.CreditTransactionRepository;
import zelisline.ub.credits.repository.LoyaltyTransactionRepository;
import zelisline.ub.credits.repository.WalletTransactionRepository;
import zelisline.ub.finance.application.LedgerBalanceQuery;

@ExtendWith(MockitoExtension.class)
class CreditBalanceReconciliationServiceTest {

    @Mock
    private CreditAccountRepository accountRepository;
    @Mock
    private CreditTransactionRepository creditTransactionRepository;
    @Mock
    private WalletTransactionRepository walletTransactionRepository;
    @Mock
    private LoyaltyTransactionRepository loyaltyTransactionRepository;
    @Mock
    private LedgerBalanceQuery ledgerBalanceQuery;
    @InjectMocks
    private CreditBalanceReconciliationService service;

    @Test
    void reportFlagsMovementDriftAndLegacyDeltaGaps() {
        CreditAccount drifted = account("a-drift", "c1", "40.00", "0", 0);
        CreditAccount legacyGap = account("a-legacy", "c2", "99.00", "20.00", 10);
        when(accountRepository.findByBusinessIdOrderById("biz")).thenReturn(List.of(drifted, legacyGap));
        when(creditTransactionRepository.sumDeltaAndCountMissingForBusiness("biz"))
                .thenReturn(List.of(
                        new Object[] {"a-drift", new BigDecimal("50.00"), 0L},
                        new Object[] {"a-legacy", new BigDecimal("50.00"), 1L}));
        when(walletTransactionRepository.sumDeltaAndCountMissingForBusiness("biz"))
                .thenReturn(List.<Object[]>of(new Object[] {"a-legacy", new BigDecimal("20.00"), 0L}));
        when(loyaltyTransactionRepository.sumDeltaAndCountMissingForBusiness("biz"))
                .thenReturn(List.<Object[]>of(new Object[] {"a-legacy", 10L, 0L}));
        when(ledgerBalanceQuery.creditBalance(eq("biz"), anyCollection()))
                .thenReturn(BigDecimal.ZERO);

        CreditBalanceReconciliationService.Report report = service.report("biz");

        assertThat(report.accountsChecked()).isEqualTo(2);
        assertThat(report.accountsWithDrift()).isEqualTo(1);
        assertThat(report.accountsWithLegacyDeltaGaps()).isEqualTo(1);
        assertThat(report.legacyDeltaGapRows()).isEqualTo(1);
        assertThat(report.accounts().get(0).movementDrift()).isTrue();
        assertThat(report.accounts().get(1).movementDrift()).isFalse();
        assertThat(report.accounts().get(1).missingDeltaRows()).isEqualTo(1);
        assertThat(report.totalOwed()).isEqualByComparingTo("139.00");
    }

    @Test
    void scheduledPathStampsTheReconciledTimestamp() {
        CreditAccount account = account("a1", "c1", "0", "0", 0);
        when(accountRepository.findByBusinessIdForUpdate("biz")).thenReturn(List.of(account));
        when(creditTransactionRepository.sumDeltaAndCountMissingForBusiness("biz")).thenReturn(List.of());
        when(walletTransactionRepository.sumDeltaAndCountMissingForBusiness("biz")).thenReturn(List.of());
        when(loyaltyTransactionRepository.sumDeltaAndCountMissingForBusiness("biz")).thenReturn(List.of());
        when(ledgerBalanceQuery.creditBalance(eq("biz"), anyCollection())).thenReturn(BigDecimal.ZERO);

        CreditBalanceReconciliationService.Report report = service.reconcileBusiness("biz");

        assertThat(report.accountsWithDrift()).isZero();
        assertThat(account.getBalancesReconciledAt()).isNotNull();
        verify(accountRepository).save(account);
    }

    private static CreditAccount account(
            String id, String customerId, String owed, String wallet, int points) {
        CreditAccount a = new CreditAccount();
        a.setId(id);
        a.setBusinessId("biz");
        a.setCustomerId(customerId);
        a.setBalanceOwed(new BigDecimal(owed));
        a.setWalletBalance(new BigDecimal(wallet));
        a.setLoyaltyPoints(points);
        return a;
    }
}
