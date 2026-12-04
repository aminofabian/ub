package zelisline.ub.desktop.license;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import zelisline.ub.desktop.application.DesktopSetupService;
import zelisline.ub.tenancy.domain.Business;
import zelisline.ub.tenancy.repository.BusinessRepository;

/** A licence key is verified completely before it is stored (ADR 0073). */
class DesktopLicenseInstallerTest {

    private static final String BIZ = "local-biz";
    private static final String NAME = "Palmart Ruiru";

    private final LicenseService licenseService = mock(LicenseService.class);
    private final BusinessRepository businessRepository = mock(BusinessRepository.class);
    private final DesktopSetupService setupService = mock(DesktopSetupService.class);
    private final DesktopLicenseKeySyncer keySyncer = mock(DesktopLicenseKeySyncer.class);
    private final DesktopLicenseInstaller installer =
        new DesktopLicenseInstaller(licenseService, businessRepository, setupService, keySyncer);
    private Business business;

    @BeforeEach
    void setUp() {
        business = new Business();
        business.setId(BIZ);
        business.setName(NAME);
        business.setSettings("{\"desktop\":{\"mode\":\"till\"},\"other\":1}");
        when(setupService.getDesktopBusinessId()).thenReturn(BIZ);
        when(businessRepository.findByIdAndDeletedAtIsNull(BIZ)).thenReturn(Optional.of(business));
    }

    @Test
    void badSignatureIsRetriedOnceAfterAKeySyncThenRejected() {
        when(licenseService.decodeAndVerify("bad")).thenReturn(null);

        assertThatThrownBy(() -> installer.install(" bad "))
            .isInstanceOfSatisfying(ResponseStatusException.class,
                e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));

        verify(keySyncer, times(1)).syncNow();
        verify(licenseService, times(2)).decodeAndVerify("bad");
        verify(businessRepository, never()).save(any());
    }

    @Test
    void aKeyForAnotherMachineOrShopIsNotStored() {
        when(licenseService.decodeAndVerify("tok")).thenReturn(payload());
        when(licenseService.checkStatus("tok", NAME))
            .thenReturn(LicenseStatus.invalid("This licence is for a different computer."));

        assertThatThrownBy(() -> installer.install("tok"))
            .isInstanceOfSatisfying(ResponseStatusException.class, e -> {
                assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
                assertThat(e.getReason()).contains("different computer");
            });
        verify(businessRepository, never()).save(any());
        verify(keySyncer, never()).syncNow();
    }

    @Test
    void aValidKeyIsStoredInTheDesktopSettings() throws Exception {
        when(licenseService.decodeAndVerify("tok")).thenReturn(payload());
        Instant exp = Instant.now().plus(30, ChronoUnit.DAYS);
        when(licenseService.checkStatus("tok", NAME)).thenReturn(LicenseStatus.valid("starter", exp, 30));

        LicenseStatus status = installer.install("  tok\n");

        assertThat(status.state()).isNotEqualTo("invalid");
        verify(businessRepository).save(business);
        JsonNode root = new ObjectMapper().readTree(business.getSettings());
        assertThat(root.path("desktop").path("licenseKey").asText()).isEqualTo("tok");
        assertThat(root.path("desktop").path("mode").asText()).isEqualTo("till");
        assertThat(root.path("other").asInt()).isEqualTo(1);
    }

    @Test
    void anUnconfiguredTillCannotInstall() {
        when(setupService.getDesktopBusinessId()).thenReturn("");
        assertThatThrownBy(() -> installer.install("tok"))
            .isInstanceOfSatisfying(ResponseStatusException.class,
                e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));
        verify(businessRepository, never()).save(any());
    }

    private static LicensePayload payload() {
        return new LicensePayload(NAME, "starter", Instant.now(), null, "f".repeat(64));
    }
}
