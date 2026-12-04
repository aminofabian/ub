package zelisline.ub.desktop.application;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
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
import org.springframework.web.server.ResponseStatusException;
import zelisline.ub.desktop.api.dto.ShiftSyncAck;
import zelisline.ub.desktop.api.dto.ShiftSyncRequest;
import zelisline.ub.desktop.api.dto.SupplySyncAck;
import zelisline.ub.desktop.api.dto.SupplySyncSnapshot;
import zelisline.ub.desktop.api.dto.WebOrderSyncAck;
import zelisline.ub.desktop.api.dto.WebOrderSyncSnapshot;
import zelisline.ub.credits.domain.CreditAccount;
import zelisline.ub.credits.domain.Customer;
import zelisline.ub.credits.domain.CustomerPhone;
import zelisline.ub.credits.repository.CreditAccountRepository;
import zelisline.ub.credits.repository.CustomerPhoneRepository;
import zelisline.ub.credits.repository.CustomerRepository;
import zelisline.ub.purchasing.domain.RawPurchaseLine;
import zelisline.ub.purchasing.domain.RawPurchaseSession;
import zelisline.ub.purchasing.domain.SupplierInvoice;
import zelisline.ub.purchasing.domain.SupplierInvoiceLine;
import zelisline.ub.purchasing.repository.RawPurchaseLineRepository;
import zelisline.ub.purchasing.repository.RawPurchaseSessionRepository;
import zelisline.ub.purchasing.repository.SupplierInvoiceLineRepository;
import zelisline.ub.purchasing.repository.SupplierInvoiceRepository;
import zelisline.ub.storefront.domain.WebOrder;
import zelisline.ub.storefront.repository.WebOrderLineRepository;
import zelisline.ub.storefront.repository.WebOrderRepository;
import zelisline.ub.sales.SalesConstants;
import zelisline.ub.sales.domain.Sale;
import zelisline.ub.sales.domain.SaleItem;
import zelisline.ub.sales.domain.SalePayment;
import zelisline.ub.sales.domain.Shift;
import zelisline.ub.sales.repository.SaleItemRepository;
import zelisline.ub.sales.repository.SalePaymentRepository;
import zelisline.ub.sales.repository.SaleRepository;
import zelisline.ub.sales.repository.ShiftRepository;
import zelisline.ub.suppliers.domain.Supplier;
import zelisline.ub.suppliers.domain.SupplierContact;
import zelisline.ub.suppliers.repository.SupplierContactRepository;
import zelisline.ub.suppliers.repository.SupplierRepository;

/**
 * Desktop-side push of till sales to the shop's online instance — the "up"
 * direction of store-and-forward sync (see {@code ShiftSyncRequest}).
 *
 * <p>Sync is tracked <em>per sale</em>: every sale whose {@code cloud_synced_at}
 * marker is still null is uploaded, whether its shift is open or closed. That
 * is what makes realtime sync work — a sale completed at the till is pushed the
 * moment it happens (see {@link DesktopSaleCompletedSyncListener}), and a till
 * that comes online later flushes everything that piled up while offline
 * (startup + periodic retry, see {@link DesktopSyncScheduler}).
 *
 * <p>Closed shifts that were never fully uploaded are pushed once more at close
 * so the cloud gets their final state (closing cash / variance). The cloud
 * ingest is idempotent (per-sale {@code idempotencyKey}), so a failed push
 * leaves the markers untouched and the next run retries safely.
 *
 * <p>v1 notes: the stored cloud access token is reused until it expires — if
 * the cloud rejects it with 401 the caller should ask the owner to reconnect.
 * Local cashier ids are remapped to the cloud owner user id (staff sync is a
 * follow-up); customer and ledger references are dropped.
 */
@Service
@Profile("desktop")
@RequiredArgsConstructor
public class DesktopSyncPushService {

    private static final Logger log = LoggerFactory.getLogger(DesktopSyncPushService.class);

    private final ShiftRepository shiftRepository;
    private final SaleRepository saleRepository;
    private final SaleItemRepository saleItemRepository;
    private final SalePaymentRepository salePaymentRepository;
    private final CustomerRepository customerRepository;
    private final CustomerPhoneRepository customerPhoneRepository;
    private final CreditAccountRepository creditAccountRepository;
    private final SupplierRepository supplierRepository;
    private final SupplierContactRepository supplierContactRepository;
    private final RawPurchaseSessionRepository rawPurchaseSessionRepository;
    private final RawPurchaseLineRepository rawPurchaseLineRepository;
    private final SupplierInvoiceRepository supplierInvoiceRepository;
    private final SupplierInvoiceLineRepository supplierInvoiceLineRepository;
    private final WebOrderRepository webOrderRepository;
    private final WebOrderLineRepository webOrderLineRepository;
    private final CloudSyncSession cloudSyncSession;
    private final RestClient.Builder restClientBuilder;

    @Value("${app.desktop.business-id:}")
    private String desktopBusinessId;

    /**
     * Movement-sync state (ADR 0078). Optional so the hand-built service in unit tests need not pass it;
     * null means no cut-over has begun.
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private zelisline.ub.credits.repository.CustomerMovementSyncRepository movementSyncRepository;

    void setMovementSyncRepository(zelisline.ub.credits.repository.CustomerMovementSyncRepository repo) {
        this.movementSyncRepository = repo;
    }

    /** Once this till's snapshot is taken, its totals travel only as movements (ADR 0078 §2). */
    private boolean movementMode(String businessId) {
        return movementSyncRepository != null && businessId != null
            && movementSyncRepository.findById(businessId)
                .map(zelisline.ub.credits.domain.CustomerMovementSync::movementMode).orElse(false);
    }

    /**
     * Cap on rows per up-stream request. A till offline for weeks would
     * otherwise build one enormous body (gateway/body-size limits, memory);
     * the scheduler's next flush pushes the remainder (WP-10).
     */
    private static final int SALES_BATCH_MAX = 200;
    private static final int SUPPLIES_BATCH_MAX = 100;
    private static final int WEB_ORDERS_BATCH_MAX = 200;

    public record SyncPushResult(
            int shiftsPushed, int salesPushed, int suppliesPushed,
            int orderConfirmationsPushed, boolean configured) {}

    public SyncPushResult pushPending() {
        String localId = desktopBusinessId == null ? "" : desktopBusinessId.trim();
        CloudSyncSession.Session mapping = cloudSyncSession
            .load()
            .orElse(null);
        if (mapping == null || localId.isEmpty()) {
            log.info("[DesktopSync] no cloud mapping — nothing to push.");
            return new SyncPushResult(0, 0, 0, 0, false);
        }

        // Sales not yet acknowledged by the cloud — includes sales made in the
        // still-open shift (realtime) and anything that piled up while offline.
        // Rows the online shop refused on their own are held back for a while
        // so they cannot block everything behind them (see isolateRejected).
        List<Sale> pendingSales = mergeById(
            saleRepository.findByBusinessIdAndCloudSyncedAtIsNullOrderBySoldAtAsc(localId),
            // Voided / refunded at the till after upload: send again (the
            // cloud applies the status change only, never the lines).
            saleRepository.findChangedSinceUploadForDesktop(
                    localId, Instant.now().minus(CHANGED_SALES_WINDOW)),
            Sale::getId)
            .stream()
            .filter(s -> !isHeldBack(s.getId()))
            .sorted(Comparator.comparing(Sale::getSoldAt, Comparator.nullsLast(Comparator.naturalOrder())))
            .toList();
        // Closed shifts whose final state was never uploaded (closing cash /
        // variance, or an empty shift) still need one last push at close.
        List<Shift> pendingClosedShifts = shiftRepository
            .findByBusinessIdAndStatusAndCloudSyncedAtIsNullOrderByClosedAtAsc(
                localId,
                SalesConstants.SHIFT_STATUS_CLOSED
            )
            .stream()
            .filter(s -> !isHeldBack(s.getId()))
            .toList();
        // Open shifts never uploaded (opened, no sale yet) and shifts changed
        // since their last upload (drawouts, paid-outs, refunds, close).
        // Copies of online shifts are never sent back.
        List<Shift> changedShifts = mergeById(
                shiftRepository.findDesktopUploadCandidates(localId),
                drawoutMirrorWriter == null
                    ? List.of()
                    : shiftRepository.findAllById(
                        drawoutMirrorWriter.shiftIdsWithDrawoutChangesAfterUpload(localId)),
                Shift::getId)
            .stream()
            .filter(s -> !isOnlineShiftCopy(s))
            .filter(s -> !isHeldBack(s.getId()))
            .toList();
        // Never upload a sale that belongs to a copy of an online shift (a web
        // sale pulled to this till and then touched here, e.g. a payment
        // correction): it would carry the copy over the real online shift.
        Set<String> copyShiftIds = shiftRepository
            .findAllById(pendingSales.stream().map(Sale::getShiftId).distinct().toList())
            .stream()
            .filter(DesktopSyncPushService::isOnlineShiftCopy)
            .map(Shift::getId)
            .collect(Collectors.toSet());
        if (!copyShiftIds.isEmpty()) {
            pendingSales = pendingSales.stream()
                .filter(s -> !copyShiftIds.contains(s.getShiftId()))
                .toList();
        }
        // Customers created or edited on the till since the last upload — pushed
        // in the SAME batch as the sales that reference them so the cloud's
        // sales.customer_id FK always resolves, whatever triggered the flush.
        List<Customer> dirtyCustomers = customerRepository.findDirtyForDesktopSync(localId)
            .stream()
            .filter(c -> !isHeldBack(c.getId()))
            .toList();
        // Same dirty-tracking pattern for the supplier directory.
        List<Supplier> dirtySuppliers = supplierRepository.findDirtyForDesktopSync(localId)
            .stream()
            .filter(s -> !isHeldBack(s.getId()))
            .toList();

        Set<String> shiftIds = new TreeSet<>();
        // Cap the batch so a long offline backlog is drained over several
        // flushes instead of one enormous request.
        List<Sale> batchSales = firstPage(pendingSales, SALES_BATCH_MAX);
        batchSales.forEach(s -> shiftIds.add(s.getShiftId()));
        pendingClosedShifts.forEach(s -> shiftIds.add(s.getId()));
        changedShifts.forEach(s -> shiftIds.add(s.getId()));
        if (shiftIds.isEmpty() && dirtyCustomers.isEmpty() && dirtySuppliers.isEmpty()) {
            int supplies = pushSupplies(localId, mapping);
            int confirmations = pushWebOrderConfirmations(localId, mapping);
            return new SyncPushResult(0, 0, supplies, confirmations, true);
        }
        log.info(
            "[DesktopSync] pushing {} of {} pending sale(s) in {} shift(s), {} customer(s) and {} supplier(s) to {}",
            batchSales.size(), pendingSales.size(), shiftIds.size(), dirtyCustomers.size(), dirtySuppliers.size(),
            mapping.origin());

        Map<String, Shift> shiftsById = shiftRepository
            .findAllById(shiftIds)
            .stream()
            .collect(Collectors.toMap(Shift::getId, s -> s));

        ShiftSyncRequest batch = buildBatch(batchSales, shiftsById, dirtyCustomers, dirtySuppliers, mapping);

        RestClient client = restClientBuilder.baseUrl(mapping.origin()).build();
        ShiftSyncAck ack;
        try {
            ack = postBatch(client, mapping, batch);
        } catch (ResponseStatusException e) {
            if (!isRejection(e)) {
                throw e;
            }
            // The cloud ingests a batch all-or-nothing, so one bad row used to
            // fail every retry and nothing newer ever reached the online shop.
            log.warn("[DesktopSync] the online shop refused a batch of {} sale(s); "
                + "sending them one at a time to find the bad row: {}", batchSales.size(), e.getReason());
            int salesPushed = isolateRejected(client, mapping, batchSales, shiftsById,
                mergeById(pendingClosedShifts, changedShifts, Shift::getId), dirtyCustomers, dirtySuppliers);
            int suppliesPushed = pushSupplies(localId, mapping);
            int confirmationsPushed = pushWebOrderConfirmations(localId, mapping);
            return new SyncPushResult(0, salesPushed, suppliesPushed, confirmationsPushed, true);
        }

        Instant syncedAt = Instant.now();
        batchSales.forEach(s -> markUploaded(s, syncedAt));

        // A closed shift is only fully uploaded once every one of its sales is
        // acknowledged; a shift with stragglers stays pending for the next run.
        List<Shift> closedToStamp = pendingClosedShifts.stream()
            .filter(s -> saleRepository.countByShiftIdAndCloudSyncedAtIsNull(s.getId()) == 0)
            .toList();
        closedToStamp.forEach(s -> markUploaded(s, syncedAt));
        stampChangedShifts(changedShifts, closedToStamp, syncedAt);

        dirtyCustomers.forEach(c -> c.setCloudSyncedAt(syncedAt));
        customerRepository.saveAll(dirtyCustomers);

        dirtySuppliers.forEach(s -> s.setCloudSyncedAt(syncedAt));
        supplierRepository.saveAll(dirtySuppliers);

        log.info(
            "[DesktopSync] acknowledged: {} sale(s) new, {} skipped; marked {} of {} sale(s), "
                + "{} shift(s), {} customer(s) and {} supplier(s) synced",
            ack.salesIngested(),
            ack.salesSkipped(),
            batchSales.size(),
            pendingSales.size(),
            closedToStamp.size(),
            dirtyCustomers.size(),
            dirtySuppliers.size()
        );

        // Supplies are pushed after the shifts batch so any suppliers upserted
        // above are already on the cloud and the raw_purchase_sessions.supplier_id
        // FK resolves even for a brand-new till-created supplier.
        int suppliesPushed = pushSupplies(localId, mapping);
        // Till-side order confirmations last: the cloud replays them through its
        // own fulfillment service (which notifies the customer).
        int confirmationsPushed = pushWebOrderConfirmations(localId, mapping);
        return new SyncPushResult(
            closedToStamp.size(), ack.salesIngested(), suppliesPushed, confirmationsPushed, true);
    }

    /**
     * Push till-side web-order confirmations (a cashier tapping "confirm" on a
     * paid online order). The cloud ingests them by replaying the transition
     * through its own fulfillment service, so the customer notification comes
     * from the same code path a web-side confirmation uses. Idempotent by
     * order id + transition; the till stamps {@code cloud_synced_at} on ack so
     * confirmed orders aren't re-pushed every flush.
     *
     * @return number of confirmations the cloud accepted
     */
    private int pushWebOrderConfirmations(String localId, CloudSyncSession.Session mapping) {
        List<WebOrder> dirtyOrders = webOrderRepository.findDirtyForDesktopSync(localId);
        if (dirtyOrders.isEmpty()) {
            return 0;
        }
        // Cap the request; un-acknowledged orders stay dirty and are re-pushed.
        List<WebOrder> batchOrders = firstPage(dirtyOrders, WEB_ORDERS_BATCH_MAX);
        log.info(
            "[DesktopSync] pushing {} of {} web order update(s) to {}",
            batchOrders.size(), dirtyOrders.size(), mapping.origin());

        List<WebOrderSyncSnapshot.OrderData> data = batchOrders.stream()
            .map(this::toWebOrderData)
            .toList();

        RestClient client = restClientBuilder.baseUrl(mapping.origin()).build();
        WebOrderSyncAck ack = postWebOrders(client, mapping, new WebOrderSyncSnapshot(data));

        // Stamp only the confirmations the cloud reports as processed:
        // applied, or permanently un-appliable. An order the cloud couldn't
        // handle transiently is left dirty so the next flush retries it — the
        // old "stamp everything" behavior silently dropped those.
        Instant syncedAt = Instant.now();
        List<String> processed = ack.processedOrderIds();
        List<WebOrder> stamped;
        if (processed == null) {
            // Older cloud with no per-order result — keep the previous
            // stamp-all behavior so we don't retry forever.
            stamped = batchOrders;
        } else {
            Set<String> done = new HashSet<>(processed);
            stamped = batchOrders.stream()
                .filter(o -> done.contains(o.getId()))
                .collect(Collectors.toList());
        }
        stamped.forEach(o -> o.setCloudSyncedAt(syncedAt));
        webOrderRepository.saveAll(stamped);

        log.info(
            "[DesktopSync] acknowledged: {} web order confirmation(s) applied, {} skipped, {} left to retry",
            ack.confirmationsApplied(),
            ack.confirmationsSkipped(),
            dirtyOrders.size() - stamped.size()
        );
        return ack.confirmationsApplied();
    }

    private static <T> List<T> firstPage(List<T> rows, int max) {
        return rows.size() <= max ? rows : rows.subList(0, max);
    }

    // ── Change tracking (ADR 0072) ────────────────────────────────────────

    /** Voids / refunds on sales older than this are not re-sent. */
    static final java.time.Duration CHANGED_SALES_WINDOW = java.time.Duration.ofDays(60);
    /** Device-key prefix the till gives its copies of online shifts. */
    public static final String ONLINE_SHIFT_KEY_PREFIX = "cloud:";

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private DrawoutMirrorWriter drawoutMirrorWriter;

    /**
     * Stamp the upload marker with a version-checked bulk update, so
     * updated_at does not move (any later write is then a real change) and a
     * row changed during the upload is not marked (it goes again).
     */
    private void markUploaded(Sale sale, Instant at) {
        if (saleRepository.markUploaded(sale.getId(), sale.getVersion(), at) == 0) {
            log.debug("[DesktopSync] sale {} changed during upload; it goes again next flush", sale.getId());
        }
    }

    private void markUploaded(Shift shift, Instant at) {
        if (shiftRepository.markUploaded(shift.getId(), shift.getVersion(), at) == 0) {
            log.debug("[DesktopSync] shift {} changed during upload; it goes again next flush", shift.getId());
        }
    }

    /** Once per start: put rows stamped by older builds in step (see the repositories). */
    public void tidyLegacyUploadMarkers() {
        String localId = desktopBusinessId == null ? "" : desktopBusinessId.trim();
        if (localId.isEmpty()) {
            return;
        }
        int sales = saleRepository.tidyLegacyUploadMarkers(localId);
        int shifts = shiftRepository.tidyLegacyUploadMarkers(localId);
        if (sales + shifts > 0) {
            log.info("[DesktopSync] put {} sale(s) and {} shift(s) stamped by an older build in step", sales, shifts);
        }
    }

    /**
     * Once per start: send this till's open shifts up again, so the online
     * shop marks each one as this till's and refuses to sell into, close or
     * move it online (ADR 0077 S4). Cheap — a till has a handful of open
     * shifts — and the online shop's ingest is idempotent.
     */
    public void requeueOpenShifts() {
        String localId = desktopBusinessId == null ? "" : desktopBusinessId.trim();
        if (localId.isEmpty()) {
            return;
        }
        int shifts = shiftRepository.requeueOpenShiftsForUpload(localId, SalesConstants.SHIFT_STATUS_OPEN);
        if (shifts > 0) {
            log.info("[DesktopSync] re-sending {} open shift(s) so the online shop knows they are this till's", shifts);
        }
    }

    /**
     * A copy of a shift run online (another till or the web POS). Current
     * copies carry the {@code cloud:} device key; copies made by older builds
     * (placeholders created by the sales pull) are closed with no counted
     * cash, which a real closed till shift always has.
     */
    public static boolean isOnlineShiftCopy(Shift s) {
        String key = s.getTillDeviceKey();
        if (key != null && key.startsWith(ONLINE_SHIFT_KEY_PREFIX)) {
            return true;
        }
        return SalesConstants.SHIFT_STATUS_CLOSED.equals(s.getStatus())
            && s.getCountedClosingCash() == null
            && s.getCloudSyncedAt() != null;
    }

    private static <T> List<T> mergeById(List<T> a, List<T> b, java.util.function.Function<T, String> id) {
        Map<String, T> out = new java.util.LinkedHashMap<>();
        a.forEach(x -> out.put(id.apply(x), x));
        b.forEach(x -> out.putIfAbsent(id.apply(x), x));
        return new ArrayList<>(out.values());
    }

    /**
     * Mark uploaded shifts as synced. An open shift is stamped right away (a
     * later sale or drawout changes it again); a closed one only once all its
     * sales are uploaded. A shift changed at the till during the upload fails
     * its optimistic-lock check and simply goes again next time.
     */
    private void stampChangedShifts(List<Shift> changed, List<Shift> alreadyStamped, Instant syncedAt) {
        Set<String> done = alreadyStamped.stream().map(Shift::getId).collect(Collectors.toSet());
        for (Shift s : changed) {
            if (done.contains(s.getId())) {
                continue;
            }
            if (SalesConstants.SHIFT_STATUS_CLOSED.equals(s.getStatus())
                    && saleRepository.countByShiftIdAndCloudSyncedAtIsNull(s.getId()) > 0) {
                continue;
            }
            markUploaded(s, syncedAt);
        }
    }

    // ── Rejected rows ─────────────────────────────────────────────────────

    /** How long a refused row waits before it is tried again (master data may have caught up). */
    static final Duration HELD_BACK_RETRY_AFTER = Duration.ofMinutes(30);
    /** Rows sent one by one per flush once a batch is refused; the rest follow next flush. */
    static final int ISOLATE_MAX = 50;

    /** A sale, shift, customer or supplier the online shop refused on its own. */
    public record HeldBack(String kind, String id, Instant soldAt, String reason, Instant heldAt) {}

    private final Map<String, HeldBack> heldBack = new ConcurrentHashMap<>();

    /** Rows currently held back, oldest sale first — shown on the sync pill. In memory; a restart retries them. */
    public List<HeldBack> heldBack() {
        return heldBack.values().stream()
            .sorted(Comparator.comparing(HeldBack::heldAt))
            .toList();
    }

    private boolean isHeldBack(String id) {
        HeldBack h = heldBack.get(id);
        if (h == null) {
            return false;
        }
        if (h.heldAt().plus(HELD_BACK_RETRY_AFTER).isBefore(Instant.now())) {
            heldBack.remove(id);
            return false;
        }
        return true;
    }

    /**
     * Send a refused batch again row by row: every row the online shop accepts
     * is stamped as synced, and each row it refuses on its own is held back
     * (with the shop's reason) so the rows behind it keep flowing. A network
     * failure part-way stops the run; what was stamped stays stamped.
     *
     * @return number of sales the online shop accepted
     */
    private int isolateRejected(
            RestClient client,
            CloudSyncSession.Session mapping,
            List<Sale> batchSales,
            Map<String, Shift> shiftsById,
            List<Shift> pendingClosedShifts,
            List<Customer> dirtyCustomers,
            List<Supplier> dirtySuppliers) {
        int budget = ISOLATE_MAX;
        // Directory rows first: sales may reference them.
        for (Customer c : dirtyCustomers) {
            if (budget-- <= 0) {
                return 0;
            }
            String why = tryPost(client, mapping,
                buildBatch(List.of(), Map.of(), List.of(c), List.of(), mapping));
            if (why == null) {
                c.setCloudSyncedAt(Instant.now());
                customerRepository.save(c);
            } else {
                hold("customer", c.getId(), null, why);
            }
        }
        for (Supplier s : dirtySuppliers) {
            if (budget-- <= 0) {
                return 0;
            }
            String why = tryPost(client, mapping,
                buildBatch(List.of(), Map.of(), List.of(), List.of(s), mapping));
            if (why == null) {
                s.setCloudSyncedAt(Instant.now());
                supplierRepository.save(s);
            } else {
                hold("supplier", s.getId(), null, why);
            }
        }
        int accepted = 0;
        for (Sale sale : batchSales) {
            if (budget-- <= 0) {
                return accepted;
            }
            Shift shift = shiftsById.get(sale.getShiftId());
            Map<String, Shift> one = shift == null ? Map.of() : Map.of(shift.getId(), shift);
            String why = tryPost(client, mapping,
                buildBatch(List.of(sale), one, List.of(), List.of(), mapping));
            if (why == null) {
                markUploaded(sale, Instant.now());
                accepted++;
            } else {
                hold("sale", sale.getId(), sale.getSoldAt(), why);
            }
        }
        for (Shift shift : pendingClosedShifts) {
            if (saleRepository.countByShiftIdAndCloudSyncedAtIsNull(shift.getId()) > 0) {
                continue;
            }
            if (budget-- <= 0) {
                return accepted;
            }
            String why = tryPost(client, mapping,
                buildBatch(List.of(), Map.of(shift.getId(), shift), List.of(), List.of(), mapping));
            if (why == null) {
                markUploaded(shift, Instant.now());
            } else {
                hold("shift", shift.getId(), null, why);
            }
        }
        return accepted;
    }

    /** Post one batch; null when accepted, the shop's reason when it refused it. Network errors propagate. */
    private String tryPost(RestClient client, CloudSyncSession.Session mapping, ShiftSyncRequest batch) {
        try {
            postBatch(client, mapping, batch);
            return null;
        } catch (ResponseStatusException e) {
            if (!isRejection(e)) {
                throw e;
            }
            return e.getReason();
        }
    }

    private void hold(String kind, String id, Instant soldAt, String reason) {
        String why = reason == null ? "refused" : reason;
        if (why.length() > 300) {
            why = why.substring(0, 300) + "…";
        }
        heldBack.put(id, new HeldBack(kind, id, soldAt, why, Instant.now()));
        log.warn("[DesktopSync] the online shop refused {} {} — held back for {} min: {}",
            kind, id, HELD_BACK_RETRY_AFTER.toMinutes(), why);
    }

    /**
     * True only when the online shop answered and refused the content: 400
     * (validation), 409 (a missing reference or duplicate — how the shop
     * reports constraint violations) or 422. Anything else — 404 or 5xx while
     * the shop is being deployed, timeouts, an expired session — is the shop
     * being unavailable, and holding good rows back would only delay them.
     */
    static boolean isRejection(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof org.springframework.web.client.RestClientResponseException r) {
                int code = r.getStatusCode().value();
                return code == 400 || code == 409 || code == 422;
            }
        }
        return false;
    }

    /** Order + its lines (context for the cloud's fulfillment transition). */
    private WebOrderSyncSnapshot.OrderData toWebOrderData(WebOrder order) {
        List<WebOrderSyncSnapshot.LineData> lines = webOrderLineRepository
            .findByOrderIdOrderByLineIndexAsc(order.getId())
            .stream()
            .map(l -> new WebOrderSyncSnapshot.LineData(
                l.getId(),
                l.getItemId(),
                l.getItemName(),
                l.getVariantName(),
                l.getQuantity(),
                l.getUnitPrice(),
                l.getLineTotal(),
                l.getLineIndex()))
            .toList();
        return new WebOrderSyncSnapshot.OrderData(
            order.getId(),
            order.getCode(),
            order.getChannel(),
            order.getCatalogBranchId(),
            order.getStatus(),
            order.getFulfillmentStatus(),
            order.getCurrency(),
            order.getGrandTotal(),
            order.getCustomerName(),
            order.getCustomerPhone(),
            order.getCustomerEmail(),
            order.getNotes(),
            order.getPaidAt(),
            order.getCreatedAt(),
            order.getUpdatedAt(),
            order.getPickupTicketPrintedAt(),
            order.getExpiresAt(),
            lines
        );
    }

    private WebOrderSyncAck postWebOrders(
            RestClient client,
            CloudSyncSession.Session session,
            WebOrderSyncSnapshot batch) {
        try {
            return doPostWebOrders(client, session, batch);
        } catch (Exception e) {
            if (!isUnauthorized(e)) {
                throw new ResponseStatusException(
                    HttpStatus.BAD_GATEWAY,
                    "Could not upload order confirmations to the online shop (" + e.getMessage() + ")"
                );
            }
            CloudSyncSession.Session refreshed = cloudSyncSession
                .refresh(client, session)
                .orElse(null);
            if (refreshed == null) {
                throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED,
                    "Your online-shop session has expired — open Settings → Sync to reconnect"
                );
            }
            try {
                return doPostWebOrders(client, refreshed, batch);
            } catch (Exception e2) {
                throw new ResponseStatusException(
                    HttpStatus.BAD_GATEWAY,
                    "Could not upload order confirmations to the online shop (" + e2.getMessage() + ")"
                );
            }
        }
    }

    private WebOrderSyncAck doPostWebOrders(
            RestClient client,
            CloudSyncSession.Session session,
            WebOrderSyncSnapshot batch) {
        WebOrderSyncAck ack = client
            .post()
            .uri("/api/v1/desktop/sync/web-orders")
            .header("Authorization", "Bearer " + session.accessToken())
            .header("X-Tenant-Id", session.cloudBusinessId())
            .contentType(MediaType.APPLICATION_JSON)
            .body(batch)
            .retrieve()
            .body(WebOrderSyncAck.class);
        if (ack == null) {
            throw new ResponseStatusException(
                HttpStatus.BAD_GATEWAY,
                "The online shop returned an empty acknowledgment"
            );
        }
        return ack;
    }

    private ShiftSyncRequest buildBatch(
            List<Sale> pendingSales,
            Map<String, Shift> shiftsById,
            List<Customer> dirtyCustomers,
            List<Supplier> dirtySuppliers,
            CloudSyncSession.Session mapping) {
        Set<String> cloudStaffIds = mapping.staffIds().stream().collect(Collectors.toSet());
        String ownerUserId = mapping.ownerUserId();

        boolean movements = movementMode(desktopBusinessId == null ? null : desktopBusinessId.trim());
        List<ShiftSyncRequest.CustomerData> customerData = dirtyCustomers.stream()
            .map(c -> toCustomerData(c, movements))
            .toList();

        List<ShiftSyncRequest.SupplierData> supplierData = dirtySuppliers.stream()
            .map(this::toSupplierData)
            .toList();

        Map<String, List<Sale>> salesByShift = pendingSales.stream()
            .collect(Collectors.groupingBy(Sale::getShiftId));

        List<ShiftSyncRequest.ShiftData> data = new ArrayList<>();
        for (Shift shift : shiftsById.values()) {
            List<ShiftSyncRequest.SaleData> sales = salesByShift
                .getOrDefault(shift.getId(), List.of())
                .stream()
                .map(s -> toSaleData(s, ownerUserId, cloudStaffIds))
                .toList();

            data.add(new ShiftSyncRequest.ShiftData(
                shift.getId(),
                shift.getBranchId(),
                blankToNull(shift.getTillDeviceKey()),
                shift.getStatus(),
                openedByCloudId(shift, ownerUserId, cloudStaffIds),
                shift.getOpeningCash(),
                shift.getExpectedClosingCash(),
                shift.getCountedClosingCash(),
                shift.getClosingVariance(),
                shift.getOpeningNotes(),
                shift.getClosingNotes(),
                shift.getVarianceReason(),
                shift.isBlindClosing(),
                shift.isAutoManaged(),
                shift.getOpenedAt(),
                shift.getClosedAt(),
                shift.getCashTakenOut(),
                sales,
                drawoutMirrorWriter == null ? null : drawoutMirrorWriter.dataForShift(shift.getId()),
                null
            ));
        }
        return new ShiftSyncRequest(data, customerData, supplierData,
            movements ? List.of(ShiftSyncRequest.CAPABILITY_CUSTOMER_MOVEMENTS) : null);
    }

    /**
     * Mirrored staff keep their cloud ids; locally-created till users fall back
     * to the owner so the shift's NOT NULL {@code opened_by} FK resolves on the
     * cloud (same rule as {@link #toSaleData} for {@code soldBy}).
     */
    private static String openedByCloudId(
            Shift shift,
            String ownerUserId,
            Set<String> cloudStaffIds) {
        return shift.getOpenedBy() != null
            && cloudStaffIds.contains(shift.getOpenedBy())
            ? shift.getOpenedBy()
            : ownerUserId;
    }

    /** Legacy shifts (no {@code X-Till-Device-Id} at open) upload a null key, never blank. */
    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private ShiftSyncRequest.SaleData toSaleData(
            Sale sale,
            String ownerUserId,
            Set<String> cloudStaffIds) {
        List<ShiftSyncRequest.SaleItemData> items = saleItemRepository
            .findBySaleIdOrderByLineIndexAsc(sale.getId())
            .stream()
            .map(this::toItemData)
            .toList();
        List<ShiftSyncRequest.SalePaymentData> payments = salePaymentRepository
            .findBySaleIdOrderBySortOrderAsc(sale.getId())
            .stream()
            .map(this::toPaymentData)
            .toList();

        // Mirrored staff keep their cloud ids, so a local cashier id is already
        // a cloud id. Locally-created till users (never seen by the cloud) fall
        // back to the owner so the sale still has a valid attribution.
        String soldByCloudId = sale.getSoldBy() != null
            && cloudStaffIds.contains(sale.getSoldBy())
            ? sale.getSoldBy()
            : ownerUserId;

        return new ShiftSyncRequest.SaleData(
            sale.getId(),
            sale.getBranchId(),
            sale.getStatus(),
            sale.getIdempotencyKey(),
            sale.getGrandTotal(),
            sale.getCashReceived(),
            soldByCloudId,
            sale.getCustomerId(),
            sale.getSoldAt(),
            sale.getVoidedAt(),
            sale.getVoidNotes(),
            sale.getRefundedTotal(),
            items,
            payments
        );
    }

    /** Customer + phones + live credit state, as the till's authoritative copy. */
    private ShiftSyncRequest.CustomerData toCustomerData(Customer customer, boolean movements) {
        List<ShiftSyncRequest.CustomerPhoneData> phones = customerPhoneRepository
            .findByCustomerIdOrderByCreatedAtAsc(customer.getId())
            .stream()
            .map(p -> new ShiftSyncRequest.CustomerPhoneData(
                p.getId(), p.getPhone(), p.isPrimary()))
            .toList();
        ShiftSyncRequest.CreditAccountData credit = creditAccountRepository
            .findByCustomerIdAndBusinessId(customer.getId(), customer.getBusinessId())
            .map(a -> movements
                // Limit and suspension only: the money travels as movements.
                ? new ShiftSyncRequest.CreditAccountData(
                    null, null, null, a.getCreditLimit(), a.isCreditSuspended(), a.getCreditSettingsChangedAt())
                : new ShiftSyncRequest.CreditAccountData(
                    a.getBalanceOwed(),
                    a.getWalletBalance(),
                    a.getLoyaltyPoints(),
                    a.getCreditLimit(),
                    a.isCreditSuspended(),
                    a.getCreditSettingsChangedAt()))
            .orElse(null);
        return new ShiftSyncRequest.CustomerData(
            customer.getId(),
            customer.getName(),
            customer.getEmail(),
            customer.getNotes(),
            phones,
            credit
        );
    }

    /** Supplier + contacts, as the till's authoritative copy (last-writer-wins). */
    private ShiftSyncRequest.SupplierData toSupplierData(Supplier supplier) {
        List<ShiftSyncRequest.SupplierContactData> contacts = supplierContactRepository
            .findBySupplierIdOrderByPrimaryContactDescNameAsc(supplier.getId())
            .stream()
            .map(c -> new ShiftSyncRequest.SupplierContactData(
                c.getId(), c.getName(), c.getRoleLabel(), c.getPhone(), c.getEmail(),
                c.isPrimaryContact()))
            .toList();
        return new ShiftSyncRequest.SupplierData(
            supplier.getId(),
            supplier.getName(),
            supplier.getCode(),
            supplier.getSupplierType(),
            supplier.getVatPin(),
            supplier.isTaxExempt(),
            supplier.getCreditTermsDays(),
            supplier.getCreditLimit(),
            supplier.getStatus(),
            supplier.getNotes(),
            supplier.getPaymentMethodPreferred(),
            supplier.getPaymentDetails(),
            supplier.getPayoutType(),
            supplier.getPayoutPhone(),
            supplier.getPayoutTillNumber(),
            supplier.getPayoutPaybillNumber(),
            supplier.getPayoutPaybillAccount(),
            supplier.getDefaultMarkupPct(),
            contacts
        );
    }

    private ShiftSyncRequest.SaleItemData toItemData(SaleItem item) {
        // Till batches are local-only (created at stock receipt on the till);
        // the cloud has no such batches, so sending the id would violate the
        // cloud's fk_si_batch foreign key and roll back the whole upload.
        return new ShiftSyncRequest.SaleItemData(
            item.getId(),
            item.getLineIndex(),
            item.getLineKind(),
            item.getLineLabel(),
            item.getDisplayName(),
            item.getItemId(),
            null,
            item.getQuantity(),
            item.getUnitPrice(),
            item.getLineTotal(),
            item.getUnitCost(),
            item.getCostTotal(),
            item.getProfit(),
            item.getRegularUnitPrice(),
            item.getDiscountAmount(),
            item.getDiscountId(),
            item.getDiscountName()
        );
    }

    private ShiftSyncRequest.SalePaymentData toPaymentData(SalePayment payment) {
        return new ShiftSyncRequest.SalePaymentData(
            payment.getId(),
            payment.getMethod(),
            payment.getAmount(),
            payment.getReference(),
            payment.getSortOrder()
        );
    }

    /**
     * Push till-recorded supplies (posted Path B sessions + their invoices) to
     * the cloud. Idempotent: the cloud skips session ids it already stored, and
     * only then does the till stamp {@code cloud_synced_at}. The sync scheduler
     * runs this AFTER the shifts/customers/suppliers batch in the same flush,
     * so referenced suppliers always exist cloud-side first.
     *
     * @return number of sessions the cloud accepted as new
     */
    private int pushSupplies(String localId, CloudSyncSession.Session mapping) {
        List<RawPurchaseSession> dirtySupplies =
            rawPurchaseSessionRepository.findDirtyForDesktopSync(localId);
        if (dirtySupplies.isEmpty()) {
            return 0;
        }
        // Cap the request; the rest is pushed on the next flush.
        List<RawPurchaseSession> batchSupplies = firstPage(dirtySupplies, SUPPLIES_BATCH_MAX);
        log.info(
            "[DesktopSync] pushing {} of {} supply session(s) to {}",
            batchSupplies.size(), dirtySupplies.size(), mapping.origin());

        List<SupplySyncSnapshot.SupplyData> data = batchSupplies.stream()
            .map(this::toSupplyData)
            .toList();

        RestClient client = restClientBuilder.baseUrl(mapping.origin()).build();
        SupplySyncAck ack = postSupplies(client, mapping, new SupplySyncSnapshot(data));

        Instant syncedAt = Instant.now();
        batchSupplies.forEach(s -> s.setCloudSyncedAt(syncedAt));
        rawPurchaseSessionRepository.saveAll(batchSupplies);

        log.info(
            "[DesktopSync] acknowledged: {} supply session(s) new, {} skipped",
            ack.sessionsIngested(),
            ack.sessionsSkipped()
        );
        return ack.sessionsIngested();
    }

    /** Session + raw lines + resulting invoice, as the till's authoritative copy. */
    private SupplySyncSnapshot.SupplyData toSupplyData(RawPurchaseSession session) {
        List<SupplySyncSnapshot.SupplyLineData> lines = rawPurchaseLineRepository
            .findBySessionIdOrderBySortOrderAscIdAsc(session.getId())
            .stream()
            .map(l -> new SupplySyncSnapshot.SupplyLineData(
                l.getId(),
                l.getSortOrder(),
                l.getDescriptionText(),
                l.getAmountMoney(),
                l.getSuggestedItemId(),
                l.getLineStatus(),
                l.getPostedItemId(),
                l.getUsableQty(),
                l.getWastageQty(),
                l.getDraftQty(),
                l.getDraftUnitCost(),
                l.getDraftSellPrice(),
                l.getDraftExpiryDate(),
                l.getPackOptionId()))
            .toList();
        // Double-posts can leave more than one invoice on a session; the newest
        // one is the authoritative document.
        List<SupplierInvoice> invoices = supplierInvoiceRepository
            .findByRawPurchaseSessionIdOrderByCreatedAtDesc(session.getId());
        SupplierInvoice invoice = invoices.isEmpty() ? null : invoices.get(0);
        List<SupplySyncSnapshot.InvoiceLineData> invoiceLines = invoice == null
            ? null
            : supplierInvoiceLineRepository
                .findByInvoiceIdOrderBySortOrderAsc(invoice.getId())
                .stream()
                .map(DesktopSyncPushService::toInvoiceLineData)
                .toList();
        return new SupplySyncSnapshot.SupplyData(
            session.getId(),
            session.getSupplierId(),
            session.getBranchId(),
            session.getReceivedAt(),
            session.getStatus(),
            session.getNotes(),
            session.getUpdatedAt(),
            lines,
            invoice == null ? null : new SupplySyncSnapshot.InvoiceData(
                invoice.getId(),
                invoice.getInvoiceNumber(),
                invoice.getInvoiceDate(),
                invoice.getDueDate(),
                invoice.getSubtotal(),
                invoice.getTaxTotal(),
                invoice.getGrandTotal(),
                invoice.getStatus(),
                invoice.getNotes(),
                invoiceLines,
                invoice.getCreatedAt()
            )
        );
    }

    private static SupplySyncSnapshot.InvoiceLineData toInvoiceLineData(SupplierInvoiceLine l) {
        return new SupplySyncSnapshot.InvoiceLineData(
            l.getId(),
            l.getDescription(),
            l.getItemId(),
            l.getQty(),
            l.getUnitCost(),
            l.getLineTotal(),
            l.getSortOrder(),
            l.getRawLineId());
    }

    private SupplySyncAck postSupplies(
            RestClient client,
            CloudSyncSession.Session session,
            SupplySyncSnapshot batch) {
        try {
            return doPostSupplies(client, session, batch);
        } catch (Exception e) {
            if (!isUnauthorized(e)) {
                throw new ResponseStatusException(
                    HttpStatus.BAD_GATEWAY,
                    "Could not upload supplies to the online shop (" + e.getMessage() + ")"
                );
            }
            CloudSyncSession.Session refreshed = cloudSyncSession
                .refresh(client, session)
                .orElse(null);
            if (refreshed == null) {
                throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED,
                    "Your online-shop session has expired — open Settings → Sync to reconnect"
                );
            }
            try {
                return doPostSupplies(client, refreshed, batch);
            } catch (Exception e2) {
                throw new ResponseStatusException(
                    HttpStatus.BAD_GATEWAY,
                    "Could not upload supplies to the online shop (" + e2.getMessage() + ")"
                );
            }
        }
    }

    private SupplySyncAck doPostSupplies(
            RestClient client,
            CloudSyncSession.Session session,
            SupplySyncSnapshot batch) {
        SupplySyncAck ack = client
            .post()
            .uri("/api/v1/desktop/sync/supplies")
            .header("Authorization", "Bearer " + session.accessToken())
            .header("X-Tenant-Id", session.cloudBusinessId())
            .contentType(MediaType.APPLICATION_JSON)
            .body(batch)
            .retrieve()
            .body(SupplySyncAck.class);
        if (ack == null) {
            throw new ResponseStatusException(
                HttpStatus.BAD_GATEWAY,
                "The online shop returned an empty acknowledgment"
            );
        }
        return ack;
    }

    /**
     * POST the batch to the cloud; refreshes the stored token once and retries
     * when the access token has expired.
     */
    private ShiftSyncAck postBatch(
            RestClient client,
            CloudSyncSession.Session session,
            ShiftSyncRequest batch) {
        try {
            return doPost(client, session, batch);
        } catch (Exception e) {
            if (!isUnauthorized(e)) {
                throw new ResponseStatusException(
                    HttpStatus.BAD_GATEWAY,
                    "Could not upload sales to the online shop (" + e.getMessage() + ")",
                    e
                );
            }
            CloudSyncSession.Session refreshed = cloudSyncSession
                .refresh(client, session)
                .orElse(null);
            if (refreshed == null) {
                throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED,
                    "Your online-shop session has expired — open Settings → Sync to reconnect"
                );
            }
            try {
                return doPost(client, refreshed, batch);
            } catch (Exception e2) {
                throw new ResponseStatusException(
                    HttpStatus.BAD_GATEWAY,
                    "Could not upload sales to the online shop (" + e2.getMessage() + ")",
                    e2
                );
            }
        }
    }

    private ShiftSyncAck doPost(
            RestClient client,
            CloudSyncSession.Session session,
            ShiftSyncRequest batch) {
        ShiftSyncAck ack = client
            .post()
            .uri("/api/v1/desktop/sync/shifts")
            .header("Authorization", "Bearer " + session.accessToken())
            .header("X-Tenant-Id", session.cloudBusinessId())
            .contentType(MediaType.APPLICATION_JSON)
            .body(batch)
            .retrieve()
            .body(ShiftSyncAck.class);
        if (ack == null) {
            throw new ResponseStatusException(
                HttpStatus.BAD_GATEWAY,
                "The online shop returned an empty acknowledgment"
            );
        }
        return ack;
    }

    private static boolean isUnauthorized(Exception e) {
        // Prefer the structural status over message matching — a differently
        // wrapped 401 must still trigger a token refresh.
        if (e instanceof org.springframework.web.client.RestClientResponseException r) {
            return r.getStatusCode().value() == 401;
        }
        if (e instanceof org.springframework.web.server.ResponseStatusException rse) {
            return rse.getStatusCode().value() == 401;
        }
        String message = e.getMessage();
        return message != null
            && (message.contains("401") || message.contains("Unauthorized"));
    }
}
