package zelisline.ub.transport.application;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import lombok.RequiredArgsConstructor;
import zelisline.ub.tenancy.api.dto.StoreTypeCodes;
import zelisline.ub.tenancy.application.TenancyService;

/**
 * Whether this business runs transport at all (transport scope §3.1). A retail tenant cannot call
 * the transport endpoints, and a transport tenant is not asked to pretend it has shelves.
 *
 * <p>Every transport surface checks this, so the answer never depends on what the sidebar happened
 * to render.
 */
@Component
@RequiredArgsConstructor
public class TransportGate {

    private final TenancyService tenancyService;

    public boolean isEnabled(String businessId) {
        return StoreTypeCodes.isTransportBusiness(tenancyService.currentStoreTypesForTenant(businessId));
    }

    public void requireEnabled(String businessId) {
        if (!isEnabled(businessId)) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN, "Transport is not one of this business's formats.");
        }
    }
}
