package zelisline.ub.inventory.application;

import java.time.Duration;
import java.time.Instant;

import org.springframework.stereotype.Service;

import lombok.RequiredArgsConstructor;
import zelisline.ub.tenancy.application.TenantPublicOriginService;

/**
 * Builds the PDF link that goes into the daily restock WhatsApp/SMS message.
 *
 * <p>The daily list belongs to the shop, so the link uses the shop's active
 * primary host (for example {@code palmart.co.ke}) rather than the platform
 * URL. That host proxies {@code /api/v1/public/**} to the API. The link is
 * minted for 48 hours: long enough to open the next morning, short enough
 * that yesterday's list does not remain an open door forever.
 */
@Service
@RequiredArgsConstructor
public class RestockShareLinkService {

    public static final String PUBLIC_PDF_PATH = "/api/v1/public/restock/";
    static final Duration LINK_TTL = Duration.ofHours(48);

    private final RestockShareToken shareToken;
    private final TenantPublicOriginService publicOriginService;

    public RestockShareLink linkForRun(String businessId, String runId) {
        Instant expiresAt = Instant.now().plus(LINK_TTL);
        String token = shareToken.issue(runId, expiresAt);
        return new RestockShareLink(
                publicOriginService.originFor(businessId) + PUBLIC_PDF_PATH + token, expiresAt);
    }

    public record RestockShareLink(String url, Instant expiresAt) {}
}
