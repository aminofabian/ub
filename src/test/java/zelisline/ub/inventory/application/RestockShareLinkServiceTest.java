package zelisline.ub.inventory.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;

import zelisline.ub.tenancy.application.TenantPublicOriginService;

class RestockShareLinkServiceTest {

    @Test
    void linkForRun_usesShopOriginAndVerifiesAsThatRun() {
        TenantPublicOriginService origin = mock(TenantPublicOriginService.class);
        when(origin.originFor("business-1")).thenReturn("https://palmart.co.ke");
        RestockShareToken tokens = new RestockShareToken("secret");
        RestockShareLinkService service = new RestockShareLinkService(tokens, origin);

        RestockShareLinkService.RestockShareLink link = service.linkForRun("business-1", "run-1");

        assertThat(link.url()).startsWith("https://palmart.co.ke/api/v1/public/restock/");
        assertThat(link.url()).doesNotContain("token=");
        String token = link.url().substring(link.url().lastIndexOf('/') + 1);
        assertThat(tokens.verify(token).orElseThrow().runId()).isEqualTo("run-1");
        assertThat(link.expiresAt()).isAfter(java.time.Instant.now());
    }
}
