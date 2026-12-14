package zelisline.ub.desktop.application;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.stream.Collectors;

import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.UriComponentsBuilder;

import zelisline.ub.credits.application.CustomerMovementApplyService;
import zelisline.ub.credits.application.CustomerMovementApplyService.ReceivedMovement;
import zelisline.ub.credits.application.CustomerMovementCutoverService;
import zelisline.ub.credits.application.CustomerMovementExchangeService;
import zelisline.ub.credits.domain.CustomerMovementSync;
import zelisline.ub.desktop.api.dto.CustomerMovementSyncSnapshot;

/**
 * Desktop till only. Customer tab, wallet and loyalty movements with the online shop (ADR 0078).
 *
 * <p>Each flush, after sales and customers have gone up: follow the cut-over the owner runs online
 * (take this till's snapshot when asked; write this till's adjustments once the owner has chosen),
 * then, once active, push the rows made here since the cut and apply the rows made online since the
 * online cut. Until then the stop-gap absolute copy stays as it was.
 */
@Service
@Profile("desktop")
@RequiredArgsConstructor
public class DesktopCustomerMovementSyncService {

    private static final Logger log = LoggerFactory.getLogger(DesktopCustomerMovementSyncService.class);
    private static final String BASE = "/api/v1/desktop/sync/customer-movements";
    private static final int PUSH_BATCH = 500;
    private static final int PULL_PAGE = 200;
    private static final int MAX_PAGES = 50;
    /**
     * Movement times are stored to the whole second and a row can commit a little after a later one,
     * so each pull starts this far before the saved cursor; rows already here are skipped by id.
     */
    static final Duration PULL_OVERLAP = Duration.ofMinutes(2);

    private final CloudSyncSession cloudSyncSession;
    private final RestClient.Builder restClientBuilder;
    private final CustomerMovementExchangeService exchangeService;
    private final CustomerMovementApplyService applyService;

    @Value("${app.desktop.business-id:}")
    private String desktopBusinessId;

    public record Result(int pushed, int applied) {}

    /** One run at a time: two overlapping flushes must never take two snapshots (ADR 0078 §3). */
    public synchronized Result sync() {
        String localId = desktopBusinessId == null ? "" : desktopBusinessId.trim();
        CloudSyncSession.Session session = cloudSyncSession.load().orElse(null);
        if (localId.isEmpty() || session == null) {
            return new Result(0, 0);
        }
        RestClient client = restClientBuilder.baseUrl(session.origin()).build();
        Call call = new Call(client, session);

        CustomerMovementSync local = exchangeService.state(localId).orElse(null);
        CustomerMovementSyncSnapshot.CutoverStatus cloud;
        try {
            cloud = call.run((c, s) -> c.get()
                    .uri(uri("/cutover").queryParam("tillId", localId).build().toUriString())
                    .headers(h -> auth(h, s))
                    .retrieve()
                    .body(CustomerMovementSyncSnapshot.CutoverStatus.class));
        } catch (ResponseStatusException e) {
            if (e.getStatusCode().value() == HttpStatus.NOT_FOUND.value()) {
                // The online shop does not have movement sync yet (the cloud ships first, ADR 0078):
                // stay on the stop-gap copy, quietly.
                log.debug("[customer-movements] the online shop does not offer movement sync yet");
                return new Result(0, 0);
            }
            if (e.getStatusCode().value() != HttpStatus.FORBIDDEN.value()) {
                throw e;
            }
            if (local != null && local.movementMode()) {
                // Movement sync was on: money no longer travels at all, so say so on the sync pill.
                throw e;
            }
            // Before any cut-over this PC simply does not take part; the stop-gap copy carries on.
            log.debug("[customer-movements] this PC's sign-in may not sync customer money");
            return new Result(0, 0);
        }
        String cloudStatus = cloud == null ? "none" : cloud.status();

        boolean mine = cloud != null && localId.equals(cloud.tillId());
        if (CustomerMovementSync.REQUESTED.equals(cloudStatus)) {
            int pushed = 0;
            int applied = 0;
            if (local != null && CustomerMovementSync.ACTIVE.equals(local.getStatus()) && mine) {
                // Comparing again while movements were on: send and fetch what is in flight first, so
                // the comparison shows only real differences.
                pushed = push(call, localId, local);
                applied = pull(call, localId, local);
            }
            sendSnapshot(call, localId);
            return new Result(pushed, applied);
        }
        if (CustomerMovementSync.RESOLVED.equals(cloudStatus) && mine
                && (local == null || CustomerMovementSync.COMPARED.equals(local.getStatus()))) {
            finishCutover(call, localId, cloud);
            local = exchangeService.state(localId).orElse(null);
        } else if (CustomerMovementSync.RESOLVED.equals(cloudStatus) && mine
                && local != null && CustomerMovementSync.ACTIVE.equals(local.getStatus())) {
            // Our adjustments are written but the cloud never heard: tell it again (safe to repeat).
            confirmApplied(call, localId);
            return new Result(0, 0);
        } else if (CustomerMovementSync.ACTIVE.equals(cloudStatus) && mine
                && local != null && CustomerMovementSync.COMPARED.equals(local.getStatus())) {
            // Should not happen: the till records "active" before it tells the cloud.
            log.warn("[customer-movements] online says active but this till had not finished; ask the owner to compare again");
        }
        if (local == null || !CustomerMovementSync.ACTIVE.equals(local.getStatus())) {
            return new Result(0, 0);
        }
        if (!CustomerMovementSync.ACTIVE.equals(cloudStatus) || !mine) {
            // A new comparison was asked for (or another PC took over): hold movements until it settles.
            return new Result(0, 0);
        }
        int pushed = push(call, localId, local);
        int applied = pull(call, localId, local);
        return new Result(pushed, applied);
    }

    private void sendSnapshot(Call call, String localId) {
        CustomerMovementExchangeService.TillSnapshot snap = exchangeService.takeTillSnapshot(localId);
        CustomerMovementSyncSnapshot.CutoverSnapshot body = new CustomerMovementSyncSnapshot.CutoverSnapshot(
                localId,
                snap.takenAt(),
                snap.customers().stream()
                        .map(t -> new CustomerMovementSyncSnapshot.CustomerTotals(
                                t.customerId(), t.owed(), t.wallet(), t.points(), t.changedAt()))
                        .toList());
        call.run((c, s) -> c.post()
                .uri(BASE + "/cutover/snapshot")
                .headers(h -> auth(h, s))
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .body(CustomerMovementSyncSnapshot.CutoverStatus.class));
        log.info("[customer-movements] sent this till's balances ({} customer(s)) for the owner's comparison",
                body.customers().size());
    }

    private void finishCutover(Call call, String localId, CustomerMovementSyncSnapshot.CutoverStatus cloud) {
        List<CustomerMovementCutoverService.TillAdjustment> adjustments = cloud.adjustments() == null
                ? List.of()
                : cloud.adjustments().stream()
                        .map(a -> new CustomerMovementCutoverService.TillAdjustment(
                                a.lineId(), a.customerId(), a.owedDelta(), a.walletDelta(), a.pointsDelta(),
                                a.creditRowId(), a.walletRowId(), a.loyaltyRowId()))
                        .toList();
        if (!exchangeService.applyTillCutover(localId, cloud.tillFloorAt(), cloud.cloudFloorAt(), adjustments)) {
            log.info("[customer-movements] cut-over not finished here yet (a customer has not reached this till, "
                    + "or the online comparison used another snapshot)");
            return;
        }
        confirmApplied(call, localId);
        log.info("[customer-movements] cut-over done ({} adjustment(s) here); movement sync is on", adjustments.size());
    }

    private void confirmApplied(Call call, String localId) {
        call.run((c, s) -> c.post()
                .uri(BASE + "/cutover/applied")
                .headers(h -> auth(h, s))
                .contentType(MediaType.APPLICATION_JSON)
                .body(new CustomerMovementSyncSnapshot.TillRef(localId))
                .retrieve()
                .body(CustomerMovementSyncSnapshot.CutoverStatus.class));
    }

    int push(Call call, String localId, CustomerMovementSync local) {
        List<ReceivedMovement> pending = exchangeService.unsyncedLocal(localId, local.getTillFloorAt(), PUSH_BATCH);
        if (pending.isEmpty()) {
            return 0;
        }
        CustomerMovementSyncSnapshot body = new CustomerMovementSyncSnapshot(
                localId,
                pending.stream().map(DesktopCustomerMovementSyncService::toWire).toList(),
                null, null, false);
        CustomerMovementSyncSnapshot.Ack ack = call.run((c, s) -> c.post()
                .uri(BASE)
                .headers(h -> auth(h, s))
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .body(CustomerMovementSyncSnapshot.Ack.class));
        Map<String, CustomerMovementSyncSnapshot.Outcome> byId = ack == null || ack.outcomes() == null
                ? Map.of()
                : ack.outcomes().stream().collect(Collectors.toMap(
                        CustomerMovementSyncSnapshot.Outcome::id, o -> o, (a, b) -> a));
        Instant now = Instant.now();
        int confirmed = 0;
        for (ReceivedMovement m : pending) {
            CustomerMovementSyncSnapshot.Outcome o = byId.get(m.id());
            if (o == null) {
                // Waits for its customer or sale online; sent again next time.
                if (m.createdAt() != null && m.createdAt().isBefore(Instant.now().minus(Duration.ofHours(1)))) {
                    log.warn("[customer-movements] {} {} has waited over an hour for its customer or sale online",
                            m.kind(), m.id());
                }
                continue;
            }
            if ("refused".equals(o.outcome())) {
                // Kept out of the retry loop, but loudly: the totals now differ by this row.
                log.error("[customer-movements] the online shop refused {} {}: {}", m.kind(), m.id(), o.detail());
            }
            exchangeService.markSynced(localId, m.kind(), m.id(), now);
            confirmed++;
        }
        return confirmed;
    }

    int pull(Call call, String localId, CustomerMovementSync local) {
        Instant saved = local.getPullCursorAt();
        Instant floor = local.getCloudFloorAt();
        Instant at = saved == null ? null : saved.minus(PULL_OVERLAP);
        if (at != null && floor != null && at.isBefore(floor)) {
            at = null;
        }
        String id = "";
        // The saved cursor stops at the first row that has to wait (its sale is not here yet), so the
        // next run starts from there again; rows after it are still applied now.
        boolean waiting = false;
        int applied = 0;
        for (int pageNo = 0; pageNo < MAX_PAGES; pageNo++) {
            final Instant since = at;
            final String sinceId = id;
            CustomerMovementSyncSnapshot page = call.run((c, s) -> c.get()
                    .uri(listUri(localId, since, sinceId))
                    .headers(h -> auth(h, s))
                    .retrieve()
                    .body(CustomerMovementSyncSnapshot.class));
            if (page == null || page.movements() == null || page.movements().isEmpty()) {
                break;
            }
            for (CustomerMovementSyncSnapshot.Movement m : page.movements()) {
                CustomerMovementApplyService.Outcome o = applyService.apply(localId, toReceived(m));
                switch (o.result()) {
                    case APPLIED -> applied++;
                    case REFUSED -> log.error("[customer-movements] could not apply {} {} from online: {}",
                            m.kind(), m.id(), o.detail());
                    case WAIT -> {
                        waiting = true;
                        if (m.createdAt() != null && m.createdAt().isBefore(Instant.now().minus(Duration.ofHours(1)))) {
                            log.warn("[customer-movements] {} from online has waited over an hour: {}", m.id(), o.detail());
                        } else {
                            log.debug("[customer-movements] {} from online waits: {}", m.id(), o.detail());
                        }
                    }
                    case ALREADY_HAD -> { }
                }
                if (!waiting && m.createdAt() != null) {
                    exchangeService.saveTillCursor(localId, m.createdAt(), m.id());
                }
            }
            at = page.nextAt();
            id = page.nextId() == null ? "" : page.nextId();
            if (!Boolean.TRUE.equals(page.more())) {
                break;
            }
        }
        if (applied > 0) {
            log.info("[customer-movements] applied {} movement(s) from the online shop", applied);
        }
        return applied;
    }

    private String listUri(String tillId, Instant since, String sinceId) {
        UriComponentsBuilder b = uri("").queryParam("tillId", tillId).queryParam("limit", PULL_PAGE);
        if (since != null) {
            b.queryParam("since", since.toString()).queryParam("sinceId", sinceId);
        }
        return b.build().toUriString();
    }

    private static UriComponentsBuilder uri(String path) {
        return UriComponentsBuilder.fromPath(BASE + path);
    }

    private static void auth(org.springframework.http.HttpHeaders h, CloudSyncSession.Session s) {
        h.set("Authorization", "Bearer " + s.accessToken());
        h.set("X-Tenant-Id", s.cloudBusinessId());
    }

    static CustomerMovementSyncSnapshot.Movement toWire(ReceivedMovement m) {
        return new CustomerMovementSyncSnapshot.Movement(m.id(), m.kind(), m.customerId(), m.saleId(),
                m.txnType(), m.amount(), m.delta(), m.createdAt());
    }

    static ReceivedMovement toReceived(CustomerMovementSyncSnapshot.Movement m) {
        return new ReceivedMovement(m.id(), m.kind(), m.customerId(), m.saleId(), m.txnType(),
                m.amount(), m.delta(), m.createdAt());
    }

    /** One online call, retried once with a refreshed session after a 401. */
    final class Call {
        private final RestClient client;
        private CloudSyncSession.Session session;

        Call(RestClient client, CloudSyncSession.Session session) {
            this.client = client;
            this.session = session;
        }

        <T> T run(BiFunction<RestClient, CloudSyncSession.Session, T> request) {
            try {
                return request.apply(client, session);
            } catch (Exception e) {
                if (isNotFound(e)) {
                    throw new ResponseStatusException(HttpStatus.NOT_FOUND,
                            "The online shop does not offer customer-balance sync yet");
                }
                if (isForbidden(e)) {
                    throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                            "Customer balances can't sync: connect this PC with the shop owner's or an admin's sign-in");
                }
                if (!isUnauthorized(e)) {
                    throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                            "Customer balances could not sync with the online shop (" + e.getMessage() + ")");
                }
                CloudSyncSession.Session refreshed = cloudSyncSession.refresh(client, session).orElse(null);
                if (refreshed == null) {
                    throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,
                            "Your online-shop session has expired -- open Settings -> Sync to reconnect");
                }
                session = refreshed;
                return request.apply(client, session);
            }
        }
    }

    private static boolean isNotFound(Exception e) {
        return e instanceof org.springframework.web.client.HttpClientErrorException.NotFound;
    }

    private static boolean isForbidden(Exception e) {
        return e instanceof org.springframework.web.client.HttpClientErrorException.Forbidden
                || (e.getMessage() != null && e.getMessage().contains("403"));
    }

    private static boolean isUnauthorized(Exception e) {
        if (e instanceof RestClientResponseException r) {
            return r.getStatusCode().value() == 401;
        }
        if (e instanceof ResponseStatusException rse) {
            return rse.getStatusCode().value() == 401;
        }
        return e.getMessage() != null
                && (e.getMessage().contains("401") || e.getMessage().contains("Unauthorized"));
    }
}
