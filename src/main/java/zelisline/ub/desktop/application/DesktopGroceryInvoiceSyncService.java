package zelisline.ub.desktop.application;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;

import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Profile;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.server.ResponseStatusException;

import zelisline.ub.catalog.repository.ItemRepository;
import zelisline.ub.desktop.api.dto.GroceryInvoiceSyncAck;
import zelisline.ub.desktop.api.dto.GroceryInvoiceSyncSnapshot;
import zelisline.ub.grocery.GroceryConstants;
import zelisline.ub.grocery.domain.GroceryInvoice;
import zelisline.ub.grocery.domain.GroceryInvoiceLine;
import zelisline.ub.grocery.repository.GroceryInvoiceLineRepository;
import zelisline.ub.grocery.repository.GroceryInvoiceRepository;
import zelisline.ub.identity.repository.UserRepository;
import zelisline.ub.platform.realtime.RealtimeBridge;
import zelisline.ub.sales.repository.SaleRepository;
import zelisline.ub.tenancy.repository.BranchRepository;

/**
 * Desktop sync for cashier-forwarded grocery invoices.
 *
 * <p>Only non-remote forwarded bills travel. The till pulls web-created bills
 * (and every lock/payment/cancel/expiry), then pushes its own; an incoming bill
 * is paid on either side and the state returns through the same stream. The
 * paid invoice references its sale, so sales are pulled first and the till
 * pushes its sale before its invoice. Terminal states are never reopened by a
 * stale local copy; the cloud accepts-without-applying such a copy and the till
 * re-reads the terminal row.
 */
@Service
@Profile("desktop")
@RequiredArgsConstructor
public class DesktopGroceryInvoiceSyncService {

    private static final Logger log = LoggerFactory.getLogger(DesktopGroceryInvoiceSyncService.class);
    private static final int PAGE_SIZE = 100;
    private static final int MAX_PAGES = 200;

    private final GroceryInvoiceRepository invoiceRepository;
    private final GroceryInvoiceLineRepository lineRepository;
    private final BranchRepository branchRepository;
    private final UserRepository userRepository;
    private final ItemRepository itemRepository;
    private final SaleRepository saleRepository;
    private final CloudSyncSession cloudSyncSession;
    private final DesktopGroceryInvoiceCursor cursorService;
    private final RestClient.Builder restClientBuilder;
    private final TransactionTemplate transactionTemplate;
    private final ApplicationEventPublisher eventPublisher;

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
        int pulled = pullInternal(localId, mapping, client);
        int pushed = pushInternal(localId, mapping, client);
        return new Result(pulled, pushed);
    }

    /** Pull only; used by the quick poll after it has just pulled cloud sales. */
    public int pullCloud() {
        String localId = desktopBusinessId == null ? "" : desktopBusinessId.trim();
        CloudSyncSession.Session mapping = cloudSyncSession.load().orElse(null);
        if (mapping == null || localId.isEmpty()) {
            return 0;
        }
        RestClient client = restClientBuilder.baseUrl(mapping.origin()).build();
        return pullInternal(localId, mapping, client);
    }

    /** Push local changes only; local events trigger this immediately. */
    public int pushLocal() {
        String localId = desktopBusinessId == null ? "" : desktopBusinessId.trim();
        CloudSyncSession.Session mapping = cloudSyncSession.load().orElse(null);
        if (mapping == null || localId.isEmpty()) {
            return 0;
        }
        RestClient client = restClientBuilder.baseUrl(mapping.origin()).build();
        return pushInternal(localId, mapping, client);
    }

    private int pullInternal(
            String localId,
            CloudSyncSession.Session mapping,
            RestClient client) {
        DesktopGroceryInvoiceCursor.Cursor cursor = cursorService.load()
            .orElse(new DesktopGroceryInvoiceCursor.Cursor(Instant.EPOCH, ""));
        int applied = 0;
        for (int page = 0; page < MAX_PAGES; page++) {
            final DesktopGroceryInvoiceCursor.Cursor pageCursor = cursor;
            GroceryInvoiceSyncSnapshot snapshot = withRefresh(
                mapping, client, session -> fetch(client, session, pageCursor));
            List<GroceryInvoiceSyncSnapshot.InvoiceData> rows = snapshot == null || snapshot.invoices() == null
                ? List.of()
                : snapshot.invoices();
            if (rows.isEmpty()) {
                break;
            }
            for (GroceryInvoiceSyncSnapshot.InvoiceData data : rows) {
                if (applyCloudInvoice(localId, data)) {
                    applied++;
                }
            }
            GroceryInvoiceSyncSnapshot.InvoiceData last = rows.getLast();
            cursor = new DesktopGroceryInvoiceCursor.Cursor(last.updatedAt(), last.id());
            cursorService.save(cursor);
            if (rows.size() < PAGE_SIZE) {
                break;
            }
        }
        if (applied > 0) {
            log.info("[DesktopGroceryInvoice] applied {} cloud forwarded invoice(s)", applied);
        }
        return applied;
    }

    private boolean applyCloudInvoice(String localId, GroceryInvoiceSyncSnapshot.InvoiceData data) {
        return Boolean.TRUE.equals(transactionTemplate.execute(
            status -> applyCloudInvoiceInTransaction(localId, data)));
    }

    private boolean applyCloudInvoiceInTransaction(
            String localId,
            GroceryInvoiceSyncSnapshot.InvoiceData data) {
        if (data == null || data.id() == null || data.id().isBlank()
                || !isStatus(data.status())) {
            return false;
        }
        GroceryInvoice local = invoiceRepository.findById(data.id()).orElse(null);
        if (local != null) {
            if (!localId.equals(local.getBusinessId()) || local.isRemote()) {
                return false;
            }
            if (local.getCloudSyncedAt() == null) {
                // Local could be dirty because web already paid while the till
                // still holds pending. A terminal cloud row wins over pending;
                // any other dirty local copy is pushed first.
                boolean cloudTerminal = isTerminal(data.status());
                boolean localTerminal = isTerminal(local.getStatus());
                if (!(cloudTerminal && !localTerminal)) {
                    return false;
                }
            }
        }
        if (branchRepository.findByIdAndBusinessIdAndDeletedAtIsNull(data.branchId(), localId).isEmpty()) {
            return false;
        }
        if (!userExists(localId, data.createdBy())) {
            return false;
        }
        if (GroceryConstants.STATUS_PAID.equals(data.status())) {
            if (data.saleId() == null
                    || saleRepository.findByIdAndBusinessId(data.saleId(), localId).isEmpty()) {
                return false;
            }
        }
        if (data.lines() == null || data.lines().isEmpty()) {
            return false;
        }
        for (GroceryInvoiceSyncSnapshot.LineData line : data.lines()) {
            if (line == null || line.itemId() == null
                    || itemRepository.findByIdAndBusinessIdAndDeletedAtIsNull(line.itemId(), localId).isEmpty()) {
                return false;
            }
        }
        var barcodeOwner = invoiceRepository.findByBarcodeCode(data.barcodeCode());
        if (barcodeOwner.isPresent() && !barcodeOwner.get().getId().equals(data.id())) {
            return false;
        }
        boolean isNew = local == null;
        String oldStatus = isNew ? null : local.getStatus();
        String oldLockedBy = isNew ? null : local.getLockedBy();
        if (isNew) {
            local = new GroceryInvoice();
            local.setId(data.id());
            local.setBusinessId(localId);
            local.setCreatedAt(data.createdAt() == null ? Instant.now() : data.createdAt());
        }
        boolean paid = GroceryConstants.STATUS_PAID.equals(data.status());
        boolean cancelled = GroceryConstants.STATUS_CANCELLED.equals(data.status());
        boolean pending = GroceryConstants.STATUS_PENDING_PAYMENT.equals(data.status());
        local.setBranchId(data.branchId());
        local.setStatus(data.status());
        local.setBarcodeCode(data.barcodeCode());
        local.setSubtotal(data.subtotal());
        local.setGrandTotal(data.grandTotal());
        local.setCreatedBy(data.createdBy());
        local.setCancelledBy(cancelled ? optionalUser(localId, data.cancelledBy()) : null);
        local.setCancelledAt(cancelled ? data.cancelledAt() : null);
        local.setCancelledReason(cancelled ? data.cancelledReason() : null);
        local.setPaidBy(paid ? optionalUser(localId, data.paidBy()) : null);
        local.setPaidAt(paid ? data.paidAt() : null);
        local.setSaleId(paid ? data.saleId() : null);
        local.setLockedBy(pending ? optionalUser(localId, data.lockedBy()) : null);
        local.setLockedAt(pending ? data.lockedAt() : null);
        local.setLockExpiresAt(pending ? data.lockExpiresAt() : null);
        local.setExpiresAt(data.expiresAt());
        local.setNotes(data.notes());
        local.setCustomerPhone(data.customerPhone());
        local.setCustomerId(data.customerId());
        local.setTradeAccountId(data.tradeAccountId());
        local.setRemote(false);
        local.setCloudSyncedAt(Instant.now());
        invoiceRepository.save(local);

        List<GroceryInvoiceLine> oldLines =
            lineRepository.findByInvoiceIdOrderByLineIndex(data.id());
        if (!oldLines.isEmpty()) {
            lineRepository.deleteAll(oldLines);
            lineRepository.flush();
        }
        List<GroceryInvoiceLine> lines = data.lines().stream().map(l -> {
            GroceryInvoiceLine line = new GroceryInvoiceLine();
            line.setId(l.id());
            line.setBusinessId(localId);
            line.setInvoiceId(data.id());
            line.setItemId(l.itemId());
            line.setItemName(l.itemName());
            line.setLineIndex(l.lineIndex());
            line.setQuantity(l.quantity());
            line.setUnitName(l.unitName());
            line.setUnitPrice(l.unitPrice());
            line.setLineTotal(l.lineTotal());
            return line;
        }).toList();
        lineRepository.saveAll(lines);

        publishApplied(localId, local, isNew, oldStatus, oldLockedBy, lines.size());
        return true;
    }

    private int pushInternal(
            String localId,
            CloudSyncSession.Session mapping,
            RestClient client) {
        List<GroceryInvoice> pending = invoiceRepository.findUnsyncedForDesktop(
            localId, PageRequest.of(0, PAGE_SIZE));
        if (pending.isEmpty()) {
            return 0;
        }
        List<GroceryInvoiceSyncSnapshot.InvoiceData> rows = pending.stream()
            .map(inv -> toData(inv, lineRepository.findByInvoiceIdOrderByLineIndex(inv.getId())))
            .toList();
        GroceryInvoiceSyncAck ack = withRefresh(
            mapping, client, session -> post(client, session, new GroceryInvoiceSyncSnapshot(rows)));
        if (ack == null || ack.acceptedIds() == null || ack.acceptedIds().isEmpty()) {
            return 0;
        }
        java.util.Set<String> accepted = java.util.Set.copyOf(ack.acceptedIds());
        Instant now = Instant.now();
        int stamped = 0;
        for (GroceryInvoice invoice : pending) {
            if (!accepted.contains(invoice.getId())) {
                continue;
            }
            invoice.setCloudSyncedAt(now);
            invoiceRepository.save(invoice);
            stamped++;
        }
        if (ack.rejectedIds() != null && !ack.rejectedIds().isEmpty()) {
            log.warn("[DesktopGroceryInvoice] online shop rejected {} invoice(s); they stay queued",
                ack.rejectedIds().size());
        }
        if (stamped > 0) {
            log.info("[DesktopGroceryInvoice] pushed {} forwarded invoice(s)", stamped);
        }
        return stamped;
    }

    private static GroceryInvoiceSyncSnapshot.InvoiceData toData(
            GroceryInvoice inv,
            List<GroceryInvoiceLine> lines) {
        return new GroceryInvoiceSyncSnapshot.InvoiceData(
            inv.getId(),
            inv.getBranchId(),
            inv.getStatus(),
            inv.getBarcodeCode(),
            inv.getSubtotal(),
            inv.getGrandTotal(),
            inv.getCreatedBy(),
            inv.getCancelledBy(),
            inv.getCancelledAt(),
            inv.getCancelledReason(),
            inv.getPaidBy(),
            inv.getPaidAt(),
            inv.getSaleId(),
            inv.getLockedBy(),
            inv.getLockedAt(),
            inv.getLockExpiresAt(),
            inv.getExpiresAt(),
            inv.getNotes(),
            inv.getCustomerPhone(),
            inv.getCustomerId(),
            inv.getTradeAccountId(),
            inv.getCreatedAt(),
            inv.getUpdatedAt(),
            lines.stream().map(l -> new GroceryInvoiceSyncSnapshot.LineData(
                l.getId(),
                l.getItemId(),
                l.getItemName(),
                l.getLineIndex(),
                l.getQuantity(),
                l.getUnitName(),
                l.getUnitPrice(),
                l.getLineTotal())).toList()
        );
    }

    private GroceryInvoiceSyncSnapshot fetch(
            RestClient client,
            CloudSyncSession.Session session,
            DesktopGroceryInvoiceCursor.Cursor cursor) {
        return client
            .get()
            .uri(uriBuilder -> uriBuilder
                .path("/api/v1/desktop/sync/grocery-invoices")
                .queryParam("since", cursor.updatedAt().toString())
                .queryParam("sinceId", cursor.id() == null ? "" : cursor.id())
                .queryParam("limit", PAGE_SIZE)
                .build())
            .header("Authorization", "Bearer " + session.accessToken())
            .header("X-Tenant-Id", session.cloudBusinessId())
            .retrieve()
            .body(GroceryInvoiceSyncSnapshot.class);
    }

    private GroceryInvoiceSyncAck post(
            RestClient client,
            CloudSyncSession.Session session,
            GroceryInvoiceSyncSnapshot body) {
        return client
            .post()
            .uri("/api/v1/desktop/sync/grocery-invoices")
            .header("Authorization", "Bearer " + session.accessToken())
            .header("X-Tenant-Id", session.cloudBusinessId())
            .contentType(MediaType.APPLICATION_JSON)
            .body(body)
            .retrieve()
            .body(GroceryInvoiceSyncAck.class);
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
                    "The online shop refused the forwarded-invoice sync: " + e.getStatusCode()
                );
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
                return call.apply(refreshed);
            } catch (RestClientResponseException retry) {
                if (retry.getStatusCode().value() == 401) {
                    throw expired();
                }
                throw new ResponseStatusException(
                    HttpStatus.BAD_GATEWAY,
                    "The online shop refused the forwarded-invoice sync: " + retry.getStatusCode()
                );
            } catch (ResourceAccessException ex) {
                throw unavailable();
            }
        } catch (ResourceAccessException e) {
            throw unavailable();
        }
    }

    private static ResponseStatusException unavailable() {
        return new ResponseStatusException(
            HttpStatus.BAD_GATEWAY,
            "Could not reach the online shop for the forwarded-invoice sync"
        );
    }

    private static ResponseStatusException expired() {
        return new ResponseStatusException(
            HttpStatus.UNAUTHORIZED,
            "The online shop session has expired — reconnect the till"
        );
    }

    private boolean userExists(String businessId, String userId) {
        return userId != null
            && userRepository.findByIdAndBusinessIdAndDeletedAtIsNull(userId, businessId).isPresent();
    }

    private String optionalUser(String businessId, String userId) {
        if (userId == null || userId.isBlank()) {
            return null;
        }
        return userExists(businessId, userId) ? userId : null;
    }

    private String userName(String businessId, String userId, String fallback) {
        if (userId == null || userId.isBlank()) {
            return fallback;
        }
        return userRepository.findByIdAndBusinessIdAndDeletedAtIsNull(userId, businessId)
            .map(u -> u.getName())
            .filter(n -> n != null && !n.isBlank())
            .orElse(fallback);
    }

    private void publishApplied(
            String businessId,
            GroceryInvoice inv,
            boolean isNew,
            String oldStatus,
            String oldLockedBy,
            int lineCount) {
        String barcode = inv.getBarcodeCode();
        if (isNew) {
            if (GroceryConstants.STATUS_PENDING_PAYMENT.equals(inv.getStatus())) {
                eventPublisher.publishEvent(new RealtimeBridge.GroceryInvoiceCreatedEvent(
                    businessId, inv.getBranchId(), inv.getId(), barcode, inv.getGrandTotal(),
                    lineCount, inv.getCreatedBy(), userName(businessId, inv.getCreatedBy(), "Clerk"),
                    false, inv.getCustomerPhone()));
                if (inv.getLockedBy() != null) {
                    eventPublisher.publishEvent(new RealtimeBridge.GroceryInvoiceLockedEvent(
                        businessId, inv.getBranchId(), inv.getId(), barcode,
                        inv.getLockedBy(), userName(businessId, inv.getLockedBy(), "Cashier")));
                }
            } else if (GroceryConstants.STATUS_PAID.equals(inv.getStatus())) {
                eventPublisher.publishEvent(new RealtimeBridge.GroceryInvoicePaidEvent(
                    businessId, inv.getBranchId(), inv.getId(), barcode, inv.getSaleId(),
                    inv.getPaidBy(), userName(businessId, inv.getPaidBy(), "Cashier")));
            } else if (GroceryConstants.STATUS_CANCELLED.equals(inv.getStatus())) {
                eventPublisher.publishEvent(new RealtimeBridge.GroceryInvoiceCancelledEvent(
                    businessId, inv.getBranchId(), inv.getId(), barcode));
            } else if (GroceryConstants.STATUS_EXPIRED.equals(inv.getStatus())) {
                eventPublisher.publishEvent(new RealtimeBridge.GroceryInvoiceExpiredEvent(
                    businessId, inv.getBranchId(), inv.getId(), barcode));
            }
            return;
        }
        if (!Objects.equals(oldStatus, inv.getStatus())) {
            if (GroceryConstants.STATUS_PAID.equals(inv.getStatus())) {
                eventPublisher.publishEvent(new RealtimeBridge.GroceryInvoicePaidEvent(
                    businessId, inv.getBranchId(), inv.getId(), barcode, inv.getSaleId(),
                    inv.getPaidBy(), userName(businessId, inv.getPaidBy(), "Cashier")));
            } else if (GroceryConstants.STATUS_CANCELLED.equals(inv.getStatus())) {
                eventPublisher.publishEvent(new RealtimeBridge.GroceryInvoiceCancelledEvent(
                    businessId, inv.getBranchId(), inv.getId(), barcode));
            } else if (GroceryConstants.STATUS_EXPIRED.equals(inv.getStatus())) {
                eventPublisher.publishEvent(new RealtimeBridge.GroceryInvoiceExpiredEvent(
                    businessId, inv.getBranchId(), inv.getId(), barcode));
            }
            return;
        }
        if (GroceryConstants.STATUS_PENDING_PAYMENT.equals(inv.getStatus())) {
            if (oldLockedBy == null && inv.getLockedBy() != null) {
                eventPublisher.publishEvent(new RealtimeBridge.GroceryInvoiceLockedEvent(
                    businessId, inv.getBranchId(), inv.getId(), barcode,
                    inv.getLockedBy(), userName(businessId, inv.getLockedBy(), "Cashier")));
            } else if (oldLockedBy != null && inv.getLockedBy() == null) {
                eventPublisher.publishEvent(new RealtimeBridge.GroceryInvoiceUnlockedEvent(
                    businessId, inv.getBranchId(), inv.getId(), barcode));
            }
        }
    }

    private static boolean isStatus(String status) {
        return GroceryConstants.STATUS_PENDING_PAYMENT.equals(status)
            || GroceryConstants.STATUS_PAID.equals(status)
            || GroceryConstants.STATUS_CANCELLED.equals(status)
            || GroceryConstants.STATUS_EXPIRED.equals(status);
    }

    private static boolean isTerminal(String status) {
        return GroceryConstants.STATUS_PAID.equals(status)
            || GroceryConstants.STATUS_CANCELLED.equals(status)
            || GroceryConstants.STATUS_EXPIRED.equals(status);
    }
}
