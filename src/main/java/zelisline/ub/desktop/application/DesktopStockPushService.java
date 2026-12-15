package zelisline.ub.desktop.application;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.server.ResponseStatusException;

import zelisline.ub.desktop.api.dto.InventoryMovementPushAck;
import zelisline.ub.desktop.api.dto.InventoryMovementPushRequest;
import zelisline.ub.purchasing.domain.StockMovement;
import zelisline.ub.purchasing.repository.StockMovementRepository;

/**
 * Desktop half of the standalone stock-action sync.
 *
 * <p>The existing cloud→till movement stream keeps the till in step with online
 * and other-till activity, but the reverse was missing: a stock-level edit,
 * stock-take result or spoilage recorded on the till never reached the online
 * shop. After the one-time {@code stock-reconcile} baseline, every standalone
 * local movement is posted once. Sales, supplies and transfers have their own
 * paths and are excluded by {@link DesktopStockActionRules}.
 *
 * <p>Retries are safe: the cloud keys the movement by the till's id and returns
 * the accepted/rejected ids. Only accepted movements are stamped, so a network
 * failure, a restart or a second flush cannot duplicate a stock change.
 */
@Service
@Profile("desktop")
@RequiredArgsConstructor
public class DesktopStockPushService {

    private static final Logger log = LoggerFactory.getLogger(DesktopStockPushService.class);

    private static final int BATCH_MAX = 200;

    private final StockMovementRepository stockMovementRepository;
    private final CloudSyncSession cloudSyncSession;
    private final RestClient.Builder restClientBuilder;
    private final DesktopStockCursor stockCursor;

    @Value("${app.desktop.business-id:}")
    private String desktopBusinessId;

    /**
     * Push up to one page of standalone local stock actions. Returns the
     * number stamped; pending rows stay for the next flush.
     */
    public int pushPending() {
        String localId = desktopBusinessId == null ? "" : desktopBusinessId.trim();
        CloudSyncSession.Session mapping = cloudSyncSession.load().orElse(null);
        if (mapping == null || localId.isEmpty()) {
            return 0;
        }
        Optional<Instant> baseline = stockCursor.reconciledAt();
        if (baseline.isEmpty()) {
            // The one-time reconcile has not run yet; adopting the till's full
            // stock is the first step, not replaying its pre-baseline history.
            return 0;
        }
        List<StockMovement> candidates = stockMovementRepository
            .findDesktopStockPushCandidates(
                localId,
                baseline.get(),
                DesktopStockActionRules.PUSHABLE_REFERENCE_TYPES,
                PageRequest.of(0, BATCH_MAX)
            );
        if (candidates.isEmpty()) {
            return 0;
        }
        List<InventoryMovementPushRequest.StockAction> rows = candidates.stream()
            .map(m -> new InventoryMovementPushRequest.StockAction(
                m.getId(),
                m.getItemId(),
                m.getBranchId(),
                m.getMovementType(),
                m.getReferenceType(),
                m.getReferenceId(),
                m.getQuantityDelta(),
                m.getUnitCost(),
                m.getReason(),
                m.getWastageReason(),
                m.getNotes()
            ))
            .toList();
        InventoryMovementPushRequest request = new InventoryMovementPushRequest(rows);
        RestClient client = restClientBuilder.baseUrl(mapping.origin()).build();
        InventoryMovementPushAck ack = postWithRefresh(client, mapping, request);
        if (ack == null || ack.acceptedIds() == null || ack.acceptedIds().isEmpty()) {
            return 0;
        }
        Set<String> accepted = Set.copyOf(ack.acceptedIds());
        Instant now = Instant.now();
        int stamped = 0;
        for (StockMovement m : candidates) {
            if (!accepted.contains(m.getId())) {
                continue;
            }
            m.setCloudSyncedAt(now);
            stockMovementRepository.save(m);
            stamped++;
        }
        if (ack.rejectedIds() != null && !ack.rejectedIds().isEmpty()) {
            log.warn("[DesktopStock] online shop rejected {} stock movement(s); they stay queued",
                ack.rejectedIds().size());
        }
        if (stamped > 0) {
            log.info("[DesktopStock] pushed {} standalone stock movement(s) to the online shop", stamped);
        }
        return stamped;
    }

    private InventoryMovementPushAck postWithRefresh(
            RestClient client,
            CloudSyncSession.Session session,
            InventoryMovementPushRequest request) {
        try {
            return doPost(client, session, request);
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().value() != 401) {
                throw refused(e);
            }
            CloudSyncSession.Session refreshed;
            try {
                refreshed = cloudSyncSession.refresh(client, session).orElse(null);
            } catch (ResourceAccessException ex) {
                throw unavailable();
            } catch (RuntimeException ex) {
                throw expired();
            }
            if (refreshed == null) {
                throw expired();
            }
            try {
                return doPost(client, refreshed, request);
            } catch (RestClientResponseException retry) {
                if (retry.getStatusCode().value() == 401) {
                    throw expired();
                }
                throw refused(retry);
            } catch (ResourceAccessException ex) {
                throw unavailable();
            }
        } catch (ResourceAccessException e) {
            throw unavailable();
        }
    }

    private InventoryMovementPushAck doPost(
            RestClient client,
            CloudSyncSession.Session session,
            InventoryMovementPushRequest request) {
        return client
            .post()
            .uri("/api/v1/desktop/sync/inventory-movements")
            .header("Authorization", "Bearer " + session.accessToken())
            .header("X-Tenant-Id", session.cloudBusinessId())
            .contentType(MediaType.APPLICATION_JSON)
            .body(request)
            .retrieve()
            .body(InventoryMovementPushAck.class);
    }

    private static ResponseStatusException unavailable() {
        return new ResponseStatusException(
            HttpStatus.BAD_GATEWAY,
            "Could not reach the online shop to push stock actions"
        );
    }

    private static ResponseStatusException expired() {
        return new ResponseStatusException(
            HttpStatus.UNAUTHORIZED,
            "The online shop session has expired — reconnect the till"
        );
    }

    private static ResponseStatusException refused(RestClientResponseException e) {
        return new ResponseStatusException(
            HttpStatus.BAD_GATEWAY,
            "The online shop refused stock actions: " + e.getStatusCode()
        );
    }
}
