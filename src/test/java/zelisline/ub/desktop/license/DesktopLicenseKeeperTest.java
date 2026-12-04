package zelisline.ub.desktop.license;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

import org.junit.jupiter.api.Test;

import zelisline.ub.desktop.application.DesktopSetupService;
import zelisline.ub.tenancy.domain.Business;
import zelisline.ub.tenancy.repository.BusinessRepository;

class DesktopLicenseKeeperTest {

    private static final Instant NOW = Instant.now();

    @Test
    void keepsAPaidKeyWhenTheBackupHasNoneOrAWorseOne() {
        LicenseStatus paid = LicenseStatus.valid("pro", NOW.plus(Duration.ofDays(365)), 365);

        assertThat(DesktopLicenseKeeper.shouldKeep(paid, null)).isTrue();
        assertThat(DesktopLicenseKeeper.shouldKeep(paid, LicenseStatus.trialActive(20))).isTrue();
        assertThat(DesktopLicenseKeeper.shouldKeep(paid, LicenseStatus.expired("pro", NOW.minus(Duration.ofDays(1))))).isTrue();
        assertThat(DesktopLicenseKeeper.shouldKeep(paid, LicenseStatus.valid("pro", NOW.plus(Duration.ofDays(30)), 30))).isTrue();
    }

    @Test
    void leavesTheRestoredKeyWhenItLastsAtLeastAsLong() {
        LicenseStatus paid = LicenseStatus.valid("pro", NOW.plus(Duration.ofDays(30)), 30);

        assertThat(DesktopLicenseKeeper.shouldKeep(paid, LicenseStatus.valid("pro", NOW.plus(Duration.ofDays(30)), 30))).isFalse();
        assertThat(DesktopLicenseKeeper.shouldKeep(paid, LicenseStatus.valid("pro", NOW.plus(Duration.ofDays(90)), 90))).isFalse();
    }

    @Test
    void reinstallsThePaidKeyAfterARestoreThatDroppedIt() {
        DesktopSetupService setup = mock(DesktopSetupService.class);
        BusinessRepository businesses = mock(BusinessRepository.class);
        LicenseService licenses = mock(LicenseService.class);
        DesktopLicenseInstaller installer = mock(DesktopLicenseInstaller.class);
        Business shop = new Business();
        shop.setName("Palmart");
        shop.setSettings("{\"desktop\":{}}");
        when(setup.getDesktopBusinessId()).thenReturn("biz-1");
        when(businesses.findByIdAndDeletedAtIsNull("biz-1")).thenReturn(Optional.of(shop));
        when(licenses.checkStatus("paid-key", "Palmart"))
                .thenReturn(LicenseStatus.valid("pro", NOW.plus(Duration.ofDays(365)), 365));

        new DesktopLicenseKeeper(setup, businesses, licenses, installer).keepAfterRestore("paid-key");

        verify(installer).install("paid-key");
    }

    @Test
    void doesNothingWhenThereWasNoKeyBeforeTheRestore() {
        DesktopLicenseInstaller installer = mock(DesktopLicenseInstaller.class);
        new DesktopLicenseKeeper(mock(DesktopSetupService.class), mock(BusinessRepository.class),
                mock(LicenseService.class), installer).keepAfterRestore(null);

        verify(installer, never()).install(anyString());
    }
}
