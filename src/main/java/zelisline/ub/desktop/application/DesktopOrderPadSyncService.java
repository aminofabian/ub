package zelisline.ub.desktop.application;

import java.time.Instant;
import java.util.List;
import java.util.function.Function;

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

import zelisline.ub.catalog.repository.ItemRepository;
import zelisline.ub.desktop.api.dto.OrderPadSyncAck;
import zelisline.ub.desktop.api.dto.OrderPadSyncSnapshot;
import zelisline.ub.identity.repository.UserRepository;
import zelisline.ub.inventory.domain.OrderPadItem;
import zelisline.ub.inventory.repository.OrderPadItemRepository;
import zelisline.ub.tenancy.repository.BranchRepository;

/**
 * Desktop order-pad sync.
 *
 * <p>The order pad is a shared list. The till pulls rows changed on the online
 * shop (including tombstones) onto its local list and pushes local creates,
 * edits and tombstones back. A local row with a null {@code cloudSyncedAt} is
 * dirty and is preserved during a pull; once the cloud acknowledges it the row
 * is stamped and the next pull may apply newer cloud state. This is
 * last-writer-wins per line, not a field-level merge — acceptable for a
 * shopping list and predictable for the staff using it.
 *
 * <p>The local order-pad service keeps its existing API; this service only
 * synchronizes the table. Offline use keeps working and drains on the next
 * successful flush.
 */
@Service
@Profile("desktop")
@RequiredArgsConstructor
public class DesktopOrderPadSyncService {

    private static final Logger log = LoggerFactory.getLogger(DesktopOrderPadSyncService.class);

    private static final int PAGE_SIZE = 200;
    private static final int MAX_PAGES = 100;

    private final OrderPadItemRepository orderPadItemRepository;
    private final UserRepository userRepository;
    private final BranchRepository branchRepository;
    private final ItemRepository itemRepository;
    private final CloudSyncSession cloudSyncSession;
    private final DesktopOrderPadCursor cursorService;
    private final RestClient.Builder restClientBuilder;

    @Value("${app.desktop.business-id:}")
    private String desktopBusinessId;

    public record Result(int pulled, int pushed) {}

    public Result sync() {
        String localId = desktopBusinessId == null ? "" : desktopBusinessId.trim();
        CloudSyncSession.Session mapping = cloudSyncSession.load().orElse(null);
        if (mapping == null || localId.isEmpty()) {
            return new Result(0, 0);
        }
        RestClient client = restClientBuilder.baseUrl(mapping.origin()).build();
        int pulled = pull(localId, mapping, client);
        int pushed = push(localId, mapping, client);
        return new Result(pulled, pushed);
    }

    private int pull(String localId, CloudSyncSession.Session mapping, RestClient client) {
        DesktopOrderPadCursor.Cursor cursor = cursorService.load()
            .orElse(new DesktopOrderPadCursor.Cursor(Instant.EPOCH, ""));
        int applied = 0;
        for (int page = 0; page < MAX_PAGES; page++) {
            final DesktopOrderPadCursor.Cursor pageCursor = cursor;
            OrderPadSyncSnapshot snapshot = withRefresh(
                mapping, client, session -> fetch(client, session, pageCursor));
            List<OrderPadSyncSnapshot.OrderPadData> rows = snapshot == null || snapshot.items() == null
                ? List.of()
                : snapshot.items();
            if (rows.isEmpty()) {
                break;
            }
            for (OrderPadSyncSnapshot.OrderPadData data : rows) {
                if (applyCloudLine(localId, data)) {
                    applied++;
                }
            }
            OrderPadSyncSnapshot.OrderPadData last = rows.getLast();
            cursor = new DesktopOrderPadCursor.Cursor(last.updatedAt(), last.id());
            cursorService.save(cursor);
            if (rows.size() < PAGE_SIZE) {
                break;
            }
        }
        if (applied > 0) {
            log.info("[DesktopOrderPad] applied {} cloud order-pad change(s)", applied);
        }
        return applied;
    }

    private boolean applyCloudLine(String localId, OrderPadSyncSnapshot.OrderPadData data) {
        if (data == null || data.id() == null || data.id().isBlank()) {
            return false;
        }
        OrderPadItem local = orderPadItemRepository.findById(data.id()).orElse(null);
        if (local != null) {
            if (!localId.equals(local.getBusinessId())) {
                return false;
            }
            if (local.getCloudSyncedAt() == null) {
                // Local create/edit/delete still has to go up; do not let the
                // cloud copy overwrite it during this cycle.
                return false;
            }
        }
        if (branchRepository.findByIdAndBusinessIdAndDeletedAtIsNull(data.branchId(), localId).isEmpty()) {
            return false;
        }
        if (userRepository.findByIdAndBusinessIdAndDeletedAtIsNull(data.createdBy(), localId).isEmpty()) {
            return false;
        }
        if (local == null && data.deletedAt() != null) {
            // A tombstone for a line this till never had needs no local row.
            return false;
        }
        String itemId = data.itemId();
        if (itemId != null && !itemId.isBlank()
                && itemRepository.findByIdAndBusinessIdAndDeletedAtIsNull(itemId, localId).isEmpty()) {
            itemId = null;
        }
        String orderedBy = data.ordered() ? data.orderedBy() : null;
        if (orderedBy != null && !orderedBy.isBlank()
                && userRepository.findByIdAndBusinessIdAndDeletedAtIsNull(orderedBy, localId).isEmpty()) {
            orderedBy = null;
        }
        if (local == null) {
            local = new OrderPadItem();
            local.setId(data.id());
            local.setBusinessId(localId);
            local.setCreatedAt(data.createdAt() == null ? Instant.now() : data.createdAt());
        }
        local.setBranchId(data.branchId());
        local.setItemId(itemId == null || itemId.isBlank() ? null : itemId);
        local.setItemName(data.itemName().trim());
        local.setQuantity(data.quantity());
        local.setNote(data.note());
        local.setOrdered(data.ordered());
        local.setOrderedBy(orderedBy == null || orderedBy.isBlank() ? null : orderedBy);
        local.setOrderedAt(data.ordered() ? data.orderedAt() : null);
        local.setCreatedBy(data.createdBy());
        local.setDeletedAt(data.deletedAt());
        local.setCloudSyncedAt(Instant.now());
        orderPadItemRepository.save(local);
        return true;
    }

    private int push(String localId, CloudSyncSession.Session mapping, RestClient client) {
        List<OrderPadItem> pending = orderPadItemRepository.findUnsyncedForDesktop(
            localId, PageRequest.of(0, PAGE_SIZE));
        if (pending.isEmpty()) {
            return 0;
        }
        OrderPadSyncSnapshot body = new OrderPadSyncSnapshot(pending.stream()
            .map(DesktopOrderPadSyncService::toData)
            .toList());
        OrderPadSyncAck ack = withRefresh(mapping, client, session -> post(client, session, body));
        if (ack == null || ack.acceptedIds() == null || ack.acceptedIds().isEmpty()) {
            return 0;
        }
        java.util.Set<String> accepted = java.util.Set.copyOf(ack.acceptedIds());
        Instant now = Instant.now();
        int stamped = 0;
        for (OrderPadItem row : pending) {
            if (!accepted.contains(row.getId())) {
                continue;
            }
            row.setCloudSyncedAt(now);
            orderPadItemRepository.save(row);
            stamped++;
        }
        if (ack.rejectedIds() != null && !ack.rejectedIds().isEmpty()) {
            log.warn("[DesktopOrderPad] online shop rejected {} line(s); they stay queued",
                ack.rejectedIds().size());
        }
        if (stamped > 0) {
            log.info("[DesktopOrderPad] pushed {} order-pad change(s)", stamped);
        }
        return stamped;
    }

    private static OrderPadSyncSnapshot.OrderPadData toData(OrderPadItem o) {
        return new OrderPadSyncSnapshot.OrderPadData(
            o.getId(),
            o.getBranchId(),
            o.getItemId(),
            o.getItemName(),
            o.getQuantity(),
            o.getNote(),
            o.isOrdered(),
            o.getOrderedBy(),
            o.getOrderedAt(),
            o.getCreatedBy(),
            o.getCreatedAt(),
            o.getUpdatedAt(),
            o.getDeletedAt()
        );
    }

    private OrderPadSyncSnapshot fetch(
            RestClient client,
            CloudSyncSession.Session session,
            DesktopOrderPadCursor.Cursor cursor) {
        return client
            .get()
            .uri(uriBuilder -> uriBuilder
                .path("/api/v1/desktop/sync/order-pad")
                .queryParam("since", cursor.updatedAt().toString())
                .queryParam("sinceId", cursor.id() == null ? "" : cursor.id())
                .queryParam("limit", PAGE_SIZE)
                .build())
            .header("Authorization", "Bearer " + session.accessToken())
            .header("X-Tenant-Id", session.cloudBusinessId())
            .retrieve()
            .body(OrderPadSyncSnapshot.class);
    }

    private OrderPadSyncAck post(
            RestClient client,
            CloudSyncSession.Session session,
            OrderPadSyncSnapshot body) {
        return client
            .post()
            .uri("/api/v1/desktop/sync/order-pad")
            .header("Authorization", "Bearer " + session.accessToken())
            .header("X-Tenant-Id", session.cloudBusinessId())
            .contentType(MediaType.APPLICATION_JSON)
            .body(body)
            .retrieve()
            .body(OrderPadSyncAck.class);
    }

    private <T> T withRefresh(
            CloudSyncSession.Session session,
            RestClient client,
            Function<CloudSyncSession.Session, T> call) {
        try {
            return call.apply(session);
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().value() != 401) {
                throw new ResponseStatusException(
                    HttpStatus.BAD_GATEWAY,
                    "The online shop refused the order-pad sync: " + e.getStatusCode()
                );
            }
            CloudSyncSession.Session refreshed;
            try {
                refreshed = cloudSyncSession.refresh(client, session).orElse(null);
            } catch (ResourceAccessException ex) {
                throw new ResponseStatusException(
                    HttpStatus.BAD_GATEWAY,
                    "Could not reach the online shop to refresh the order-pad session"
                );
            } catch (RuntimeException ex) {
                throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED,
                    "The online shop session has expired — reconnect the till"
                );
            }
            if (refreshed == null) {
                throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED,
                    "The online shop session has expired — reconnect the till"
                );
            }
            try {
                return call.apply(refreshed);
            } catch (RestClientResponseException retry) {
                throw new ResponseStatusException(
                    retry.getStatusCode().value() == 401 ? HttpStatus.UNAUTHORIZED : HttpStatus.BAD_GATEWAY,
                    retry.getStatusCode().value() == 401
                        ? "The online shop session has expired — reconnect the till"
                        : "The online shop refused the order-pad sync: " + retry.getStatusCode()
                );
            } catch (ResourceAccessException ex) {
                throw new ResponseStatusException(
                    HttpStatus.BAD_GATEWAY,
                    "Could not reach the online shop for the order-pad sync"
                );
            }
        } catch (ResourceAccessException e) {
            throw new ResponseStatusException(
                HttpStatus.BAD_GATEWAY,
                "Could not reach the online shop for the order-pad sync"
            );
        }
    }
}
