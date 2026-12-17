package zelisline.ub.tenancy.application;

import java.util.Locale;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import zelisline.ub.tenancy.domain.Business;
import zelisline.ub.tenancy.domain.DomainMapping;
import zelisline.ub.tenancy.repository.BusinessRepository;
import zelisline.ub.tenancy.repository.DomainMappingRepository;

/**
 * The public origin a shop's own links should use.
 *
 * <p>Prefer the active primary domain mapping (a custom domain such as
 * {@code palmart.co.ke}), then configured platform subdomain, then the
 * configured frontend base URL. This is used by server-generated messages
 * which have no browser request from which to read the host.
 */
@Service
public class TenantPublicOriginService {

    private final BusinessRepository businessRepository;
    private final DomainMappingRepository domainMappingRepository;
    private final String frontendBaseUrl;
    private final String slugDomainSuffix;

    public TenantPublicOriginService(
            BusinessRepository businessRepository,
            DomainMappingRepository domainMappingRepository,
            @Value("${app.public.frontend-base-url:http://localhost:3000}")
                    String frontendBaseUrl,
            @Value("${app.tenancy.slug-domain-suffix:}") String slugDomainSuffix
    ) {
        this.businessRepository = businessRepository;
        this.domainMappingRepository = domainMappingRepository;
        this.frontendBaseUrl = frontendBaseUrl == null
                ? "http://localhost:3000"
                : frontendBaseUrl.trim().replaceAll("/+$", "");
        this.slugDomainSuffix = slugDomainSuffix == null
                ? ""
                : slugDomainSuffix.trim().toLowerCase(Locale.ROOT);
    }

    public String originFor(String businessId) {
        String host = primaryHost(businessId);
        if (host == null || host.isBlank()) {
            return frontendBaseUrl;
        }
        boolean local = host.contains("localhost") || host.endsWith(".localhost")
                || "127.0.0.1".equals(host) || "::1".equals(host);
        return (local ? "http" : "https") + "://" + host;
    }

    private String primaryHost(String businessId) {
        String mapped = domainMappingRepository.findByBusinessIdAndDeletedAtIsNull(businessId).stream()
                .filter(d -> d.isPrimary() && d.isActive() && d.getDeletedAt() == null)
                .map(DomainMapping::getDomain)
                .filter(value -> value != null && !value.isBlank())
                .findFirst()
                .map(value -> value.trim().toLowerCase(Locale.ROOT))
                .orElse(null);
        if (mapped != null) {
            return mapped;
        }
        if (slugDomainSuffix.isBlank()) {
            return null;
        }
        Business business = businessRepository.findById(businessId).orElse(null);
        if (business == null || business.getSlug() == null || business.getSlug().isBlank()) {
            return null;
        }
        return business.getSlug().trim().toLowerCase(Locale.ROOT) + "." + slugDomainSuffix;
    }
}
