package zelisline.ub.tenancy.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;

import zelisline.ub.tenancy.domain.Business;
import zelisline.ub.tenancy.domain.DomainMapping;
import zelisline.ub.tenancy.repository.BusinessRepository;
import zelisline.ub.tenancy.repository.DomainMappingRepository;

class TenantPublicOriginServiceTest {

    private final BusinessRepository businessRepository = mock(BusinessRepository.class);
    private final DomainMappingRepository domainRepository = mock(DomainMappingRepository.class);
    private final TenantPublicOriginService service = new TenantPublicOriginService(
            businessRepository, domainRepository, "https://kiosk.ke/", "kiosk.ke");

    @Test
    void prefersTheActivePrimaryShopDomain() {
        DomainMapping primary = mapping("palmart.co.ke", true, true);
        DomainMapping old = mapping("old.palmart.co.ke", false, true);
        when(domainRepository.findByBusinessIdAndDeletedAtIsNull("business-1"))
                .thenReturn(List.of(old, primary));

        assertThat(service.originFor("business-1")).isEqualTo("https://palmart.co.ke");
    }

    @Test
    void fallsBackToTheSlugThenPlatformBaseUrl() {
        when(domainRepository.findByBusinessIdAndDeletedAtIsNull("business-1"))
                .thenReturn(List.of());
        Business business = new Business();
        business.setId("business-1");
        business.setSlug("palmart");
        when(businessRepository.findById("business-1")).thenReturn(Optional.of(business));

        assertThat(service.originFor("business-1")).isEqualTo("https://palmart.kiosk.ke");

        TenantPublicOriginService noSuffix = new TenantPublicOriginService(
                businessRepository, domainRepository, "https://kiosk.ke/", "");
        assertThat(noSuffix.originFor("business-1")).isEqualTo("https://kiosk.ke");
    }

    private static DomainMapping mapping(String host, boolean primary, boolean active) {
        DomainMapping mapping = new DomainMapping();
        mapping.setBusinessId("business-1");
        mapping.setDomain(host);
        mapping.setPrimary(primary);
        mapping.setActive(active);
        mapping.setStatus(zelisline.ub.tenancy.domain.DomainStatus.ACTIVE);
        mapping.setVerifiedAt(Instant.now());
        return mapping;
    }
}
