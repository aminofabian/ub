package zelisline.ub.desktop.application;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.server.ResponseStatusException;
import zelisline.ub.catalog.domain.Category;
import zelisline.ub.catalog.domain.Item;
import zelisline.ub.catalog.domain.ItemType;
import zelisline.ub.catalog.repository.CategoryRepository;
import zelisline.ub.catalog.repository.ItemRepository;
import zelisline.ub.catalog.repository.ItemTypeRepository;
import zelisline.ub.credits.domain.CreditAccount;
import zelisline.ub.credits.domain.Customer;
import zelisline.ub.credits.domain.CustomerPhone;
import zelisline.ub.credits.repository.CreditAccountRepository;
import zelisline.ub.credits.repository.CustomerPhoneRepository;
import zelisline.ub.credits.repository.CustomerRepository;
import zelisline.ub.desktop.api.dto.CloudSalesSnapshot;
import zelisline.ub.desktop.api.dto.MasterDataSnapshot;
import zelisline.ub.desktop.api.dto.SupplierInvoicePaymentsRequest;
import zelisline.ub.desktop.api.dto.SupplierInvoicePaymentsSnapshot;
import zelisline.ub.desktop.api.dto.SupplySyncSnapshot;
import zelisline.ub.desktop.api.dto.WebOrderSyncSnapshot;
import zelisline.ub.identity.repository.UserRepository;
import zelisline.ub.pricing.domain.TaxRate;
import zelisline.ub.pricing.repository.TaxRateRepository;
import zelisline.ub.purchasing.PurchasingConstants;
import zelisline.ub.purchasing.domain.RawPurchaseLine;
import zelisline.ub.purchasing.domain.RawPurchaseSession;
import zelisline.ub.purchasing.domain.StockMovement;
import zelisline.ub.purchasing.domain.SupplierInvoice;
import zelisline.ub.purchasing.domain.SupplierInvoiceLine;
import zelisline.ub.purchasing.repository.RawPurchaseLineRepository;
import zelisline.ub.purchasing.repository.RawPurchaseSessionRepository;
import zelisline.ub.purchasing.repository.StockMovementRepository;
import zelisline.ub.purchasing.repository.SupplierInvoiceLineRepository;
import zelisline.ub.purchasing.repository.SupplierInvoiceRepository;
import zelisline.ub.desktop.api.dto.InventoryMovementSyncSnapshot;
import zelisline.ub.desktop.api.dto.CloudCustomerSyncSnapshot;
import zelisline.ub.desktop.api.dto.StockReconcileSnapshot;
import zelisline.ub.sales.SalesConstants;
import zelisline.ub.sales.domain.Sale;
import zelisline.ub.sales.domain.SaleItem;
import zelisline.ub.sales.domain.SaleLineKinds;
import zelisline.ub.sales.domain.SalePayment;
import zelisline.ub.sales.domain.Shift;
import zelisline.ub.sales.repository.SaleItemRepository;
import zelisline.ub.sales.repository.SalePaymentRepository;
import zelisline.ub.sales.repository.SaleRepository;
import zelisline.ub.sales.repository.ShiftRepository;
import zelisline.ub.suppliers.application.SupplierPayoutPhoneVerificationService;
import zelisline.ub.suppliers.domain.Supplier;
import zelisline.ub.suppliers.domain.SupplierContact;
import zelisline.ub.suppliers.repository.SupplierContactRepository;
import zelisline.ub.suppliers.repository.SupplierRepository;
import zelisline.ub.storefront.domain.WebOrder;
import zelisline.ub.wholesale.domain.SalesOrder;
import zelisline.ub.wholesale.domain.SalesOrderLine;
import zelisline.ub.wholesale.repository.SalesOrderRepository;
import zelisline.ub.wholesale.repository.SalesOrderLineRepository;
import zelisline.ub.desktop.api.dto.SalesOrderSyncSnapshot;
import zelisline.ub.desktop.api.dto.TradeAccountSyncSnapshot;
import zelisline.ub.desktop.api.dto.SalesInvoiceSyncSnapshot;
import zelisline.ub.wholesale.domain.TradeAccount;
import zelisline.ub.wholesale.domain.SalesInvoice;
import zelisline.ub.wholesale.domain.SalesReceipt;
import zelisline.ub.wholesale.domain.SalesCreditNote;
import zelisline.ub.wholesale.repository.TradeAccountRepository;
import zelisline.ub.wholesale.repository.SalesInvoiceRepository;
import zelisline.ub.wholesale.repository.SalesReceiptRepository;
import zelisline.ub.wholesale.repository.SalesCreditNoteRepository;
import zelisline.ub.tenancy.application.FeatureFlagService;
import zelisline.ub.storefront.domain.WebOrderLine;
import zelisline.ub.storefront.repository.WebOrderLineRepository;
import zelisline.ub.storefront.repository.WebOrderRepository;
import zelisline.ub.tenancy.domain.Branch;
import zelisline.ub.tenancy.domain.Business;
import zelisline.ub.tenancy.repository.BranchRepository;
import zelisline.ub.tenancy.repository.BusinessRepository;

/**
 * Re-pull of the online shop's master data into a connected desktop install —
 * the "down" direction of sync, run by the Settings → Sync now action.
 *
 * <p>Idempotent upsert by the shared entity ids: rows that already exist are
 * updated (so price/catalog changes from the cloud reach the till), new rows
 * are inserted. Deletions are intentionally NOT propagated in v1 — the till
 * may still hold local sales referencing items the cloud retired.
 *
 * <p>Auth: uses the stored cloud session, refreshing the token once when it
 * has expired (see {@link CloudSyncSession}).
 */
@Service
@Profile("desktop")
@RequiredArgsConstructor
public class DesktopSyncPullService {

    private static final Logger log = LoggerFactory.getLogger(DesktopSyncPullService.class);

    private static final ObjectMapper JSON = new ObjectMapper();

    /** Page size used when downloading cloud sales (matches the controller). */
    private static final int SALES_PAGE_SIZE = 500;
    private static final int MOVEMENTS_PAGE_SIZE = 500;
    /** Safety cap on pull pagination so a pathological cursor cannot loop forever. */
    private static final int MAX_PULL_PAGES = 200;
    /** How far back the startup repair pass re-pulls supplies. */
    static final java.time.Duration SUPPLIES_REPAIR_WINDOW = java.time.Duration.ofDays(30);
    /** Supplier bills whose online paid total the till keeps current. */
    static final java.time.Period SUPPLIER_PAYMENTS_WINDOW = java.time.Period.ofDays(180);
    /** Minimum gap between supplier-payment refreshes. */
    static final java.time.Duration SUPPLIER_PAYMENTS_MIN_INTERVAL = java.time.Duration.ofMinutes(5);
    /** How far back the startup repair pass re-pulls cloud sales. */
    static final java.time.Duration REPAIR_WINDOW = java.time.Duration.ofDays(3);
    /** Minimum gap between master-data refreshes triggered by the sales pull. */
    static final java.time.Duration MASTER_REFRESH_MIN_INTERVAL = java.time.Duration.ofMinutes(10);

    private final BusinessRepository businessRepository;
    private final BranchRepository branchRepository;
    private final CategoryRepository categoryRepository;
    private final ItemRepository itemRepository;
    private final ItemTypeRepository itemTypeRepository;
    private final TaxRateRepository taxRateRepository;
    private final DesktopStaffSyncService staffSyncService;
    private final DesktopMediaSyncService mediaSyncService;
    private final CloudSyncSession cloudSyncSession;
    private final TransactionTemplate transactionTemplate;
    private final DesktopSyncProgressService syncProgress;
    private final SaleRepository saleRepository;
    private final SaleItemRepository saleItemRepository;
    private final SalePaymentRepository salePaymentRepository;
    private final ShiftRepository shiftRepository;
    private final UserRepository userRepository;
    private final SupplierRepository supplierRepository;
    private final SupplierContactRepository supplierContactRepository;
    private final CustomerRepository customerRepository;
    private final CustomerPhoneRepository customerPhoneRepository;
    private final CreditAccountRepository creditAccountRepository;
    private final RawPurchaseSessionRepository rawPurchaseSessionRepository;
    private final RawPurchaseLineRepository rawPurchaseLineRepository;
    private final SupplierInvoiceRepository supplierInvoiceRepository;
    private final SupplierInvoiceLineRepository supplierInvoiceLineRepository;
    private final WebOrderRepository webOrderRepository;
    private final WebOrderLineRepository webOrderLineRepository;
    private final RestClient.Builder restClientBuilder;
    private final StockMovementRepository stockMovementRepository;
    private final DesktopStockCursor stockCursor;
    private final SalesOrderRepository salesOrderRepository;
    private final SalesOrderLineRepository salesOrderLineRepository;
    private final DesktopTradeCursor tradeCursor;
    private final FeatureFlagService featureFlagService;
    private final TradeAccountRepository tradeAccountRepository;
    private final SalesInvoiceRepository salesInvoiceRepository;
    private final SalesReceiptRepository salesReceiptRepository;
    private final SalesCreditNoteRepository salesCreditNoteRepository;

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

    /** APP_DATA; holds the one-time sale-time repair marker. */
    @Value("${APP_DATA:${user.home}/.palmart}")
    private String appDataDir;

    /**
     * Written after the first full-history pass that took every synced sale's time from the
     * online shop. Tills whose Windows time zone was wrong (or later changed) stored sale times
     * hours off; that pass puts them right once, then the 3-day repair keeps them right.
     */
    static final String SALE_TIME_REPAIR_MARKER = "conf/sale-times-from-cloud-v1";
    /** Differences smaller than this are rounding, not a wrong time. */
    static final java.time.Duration SALE_TIME_TOLERANCE = java.time.Duration.ofMinutes(1);

    public record PullResult(
        int branches,
        int categories,
        int items,
        int taxRates,
        int staff,
        int images,
        int suppliers
    ) {}

    // synchronized: the full sync and the sales pull can both trigger it.
    public synchronized PullResult pullMasterData() {
        java.time.Instant startedAt = java.time.Instant.now();
        String localId = desktopBusinessId == null ? "" : desktopBusinessId.trim();
        CloudSyncSession.Session mapping = cloudSyncSession.load().orElse(null);
        if (mapping == null || localId.isEmpty()) {
            throw new ResponseStatusException(
                HttpStatus.CONFLICT,
                "This PC is not connected to an online shop yet"
            );
        }

        RestClient client = restClientBuilder.baseUrl(mapping.origin()).build();
        syncProgress.downloadStarted();
        SnapshotFetch fetch = fetchSnapshot(client, mapping);
        MasterDataSnapshot snapshot = fetch.snapshot();
        syncProgress.applyStarted(snapshot.items() == null ? 0 : snapshot.items().size());

        UpsertOutcome outcome = transactionTemplate.execute(status -> upsert(localId, snapshot));
        if (outcome == null) {
            throw new ResponseStatusException(
                HttpStatus.INTERNAL_SERVER_ERROR,
                "Sync failed — nothing was written"
            );
        }

        // Re-host product photos + store branding in the background (network I/O
        // must not hold the transaction OR the HTTP request open) and remember
        // the mirrored staff ids so pushed sales can be attributed to the real cashier.
        mediaSyncService.rehostAsync(localId, outcome.pendingImages(), outcome.pendingBranding());
        cloudSyncSession.persistStaffIds(fetch.session(), outcome.staffIds());

        lastMasterDataOkStartedAt = startedAt;
        PullResult result = outcome.result();
        log.info(
            "[DesktopSync] pull refresh: {} branch(es), {} category(ies), {} item(s), {} tax rate(s), {} staff, {} image(s)",
            result.branches(),
            result.categories(),
            result.items(),
            result.taxRates(),
            result.staff(),
            result.images()
        );
        return result;
    }

    /**
     * Pull sales made on the cloud (web POS / other tills) into this till —
     * the "down" direction for sales, so every sale shows up at the till and in
     * its local reports regardless of where it was made.
     *
     * <p>Incremental via {@code lastSalesPullAt} (stored in cloud-sync.json) and
     * idempotent by sale id: sales already present locally (including this
     * till's own uploads) are skipped. Pulled sales are stamped
     * {@code cloud_synced_at} so they are never pushed back up.
     *
     * @return number of new sales mirrored into the local database
     */
    public int pullCloudSales() {
        return pullCloudSales(null);
    }

    /**
     * Startup repair pass: pull the last {@link #REPAIR_WINDOW} again, even if
     * the cursor is past it. Re-pulled sales already on the till get any lines
     * an older pull dropped, and cloud sales uploaded late (another till or an
     * offline web POS catching up, with an older {@code soldAt}) are picked up.
     * The stored cursor never moves backwards.
     */
    public int repairRecentCloudSales() {
        java.nio.file.Path marker = appDataDir == null || appDataDir.isBlank()
            ? null
            : java.nio.file.Path.of(appDataDir).resolve(SALE_TIME_REPAIR_MARKER);
        if (marker != null && !java.nio.file.Files.exists(marker)) {
            // First start with this build: walk the whole history once so every synced sale
            // takes the online shop's time (see SALE_TIME_REPAIR_MARKER).
            int n = pullCloudSales(java.time.Instant.EPOCH);
            try {
                java.nio.file.Files.createDirectories(marker.getParent());
                java.nio.file.Files.writeString(marker, java.time.Instant.now().toString());
            } catch (java.io.IOException e) {
                log.warn("[DesktopSync] could not record the sale-time repair: {}", e.getMessage());
            }
            return n;
        }
        return pullCloudSales(java.time.Instant.now().minus(REPAIR_WINDOW));
    }

    /** One sales pull at a time: the quick web-sales poll and the full flush both call it. */
    private final java.util.concurrent.locks.ReentrantLock salesPullLock =
        new java.util.concurrent.locks.ReentrantLock();

    private int pullCloudSales(java.time.Instant repairFrom) {
        if (!salesPullLock.tryLock()) {
            return 0; // another pull is running; it will bring the same sales
        }
        try {
            return doPullCloudSales(repairFrom);
        } finally {
            salesPullLock.unlock();
        }
    }

    private int doPullCloudSales(java.time.Instant repairFrom) {
        String localId = desktopBusinessId == null ? "" : desktopBusinessId.trim();
        CloudSyncSession.Session mapping = cloudSyncSession.load().orElse(null);
        if (mapping == null || localId.isEmpty()) {
            throw new ResponseStatusException(
                HttpStatus.CONFLICT,
                "This PC is not connected to an online shop yet"
            );
        }

        java.time.Instant saved = mapping.lastSalesPullAt() != null
            ? mapping.lastSalesPullAt()
            : java.time.Instant.EPOCH;
        java.time.Instant cursor = repairFrom != null && repairFrom.isBefore(saved)
            ? repairFrom
            : saved;
        RestClient client = restClientBuilder.baseUrl(mapping.origin()).build();

        // A till that was offline for a while can have many pages of cloud sales
        // to mirror; keep pulling until a page comes back short (the cursor
        // advances per page, so an interrupted run resumes where it left off).
        int total = 0;
        int pages = 0;
        while (true) {
            if (++pages > MAX_PULL_PAGES) {
                log.warn("[DesktopSync] cloud-sales pull hit the {} page cap; the rest follows next flush",
                    MAX_PULL_PAGES);
                break;
            }
            java.time.Instant pageFetchedAt = java.time.Instant.now();
            CloudSalesSnapshot snapshot = fetchSales(client, mapping, cursor);
            List<CloudSalesSnapshot.CloudSaleData> sales = snapshot.sales();
            if (sales == null || sales.isEmpty()) {
                break;
            }

            // New products, branches or staff made online since the last
            // master-data sync: fetch them first so the sales keep their lines.
            refreshMasterDataIfMissing(localId, sales);

            Integer inserted = transactionTemplate.execute(status ->
                upsertCloudSales(localId, snapshot, pageFetchedAt));
            if (inserted == null) {
                throw new ResponseStatusException(
                    HttpStatus.INTERNAL_SERVER_ERROR,
                    "Sales pull failed — nothing was written"
                );
            }
            total += inserted;

            // Advance the cursor to the newest sale we've seen (>= semantics +
            // the idempotent skip make re-pulls safe).
            java.time.Instant newest = sales.stream()
                .map(CloudSalesSnapshot.CloudSaleData::soldAt)
                .filter(java.util.Objects::nonNull)
                .max(java.time.Instant::compareTo)
                .orElse(null);
            if (newest != null && newest.isAfter(cursor)) {
                cursor = newest;
                if (cursor.isAfter(saved)) {
                    cloudSyncSession.persistLastSalesPullAt(mapping, cursor);
                    saved = cursor;
                }
            }

            if (sales.size() < SALES_PAGE_SIZE) {
                break;
            }
        }
        log.info(
            "[DesktopSync] sales pull: {} new sale(s) from {} (cursor now {})",
            total, mapping.origin(), cursor
        );
        return total;
    }

    /**
     * Pull supplies posted on the cloud (web Path B receives) into this till —
     * the "down" direction of the supplies sync, so purchases made in the web
     * portal show up in the till's purchasing views and the two sides agree on
     * what was received and what is owed.
     *
     * <p>Incremental via {@code lastSuppliesPullAt} (stored in cloud-sync.json)
     * and idempotent by session id: sessions already present locally (including
     * this till's own uploads) are skipped. Mirrored sessions are stamped
     * {@code cloud_synced_at} so they are never pushed back up.
     *
     * @return number of new supply sessions mirrored into the local database
     */
    public int pullSupplies() {
        return pullSupplies(null);
    }

    /**
     * Startup repair pass for supplies: re-pull the last {@link #SUPPLIES_REPAIR_WINDOW}
     * so bills mirrored by older builds get their real creation time and
     * current status. The stored cursor never moves backwards.
     */
    public int repairRecentSupplies() {
        return pullSupplies(java.time.Instant.now().minus(SUPPLIES_REPAIR_WINDOW));
    }

    private int pullSupplies(java.time.Instant repairFrom) {
        String localId = desktopBusinessId == null ? "" : desktopBusinessId.trim();
        CloudSyncSession.Session mapping = cloudSyncSession.load().orElse(null);
        if (mapping == null || localId.isEmpty()) {
            throw new ResponseStatusException(
                HttpStatus.CONFLICT,
                "This PC is not connected to an online shop yet"
            );
        }

        java.time.Instant savedSupplies = mapping.lastSuppliesPullAt() != null
            ? mapping.lastSuppliesPullAt()
            : java.time.Instant.EPOCH;
        java.time.Instant cursor = repairFrom != null && repairFrom.isBefore(savedSupplies)
            ? repairFrom
            : savedSupplies;
        RestClient client = restClientBuilder.baseUrl(mapping.origin()).build();

        int total = 0;
        int pages = 0;
        while (true) {
            if (++pages > MAX_PULL_PAGES) {
                log.warn("[DesktopSync] supplies pull hit the {} page cap; the rest follows next flush",
                    MAX_PULL_PAGES);
                break;
            }
            SupplySyncSnapshot snapshot = fetchSupplies(client, mapping, cursor);
            List<SupplySyncSnapshot.SupplyData> supplies = snapshot.supplies();
            if (supplies == null || supplies.isEmpty()) {
                break;
            }

            Integer inserted = transactionTemplate.execute(status ->
                insertCloudSupplies(localId, supplies));
            if (inserted == null) {
                throw new ResponseStatusException(
                    HttpStatus.INTERNAL_SERVER_ERROR,
                    "Supplies pull failed — nothing was written"
                );
            }
            total += inserted;

            java.time.Instant newest = supplies.stream()
                .map(SupplySyncSnapshot.SupplyData::updatedAt)
                .filter(java.util.Objects::nonNull)
                .max(java.time.Instant::compareTo)
                .orElse(null);
            if (newest != null && newest.isAfter(cursor)) {
                cursor = newest;
                if (cursor.isAfter(savedSupplies)) {
                    cloudSyncSession.persistLastSuppliesPullAt(mapping, cursor);
                    savedSupplies = cursor;
                }
            }

            if (supplies.size() < SALES_PAGE_SIZE) {
                break;
            }
        }
        log.info(
            "[DesktopSync] supplies pull: {} new supply session(s) from {} (cursor now {})",
            total, mapping.origin(), cursor
        );
        return total;
    }

    private SupplySyncSnapshot fetchSupplies(
            RestClient client,
            CloudSyncSession.Session mapping,
            java.time.Instant since) {
        try {
            return doFetchSupplies(client, mapping, since);
        } catch (Exception e) {
            if (!isUnauthorized(e)) {
                throw new ResponseStatusException(
                    HttpStatus.BAD_GATEWAY,
                    "Could not download supplies (" + e.getMessage() + ")"
                );
            }
            CloudSyncSession.Session refreshed = cloudSyncSession
                .refresh(client, mapping)
                .orElse(null);
            if (refreshed == null) {
                throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED,
                    "Your online-shop session has expired — open Settings → Sync to reconnect"
                );
            }
            try {
                return doFetchSupplies(client, refreshed, since);
            } catch (Exception e2) {
                throw new ResponseStatusException(
                    HttpStatus.BAD_GATEWAY,
                    "Could not download supplies (" + e2.getMessage() + ")"
                );
            }
        }
    }

    private SupplySyncSnapshot doFetchSupplies(
            RestClient client,
            CloudSyncSession.Session mapping,
            java.time.Instant since) {
        SupplySyncSnapshot snapshot = client
            .get()
            .uri(uriBuilder -> uriBuilder
                .path("/api/v1/desktop/sync/supplies")
                .queryParam("since", since.toString())
                .build())
            .header("Authorization", "Bearer " + mapping.accessToken())
            .header("X-Tenant-Id", mapping.cloudBusinessId())
            .accept(MediaType.APPLICATION_JSON)
            .retrieve()
            .body(SupplySyncSnapshot.class);
        if (snapshot == null) {
            throw new ResponseStatusException(
                HttpStatus.BAD_GATEWAY,
                "The online shop returned an empty supplies snapshot"
            );
        }
        return snapshot;
    }

    /**
     * Insert cloud supplies that don't exist locally yet. Runs in the caller's
     * transaction. Returns the number of newly inserted sessions.
     */
    private Integer insertCloudSupplies(
            String localId,
            List<SupplySyncSnapshot.SupplyData> supplies) {
        int inserted = 0;
        for (SupplySyncSnapshot.SupplyData data : supplies) {
            if (rawPurchaseSessionRepository.findByIdAndBusinessId(data.sessionId(), localId).isPresent()) {
                refreshMirroredInvoice(localId, data);
                continue;
            }
            try {
                insertCloudSupply(localId, data);
                inserted++;
            } catch (Exception e) {
                // Do NOT swallow: the caller advances the cursor to this page's
                // max updatedAt, and the cloud query is `updatedAt >= cursor`,
                // so a swallowed failure is never re-fetched — permanent silent
                // loss. Failing the page rolls back this page's transaction and
                // keeps the cursor, so the whole page is retried on the next
                // flush — the same policy the sales pull already uses.
                throw new IllegalStateException(
                    "supply pull failed for session " + data.sessionId()
                        + " (supplier=" + data.supplierId() + "): " + e.getMessage(),
                    e
                );
            }
        }
        return inserted;
    }

    /**
     * A supply already on the till was edited online (status, totals, due
     * date) or was mirrored by an older build without its creation time:
     * bring the till's copy of the bill in line. Lines are left as they are.
     */
    private void refreshMirroredInvoice(String localId, SupplySyncSnapshot.SupplyData data) {
        SupplySyncSnapshot.InvoiceData remote = data.invoice();
        if (remote == null) {
            return;
        }
        SupplierInvoice local = supplierInvoiceRepository.findById(remote.id())
            .filter(i -> localId.equals(i.getBusinessId()))
            .orElse(null);
        if (local == null) {
            return;
        }
        boolean changed = !java.util.Objects.equals(local.getStatus(), remote.status())
            || !bdEquals(local.getGrandTotal(), remote.grandTotal())
            || !bdEquals(local.getSubtotal(), remote.subtotal())
            || !bdEquals(local.getTaxTotal(), remote.taxTotal())
            || !java.util.Objects.equals(local.getDueDate(), remote.dueDate());
        if (changed) {
            local.setStatus(remote.status());
            local.setSubtotal(remote.subtotal());
            local.setTaxTotal(remote.taxTotal());
            local.setGrandTotal(remote.grandTotal());
            local.setDueDate(remote.dueDate());
            supplierInvoiceRepository.save(local);
        }
        // Keep the earlier time. A bill mirrored from the online shop was
        // stamped when it was pulled (later than its real time); a bill this
        // till created and uploaded may carry the upload time online (later
        // than the till's). Earlier is right in both cases.
        if (remote.createdAt() != null
                && (local.getCreatedAt() == null || remote.createdAt().isBefore(local.getCreatedAt()))) {
            supplierInvoiceRepository.updateCreatedAt(localId, local.getId(), remote.createdAt());
        }
    }

    /** Insert one cloud supply session (lines + invoice) as a till-local mirror. */
    private void insertCloudSupply(String localId, SupplySyncSnapshot.SupplyData data) {
        // Incremental supplies pull can arrive before master-data has mirrored
        // a brand-new cloud supplier/branch — stub them so fk_rps_* does not
        // abort the whole sync with a toast.
        ensureLocalSupplier(localId, data.supplierId());
        ensureLocalBranch(localId, data.branchId());

        RawPurchaseSession session = new RawPurchaseSession();
        session.setId(data.sessionId());
        session.setBusinessId(localId);
        session.setSupplierId(data.supplierId());
        session.setBranchId(data.branchId());
        session.setReceivedAt(data.receivedAt());
        session.setNotes(data.notes());
        session.setClientDraftJson(null);
        session.setStatus(data.status());
        // Stamped so a mirrored supply is never pushed back up by the till.
        // +2s grace covers @PreUpdate re-stamping updated_at at flush time.
        session.setCloudSyncedAt(java.time.Instant.now().plusSeconds(2));
        rawPurchaseSessionRepository.save(session);

        if (data.lines() != null) {
            for (SupplySyncSnapshot.SupplyLineData lineData : data.lines()) {
                RawPurchaseLine line = new RawPurchaseLine();
                line.setId(lineData.id());
                line.setBusinessId(session.getBusinessId());
                line.setSessionId(session.getId());
                line.setSortOrder(lineData.sortOrder());
                line.setDescriptionText(lineData.descriptionText());
                line.setAmountMoney(lineData.amountMoney());
                line.setSuggestedItemId(knownLocalItem(localId, lineData.suggestedItemId()));
                line.setLineStatus(lineData.lineStatus());
                line.setPostedItemId(knownLocalItem(localId, lineData.postedItemId()));
                line.setUsableQty(lineData.usableQty());
                line.setWastageQty(lineData.wastageQty());
                line.setDraftQty(lineData.draftQty());
                line.setDraftUnitCost(lineData.draftUnitCost());
                line.setDraftSellPrice(lineData.draftSellPrice());
                line.setDraftExpiryDate(lineData.draftExpiryDate());
                line.setPackOptionId(lineData.packOptionId());
                // Cloud-side inventory batches don't exist locally (fk_rpl_inventory_batch).
                line.setInventoryBatchId(null);
                rawPurchaseLineRepository.save(line);
            }
        }

        if (data.invoice() != null) {
            SupplierInvoice invoice = new SupplierInvoice();
            invoice.setId(data.invoice().id());
            invoice.setBusinessId(localId);
            invoice.setSupplierId(data.supplierId());
            invoice.setRawPurchaseSessionId(session.getId());
            // The cloud and the till allocate PB-#### numbers from independent
            // sequences; disambiguate a collision instead of failing the batch
            // (uq_supplier_invoices_business_no).
            String invoiceNumber = data.invoice().invoiceNumber();
            if (supplierInvoiceRepository.existsByBusinessIdAndInvoiceNumber(localId, invoiceNumber)) {
                String suffixed = invoiceNumber + "-T";
                invoice.setInvoiceNumber(suffixed.length() > 64
                    ? suffixed.substring(0, 64)
                    : suffixed);
            } else {
                invoice.setInvoiceNumber(invoiceNumber);
            }
            invoice.setInvoiceDate(data.invoice().invoiceDate());
            invoice.setDueDate(data.invoice().dueDate());
            invoice.setSubtotal(data.invoice().subtotal());
            invoice.setTaxTotal(data.invoice().taxTotal());
            invoice.setGrandTotal(data.invoice().grandTotal());
            invoice.setStatus(data.invoice().status());
            invoice.setNotes(data.invoice().notes());
            invoice.setGoodsReceiptId(null);
            // Keep the online creation time: the supplies list groups "today"
            // by it, and a mirror stamped at pull time put every bill pulled
            // after an outage under the wrong day.
            if (data.invoice().createdAt() != null) {
                invoice.setCreatedAt(data.invoice().createdAt());
            }
            supplierInvoiceRepository.save(invoice);

            if (data.invoice().lines() != null) {
                for (SupplySyncSnapshot.InvoiceLineData lineData : data.invoice().lines()) {
                    SupplierInvoiceLine line = new SupplierInvoiceLine();
                    line.setId(lineData.id());
                    line.setBusinessId(invoice.getBusinessId());
                    line.setInvoiceId(invoice.getId());
                    line.setDescription(lineData.description());
                    line.setItemId(knownLocalItem(localId, lineData.itemId()));
                    line.setQty(lineData.qty());
                    line.setUnitCost(lineData.unitCost());
                    line.setLineTotal(lineData.lineTotal());
                    line.setSortOrder(lineData.sortOrder());
                    line.setRawLineId(lineData.rawLineId());
                    supplierInvoiceLineRepository.save(line);
                }
            }
        }
    }

    /** Keep a cross-side item reference only when this till knows the item. */
    private String knownLocalItem(String localId, String itemId) {
        if (itemId == null || itemId.isBlank()) {
            return null;
        }
        return itemRepository.findByIdAndBusinessIdAndDeletedAtIsNull(itemId, localId).isPresent()
            ? itemId
            : null;
    }

    /**
     * Create a placeholder supplier when supplies arrive before master-data
     * has mirrored the cloud supplier (avoids {@code fk_rps_supplier}).
     */
    private void ensureLocalSupplier(String localId, String supplierId) {
        if (supplierId == null || supplierId.isBlank()) {
            throw new IllegalArgumentException("supply session is missing supplierId");
        }
        if (supplierRepository.findByIdAndBusinessId(supplierId, localId).isPresent()) {
            return;
        }
        Supplier stub = new Supplier();
        stub.setId(supplierId);
        stub.setBusinessId(localId);
        stub.setName("Supplier (syncing…)");
        stub.setSupplierType("distributor");
        stub.setStatus("active");
        stub.setTaxExempt(false);
        stub.setPayoutType(zelisline.ub.suppliers.domain.SupplierPayoutTypes.MANUAL);
        stub.setCloudSyncedAt(java.time.Instant.now());
        supplierRepository.saveAndFlush(stub);
        log.info("[DesktopSync] stubbed missing supplier {} until next master pull", supplierId);
    }

    /** Same race as suppliers — stub a branch so {@code fk_rps_branch} holds. */
    private void ensureLocalBranch(String localId, String branchId) {
        if (branchId == null || branchId.isBlank()) {
            throw new IllegalArgumentException("supply session is missing branchId");
        }
        if (branchRepository.findById(branchId)
                .filter(b -> localId.equals(b.getBusinessId()))
                .isPresent()) {
            return;
        }
        Branch stub = new Branch();
        stub.setId(branchId);
        stub.setBusinessId(localId);
        stub.setName("Branch (syncing…)");
        stub.setActive(true);
        stub.setDeletedAt(null);
        branchRepository.saveAndFlush(stub);
        log.info("[DesktopSync] stubbed missing branch {} until next master pull", branchId);
    }

    /** Pull buyer accounts cloud -> till (S3). Gated on desktop.trade_sync. Upsert by id. */
    public int pullTradeAccounts() {
        return pullTradeStream("trade-accounts", TradeAccountSyncSnapshot.class,
            tradeCursor.loadTradeAccounts().orElse(java.time.Instant.EPOCH),
            (client, mapping, since) -> getTrade(client, mapping, "trade-accounts", since, TradeAccountSyncSnapshot.class),
            snapshot -> snapshot.accounts() == null ? List.of() : snapshot.accounts(),
            (localId, accounts) -> upsertAccounts(localId, accounts),
            accounts -> accounts.stream().map(TradeAccountSyncSnapshot.AccountData::updatedAt),
            tradeCursor::saveTradeAccounts);
    }

    /** Pull invoices (+ receipts + credit notes) cloud -> till (S3). Gated on desktop.trade_sync. Upsert by id. */
    public int pullTradeInvoices() {
        return pullTradeStream("trade-invoices", SalesInvoiceSyncSnapshot.class,
            tradeCursor.loadTradeInvoices().orElse(java.time.Instant.EPOCH),
            (client, mapping, since) -> getTrade(client, mapping, "trade-invoices", since, SalesInvoiceSyncSnapshot.class),
            snapshot -> snapshot.invoices() == null ? List.of() : snapshot.invoices(),
            (localId, invoices) -> upsertInvoices(localId, invoices),
            invoices -> invoices.stream().map(SalesInvoiceSyncSnapshot.InvoiceData::updatedAt),
            tradeCursor::saveTradeInvoices);
    }

    /**
     * Shared loop for a cursor-paged trade mirror: fetch a page, upsert it in a transaction, advance the
     * cursor by the newest updated_at, repeat. Off unless desktop.trade_sync is on.
     */
    private <S, R> int pullTradeStream(
            String label,
            Class<S> snapshotType,
            java.time.Instant start,
            TradeFetch<S> fetch,
            java.util.function.Function<S, List<R>> rows,
            java.util.function.BiFunction<String, List<R>, Integer> upsert,
            java.util.function.Function<List<R>, java.util.stream.Stream<java.time.Instant>> updatedAts,
            java.util.function.Consumer<java.time.Instant> saveCursor) {
        String localId = desktopBusinessId == null ? "" : desktopBusinessId.trim();
        if (localId.isEmpty() || !featureFlagService.isEnabled(localId, FeatureFlagService.FLAG_DESKTOP_TRADE_SYNC)) {
            return 0;
        }
        CloudSyncSession.Session mapping = cloudSyncSession.load().orElse(null);
        if (mapping == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This PC is not connected to an online shop yet");
        }
        java.time.Instant cursor = start;
        RestClient client = restClientBuilder.baseUrl(mapping.origin()).build();
        int total = 0;
        int pages = 0;
        while (true) {
            if (++pages > MAX_PULL_PAGES) {
                log.warn("[DesktopSync] {} pull hit the {} page cap; the rest follows next flush", label, MAX_PULL_PAGES);
                break;
            }
            List<R> page = rows.apply(fetch.fetch(client, mapping, cursor));
            if (page.isEmpty()) {
                break;
            }
            final java.time.Instant at = cursor;
            Integer synced = transactionTemplate.execute(status -> upsert.apply(localId, page));
            if (synced == null) {
                throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, label + " pull failed -- nothing written");
            }
            total += synced;
            java.time.Instant newest = updatedAts.apply(page)
                .filter(java.util.Objects::nonNull).max(java.time.Instant::compareTo).orElse(null);
            if (newest != null && newest.isAfter(at)) {
                cursor = newest;
                saveCursor.accept(cursor);
            }
            if (page.size() < SALES_PAGE_SIZE) {
                break;
            }
        }
        log.info("[DesktopSync] {} pull: {} row(s) mirrored from {}", label, total, mapping.origin());
        return total;
    }

    @FunctionalInterface
    private interface TradeFetch<S> {
        S fetch(RestClient client, CloudSyncSession.Session mapping, java.time.Instant since);
    }

    private <S> S getTrade(RestClient client, CloudSyncSession.Session mapping, String path,
                           java.time.Instant since, Class<S> type) {
        try {
            return doGetTrade(client, mapping, path, since, type);
        } catch (Exception e) {
            if (!isUnauthorized(e)) {
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                    "Could not download " + path + " (" + e.getMessage() + ")");
            }
            CloudSyncSession.Session refreshed = cloudSyncSession.refresh(client, mapping).orElse(null);
            if (refreshed == null) {
                throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,
                    "Your online-shop session has expired -- open Settings -> Sync to reconnect");
            }
            try {
                return doGetTrade(client, refreshed, path, since, type);
            } catch (Exception e2) {
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                    "Could not download " + path + " (" + e2.getMessage() + ")");
            }
        }
    }

    private <S> S doGetTrade(RestClient client, CloudSyncSession.Session mapping, String path,
                             java.time.Instant since, Class<S> type) {
        S snapshot = client.get()
            .uri(uriBuilder -> uriBuilder.path("/api/v1/desktop/sync/" + path)
                .queryParam("since", since.toString()).build())
            .header("Authorization", "Bearer " + mapping.accessToken())
            .header("X-Tenant-Id", mapping.cloudBusinessId())
            .accept(MediaType.APPLICATION_JSON)
            .retrieve()
            .body(type);
        if (snapshot == null) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "The online shop returned an empty " + path + " snapshot");
        }
        return snapshot;
    }

    private Integer upsertAccounts(String localId, List<TradeAccountSyncSnapshot.AccountData> accounts) {
        int n = 0;
        for (TradeAccountSyncSnapshot.AccountData d : accounts) {
            TradeAccount a = tradeAccountRepository.findByIdAndBusinessId(d.id(), localId).orElseGet(() -> {
                TradeAccount created = new TradeAccount();
                created.setId(d.id());
                created.setBusinessId(localId);
                created.setCreatedAt(d.createdAt() == null ? java.time.Instant.now() : d.createdAt());
                return created;
            });
            a.setPhoneKey(d.phoneKey());
            a.setBuyerPhone(d.buyerPhone());
            a.setBuyerName(d.buyerName());
            a.setBusinessName(d.businessName());
            a.setNote(d.note());
            a.setStatus(d.status());
            a.setCreditLimit(d.creditLimit());
            a.setTermsDays(d.termsDays());
            a.setBuyerBusinessId(d.buyerBusinessId());
            a.setDiscountPercent(d.discountPercent());
            a.setUpdatedAt(d.updatedAt() == null ? java.time.Instant.now() : d.updatedAt());
            a.setCloudSyncedAt(java.time.Instant.now().plusSeconds(2));
            tradeAccountRepository.save(a);
            n++;
        }
        return n;
    }

    private Integer upsertInvoices(String localId, List<SalesInvoiceSyncSnapshot.InvoiceData> invoices) {
        int n = 0;
        for (SalesInvoiceSyncSnapshot.InvoiceData d : invoices) {
            SalesInvoice inv = salesInvoiceRepository.findByIdAndBusinessId(d.id(), localId).orElseGet(() -> {
                SalesInvoice created = new SalesInvoice();
                created.setId(d.id());
                created.setBusinessId(localId);
                created.setCreatedAt(d.createdAt() == null ? java.time.Instant.now() : d.createdAt());
                return created;
            });
            inv.setSalesOrderId(d.salesOrderId());
            inv.setInvoiceNo(d.invoiceNo());
            inv.setStatus(d.status());
            inv.setCurrency(d.currency());
            inv.setTotal(d.total());
            inv.setAmountPaid(d.amountPaid());
            inv.setAmountCredited(d.amountCredited());
            inv.setCostOfGoods(d.costOfGoods());
            inv.setIssuedOn(d.issuedOn());
            inv.setDueOn(d.dueOn());
            inv.setBuyerName(d.buyerName());
            inv.setBuyerBusinessName(d.buyerBusinessName());
            inv.setBuyerPhone(d.buyerPhone());
            inv.setUpdatedAt(d.updatedAt() == null ? java.time.Instant.now() : d.updatedAt());
            inv.setCloudSyncedAt(java.time.Instant.now().plusSeconds(2));
            salesInvoiceRepository.save(inv);

            salesReceiptRepository.findByInvoiceIdAndBusinessIdOrderByCreatedAtAsc(d.id(), localId)
                .forEach(salesReceiptRepository::delete);
            if (d.receipts() != null) {
                for (SalesInvoiceSyncSnapshot.ReceiptData r : d.receipts()) {
                    SalesReceipt row = new SalesReceipt();
                    row.setId(r.id());
                    row.setBusinessId(localId);
                    row.setInvoiceId(d.id());
                    row.setAmount(r.amount());
                    row.setMethod(r.method());
                    row.setReference(r.reference());
                    row.setReceivedOn(r.receivedOn());
                    if (r.createdAt() != null) {
                        row.setCreatedAt(r.createdAt());
                    }
                    salesReceiptRepository.save(row);
                }
            }
            salesCreditNoteRepository.findByInvoiceIdAndBusinessIdOrderByCreatedAtAsc(d.id(), localId)
                .forEach(salesCreditNoteRepository::delete);
            if (d.creditNotes() != null) {
                for (SalesInvoiceSyncSnapshot.CreditNoteData c : d.creditNotes()) {
                    SalesCreditNote row = new SalesCreditNote();
                    row.setId(c.id());
                    row.setBusinessId(localId);
                    row.setInvoiceId(d.id());
                    row.setAmount(c.amount());
                    row.setReason(c.reason());
                    if (c.createdAt() != null) {
                        row.setCreatedAt(c.createdAt());
                    }
                    salesCreditNoteRepository.save(row);
                }
            }
            n++;
        }
        return n;
    }

        /**
     * Pull supplier trade orders from the online shop into this till (S1). Off unless
     * {@code desktop.trade_sync} is on for this business; a shop that is not a supplier
     * never has it on, so this is a no-op for an ordinary mini mart.
     *
     * <p>Incremental by {@code updated_at}, upsert by id, lines replaced wholesale --
     * exactly like {@link #pullWebOrders()}. A mirrored order is stamped
     * {@code cloud_synced_at} so the action push (S2) never mistakes it for a local edit.
     *
     * @return number of trade orders mirrored (inserted or refreshed)
     */
    public int pullTradeOrders() {
        String localId = desktopBusinessId == null ? "" : desktopBusinessId.trim();
        if (localId.isEmpty() || !featureFlagService.isEnabled(localId, FeatureFlagService.FLAG_DESKTOP_TRADE_SYNC)) {
            return 0;
        }
        CloudSyncSession.Session mapping = cloudSyncSession.load().orElse(null);
        if (mapping == null) {
            throw new ResponseStatusException(
                HttpStatus.CONFLICT,
                "This PC is not connected to an online shop yet"
            );
        }
        java.time.Instant cursor = tradeCursor.loadTradeOrders().orElse(java.time.Instant.EPOCH);
        RestClient client = restClientBuilder.baseUrl(mapping.origin()).build();

        int total = 0;
        int pages = 0;
        while (true) {
            if (++pages > MAX_PULL_PAGES) {
                log.warn("[DesktopSync] trade-orders pull hit the {} page cap; the rest follows next flush",
                    MAX_PULL_PAGES);
                break;
            }
            SalesOrderSyncSnapshot snapshot = fetchTradeOrders(client, mapping, cursor);
            List<SalesOrderSyncSnapshot.OrderData> orders = snapshot.orders();
            if (orders == null || orders.isEmpty()) {
                break;
            }
            Integer synced = transactionTemplate.execute(status -> upsertCloudTradeOrders(localId, orders));
            if (synced == null) {
                throw new ResponseStatusException(
                    HttpStatus.INTERNAL_SERVER_ERROR,
                    "Trade-orders pull failed -- nothing was written"
                );
            }
            total += synced;

            java.time.Instant newest = orders.stream()
                .map(SalesOrderSyncSnapshot.OrderData::updatedAt)
                .filter(java.util.Objects::nonNull)
                .max(java.time.Instant::compareTo)
                .orElse(null);
            if (newest != null && newest.isAfter(cursor)) {
                cursor = newest;
                tradeCursor.saveTradeOrders(cursor);
            }
            if (orders.size() < SALES_PAGE_SIZE) {
                break;
            }
        }
        log.info("[DesktopSync] trade-orders pull: {} order(s) mirrored from {} (cursor now {})",
            total, mapping.origin(), cursor);
        return total;
    }

    private SalesOrderSyncSnapshot fetchTradeOrders(
            RestClient client,
            CloudSyncSession.Session mapping,
            java.time.Instant since) {
        try {
            return doFetchTradeOrders(client, mapping, since);
        } catch (Exception e) {
            if (!isUnauthorized(e)) {
                throw new ResponseStatusException(
                    HttpStatus.BAD_GATEWAY,
                    "Could not download trade orders (" + e.getMessage() + ")"
                );
            }
            CloudSyncSession.Session refreshed = cloudSyncSession.refresh(client, mapping).orElse(null);
            if (refreshed == null) {
                throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED,
                    "Your online-shop session has expired -- open Settings -> Sync to reconnect"
                );
            }
            try {
                return doFetchTradeOrders(client, refreshed, since);
            } catch (Exception e2) {
                throw new ResponseStatusException(
                    HttpStatus.BAD_GATEWAY,
                    "Could not download trade orders (" + e2.getMessage() + ")"
                );
            }
        }
    }

    private SalesOrderSyncSnapshot doFetchTradeOrders(
            RestClient client,
            CloudSyncSession.Session mapping,
            java.time.Instant since) {
        SalesOrderSyncSnapshot snapshot = client
            .get()
            .uri(uriBuilder -> uriBuilder
                .path("/api/v1/desktop/sync/trade-orders")
                .queryParam("since", since.toString())
                .build())
            .header("Authorization", "Bearer " + mapping.accessToken())
            .header("X-Tenant-Id", mapping.cloudBusinessId())
            .accept(MediaType.APPLICATION_JSON)
            .retrieve()
            .body(SalesOrderSyncSnapshot.class);
        if (snapshot == null) {
            throw new ResponseStatusException(
                HttpStatus.BAD_GATEWAY,
                "The online shop returned an empty trade-orders snapshot"
            );
        }
        return snapshot;
    }

    /** Upsert cloud trade orders (insert or refresh) in the caller's transaction. */
    private Integer upsertCloudTradeOrders(String localId, List<SalesOrderSyncSnapshot.OrderData> orders) {
        int synced = 0;
        for (SalesOrderSyncSnapshot.OrderData data : orders) {
            SalesOrder order = salesOrderRepository
                .findByIdAndBusinessId(data.id(), localId)
                .orElseGet(() -> {
                    SalesOrder created = new SalesOrder();
                    created.setId(data.id());
                    created.setBusinessId(localId);
                    created.setCreatedAt(data.createdAt() == null ? java.time.Instant.now() : data.createdAt());
                    return created;
                });
            order.setBranchId(data.branchId());
            order.setStatus(data.status());
            order.setSource(data.source());
            order.setCurrency(data.currency());
            order.setTotal(data.total());
            order.setBuyerName(data.buyerName());
            order.setBuyerPhone(data.buyerPhone());
            order.setBuyerEmail(data.buyerEmail());
            order.setBuyerBusinessName(data.buyerBusinessName());
            order.setBuyerBusinessId(data.buyerBusinessId());
            order.setBuyerPhoneKey(data.buyerPhoneKey());
            order.setPaymentTerms(data.paymentTerms());
            order.setTradeAccountId(data.tradeAccountId());
            order.setOverCreditLimit(data.overCreditLimit());
            order.setNotes(data.notes());
            order.setAnsweredAt(data.answeredAt());
            order.setDispatchedAt(data.dispatchedAt());
            order.setUpdatedAt(data.updatedAt() == null ? java.time.Instant.now() : data.updatedAt());
            // Stamped so the mirror is never pushed back; a local action (S2) bumps updated_at past
            // this. The +2s grace covers @PreUpdate re-stamping updated_at at flush time.
            order.setCloudSyncedAt(java.time.Instant.now().plusSeconds(2));
            salesOrderRepository.save(order);

            // Lines are replaced wholesale, idempotent.
            salesOrderLineRepository
                .findByOrderIdAndBusinessIdOrderByLineIndexAsc(order.getId(), localId)
                .forEach(salesOrderLineRepository::delete);
            if (data.lines() != null) {
                for (SalesOrderSyncSnapshot.LineData lineData : data.lines()) {
                    SalesOrderLine line = new SalesOrderLine();
                    line.setId(lineData.id());
                    line.setOrderId(order.getId());
                    line.setBusinessId(localId);
                    line.setItemId(lineData.itemId());
                    line.setItemName(lineData.itemName());
                    line.setQuantity(lineData.quantity());
                    line.setUnitPrice(lineData.unitPrice());
                    line.setLineTotal(lineData.lineTotal());
                    line.setLineIndex(lineData.lineIndex());
                    if (lineData.status() != null) {
                        line.setStatus(lineData.status());
                    }
                    line.setAcceptedQty(lineData.acceptedQty());
                    salesOrderLineRepository.save(line);
                }
            }
            synced++;
        }
        return synced;
    }

    /**
     * Pull web orders placed in the online shop into this till — orders and
     * their order-confirmation state, so the cashier sees "paid, awaiting
     * confirmation" pickups without the web dashboard. The confirmation push
     * (the "up" direction) lives in the push service.
     *
     * <p>Incremental via {@code lastWebOrdersPullAt} and <b>upsert</b> by order
     * id (unlike supplies, orders mutate — status, fulfillment state — so the
     * till's mirror is refreshed rather than insert-only; lines are replaced
     * wholesale). Mirrored orders are stamped {@code cloud_synced_at}; a local
     * confirmation bumps {@code updated_at} past the stamp and re-pushes.
     *
     * @return number of orders mirrored (inserted or refreshed)
     */
    public int pullWebOrders() {
        String localId = desktopBusinessId == null ? "" : desktopBusinessId.trim();
        CloudSyncSession.Session mapping = cloudSyncSession.load().orElse(null);
        if (mapping == null || localId.isEmpty()) {
            throw new ResponseStatusException(
                HttpStatus.CONFLICT,
                "This PC is not connected to an online shop yet"
            );
        }

        java.time.Instant cursor = mapping.lastWebOrdersPullAt() != null
            ? mapping.lastWebOrdersPullAt()
            : java.time.Instant.EPOCH;
        RestClient client = restClientBuilder.baseUrl(mapping.origin()).build();

        int total = 0;
        int pages = 0;
        while (true) {
            if (++pages > MAX_PULL_PAGES) {
                log.warn("[DesktopSync] web-orders pull hit the {} page cap; the rest follows next flush",
                    MAX_PULL_PAGES);
                break;
            }
            WebOrderSyncSnapshot snapshot = fetchWebOrders(client, mapping, cursor);
            List<WebOrderSyncSnapshot.OrderData> orders = snapshot.orders();
            if (orders == null || orders.isEmpty()) {
                break;
            }

            Integer synced = transactionTemplate.execute(status ->
                upsertCloudWebOrders(localId, orders));
            if (synced == null) {
                throw new ResponseStatusException(
                    HttpStatus.INTERNAL_SERVER_ERROR,
                    "Web-orders pull failed — nothing was written"
                );
            }
            total += synced;

            java.time.Instant newest = orders.stream()
                .map(WebOrderSyncSnapshot.OrderData::updatedAt)
                .filter(java.util.Objects::nonNull)
                .max(java.time.Instant::compareTo)
                .orElse(null);
            if (newest != null && newest.isAfter(cursor)) {
                cursor = newest;
                cloudSyncSession.persistLastWebOrdersPullAt(mapping, cursor);
            }

            if (orders.size() < SALES_PAGE_SIZE) {
                break;
            }
        }
        log.info(
            "[DesktopSync] web-orders pull: {} order(s) mirrored from {} (cursor now {})",
            total, mapping.origin(), cursor
        );
        return total;
    }

    private WebOrderSyncSnapshot fetchWebOrders(
            RestClient client,
            CloudSyncSession.Session mapping,
            java.time.Instant since) {
        try {
            return doFetchWebOrders(client, mapping, since);
        } catch (Exception e) {
            if (!isUnauthorized(e)) {
                throw new ResponseStatusException(
                    HttpStatus.BAD_GATEWAY,
                    "Could not download web orders (" + e.getMessage() + ")"
                );
            }
            CloudSyncSession.Session refreshed = cloudSyncSession
                .refresh(client, mapping)
                .orElse(null);
            if (refreshed == null) {
                throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED,
                    "Your online-shop session has expired — open Settings → Sync to reconnect"
                );
            }
            try {
                return doFetchWebOrders(client, refreshed, since);
            } catch (Exception e2) {
                throw new ResponseStatusException(
                    HttpStatus.BAD_GATEWAY,
                    "Could not download web orders (" + e2.getMessage() + ")"
                );
            }
        }
    }

    private WebOrderSyncSnapshot doFetchWebOrders(
            RestClient client,
            CloudSyncSession.Session mapping,
            java.time.Instant since) {
        WebOrderSyncSnapshot snapshot = client
            .get()
            .uri(uriBuilder -> uriBuilder
                .path("/api/v1/desktop/sync/web-orders")
                .queryParam("since", since.toString())
                .build())
            .header("Authorization", "Bearer " + mapping.accessToken())
            .header("X-Tenant-Id", mapping.cloudBusinessId())
            .accept(MediaType.APPLICATION_JSON)
            .retrieve()
            .body(WebOrderSyncSnapshot.class);
        if (snapshot == null) {
            throw new ResponseStatusException(
                HttpStatus.BAD_GATEWAY,
                "The online shop returned an empty web-orders snapshot"
            );
        }
        return snapshot;
    }

    /** Upsert cloud orders (insert or refresh) in the caller's transaction. */
    private Integer upsertCloudWebOrders(
            String localId,
            List<WebOrderSyncSnapshot.OrderData> orders) {
        int synced = 0;
        for (WebOrderSyncSnapshot.OrderData data : orders) {
            WebOrder order = webOrderRepository
                .findByIdAndBusinessId(data.id(), localId)
                .orElseGet(() -> {
                    WebOrder created = new WebOrder();
                    created.setId(data.id());
                    created.setBusinessId(localId);
                    created.setCreatedAt(data.createdAt() == null
                        ? java.time.Instant.now()
                        : data.createdAt());
                    return created;
                });
            order.setCartId(data.id()); // not null in the schema; order id is a stable stand-in
            order.setCatalogBranchId(data.catalogBranchId());
            order.setStatus(data.status());
            order.setFulfillmentStatus(data.fulfillmentStatus());
            order.setCurrency(data.currency());
            order.setGrandTotal(data.grandTotal());
            order.setCustomerName(data.customerName());
            order.setCustomerPhone(data.customerPhone());
            order.setCustomerEmail(data.customerEmail());
            order.setNotes(data.notes());
            order.setPaidAt(data.paidAt());
            order.setCode(data.code());
            order.setChannel(data.channel());
            order.setPickupTicketPrintedAt(data.pickupTicketPrintedAt());
            order.setExpiresAt(data.expiresAt());
            order.setUpdatedAt(data.updatedAt() == null
                ? java.time.Instant.now()
                : data.updatedAt());
            // Stamped so the mirror itself is never pushed back; a local
            // confirmation bumps updated_at past this stamp and re-pushes.
            // The +2s grace covers @PreUpdate re-stamping updated_at at flush
            // time (a microsecond "newer" than the stamp would otherwise look
            // like a local edit and re-push the mirror once).
            order.setCloudSyncedAt(java.time.Instant.now().plusSeconds(2));
            webOrderRepository.save(order);

            // Lines are immutable once placed — replace wholesale, idempotent.
            webOrderLineRepository.findByOrderIdOrderByLineIndexAsc(order.getId())
                .forEach(webOrderLineRepository::delete);
            if (data.lines() != null) {
                for (WebOrderSyncSnapshot.LineData lineData : data.lines()) {
                    WebOrderLine line = new WebOrderLine();
                    line.setId(lineData.id());
                    line.setBusinessId(order.getBusinessId());
                    line.setOrderId(order.getId());
                    line.setItemId(lineData.itemId());
                    line.setItemName(lineData.itemName());
                    line.setVariantName(lineData.variantName());
                    line.setQuantity(lineData.quantity());
                    line.setUnitPrice(lineData.unitPrice());
                    line.setLineTotal(lineData.lineTotal());
                    line.setLineIndex(lineData.lineIndex());
                    webOrderLineRepository.save(line);
                }
            }
            synced++;
        }
        return synced;
    }

    private CloudSalesSnapshot fetchSales(
            RestClient client,
            CloudSyncSession.Session mapping,
            java.time.Instant since) {
        try {
            return doFetchSales(client, mapping, since);
        } catch (Exception e) {
            if (!isUnauthorized(e)) {
                throw new ResponseStatusException(
                    HttpStatus.BAD_GATEWAY,
                    "Could not download sales (" + e.getMessage() + ")"
                );
            }
            CloudSyncSession.Session refreshed = cloudSyncSession
                .refresh(client, mapping)
                .orElse(null);
            if (refreshed == null) {
                throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED,
                    "Your online-shop session has expired — open Settings → Sync to reconnect"
                );
            }
            try {
                return doFetchSales(client, refreshed, since);
            } catch (Exception e2) {
                throw new ResponseStatusException(
                    HttpStatus.BAD_GATEWAY,
                    "Could not download sales (" + e2.getMessage() + ")"
                );
            }
        }
    }

    private CloudSalesSnapshot doFetchSales(
            RestClient client,
            CloudSyncSession.Session mapping,
            java.time.Instant since) {
        CloudSalesSnapshot snapshot = client
            .get()
            .uri(uriBuilder -> uriBuilder
                .path("/api/v1/desktop/sync/sales")
                .queryParam("since", since.toString())
                .build())
            .header("Authorization", "Bearer " + mapping.accessToken())
            .header("X-Tenant-Id", mapping.cloudBusinessId())
            .accept(MediaType.APPLICATION_JSON)
            .retrieve()
            .body(CloudSalesSnapshot.class);
        if (snapshot == null) {
            throw new ResponseStatusException(
                HttpStatus.BAD_GATEWAY,
                "The online shop returned an empty sales snapshot"
            );
        }
        return snapshot;
    }

    /**
     * Insert cloud sales that don't exist locally yet. Runs in the caller's
     * transaction. Returns the number of newly inserted sales.
     */
    private Integer upsertCloudSales(
            String localId, CloudSalesSnapshot snapshot, java.time.Instant pageFetchedAt) {
        String fallbackUser = userRepository
            .findIdsByBusinessIdAndDeletedAtIsNull(localId)
            .stream()
            .findFirst()
            .orElse(null);
        // Mirror the cloud's customer directory (phones + live credit state)
        // before the sales that reference it, so sales.customer_id resolves.
        // Stamped cloud_synced_at so an untouched mirror is never pushed back;
        // the next local edit (balance change from a till sale) re-pushes it.
        if (snapshot.customers() != null) {
            for (CloudSalesSnapshot.CloudCustomerData customerData : snapshot.customers()) {
                upsertCloudCustomer(localId, customerData);
            }
        }
        int inserted = 0;
        for (CloudSalesSnapshot.CloudSaleData data : snapshot.sales()) {
            Sale existing = saleRepository.findByIdAndBusinessId(data.id(), localId).orElse(null);
            if (existing != null) {
                // Synced sales only: mirrored cloud sales, and the till's own
                // uploads (the cloud keeps their line ids, so nothing is
                // added to them). Unsent till sales are never touched.
                if (existing.getCloudSyncedAt() != null) {
                    fillMissingLines(existing, data);
                    adoptCloudSaleTime(existing, data);
                }
                continue;
            }
            if (insertCloudSale(localId, data, fallbackUser, pageFetchedAt)) {
                inserted++;
            }
        }
        return inserted;
    }

    /**
     * The online shop's sold time is the true one (the till sent it as an instant). A till copy
     * that disagrees by a minute or more was stored under a different Windows time zone — the
     * sale then counts on the wrong day and hour — so take the shop's time. Not a new sale: it
     * neither sounds the chime nor uploads again.
     */
    private void adoptCloudSaleTime(Sale existing, CloudSalesSnapshot.CloudSaleData data) {
        if (!saleTimeDiffers(existing.getSoldAt(), data.soldAt())) {
            return;
        }
        log.info("[DesktopSync] sale {} time {} -> {} (from the online shop)",
            existing.getId(), existing.getSoldAt(), data.soldAt());
        existing.setSoldAt(data.soldAt());
        saleRepository.save(existing);
        saleRepository.alignUploadMarker(existing.getId());
    }

    static boolean saleTimeDiffers(java.time.Instant local, java.time.Instant cloud) {
        if (cloud == null) {
            return false;
        }
        if (local == null) {
            return true;
        }
        return java.time.Duration.between(local, cloud).abs().compareTo(SALE_TIME_TOLERANCE) >= 0;
    }

    /**
     * Upsert a cloud customer (phones replaced wholesale; balance adopted
     * as-is) — except a credit account the till changed and has not pushed
     * yet: that one is left alone so the next push carries it up instead of
     * this pull erasing it (ADR 0078 stop-gap; the full fix syncs movements).
     */
    private void upsertCloudCustomer(String localId, CloudSalesSnapshot.CloudCustomerData data) {
        // Mirror is change-aware: an unchanged copy is left untouched (no
        // updated_at / cloud_synced_at bump, no phone delete+reinsert), so the
        // 2-minute pull doesn't rewrite the whole directory — and an untouched
        // mirror is never re-pushed (updated_at stays <= cloud_synced_at).
        java.util.Optional<Customer> existing = customerRepository
            .findByIdAndBusinessIdAndDeletedAtIsNull(data.id(), localId);
        Customer customer = existing.orElseGet(() -> {
            Customer c = new Customer();
            c.setId(data.id());
            c.setBusinessId(localId);
            return c;
        });
        java.util.Optional<CreditAccount> localAccount = existing.isEmpty()
            ? java.util.Optional.empty()
            : creditAccountRepository.findByCustomerIdAndBusinessId(customer.getId(), localId);
        // Once this till's cut-over snapshot is taken, tab, wallet and points arrive only as
        // movements (ADR 0078 §2): the online totals are never adopted, and nothing is held back.
        boolean movementMode = movementSyncRepository != null
            && movementSyncRepository.findById(localId)
                .map(zelisline.ub.credits.domain.CustomerMovementSync::movementMode).orElse(false);
        // The credit-account part of the push's dirty query
        // (CustomerRepository.findDirtyForDesktopSync): changed here after the
        // last push, or never pushed.
        boolean unpushedMoney = !movementMode && localAccount
            .map(acc -> customer.getCloudSyncedAt() == null
                || (acc.getUpdatedAt() != null && acc.getUpdatedAt().isAfter(customer.getCloudSyncedAt())))
            .orElse(false);

        boolean changed = existing.isEmpty()
            || !java.util.Objects.equals(customer.getName(), data.name())
            || !java.util.Objects.equals(customer.getEmail(), data.email())
            || !java.util.Objects.equals(customer.getNotes(), data.notes());
        if (changed) {
            customer.setName(data.name());
            customer.setEmail(data.email());
            customer.setNotes(data.notes());
            // Flush BEFORE any child row (phones / credit account) is queued —
            // Hibernate does not order unassociated inserts, and the FK on
            // credit_accounts.customer_id would otherwise fire first. The sync
            // stamp is set again at the end, after the account is flushed;
            // with unpushed money it must not move at all.
            if (!unpushedMoney) {
                customer.setCloudSyncedAt(java.time.Instant.now());
            }
            customerRepository.saveAndFlush(customer);
        }

        boolean phonesChanged = data.phones() != null && phonesDiffer(customer.getId(), data.phones());
        if (phonesChanged) {
            customerPhoneRepository.findByCustomerIdOrderByCreatedAtAsc(customer.getId())
                .forEach(p -> customerPhoneRepository.delete(p));
            for (CloudSalesSnapshot.CloudCustomerPhoneData phoneData : data.phones()) {
                if (customerPhoneRepository.existsByBusinessIdAndPhone(localId, phoneData.phone())) {
                    continue;
                }
                CustomerPhone phone = new CustomerPhone();
                phone.setId(phoneData.id());
                phone.setBusinessId(localId);
                phone.setCustomerId(customer.getId());
                phone.setPhone(phoneData.phone());
                phone.setPrimary(phoneData.primary());
                customerPhoneRepository.save(phone);
            }
        }

        boolean accountChanged = false;
        CreditAccount savedAccount = null;
        if (data.creditAccount() != null) {
            boolean[] created = {false};
            CreditAccount acc = localAccount
                .or(() -> creditAccountRepository.findByCustomerIdAndBusinessId(customer.getId(), localId))
                .orElseGet(() -> {
                    created[0] = true;
                    CreditAccount createdAcc = new CreditAccount();
                    createdAcc.setId(java.util.UUID.randomUUID().toString());
                    createdAcc.setBusinessId(localId);
                    createdAcc.setCustomerId(customer.getId());
                    return createdAcc;
                });
            java.time.Instant updatedBefore = acc.getUpdatedAt();
            BigDecimal incoming = data.creditAccount().balanceOwed() == null
                ? java.math.BigDecimal.ZERO
                : data.creditAccount().balanceOwed();
            if (movementMode) {
                // Money arrives as movements only.
            } else if (unpushedMoney) {
                // Keep the till's tab, wallet and points for the next push.
                // Logged at warn: while the account stays unpushed (push
                // failing or held back) the cloud's payments don't reach the
                // till, and the till's next push overwrites them online.
                if (incoming.compareTo(acc.getBalanceOwed()) != 0
                        || data.creditAccount().loyaltyPoints() != acc.getLoyaltyPoints()
                        || (data.creditAccount().walletBalance() != null
                            && data.creditAccount().walletBalance().compareTo(acc.getWalletBalance()) != 0)) {
                    log.warn("[desktop-sync] customer {}: the till has an unpushed tab/wallet/points change, "
                        + "so the online figures were not adopted; the next push sends the till's", customer.getId());
                }
            } else {
                // BigDecimal equality keeps an unchanged balance from dirtying
                // the row; only touch last_activity_at when it actually moved.
                if (incoming.compareTo(acc.getBalanceOwed()) != 0) {
                    acc.setBalanceOwed(incoming);
                    acc.setLastActivityAt(java.time.Instant.now());
                }
                if (data.creditAccount().walletBalance() != null) {
                    acc.setWalletBalance(data.creditAccount().walletBalance());
                }
                acc.setLoyaltyPoints(data.creditAccount().loyaltyPoints());
            }
            // Credit limit and suspension are settings, not money: the online
            // value is adopted even while the till's money is unpushed, or the
            // till's push would silently undo a suspension made online.
            // Last writer wins by time when the online shop sends it (ADR 0078 D4).
            DesktopSyncIngestService.adoptCreditSettings(acc, data.creditAccount().creditLimit(),
                data.creditAccount().creditSuspended(), data.creditAccount().creditSettingsChangedAt());
            // Flushed now so @PreUpdate has stamped updated_at before the sync
            // stamp below is chosen to cover it. Hibernate issues no UPDATE
            // when nothing changed, so updated_at then stays as it was.
            savedAccount = creditAccountRepository.saveAndFlush(acc);
            accountChanged = created[0]
                || !java.util.Objects.equals(updatedBefore, savedAccount.getUpdatedAt());
        }

        // Advance the sync stamp only when something was written, so the dirty
        // query sees nothing to re-push (a balance the till merely adopted
        // from the cloud must not bounce back) and an unchanged mirror isn't
        // rewritten on every pull. Never while the till holds unpushed money:
        // that stays dirty so the next push carries it. Flushed at once so
        // Customer @PreUpdate's updated_at lands inside the stamp's second.
        if (!unpushedMoney && (changed || phonesChanged || accountChanged)) {
            customer.setCloudSyncedAt(syncStampCovering(savedAccount));
            customerRepository.save(customer);
            customerRepository.flush();
        }
    }

    /**
     * A sync stamp no earlier than the account's {@code updated_at} as stored.
     * That column is a whole-second TIMESTAMP — MariaDB (the desktop's
     * database) truncates the fraction, MySQL rounds it — while
     * {@code cloud_synced_at} keeps milliseconds; stamping "now" could leave
     * the stored updated_at a fraction of a second later, so the account
     * looked unpushed and bounced back to the cloud. Rounded up to the next
     * whole second. Known gap until movements sync (ADR 0078): a till change
     * to the same account committed within about two seconds of the pull
     * stores an updated_at no later than this stamp, so it isn't seen as
     * unpushed and a later pull can overwrite it.
     */
    static java.time.Instant syncStampCovering(CreditAccount account) {
        java.time.Instant latest = java.time.Instant.now();
        if (account != null && account.getUpdatedAt() != null && account.getUpdatedAt().isAfter(latest)) {
            latest = account.getUpdatedAt();
        }
        java.time.Instant whole = latest.truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        return whole.equals(latest) ? whole : whole.plusSeconds(1);
    }

    private boolean phonesDiffer(
            String customerId,
            List<CloudSalesSnapshot.CloudCustomerPhoneData> incoming) {
        List<CustomerPhone> existing = customerPhoneRepository
            .findByCustomerIdOrderByCreatedAtAsc(customerId);
        if (existing.size() != incoming.size()) {
            return true;
        }
        java.util.Map<String, CloudSalesSnapshot.CloudCustomerPhoneData> byId = incoming.stream()
            .collect(java.util.stream.Collectors.toMap(
                CloudSalesSnapshot.CloudCustomerPhoneData::id, p -> p));
        for (CustomerPhone phone : existing) {
            CloudSalesSnapshot.CloudCustomerPhoneData match = byId.get(phone.getId());
            if (match == null
                || !java.util.Objects.equals(match.phone(), phone.getPhone())
                || match.primary() != phone.isPrimary()) {
                return true;
            }
        }
        return false;
    }

    private boolean insertCloudSale(
            String localId,
            CloudSalesSnapshot.CloudSaleData data,
            String fallbackUser,
            java.time.Instant pageFetchedAt) {
        // sales.branch_id / shifts.branch_id are NOT NULL FKs to branches the
        // till mirrors during master-data sync.
        if (branchRepository
            .findByIdAndBusinessIdAndDeletedAtIsNull(data.branchId(), localId)
            .isEmpty()) {
            if (masterDataLoadedSince(pageFetchedAt)) {
                // Branches were reloaded successfully after this page was
                // fetched and this one is still missing, so it is gone online.
                // Skip this one sale: failing the page would stop every newer
                // sale too.
                log.warn("[DesktopSync] skipping cloud sale {}: its branch {} is not on this till",
                    data.id(), data.branchId());
                return false;
            }
            // Master data could not be refreshed: fail the page so the cursor
            // stays put and the sale is retried after the next refresh, rather
            // than being skipped for good.
            throw new ResponseStatusException(
                HttpStatus.CONFLICT,
                "A cloud sale (" + data.id() + ") is at a branch this till hasn't "
                    + "synced yet — run Settings → Sync now to refresh master data"
            );
        }

        // sales.sold_by / shifts.opened_by are NOT NULL FKs to local users.
        // Cloud users are mirrored by the staff sync; if one isn't mirrored yet
        // (new hire after the last master pull), attribute to any local user so
        // the sale still records. Customers/ledger refs are not synced in v1.
        String soldBy = (data.soldBy() != null
            && userRepository.findByIdAndBusinessIdAndDeletedAtIsNull(
                data.soldBy(), localId).isPresent())
            ? data.soldBy()
            : fallbackUser;
        if (soldBy == null) {
            throw new ResponseStatusException(
                HttpStatus.CONFLICT,
                "This till has no local staff user to attribute cloud sales to "
                    + "— run Settings → Sync now to refresh staff"
            );
        }

        // The sales.shift_id FK requires the shift to exist — create a closed
        // placeholder for remote shifts. It is stamped cloud_synced_at so the
        // push side never uploads it (its zero cash figures must not overwrite
        // the cloud's real shift totals).
        Shift shift = shiftRepository
            .findByIdAndBusinessId(data.shiftId(), localId)
            .orElseGet(() -> {
                Shift created = new Shift();
                created.setId(data.shiftId());
                created.setBusinessId(localId);
                created.setBranchId(data.branchId());
                // Marks it as a copy of an online shift: never uploaded, never
                // picked as this till's shift (ADR 0072). The shift pull fills
                // in its real figures.
                created.setTillDeviceKey(DesktopSyncPushService.ONLINE_SHIFT_KEY_PREFIX + "shared");
                created.setOpenedBy(soldBy);
                created.setStatus(SalesConstants.SHIFT_STATUS_CLOSED);
                created.setOpeningCash(java.math.BigDecimal.ZERO);
                created.setExpectedClosingCash(java.math.BigDecimal.ZERO);
                created.setOpenedAt(data.shiftOpenedAt() != null
                    ? data.shiftOpenedAt()
                    : data.soldAt() != null ? data.soldAt() : java.time.Instant.now());
                created.setClosedAt(data.soldAt());
                created.setCloudSyncedAt(java.time.Instant.now());
                return created;
            });
        boolean newPlaceholder = shift.getVersion() == 0 && shift.getUpdatedAt() == null;
        shiftRepository.save(shift);
        if (newPlaceholder) {
            shiftRepository.alignUploadMarker(shift.getId());
        }

        Sale sale = new Sale();
        sale.setId(data.id());
        sale.setBusinessId(localId);
        sale.setBranchId(data.branchId());
        sale.setShiftId(data.shiftId());
        sale.setStatus(data.status());
        sale.setIdempotencyKey(data.idempotencyKey());
        sale.setGrandTotal(data.grandTotal());
        sale.setTaxTotal(data.taxTotal() == null ? java.math.BigDecimal.ZERO : data.taxTotal());
        sale.setCashReceived(data.cashReceived());
        // Keep the cloud receipt number so the local next-receipt sequence
        // stays aligned — unless another local sale already holds it (the till
        // and the cloud allocate MAX+1 independently), in which case leave it
        // blank rather than trip the unique key and roll back the whole batch.
        Long receiptNo = data.receiptNo();
        if (receiptNo != null
            && saleRepository.existsByBusinessIdAndReceiptNo(localId, receiptNo)) {
            log.warn(
                "[DesktopSync] cloud sale {} reuses local receipt {} — leaving receipt blank",
                data.id(), receiptNo
            );
            receiptNo = null;
        }
        sale.setReceiptNo(receiptNo);
        sale.setSoldBy(soldBy);
        // Customer was just mirrored from the same snapshot, so the FK resolves;
        // old sales referencing a customer the cloud has since deleted drop it.
        if (data.customerId() != null
            && customerRepository.findByIdAndBusinessIdAndDeletedAtIsNull(
                data.customerId(), localId).isPresent()) {
            sale.setCustomerId(data.customerId());
        }
        sale.setSoldAt(data.soldAt() == null ? java.time.Instant.now() : data.soldAt());
        sale.setVoidedAt(data.voidedAt());
        sale.setVoidNotes(data.voidNotes());
        sale.setRefundedTotal(data.refundedTotal() == null
            ? java.math.BigDecimal.ZERO
            : data.refundedTotal());
        sale.setCloudSyncedAt(java.time.Instant.now());
        saleRepository.save(sale);
        // In step as of its own insert, so it never counts as changed here.
        saleRepository.alignUploadMarker(sale.getId());

        if (data.items() != null) {
            for (CloudSalesSnapshot.CloudSaleItemData itemData : data.items()) {
                saleItemRepository.save(toSaleItem(localId, sale.getId(), itemData));
            }
        }

        if (data.payments() != null) {
            for (CloudSalesSnapshot.CloudSalePaymentData paymentData : data.payments()) {
                SalePayment payment = new SalePayment();
                payment.setId(paymentData.id());
                payment.setBusinessId(sale.getBusinessId());
                payment.setSaleId(sale.getId());
                payment.setMethod(paymentData.method());
                payment.setAmount(paymentData.amount());
                payment.setReference(paymentData.reference());
                payment.setSortOrder(paymentData.sortOrder());
                salePaymentRepository.save(payment);
            }
        }
        return true;
    }

    /**
     * A cloud sale line as stored on the till. A line whose product is not on
     * the till even after the master-data refresh keeps its name, quantity and
     * total with no product link, rather than being dropped — a dropped line
     * made the sale vanish from the till's activity feed and revenue.
     */
    private SaleItem toSaleItem(String businessId, String saleId, CloudSalesSnapshot.CloudSaleItemData itemData) {
        SaleItem item = new SaleItem();
        item.setId(itemData.id());
        item.setBusinessId(businessId);
        item.setSaleId(saleId);
        item.setLineIndex(itemData.lineIndex());
        item.setLineKind(itemData.lineKind() == null
            ? SaleLineKinds.ITEM
            : itemData.lineKind());
        item.setLineLabel(itemData.lineLabel());
        item.setDisplayName(itemData.displayName());
        item.setItemId(knownItem(businessId, itemData.itemId()));
        item.setBatchId(null);
        item.setQuantity(itemData.quantity());
        item.setUnitPrice(itemData.unitPrice());
        item.setLineTotal(itemData.lineTotal());
        item.setUnitCost(itemData.unitCost());
        item.setCostTotal(itemData.costTotal());
        item.setProfit(itemData.profit());
        item.setRegularUnitPrice(itemData.regularUnitPrice());
        item.setDiscountAmount(itemData.discountAmount());
        item.setDiscountId(itemData.discountId());
        item.setDiscountName(itemData.discountName());
        // Tax breakdown rides along so cloud-originated sales carry VAT on the till too.
        item.setTaxCode(itemData.taxCode());
        item.setTaxRatePercent(itemData.taxRatePercent());
        item.setTaxAmount(itemData.taxAmount() == null
            ? java.math.BigDecimal.ZERO
            : itemData.taxAmount());
        return item;
    }

    private String knownItem(String localId, String itemId) {
        if (itemId == null) {
            return null;
        }
        return itemRepository.findByIdAndBusinessIdAndDeletedAtIsNull(itemId, localId).isPresent()
            ? itemId
            : null;
    }

    /** Add lines an older pull dropped (it skipped lines for products the till did not have yet). */
    private void fillMissingLines(Sale sale, CloudSalesSnapshot.CloudSaleData data) {
        if (data.items() == null || data.items().isEmpty()) {
            return;
        }
        java.util.Map<String, SaleItem> have = saleItemRepository.findBySaleIdOrderByLineIndexAsc(sale.getId())
            .stream()
            .collect(java.util.stream.Collectors.toMap(SaleItem::getId, x -> x, (a, b) -> a));
        int added = 0;
        for (CloudSalesSnapshot.CloudSaleItemData itemData : data.items()) {
            if (itemData.id() == null) {
                continue;
            }
            SaleItem local = have.get(itemData.id());
            if (local != null) {
                // Saved earlier without its product (not on the till then):
                // link it now that the product has arrived.
                if (local.getItemId() == null && itemData.itemId() != null) {
                    String known = knownItem(sale.getBusinessId(), itemData.itemId());
                    if (known != null) {
                        local.setItemId(known);
                        saleItemRepository.save(local);
                        added++;
                    }
                }
                continue;
            }
            saleItemRepository.save(toSaleItem(sale.getBusinessId(), sale.getId(), itemData));
            added++;
        }
        if (added > 0) {
            log.info("[DesktopSync] filled or relinked {} line(s) of cloud sale {}", added, sale.getId());
        }
    }

    // ── Changed online sales (ADR 0072) ───────────────────────────────────

    /** Where the changed-sales pull resumes; in memory, so a restart looks back {@link #CHANGED_SALES_FIRST_WINDOW}. */
    private volatile java.time.Instant changedSalesCursor;
    static final java.time.Duration CHANGED_SALES_FIRST_WINDOW = java.time.Duration.ofHours(36);

    /**
     * Bring this till's copies of online sales up to date when they change
     * online after being pulled: payment corrections (cash → M-Pesa, credit),
     * voids and refunds. Only copies are touched (the sale's shift is a copy
     * of an online shift); this till's own sales are its source of truth.
     *
     * @return number of copies updated
     */
    public int pullChangedCloudSales() {
        String localId = desktopBusinessId == null ? "" : desktopBusinessId.trim();
        CloudSyncSession.Session mapping = cloudSyncSession.load().orElse(null);
        if (mapping == null || localId.isEmpty()) {
            return 0;
        }
        java.time.Instant since = changedSalesCursor != null
            ? changedSalesCursor
            : java.time.Instant.now().minus(CHANGED_SALES_FIRST_WINDOW);
        RestClient client = restClientBuilder.baseUrl(mapping.origin()).build();
        int updated = 0;
        for (int page = 0; page < MAX_SHIFT_PAGES; page++) {
            CloudSalesSnapshot snapshot = fetchChangedSales(client, mapping, since);
            List<CloudSalesSnapshot.CloudSaleData> rows = snapshot.sales() == null ? List.of() : snapshot.sales();
            Integer n = transactionTemplate.execute(status -> {
                int c = 0;
                for (CloudSalesSnapshot.CloudSaleData d : rows) {
                    if (updateOnlineSaleCopy(localId, d)) {
                        c++;
                    }
                }
                return c;
            });
            updated += n == null ? 0 : n;
            java.time.Instant newest = rows.stream()
                .map(CloudSalesSnapshot.CloudSaleData::updatedAt)
                .filter(java.util.Objects::nonNull)
                .max(java.time.Instant::compareTo)
                .orElse(null);
            if (rows.size() < SALES_PAGE_SIZE || newest == null || !newest.isAfter(since)) {
                if (newest != null && newest.isAfter(since)) {
                    since = newest;
                }
                break; // short page, or a full page that cannot move the cursor
            }
            since = newest;
        }
        changedSalesCursor = since;
        if (updated > 0) {
            log.info("[DesktopSync] changed online sales: {} copy(ies) updated", updated);
        }
        return updated;
    }

    private boolean updateOnlineSaleCopy(String localId, CloudSalesSnapshot.CloudSaleData d) {
        if (d == null || d.id() == null) {
            return false;
        }
        Sale sale = saleRepository.findByIdAndBusinessId(d.id(), localId).orElse(null);
        if (sale == null) {
            return false; // not here yet: the new-sales pull brings it
        }
        Shift shift = shiftRepository.findByIdAndBusinessId(sale.getShiftId(), localId).orElse(null);
        if (shift == null || !DesktopSyncPushService.isOnlineShiftCopy(shift)) {
            return false; // this till's own sale
        }
        boolean changed = false;
        if (!java.util.Objects.equals(sale.getStatus(), d.status()) && d.status() != null) {
            sale.setStatus(d.status());
            changed = true;
        }
        // The till stores whole seconds; the cloud sends fractions. Compare seconds,
        // or every voided sale looks changed on every pass.
        if (!sameSecond(sale.getVoidedAt(), d.voidedAt())) {
            sale.setVoidedAt(d.voidedAt());
            sale.setVoidNotes(d.voidNotes());
            changed = true;
        }
        if (d.refundedTotal() != null && !bdEquals(sale.getRefundedTotal(), d.refundedTotal())) {
            sale.setRefundedTotal(d.refundedTotal());
            changed = true;
        }
        if (!bdEquals(sale.getCashReceived(), d.cashReceived())) {
            sale.setCashReceived(d.cashReceived());
            changed = true;
        }
        if (d.payments() != null && paymentsDiffer(sale.getId(), d.payments())) {
            salePaymentRepository.deleteBySaleId(sale.getId());
            salePaymentRepository.flush();
            for (CloudSalesSnapshot.CloudSalePaymentData p : d.payments()) {
                SalePayment payment = new SalePayment();
                payment.setId(p.id());
                payment.setBusinessId(sale.getBusinessId());
                payment.setSaleId(sale.getId());
                payment.setMethod(p.method());
                payment.setAmount(p.amount());
                payment.setReference(p.reference());
                payment.setSortOrder(p.sortOrder());
                salePaymentRepository.save(payment);
            }
            changed = true;
        }
        fillMissingLines(sale, d);
        if (!changed) {
            return false;
        }
        saleRepository.save(sale);
        saleRepository.alignUploadMarker(sale.getId());
        return true;
    }

    private boolean paymentsDiffer(String saleId, List<CloudSalesSnapshot.CloudSalePaymentData> incoming) {
        List<SalePayment> current = salePaymentRepository.findBySaleIdOrderBySortOrderAsc(saleId);
        List<CloudSalesSnapshot.CloudSalePaymentData> sorted = incoming.stream()
            .sorted(java.util.Comparator.comparingInt(CloudSalesSnapshot.CloudSalePaymentData::sortOrder))
            .toList();
        if (current.size() != sorted.size()) {
            return true;
        }
        for (int i = 0; i < sorted.size(); i++) {
            SalePayment a = current.get(i);
            CloudSalesSnapshot.CloudSalePaymentData b = sorted.get(i);
            if (!java.util.Objects.equals(a.getMethod(), b.method())
                    || !bdEquals(a.getAmount(), b.amount())
                    || !java.util.Objects.equals(blankAsNull(a.getReference()), blankAsNull(b.reference()))) {
                return true;
            }
        }
        return false;
    }

    static boolean sameSecond(java.time.Instant a, java.time.Instant b) {
        if (a == null || b == null) {
            return a == b;
        }
        return a.getEpochSecond() == b.getEpochSecond();
    }

    private static String blankAsNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private CloudSalesSnapshot fetchChangedSales(
            RestClient client, CloudSyncSession.Session mapping, java.time.Instant since) {
        java.util.function.Function<CloudSyncSession.Session, CloudSalesSnapshot> call = session -> {
            CloudSalesSnapshot body = client
                .get()
                .uri(uriBuilder -> uriBuilder
                    .path("/api/v1/desktop/sync/sales/changed")
                    .queryParam("since", since.toString())
                    .build())
                .header("Authorization", "Bearer " + session.accessToken())
                .header("X-Tenant-Id", session.cloudBusinessId())
                .accept(MediaType.APPLICATION_JSON)
                .retrieve()
                .body(CloudSalesSnapshot.class);
            return body == null ? new CloudSalesSnapshot(List.of(), List.of()) : body;
        };
        try {
            return call.apply(mapping);
        } catch (Exception e) {
            if (!isUnauthorized(e)) {
                throw new ResponseStatusException(
                    HttpStatus.BAD_GATEWAY, "Could not download changed sales (" + e.getMessage() + ")");
            }
            CloudSyncSession.Session refreshed = cloudSyncSession.refresh(client, mapping).orElse(null);
            if (refreshed == null) {
                throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED,
                    "Your online-shop session has expired — open Settings → Sync to reconnect");
            }
            try {
                return call.apply(refreshed);
            } catch (Exception e2) {
                throw new ResponseStatusException(
                    HttpStatus.BAD_GATEWAY, "Could not download changed sales (" + e2.getMessage() + ")");
            }
        }
    }

    // ── Online shifts (ADR 0072) ──────────────────────────────────────────

    /** Local status for a shift that is open online: no "open shift" lookup on the till matches it. */
    public static final String SHIFT_STATUS_OPEN_ONLINE = "open_remote";
    /** Shifts changed online within this window are pulled each flush (stateless; no cursor). */
    static final java.time.Duration SHIFTS_WINDOW = java.time.Duration.ofHours(36);
    /** First pull after the app starts looks further back. */
    static final java.time.Duration SHIFTS_FIRST_WINDOW = java.time.Duration.ofDays(7);
    static final int SHIFTS_PAGE_SIZE = 500;
    static final int MAX_SHIFT_PAGES = 20;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private DrawoutMirrorWriter drawoutMirrorWriter;

    private volatile boolean shiftsPulledOnce;

    /**
     * Pull shifts run online (web POS, other tills) with their real figures
     * and drawouts, so the till shows them as they are instead of as zeroed
     * placeholders. This till's own shifts are skipped. A shift open online
     * is stored as {@link #SHIFT_STATUS_OPEN_ONLINE} with a {@code cloud:}
     * device key, so the till never sells into it, auto-closes it or carries
     * its float forward.
     *
     * @return number of online shifts stored or updated
     */
    public int pullCloudShifts() {
        String localId = desktopBusinessId == null ? "" : desktopBusinessId.trim();
        CloudSyncSession.Session mapping = cloudSyncSession.load().orElse(null);
        if (mapping == null || localId.isEmpty()) {
            return 0;
        }
        java.time.Instant since = java.time.Instant.now()
            .minus(shiftsPulledOnce ? SHIFTS_WINDOW : SHIFTS_FIRST_WINDOW);
        // (reassigned while paging)
        RestClient client = restClientBuilder.baseUrl(mapping.origin()).build();
        String fallbackUser = userRepository.findIdsByBusinessIdAndDeletedAtIsNull(localId)
            .stream().findFirst().orElse(null);
        int result = 0;
        // The online shop answers 500 shifts per call, oldest change first:
        // page forward from the last change seen until a short page.
        for (int page = 0; page < MAX_SHIFT_PAGES; page++) {
            zelisline.ub.desktop.api.dto.CloudShiftsSnapshot snapshot = fetchCloudShifts(client, mapping, since);
            List<zelisline.ub.desktop.api.dto.ShiftSyncRequest.ShiftData> rows = snapshot.shifts();
            Integer stored = transactionTemplate.execute(status -> {
                int n = 0;
                for (zelisline.ub.desktop.api.dto.ShiftSyncRequest.ShiftData d : rows) {
                    if (upsertOnlineShift(localId, d, fallbackUser)) {
                        n++;
                    }
                }
                return n;
            });
            result += stored == null ? 0 : stored;
            if (rows.size() < SHIFTS_PAGE_SIZE) {
                break;
            }
            java.time.Instant last = rows.get(rows.size() - 1).updatedAt();
            if (last == null || !last.isAfter(since)) {
                break; // cannot move forward safely
            }
            since = last;
        }
        shiftsPulledOnce = true;
        if (result > 0) {
            log.info("[DesktopSync] shifts pull: {} online shift(s) updated from {}", result, mapping.origin());
        }
        return result;
    }

    private boolean upsertOnlineShift(
            String localId,
            zelisline.ub.desktop.api.dto.ShiftSyncRequest.ShiftData d,
            String fallbackUser) {
        if (d == null || d.id() == null || d.branchId() == null) {
            return false;
        }
        // Hidden shifts the system runs when a shop has shifts turned off:
        // nothing to show at the till.
        if (d.autoManaged()) {
            return false;
        }
        Shift local = shiftRepository.findByIdAndBusinessId(d.id(), localId).orElse(null);
        if (local != null && !DesktopSyncPushService.isOnlineShiftCopy(local)) {
            return false; // this till's own shift: the till is its source of truth
        }
        if (branchRepository.findByIdAndBusinessIdAndDeletedAtIsNull(d.branchId(), localId).isEmpty()) {
            return false;
        }
        String openedBy = d.openedBy() != null
            && userRepository.findByIdAndBusinessIdAndDeletedAtIsNull(d.openedBy(), localId).isPresent()
            ? d.openedBy()
            : fallbackUser;
        if (openedBy == null) {
            return false;
        }
        if (local == null) {
            local = new Shift();
            local.setId(d.id());
            local.setBusinessId(localId);
        }
        String key = DesktopSyncPushService.ONLINE_SHIFT_KEY_PREFIX
            + (d.tillDeviceKey() == null || d.tillDeviceKey().isBlank() ? "shared" : d.tillDeviceKey());
        local.setTillDeviceKey(key.length() > 64 ? key.substring(0, 64) : key);
        local.setBranchId(d.branchId());
        local.setStatus(SalesConstants.SHIFT_STATUS_OPEN.equals(d.status())
            ? SHIFT_STATUS_OPEN_ONLINE
            : d.status());
        local.setOpenedBy(openedBy);
        local.setOpeningCash(d.openingCash() == null ? java.math.BigDecimal.ZERO : d.openingCash());
        local.setExpectedClosingCash(d.expectedClosingCash() == null
            ? java.math.BigDecimal.ZERO : d.expectedClosingCash());
        local.setCountedClosingCash(d.countedClosingCash());
        local.setClosingVariance(d.closingVariance());
        if (d.cashTakenOut() != null) {
            local.setCashTakenOut(d.cashTakenOut());
        }
        local.setOpeningNotes(d.openingNotes());
        local.setClosingNotes(d.closingNotes());
        local.setVarianceReason(d.varianceReason());
        local.setBlindClosing(d.blindClosing());
        local.setAutoManaged(false); // never let the till's auto-shift job touch a copy
        local.setOpenedAt(d.openedAt() == null ? java.time.Instant.now() : d.openedAt());
        local.setClosedAt(d.closedAt());
        local.setCloudSyncedAt(java.time.Instant.now());
        shiftRepository.save(local);
        shiftRepository.alignUploadMarker(local.getId());
        if (drawoutMirrorWriter != null) {
            drawoutMirrorWriter.upsert(localId, local, d.drawouts());
        }
        return true;
    }

    private zelisline.ub.desktop.api.dto.CloudShiftsSnapshot fetchCloudShifts(
            RestClient client, CloudSyncSession.Session mapping, java.time.Instant since) {
        java.util.function.Function<CloudSyncSession.Session, zelisline.ub.desktop.api.dto.CloudShiftsSnapshot> call =
            session -> {
                zelisline.ub.desktop.api.dto.CloudShiftsSnapshot body = client
                    .get()
                    .uri(uriBuilder -> uriBuilder
                        .path("/api/v1/desktop/sync/shifts")
                        .queryParam("since", since.toString())
                        .build())
                    .header("Authorization", "Bearer " + session.accessToken())
                    .header("X-Tenant-Id", session.cloudBusinessId())
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(zelisline.ub.desktop.api.dto.CloudShiftsSnapshot.class);
                return body == null || body.shifts() == null
                    ? new zelisline.ub.desktop.api.dto.CloudShiftsSnapshot(List.of())
                    : body;
            };
        try {
            return call.apply(mapping);
        } catch (Exception e) {
            if (!isUnauthorized(e)) {
                throw new ResponseStatusException(
                    HttpStatus.BAD_GATEWAY, "Could not download shifts (" + e.getMessage() + ")");
            }
            CloudSyncSession.Session refreshed = cloudSyncSession.refresh(client, mapping).orElse(null);
            if (refreshed == null) {
                throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED,
                    "Your online-shop session has expired — open Settings → Sync to reconnect");
            }
            try {
                return call.apply(refreshed);
            } catch (Exception e2) {
                throw new ResponseStatusException(
                    HttpStatus.BAD_GATEWAY, "Could not download shifts (" + e2.getMessage() + ")");
            }
        }
    }

    // ── Supplier bill payments (ADR 0071) ─────────────────────────────────

    private volatile java.time.Instant lastSupplierPaymentsPull = java.time.Instant.EPOCH;

    /**
     * Ask the online shop how much has been paid on this till's recent
     * supplier bills and keep that total on each bill, so bills paid online no
     * longer show as unpaid at the till. Stateless (the till sends ids, no
     * cursor): a payment reversed online lowers the total again. Runs at most
     * every {@link #SUPPLIER_PAYMENTS_MIN_INTERVAL}.
     *
     * @return number of bills whose paid total changed
     */
    public int pullSupplierPayments() {
        String localId = desktopBusinessId == null ? "" : desktopBusinessId.trim();
        CloudSyncSession.Session mapping = cloudSyncSession.load().orElse(null);
        if (mapping == null || localId.isEmpty()) {
            return 0;
        }
        java.time.Instant now = java.time.Instant.now();
        if (lastSupplierPaymentsPull.plus(SUPPLIER_PAYMENTS_MIN_INTERVAL).isAfter(now)) {
            return 0;
        }
        List<String> ids = supplierInvoiceRepository.findRecentIdsForDesktopPaymentSync(
            localId,
            java.time.LocalDate.now(java.time.ZoneId.of("Africa/Nairobi")).minus(SUPPLIER_PAYMENTS_WINDOW),
            org.springframework.data.domain.PageRequest.of(0, SupplierInvoicePaymentsRequest.MAX_IDS));
        if (ids.isEmpty()) {
            lastSupplierPaymentsPull = now;
            return 0;
        }
        RestClient client = restClientBuilder.baseUrl(mapping.origin()).build();
        SupplierInvoicePaymentsSnapshot snapshot = fetchSupplierPayments(client, mapping, ids);
        Integer changed = transactionTemplate.execute(status -> {
            int n = 0;
            for (SupplierInvoicePaymentsSnapshot.InvoicePaid row : snapshot.invoices()) {
                if (row.invoiceId() == null || row.amountPaid() == null) {
                    continue;
                }
                SupplierInvoice inv = supplierInvoiceRepository.findById(row.invoiceId())
                    .filter(i -> localId.equals(i.getBusinessId()))
                    .orElse(null);
                if (inv == null || bdEquals(inv.getCloudAmountPaid(), row.amountPaid())) {
                    continue;
                }
                n += supplierInvoiceRepository.updateCloudAmountPaid(localId, inv.getId(), row.amountPaid());
            }
            return n;
        });
        lastSupplierPaymentsPull = now;
        int result = changed == null ? 0 : changed;
        if (result > 0) {
            log.info("[DesktopSync] supplier payments: {} bill(s) updated from {}", result, mapping.origin());
        }
        return result;
    }

    private SupplierInvoicePaymentsSnapshot fetchSupplierPayments(
            RestClient client, CloudSyncSession.Session mapping, List<String> ids) {
        java.util.function.Function<CloudSyncSession.Session, SupplierInvoicePaymentsSnapshot> call = session -> {
            SupplierInvoicePaymentsSnapshot body = client
                .post()
                .uri("/api/v1/desktop/sync/supplier-invoice-payments")
                .header("Authorization", "Bearer " + session.accessToken())
                .header("X-Tenant-Id", session.cloudBusinessId())
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON)
                .body(new SupplierInvoicePaymentsRequest(ids))
                .retrieve()
                .body(SupplierInvoicePaymentsSnapshot.class);
            return body == null || body.invoices() == null
                ? new SupplierInvoicePaymentsSnapshot(List.of())
                : body;
        };
        try {
            return call.apply(mapping);
        } catch (Exception e) {
            if (!isUnauthorized(e)) {
                throw new ResponseStatusException(
                    HttpStatus.BAD_GATEWAY,
                    "Could not download supplier payments (" + e.getMessage() + ")");
            }
            CloudSyncSession.Session refreshed = cloudSyncSession.refresh(client, mapping).orElse(null);
            if (refreshed == null) {
                throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED,
                    "Your online-shop session has expired — open Settings → Sync to reconnect");
            }
            try {
                return call.apply(refreshed);
            } catch (Exception e2) {
                throw new ResponseStatusException(
                    HttpStatus.BAD_GATEWAY,
                    "Could not download supplier payments (" + e2.getMessage() + ")");
            }
        }
    }

    /** When the last successful master-data pull (any trigger) started. */
    private volatile java.time.Instant lastMasterDataOkStartedAt = java.time.Instant.EPOCH;

    /**
     * True when branches/products were loaded successfully by a pull that
     * started after this page of sales was fetched — so a branch still
     * missing really is gone online, not just newer than the last refresh.
     */
    private boolean masterDataLoadedSince(java.time.Instant pageFetchedAt) {
        return !lastMasterDataOkStartedAt.isBefore(pageFetchedAt);
    }

    /** Last master-data refresh triggered by the sales pull (rate limit). */
    private volatile java.time.Instant lastSalesMasterRefresh = java.time.Instant.EPOCH;

    /**
     * If a page of cloud sales references branches or products the till has
     * not mirrored yet, run a master-data pull first — at most every
     * {@link #MASTER_REFRESH_MIN_INTERVAL}, so a product deleted online cannot
     * make every flush download the whole catalogue. Failures are logged and
     * the sales are still stored (unknown lines keep no product link).
     */
    private void refreshMasterDataIfMissing(String localId, List<CloudSalesSnapshot.CloudSaleData> sales) {
        boolean missing = false;
        boolean branchMissing = false;
        for (CloudSalesSnapshot.CloudSaleData sale : sales) {
            if (sale.branchId() != null && branchRepository
                    .findByIdAndBusinessIdAndDeletedAtIsNull(sale.branchId(), localId).isEmpty()) {
                missing = true;
                branchMissing = true;
                break;
            }
            if (sale.items() != null && sale.items().stream()
                    .anyMatch(l -> l.itemId() != null && knownItem(localId, l.itemId()) == null)) {
                missing = true;
                break;
            }
        }
        if (!missing) {
            return;
        }
        java.time.Instant now = java.time.Instant.now();
        // A missing branch is rare and decides whether a sale is skipped, so
        // it always gets a fresh load; missing products are rate-limited.
        if (!branchMissing && lastSalesMasterRefresh.plus(MASTER_REFRESH_MIN_INTERVAL).isAfter(now)) {
            return;
        }
        lastSalesMasterRefresh = now;
        try {
            log.info("[DesktopSync] cloud sales reference products or branches this till lacks — refreshing master data first");
            pullMasterData();
        } catch (Exception e) {
            log.warn("[DesktopSync] master-data refresh before the sales pull failed: {}", e.getMessage());
        }
    }

    private record SnapshotFetch(MasterDataSnapshot snapshot, CloudSyncSession.Session session) {}

    private SnapshotFetch fetchSnapshot(
            RestClient client,
            CloudSyncSession.Session mapping) {
        try {
            return new SnapshotFetch(doFetch(client, mapping), mapping);
        } catch (Exception e) {
            if (e instanceof org.springframework.web.client.HttpStatusCodeException http
                    && DesktopConnectService.isMedicineShopRefusal(http)) {
                // ADR 0033 B5: the shop now sells medicines; this till keeps uploading what it
                // sold but no longer receives the catalogue.
                throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    zelisline.ub.pharmacy.application.DesktopTillPolicy.REFUSAL_MESSAGE
                );
            }
            if (!isUnauthorized(e)) {
                throw new ResponseStatusException(
                    HttpStatus.BAD_GATEWAY,
                    "Could not download shop data (" + e.getMessage() + ")"
                );
            }
            CloudSyncSession.Session refreshed = cloudSyncSession
                .refresh(client, mapping)
                .orElse(null);
            if (refreshed == null) {
                throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED,
                    "Your online-shop session has expired — open Settings → Sync to reconnect"
                );
            }
            try {
                return new SnapshotFetch(doFetch(client, refreshed), refreshed);
            } catch (Exception e2) {
                throw new ResponseStatusException(
                    HttpStatus.BAD_GATEWAY,
                    "Could not download shop data (" + e2.getMessage() + ")"
                );
            }
        }
    }

    private MasterDataSnapshot doFetch(
            RestClient client,
            CloudSyncSession.Session mapping) {
        MasterDataSnapshot snapshot = client
            .get()
            .uri("/api/v1/desktop/sync/master-data")
            .header("Authorization", "Bearer " + mapping.accessToken())
            .header("X-Tenant-Id", mapping.cloudBusinessId())
            .accept(MediaType.APPLICATION_JSON)
            .retrieve()
            .body(MasterDataSnapshot.class);
        if (snapshot == null || snapshot.business() == null) {
            throw new ResponseStatusException(
                HttpStatus.BAD_GATEWAY,
                "The online shop returned an empty snapshot"
            );
        }
        return snapshot;
    }

    private record UpsertOutcome(
        PullResult result,
        List<DesktopMediaSyncService.PendingImage> pendingImages,
        List<DesktopMediaSyncService.PendingBrandingAsset> pendingBranding,
        List<String> staffIds
    ) {}

    private UpsertOutcome upsert(String localId, MasterDataSnapshot snapshot) {
        // Business row must exist (created at connect); refresh its settings.
        final List<DesktopMediaSyncService.PendingBrandingAsset> pendingBranding =
            new ArrayList<>();
        businessRepository
            .findByIdAndDeletedAtIsNull(localId)
            .ifPresentOrElse(
                b -> {
                    applyBusiness(b, snapshot.business());
                    b.setSettings(mediaSyncService.restoreLocalBrandingUrls(b.getSettings()));
                    pendingBranding.addAll(
                        mediaSyncService.collectPendingBranding(b.getSettings()));
                },
                () -> {
                    throw new ResponseStatusException(
                        HttpStatus.CONFLICT,
                        "Local shop record is missing — reconnect instead"
                    );
                }
            );

        int branches = 0;
        for (MasterDataSnapshot.BranchData d : snapshot.branches()) {
            Branch branch = branchRepository
                .findByIdAndBusinessIdAndDeletedAtIsNull(d.id(), localId)
                .orElseGet(() -> {
                    Branch created = new Branch();
                    created.setId(d.id());
                    created.setBusinessId(localId);
                    return created;
                });
            applyBranch(branch, d);
            branchRepository.save(branch);
            branches++;
        }

        // Categories — parent links deferred (position ordering does not
        // guarantee a parent precedes its child; the local FK rejects an
        // insert whose parent is absent).
        int categories = 0;
        List<MasterDataSnapshot.CategoryData> categoryParents = new ArrayList<>();
        for (MasterDataSnapshot.CategoryData d : snapshot.categories()) {
            Category category = categoryRepository
                .findByIdAndBusinessId(d.id(), localId)
                .orElseGet(() -> {
                    Category created = new Category();
                    created.setId(d.id());
                    created.setBusinessId(localId);
                    return created;
                });
            applyCategory(category, d);
            categoryRepository.save(category);
            categories++;
            if (d.parentId() != null && !d.parentId().isBlank()) {
                categoryParents.add(d);
            }
        }
        for (MasterDataSnapshot.CategoryData d : categoryParents) {
            categoryRepository.findByIdAndBusinessId(d.parentId(), localId)
                .ifPresent(parent -> categoryRepository
                    .findByIdAndBusinessId(d.id(), localId)
                    .ifPresent(category -> {
                        category.setParentId(parent.getId());
                        categoryRepository.save(category);
                    }));
        }

        // Item types (items.item_type_id is NOT NULL + FK-bound).
        // Null-tolerant: a cloud that hasn't deployed the item-types field
        // sends no list; the fallback then resolves the local default.
        java.util.List<MasterDataSnapshot.ItemTypeData> itemTypes =
            snapshot.itemTypes() == null ? List.of() : snapshot.itemTypes();
        java.util.Map<String, String> itemTypeIds = new java.util.HashMap<>();
        for (MasterDataSnapshot.ItemTypeData t : itemTypes) {
            if (t.id() == null || t.id().isBlank()) {
                continue;
            }
            ItemType itemType = itemTypeRepository
                .findByIdAndBusinessId(t.id(), localId)
                .orElseGet(() -> {
                    ItemType created = new ItemType();
                    created.setId(t.id());
                    created.setBusinessId(localId);
                    return created;
                });
            itemType.setTypeKey(t.typeKey());
            itemType.setLabel(t.label());
            itemType.setIcon(t.icon());
            itemType.setColor(t.color());
            itemType.setSortOrder(t.sortOrder());
            itemType.setActive(t.active());
            itemType.setDefault(t.isDefault());
            itemType.setDefaultMarkupPct(t.defaultMarkupPct());
            itemTypeRepository.save(itemType);
            itemTypeIds.put(t.id(), t.id());
        }
        String fallbackItemTypeId = itemTypeIds.isEmpty()
            ? itemTypeRepository.findByBusinessIdAndIsDefaultTrue(localId)
                .map(ItemType::getId)
                .orElseGet(() -> itemTypeRepository.findByBusinessIdOrderBySortOrderAsc(localId)
                    .stream().map(ItemType::getId).findFirst().orElse(null))
            : itemTypeIds.values().iterator().next();

        // Items — variant links deferred: a variant may precede its parent in
        // the snapshot, or the parent may be missing (soft-deleted on the
        // cloud), either of which the local FK rejects. Phase 2 links only
        // variants whose parent landed locally.
        int items = 0;
        List<MasterDataSnapshot.ItemData> variantLinks = new ArrayList<>();
        for (MasterDataSnapshot.ItemData d : snapshot.items()) {
            java.util.Optional<Item> existing = itemRepository
                .findById(d.id())
                .filter(row -> localId.equals(row.getBusinessId()));
            if (existing.isEmpty() && d.sku() != null && !d.sku().isBlank()) {
                // A local row may already own this SKU (leftover from a prior
                // shop setup / earlier connect). uq_items_business_sku is
                // business-wide and ignores deleted_at, so inserting a second
                // row with the same SKU aborts the whole sync. Adopt the
                // existing row — the till's own count wins.
                existing = itemRepository.findByBusinessIdAndSku(localId, d.sku());
            }
            // The cloud value is only a valid stock baseline for an item the
            // till has never held (see applyItem). For items the till already
            // knows, its own count wins — see "one stock, one ledger" in
            // docs/scopes/DESKTOP_APP_AUDIT_SCOPE.md §4.5.
            boolean brandNew = existing.isEmpty();
            Item item = existing.orElseGet(() -> {
                Item created = new Item();
                created.setId(d.id());
                created.setBusinessId(localId);
                return created;
            });
            item.setDeletedAt(null);
            applyItem(item, d, fallbackItemTypeId, itemTypeIds, brandNew);
            itemRepository.save(item);
            items++;
            syncProgress.applyProgress(items);
            if (d.variantOfItemId() != null && !d.variantOfItemId().isBlank()) {
                variantLinks.add(d);
            }
        }
        for (MasterDataSnapshot.ItemData d : variantLinks) {
            itemRepository.findByIdAndBusinessIdAndDeletedAtIsNull(d.variantOfItemId(), localId)
                .ifPresent(parent -> itemRepository
                    .findByIdAndBusinessIdAndDeletedAtIsNull(d.id(), localId)
                    .ifPresent(item -> {
                        item.setVariantOfItemId(parent.getId());
                        itemRepository.save(item);
                    }));
        }

        int taxRates = 0;
        for (MasterDataSnapshot.TaxRateData d : snapshot.taxRates()) {
            TaxRate taxRate = taxRateRepository
                .findByIdAndBusinessId(d.id(), localId)
                .orElseGet(() -> {
                    TaxRate created = new TaxRate();
                    created.setId(d.id());
                    created.setBusinessId(localId);
                    return created;
                });
            applyTaxRate(taxRate, d);
            taxRateRepository.save(taxRate);
            taxRates++;
        }

        // Staff mirrors (same ids as the cloud → push attribution by id).
        // Only staff on branches present in the snapshot keep a branch id.
        List<MasterDataSnapshot.StaffData> staff = snapshot.staff();
        java.util.Set<String> validBranchIds = snapshot.branches() == null
            ? java.util.Set.of()
            : snapshot.branches().stream()
                .map(MasterDataSnapshot.BranchData::id)
                .collect(java.util.stream.Collectors.toSet());
        java.util.Set<String> validItemTypeIds = snapshot.itemTypes() == null
            ? java.util.Set.of()
            : snapshot.itemTypes().stream()
                .map(MasterDataSnapshot.ItemTypeData::id)
                .collect(java.util.stream.Collectors.toSet());
        int staffCount = staffSyncService.upsertStaff(
            localId, staff, validBranchIds, validItemTypeIds);
        // Clean up any buyer (storefront customer) rows a pre-fix sync already
        // mirrored — they are not till staff.
        staffSyncService.removeBuyerStaff(localId);
        List<String> staffIds = new ArrayList<>();
        if (staff != null) {
            staff.forEach(d -> {
                if (d.id() != null && !d.id().isBlank()) {
                    staffIds.add(d.id());
                }
            });
        }

        // Image metadata (files re-hosted after the transaction).
        List<DesktopMediaSyncService.PendingImage> pending =
            mediaSyncService.upsertMetadata(localId, snapshot.images());

        int suppliers = upsertSuppliers(localId, snapshot.suppliers());
        applySupplierTombstones(localId, snapshot.deletedSupplierIds());

        return new UpsertOutcome(
            new PullResult(branches, categories, items, taxRates, staffCount,
                snapshot.images() == null ? 0 : snapshot.images().size(), suppliers),
            pending,
            pendingBranding,
            staffIds
        );
    }

    /**
     * Mirror the cloud's supplier directory (scopes/DESKTOP_SUPPLIERS_SYNC_SCOPE.md
     * §4). Change-aware like the customer mirror: an unchanged copy is left
     * untouched so the periodic pull never rewrites the directory — and an
     * untouched mirror is never re-pushed (updated_at stays <= cloud_synced_at).
     * Contacts are replaced wholesale when they differ.
     *
     * @return number of suppliers processed (mirrored or confirmed unchanged)
     */
    private int upsertSuppliers(
            String localId,
            List<MasterDataSnapshot.SupplierData> suppliers) {
        if (suppliers == null || suppliers.isEmpty()) {
            return 0;
        }
        int count = 0;
        for (MasterDataSnapshot.SupplierData d : suppliers) {
            if (d.id() == null || d.id().isBlank()) {
                continue;
            }
            java.util.Optional<Supplier> existing = supplierRepository
                .findByIdAndBusinessId(d.id(), localId);
            Supplier supplier = existing.orElseGet(() -> {
                Supplier created = new Supplier();
                created.setId(d.id());
                created.setBusinessId(localId);
                return created;
            });
            boolean changed = existing.isEmpty() || supplierDiffers(supplier, d);
            if (changed) {
                applySupplier(supplier, d);
                supplier.setCloudSyncedAt(java.time.Instant.now());
                // Flush BEFORE contacts are queued — Hibernate does not order
                // unassociated inserts, so supplier_contacts (alphabetically
                // first) would hit the suppliers FK before the row exists.
                supplierRepository.saveAndFlush(supplier);
            }

            boolean contactsChanged =
                d.contacts() != null && supplierContactsDiffer(supplier.getId(), d.contacts());
            if (contactsChanged) {
                supplierContactRepository.findBySupplierIdOrderByPrimaryContactDescNameAsc(supplier.getId())
                    .forEach(supplierContactRepository::delete);
                for (MasterDataSnapshot.SupplierContactData c : d.contacts()) {
                    SupplierContact contact = new SupplierContact();
                    contact.setBusinessId(supplier.getBusinessId());
                    contact.setId(c.id());
                    contact.setSupplierId(supplier.getId());
                    contact.setName(c.name());
                    contact.setRoleLabel(c.roleLabel());
                    contact.setPhone(c.phone());
                    contact.setEmail(c.email());
                    contact.setPrimaryContact(c.primary());
                    supplierContactRepository.save(contact);
                }
            }

            // Advance the stamp whenever any part changed so the dirty query
            // sees nothing to re-push (a copy the till merely adopted from the
            // cloud must not bounce back).
            if (!changed && contactsChanged) {
                supplier.setCloudSyncedAt(java.time.Instant.now());
                supplierRepository.save(supplier);
            }
            count++;
        }
        return count;
    }

    private static boolean supplierDiffers(Supplier s, MasterDataSnapshot.SupplierData d) {
        return !java.util.Objects.equals(s.getName(), d.name())
            || !java.util.Objects.equals(s.getCode(), d.code())
            || !java.util.Objects.equals(s.getSupplierType(), d.supplierType())
            || !java.util.Objects.equals(s.getVatPin(), d.vatPin())
            || s.isTaxExempt() != d.taxExempt()
            || !java.util.Objects.equals(s.getCreditTermsDays(), d.creditTermsDays())
            || !bdEquals(s.getCreditLimit(), d.creditLimit())
            || !java.util.Objects.equals(s.getStatus(), d.status())
            || !java.util.Objects.equals(s.getNotes(), d.notes())
            || !java.util.Objects.equals(s.getPaymentMethodPreferred(), d.paymentMethodPreferred())
            || !java.util.Objects.equals(s.getPaymentDetails(), d.paymentDetails())
            || !java.util.Objects.equals(s.getPayoutType(), d.payoutType())
            || !java.util.Objects.equals(s.getPayoutPhone(), d.payoutPhone())
            || !java.util.Objects.equals(s.getPayoutTillNumber(), d.payoutTillNumber())
            || !java.util.Objects.equals(s.getPayoutPaybillNumber(), d.payoutPaybillNumber())
            || !java.util.Objects.equals(s.getPayoutPaybillAccount(), d.payoutPaybillAccount())
            || !bdEquals(s.getPrepaymentBalance(), d.prepaymentBalance())
            || !bdEquals(s.getDefaultMarkupPct(), d.defaultMarkupPct());
    }

    private static void applySupplier(Supplier s, MasterDataSnapshot.SupplierData d) {
        s.setName(d.name());
        s.setCode(d.code());
        s.setSupplierType(d.supplierType() == null ? "distributor" : d.supplierType());
        s.setVatPin(d.vatPin());
        s.setTaxExempt(d.taxExempt());
        s.setCreditTermsDays(d.creditTermsDays());
        s.setCreditLimit(d.creditLimit());
        s.setStatus(d.status() == null || d.status().isBlank() ? "active" : d.status());
        s.setNotes(d.notes());
        s.setPaymentMethodPreferred(d.paymentMethodPreferred());
        s.setPaymentDetails(d.paymentDetails());
        String prevPayoutType = s.getPayoutType();
        String prevPayoutPhone = s.getPayoutPhone();
        s.setPayoutType(d.payoutType() == null ? "manual" : d.payoutType());
        s.setPayoutPhone(d.payoutPhone());
        s.setPayoutTillNumber(d.payoutTillNumber());
        s.setPayoutPaybillNumber(d.payoutPaybillNumber());
        s.setPayoutPaybillAccount(d.payoutPaybillAccount());
        // Pull-sync bypasses the portal/patch paths — a changed payout destination
        // must not keep a stale OTP-verified flag.
        SupplierPayoutPhoneVerificationService.clearIfPhoneChanged(s, prevPayoutPhone, prevPayoutType);
        if (d.prepaymentBalance() != null) {
            s.setPrepaymentBalance(d.prepaymentBalance());
        }
        s.setDefaultMarkupPct(d.defaultMarkupPct());
        // deletedAt stays null — tombstoned rows are handled separately so a
        // live snapshot row always revives a local row an earlier tombstone hit.
        s.setDeletedAt(null);
    }

    private static boolean bdEquals(BigDecimal a, BigDecimal b) {
        if (a == null && b == null) {
            return true;
        }
        if (a == null || b == null) {
            return false;
        }
        return a.compareTo(b) == 0;
    }

    private boolean supplierContactsDiffer(
            String supplierId,
            List<MasterDataSnapshot.SupplierContactData> incoming) {
        List<SupplierContact> existing = supplierContactRepository
            .findBySupplierIdOrderByPrimaryContactDescNameAsc(supplierId);
        if (existing.size() != incoming.size()) {
            return true;
        }
        java.util.Map<String, MasterDataSnapshot.SupplierContactData> byId = incoming.stream()
            .collect(java.util.stream.Collectors.toMap(
                MasterDataSnapshot.SupplierContactData::id, c -> c));
        for (SupplierContact contact : existing) {
            MasterDataSnapshot.SupplierContactData match = byId.get(contact.getId());
            if (match == null
                || !java.util.Objects.equals(match.name(), contact.getName())
                || !java.util.Objects.equals(match.roleLabel(), contact.getRoleLabel())
                || !java.util.Objects.equals(match.phone(), contact.getPhone())
                || !java.util.Objects.equals(match.email(), contact.getEmail())
                || match.primary() != contact.isPrimaryContact()) {
                return true;
            }
        }
        return false;
    }

    /** Hide suppliers the cloud soft-deleted (idempotent — already-gone ids skip). */
    private void applySupplierTombstones(String localId, List<String> deletedIds) {
        if (deletedIds == null || deletedIds.isEmpty()) {
            return;
        }
        for (String id : deletedIds) {
            supplierRepository.findByIdAndBusinessId(id, localId)
                .filter(s -> s.getDeletedAt() == null)
                .ifPresent(s -> {
                    s.setDeletedAt(java.time.Instant.now());
                    s.setCloudSyncedAt(java.time.Instant.now());
                    supplierRepository.save(s);
                });
        }
    }

    private static void applyBusiness(Business b, MasterDataSnapshot.BusinessData d) {
        b.setName(d.name() == null ? b.getName() : d.name().trim());
        b.setSlug(d.slug() == null ? b.getSlug() : d.slug());
        b.setCurrency(d.currency() == null ? b.getCurrency() : d.currency());
        b.setCountryCode(d.countryCode() == null ? b.getCountryCode() : d.countryCode());
        b.setTimezone(d.timezone() == null ? b.getTimezone() : d.timezone());
        // The cloud's settings JSON doesn't carry the local desktop node (license
        // key, synced-key state) — replacing it wholesale would silently drop the
        // till's license on every master-data pull. Merge instead.
        String merged = mergeBusinessSettings(b.getSettings(), d.settings());
        b.setSettings(storeCloudPrimaryDomain(
            storeCloudPlan(
                merged,
                d.subscriptionTier(),
                d.subscriptionStatus(),
                d.currentPeriodEnd()
            ),
            d.primaryDomain()
        ));
    }

    /** Copy the cloud's settings but keep the local {@code desktop} node. */
    static String mergeBusinessSettings(String localSettings, String cloudSettings) {
        if (cloudSettings == null || cloudSettings.isBlank()) {
            return localSettings;
        }
        try {
            ObjectNode cloud = (ObjectNode) JSON.readTree(cloudSettings);
            if (localSettings != null && !localSettings.isBlank()) {
                JsonNode desktop = JSON.readTree(localSettings).path("desktop");
                if (desktop.isObject()) {
                    cloud.set("desktop", desktop);
                }
            }
            return JSON.writeValueAsString(cloud);
        } catch (Exception e) {
            log.warn("[DesktopSync] could not merge cloud settings: {}", e.getMessage());
            return cloudSettings;
        }
    }

    /**
     * Stamp the shop's cloud subscription tier/status/period-end into the local
     * desktop node so the license banner and Sync view match kiosk.ke.
     */
    static String storeCloudPlan(
            String settings,
            String tier,
            String status,
            java.time.Instant currentPeriodEnd) {
        try {
            ObjectNode root = settings == null || settings.isBlank()
                ? JSON.createObjectNode()
                : (ObjectNode) JSON.readTree(settings);
            ObjectNode desktop = root.withObject("/desktop");
            if (tier != null && !tier.isBlank()) {
                desktop.put("cloudPlanTier", tier.trim().toLowerCase(Locale.ROOT));
            }
            if (status != null && !status.isBlank()) {
                desktop.put("cloudPlanStatus", status.trim().toUpperCase(Locale.ROOT));
            }
            if (currentPeriodEnd != null) {
                desktop.put("cloudPlanExpiresAt", currentPeriodEnd.toString());
            }
            return JSON.writeValueAsString(root);
        } catch (Exception e) {
            log.warn("[DesktopSync] could not store cloud plan: {}", e.getMessage());
            return settings;
        }
    }

    static final String CLOUD_PRIMARY_DOMAIN_KEY = "cloudPrimaryDomain";

    /**
     * Stamp the shop's cloud primary host into the local desktop node so the
     * till shows (and advertises on the LAN) the shop's custom domain instead
     * of {@code <slug>.kiosk.ke}. A null/blank host removes the stored one.
     */
    public static String storeCloudPrimaryDomain(String settings, String primaryDomain) {
        try {
            ObjectNode root = settings == null || settings.isBlank()
                ? JSON.createObjectNode()
                : (ObjectNode) JSON.readTree(settings);
            ObjectNode desktop = root.withObject("/desktop");
            String host = primaryDomain == null
                ? ""
                : primaryDomain.trim().toLowerCase(Locale.ROOT);
            if (host.isEmpty()) {
                desktop.remove(CLOUD_PRIMARY_DOMAIN_KEY);
            } else {
                desktop.put(CLOUD_PRIMARY_DOMAIN_KEY, host);
            }
            return JSON.writeValueAsString(root);
        } catch (Exception e) {
            log.warn("[DesktopSync] could not store cloud primary domain: {}", e.getMessage());
            return settings;
        }
    }

    /** The host stored by {@link #storeCloudPrimaryDomain}, or null. */
    public static String readCloudPrimaryDomain(String settings) {
        if (settings == null || settings.isBlank()) {
            return null;
        }
        try {
            String host = JSON.readTree(settings)
                .path("desktop")
                .path(CLOUD_PRIMARY_DOMAIN_KEY)
                .asText("")
                .trim();
            return host.isEmpty() ? null : host;
        } catch (Exception e) {
            return null;
        }
    }

    @Deprecated
    static String storeCloudPlan(String settings, String tier, String status) {
        return storeCloudPlan(settings, tier, status, null);
    }

    private static void applyBranch(Branch b, MasterDataSnapshot.BranchData d) {
        b.setName(d.name());
        b.setAddress(d.address());
        b.setReceiptSettings(d.receiptSettings());
        b.setActive(d.active());
    }

    private static void applyCategory(Category c, MasterDataSnapshot.CategoryData d) {
        c.setName(d.name());
        c.setSlug(d.slug() == null || d.slug().isBlank() ? slugify(d.name()) : d.slug());
        c.setDescription(d.description());
        // Parent link is set in the deferred pass (see upsert).
        c.setParentId(null);
        c.setPosition(d.position());
        c.setDefaultTaxRateId(d.defaultTaxRateId());
        c.setDefaultMarkupPct(d.defaultMarkupPct());
        c.setActive(d.active());
    }

    /**
     * Apply a cloud snapshot to a local item.
     *
     * <p><b>Stock is deliberately not taken from the snapshot for items the
     * till already knows.</b> The till decrements stock locally on every sale,
     * and the cloud ingest does not (yet) post stock movements for till sales,
     * so writing the cloud's value on each master pull would raise the local
     * count back up after every sale — the inventory feedback loop in
     * docs/scopes/DESKTOP_APP_AUDIT_SCOPE.md §4.5. {@code brandNew} is the one
     * case where the cloud value is a valid baseline: an item the till has
     * never held.
     *
     * <p>Consequence: a cloud-side stock edit to an <em>existing</em> item does
     * not reach the till today. Propagating those edits needs the cloud ingest
     * to post stock movements plus a movement/ledger replay on the pull —
     * tracked as a follow-up in the audit scope, not solved by this method.
     */
    /**
     * Pull the cloud customer-directory delta: customers (with phones + live
     * credit) changed since the till's customer cursor, so a customer or credit
     * edit with no accompanying sale still reaches the till (WP-11).
     */
    public int pullCustomers() {
        String localId = desktopBusinessId == null ? "" : desktopBusinessId.trim();
        CloudSyncSession.Session mapping = cloudSyncSession.load().orElse(null);
        if (mapping == null || localId.isEmpty()) {
            throw new ResponseStatusException(
                HttpStatus.CONFLICT,
                "This PC is not connected to an online shop yet"
            );
        }
        java.time.Instant cursor = mapping.lastCustomersPullAt() != null
            ? mapping.lastCustomersPullAt()
            : java.time.Instant.EPOCH;
        RestClient client = restClientBuilder.baseUrl(mapping.origin()).build();

        int total = 0;
        int pages = 0;
        while (true) {
            if (++pages > MAX_PULL_PAGES) {
                log.warn("[DesktopSync] customer pull hit the {} page cap; the rest follows next flush",
                    MAX_PULL_PAGES);
                break;
            }
            CloudCustomerSyncSnapshot snapshot = fetchCustomers(client, mapping, cursor);
            List<CloudSalesSnapshot.CloudCustomerData> customers = snapshot.customers();
            if (customers == null || customers.isEmpty()) {
                break;
            }
            Integer upserted = transactionTemplate.execute(status -> {
                for (CloudSalesSnapshot.CloudCustomerData c : customers) {
                    upsertCloudCustomer(localId, c);
                }
                return customers.size();
            });
            total += upserted == null ? 0 : upserted;

            java.time.Instant next = snapshot.nextCursor();
            if (next == null || !next.isAfter(cursor)) {
                break; // no progress — stop rather than spin on the same page
            }
            cursor = next;
            cloudSyncSession.persistLastCustomersPullAt(mapping, cursor);
            if (customers.size() < SALES_PAGE_SIZE) {
                break;
            }
        }
        if (total > 0) {
            log.info("[DesktopSync] customer delta: {} customer(s) refreshed from {}",
                total, mapping.origin());
        }
        return total;
    }

    private CloudCustomerSyncSnapshot fetchCustomers(
            RestClient client,
            CloudSyncSession.Session mapping,
            java.time.Instant since) {
        try {
            CloudCustomerSyncSnapshot snapshot = client
                .get()
                .uri(uriBuilder -> uriBuilder
                    .path("/api/v1/desktop/sync/customers")
                    .queryParam("since", since.toString())
                    .queryParam("limit", SALES_PAGE_SIZE)
                    .build())
                .header("Authorization", "Bearer " + mapping.accessToken())
                .header("X-Tenant-Id", mapping.cloudBusinessId())
                .accept(MediaType.APPLICATION_JSON)
                .retrieve()
                .body(CloudCustomerSyncSnapshot.class);
            return snapshot == null
                ? new CloudCustomerSyncSnapshot(List.of(), null)
                : snapshot;
        } catch (Exception e) {
            throw new ResponseStatusException(
                HttpStatus.BAD_GATEWAY,
                "Could not download customers (" + e.getMessage() + ")",
                e
            );
        }
    }

    /**
     * Replay cloud-origin stock movements onto the till: online-storefront
     * sales, cloud purchases, stocktakes and manual adjustments. The till is
     * the source of truth for what it sold, so movements it originated (a sale
     * or a supply it already applied locally) are skipped. Idempotent: each
     * applied movement is mirrored into the local {@code stock_movements} table
     * under the cloud's id, so a re-run cannot double-count.
     *
     * <p>On the first run after this feature ships there is no cursor; it is
     * seeded to now rather than replaying history the till already absorbed at
     * connect (which would double-count).
     */
    public int pullInventoryMovements() {
        String localId = desktopBusinessId == null ? "" : desktopBusinessId.trim();
        CloudSyncSession.Session mapping = cloudSyncSession.load().orElse(null);
        if (mapping == null || localId.isEmpty()) {
            throw new ResponseStatusException(
                HttpStatus.CONFLICT,
                "This PC is not connected to an online shop yet"
            );
        }
        RestClient client = restClientBuilder.baseUrl(mapping.origin()).build();

        DesktopStockCursor.Cursor cursor = stockCursor.load().orElse(null);
        if (cursor == null) {
            stockCursor.save(new DesktopStockCursor.Cursor(java.time.Instant.now(), ""));
            return 0;
        }

        int total = 0;
        int pages = 0;
        while (true) {
            if (++pages > MAX_PULL_PAGES) {
                log.warn("[DesktopSync] stock-movements pull hit the {} page cap; the rest follows next flush",
                    MAX_PULL_PAGES);
                break;
            }
            InventoryMovementSyncSnapshot snapshot =
                fetchInventoryMovements(client, mapping, cursor);
            List<InventoryMovementSyncSnapshot.MovementData> movements = snapshot.movements();
            if (movements == null || movements.isEmpty()) {
                break;
            }
            Integer applied = transactionTemplate.execute(status -> {
                int n = 0;
                for (InventoryMovementSyncSnapshot.MovementData m : movements) {
                    if (applyCloudMovement(localId, m)) {
                        n++;
                    }
                }
                return n;
            });
            total += applied == null ? 0 : applied;

            InventoryMovementSyncSnapshot.MovementData last = movements.get(movements.size() - 1);
            cursor = new DesktopStockCursor.Cursor(last.createdAt(), last.id());
            stockCursor.save(cursor);

            if (movements.size() < MOVEMENTS_PAGE_SIZE) {
                break;
            }
        }
        if (total > 0) {
            log.info("[DesktopSync] applied {} cloud stock movement(s) from {}",
                total, mapping.origin());
        }
        return total;
    }

    private InventoryMovementSyncSnapshot fetchInventoryMovements(
            RestClient client,
            CloudSyncSession.Session mapping,
            DesktopStockCursor.Cursor cursor) {
        try {
            InventoryMovementSyncSnapshot snapshot = client
                .get()
                .uri(uriBuilder -> uriBuilder
                    .path("/api/v1/desktop/sync/inventory-movements")
                    .queryParam("since", cursor.createdAt().toString())
                    .queryParam("sinceId", cursor.id() == null ? "" : cursor.id())
                    .queryParam("limit", MOVEMENTS_PAGE_SIZE)
                    .build())
                .header("Authorization", "Bearer " + mapping.accessToken())
                .header("X-Tenant-Id", mapping.cloudBusinessId())
                .retrieve()
                .body(InventoryMovementSyncSnapshot.class);
            return snapshot == null ? new InventoryMovementSyncSnapshot(List.of()) : snapshot;
        } catch (Exception e) {
            throw new ResponseStatusException(
                HttpStatus.BAD_GATEWAY,
                "Could not pull stock movements: " + e.getMessage(),
                e
            );
        }
    }

    /**
     * Apply one cloud movement to the local stock. Returns {@code true} when it
     * changed something. No-ops (returns {@code false}) for movements the till
     * originated, movements already applied (their id is already in the local
     * table), and movements for items not mirrored locally.
     */
    boolean applyCloudMovement(String localId, InventoryMovementSyncSnapshot.MovementData m) {
        if (isTillOrigin(localId, m)) {
            return false;
        }
        if (m.id() != null && stockMovementRepository.existsById(m.id())) {
            return false; // already applied on an earlier run
        }
        Item item = itemRepository
            .findByIdAndBusinessIdAndDeletedAtIsNull(m.itemId(), localId)
            .orElse(null);
        if (item == null) {
            // Item not mirrored (or deleted) on this till — nothing to adjust.
            // Its count is seeded from the cloud if it is created here later.
            return false;
        }
        if (m.quantityDelta() != null) {
            BigDecimal base = item.getCurrentStock() == null
                ? BigDecimal.ZERO
                : item.getCurrentStock();
            item.setCurrentStock(base.add(m.quantityDelta()));
            itemRepository.save(item);
        }

        StockMovement mirror = new StockMovement();
        mirror.setId(m.id());
        mirror.setBusinessId(localId);
        mirror.setBranchId(m.branchId());
        mirror.setItemId(m.itemId());
        mirror.setBatchId(null);
        mirror.setMovementType(m.movementType());
        mirror.setReferenceType(m.referenceType());
        mirror.setReferenceId(m.referenceId());
        mirror.setQuantityDelta(m.quantityDelta() == null ? BigDecimal.ZERO : m.quantityDelta());
        mirror.setNotes("From cloud (desktop sync)");
        // Cloud-origin movements must never travel back up as local actions.
        mirror.setCloudSyncedAt(Instant.now());
        stockMovementRepository.save(mirror);
        return true;
    }

    /**
     * True when the movement was created by this till, so replaying it would
     * double-count: a sale the till already deducted locally, or a supply
     * receipt it already applied locally.
     */
    private boolean isTillOrigin(String localId, InventoryMovementSyncSnapshot.MovementData m) {
        String refId = m.referenceId();
        if (refId == null || refId.isBlank() || m.referenceType() == null) {
            return false;
        }
        if (SalesConstants.STOCK_REFERENCE_TYPE_SALE.equals(m.referenceType())) {
            return isSaleMadeOnThisTill(localId, refId);
        }
        if (PurchasingConstants.STOCK_REF_RAW_LINE.equals(m.referenceType())) {
            return rawPurchaseLineRepository.existsById(refId);
        }
        // A reconcile the till pushed: it originated it, the cloud adopted it.
        if (SalesConstants.STOCK_REFERENCE_TYPE_DESKTOP_RECONCILE.equals(m.referenceType())) {
            return true;
        }
        return false;
    }

    /**
     * True when the sale was rung up on this till, which already deducted its
     * stock locally. A sale merely present here is not enough: the sales pull
     * mirrors web-till and other-till sales first, with no stock change, so
     * their cloud movement is the only deduction they get. Copies of online
     * sales sit in a copy of an online shift (ADR 0072) — the same rule
     * {@link #updateOnlineSaleCopy} uses. A sale not here yet was not made
     * here either: the till only uploads sales it has stored.
     */
    private boolean isSaleMadeOnThisTill(String localId, String saleId) {
        Sale sale = saleRepository.findByIdAndBusinessId(saleId, localId).orElse(null);
        if (sale == null) {
            return false;
        }
        Shift shift = sale.getShiftId() == null
            ? null
            : shiftRepository.findByIdAndBusinessId(sale.getShiftId(), localId).orElse(null);
        // No shift to tell by (the FK makes this unexpected): keep the old,
        // never-double-count answer.
        return shift == null || !DesktopSyncPushService.isOnlineShiftCopy(shift);
    }

    /** True once the till's authoritative stock has been adopted by the cloud. */
    public boolean isStockReconciled() {
        return stockCursor.isReconciled();
    }

    public void markStockReconciled() {
        stockCursor.markReconciled();
    }

    /**
     * One-time reconcile: push the till's authoritative per-item stock to the
     * cloud so a mirror that drifted before desktop stock sync existed is
     * corrected (see {@link StockReconcileSnapshot}). Batched; returns how many
     * items the cloud adjusted.
     */
    public int reconcileStockToCloud() {
        String localId = desktopBusinessId == null ? "" : desktopBusinessId.trim();
        CloudSyncSession.Session mapping = cloudSyncSession.load().orElse(null);
        if (mapping == null || localId.isEmpty()) {
            throw new ResponseStatusException(
                HttpStatus.CONFLICT,
                "This PC is not connected to an online shop yet"
            );
        }
        Branch branch = branchRepository
            .findByBusinessIdAndDeletedAtIsNullOrderByNameAsc(localId)
            .stream().findFirst().orElse(null);
        if (branch == null) {
            return 0;
        }
        List<Item> items = itemRepository.findByBusinessIdAndDeletedAtIsNull(localId);
        if (items.isEmpty()) {
            return 0;
        }
        RestClient client = restClientBuilder.baseUrl(mapping.origin()).build();
        int adjusted = 0;
        for (int i = 0; i < items.size(); i += MOVEMENTS_PAGE_SIZE) {
            List<Item> chunk = items.subList(i, Math.min(i + MOVEMENTS_PAGE_SIZE, items.size()));
            List<StockReconcileSnapshot.ItemStock> rows = chunk.stream()
                .map(it -> new StockReconcileSnapshot.ItemStock(it.getId(), it.getCurrentStock()))
                .toList();
            adjusted += postReconcile(client, mapping, branch.getId(), rows);
        }
        return adjusted;
    }

    private int postReconcile(
            RestClient client,
            CloudSyncSession.Session mapping,
            String branchId,
            List<StockReconcileSnapshot.ItemStock> rows) {
        try {
            Integer adjusted = client
                .post()
                .uri("/api/v1/desktop/sync/stock-reconcile")
                .header("Authorization", "Bearer " + mapping.accessToken())
                .header("X-Tenant-Id", mapping.cloudBusinessId())
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                .body(new StockReconcileSnapshot(branchId, rows))
                .retrieve()
                .body(Integer.class);
            return adjusted == null ? 0 : adjusted;
        } catch (Exception e) {
            throw new ResponseStatusException(
                HttpStatus.BAD_GATEWAY,
                "Could not reconcile stock: " + e.getMessage(),
                e
            );
        }
    }

    static void applyItem(
            Item i,
            MasterDataSnapshot.ItemData d,
            String fallbackItemTypeId,
            java.util.Map<String, String> itemTypeIds,
            boolean brandNew) {
        i.setSku(d.sku());
        i.setBarcode(d.barcode());
        i.setPluCode(d.pluCode());
        i.setName(d.name());
        i.setDescription(d.description());
        i.setCategoryId(d.categoryId());
        i.setUnitType(d.unitType() == null ? "each" : d.unitType());
        i.setStocked(d.stocked());
        if (brandNew) {
            i.setCurrentStock(
                d.currentStock() == null ? BigDecimal.ZERO : d.currentStock());
        }
        i.setPackagingUnitName(d.packagingUnitName());
        i.setPackagingUnitQty(d.packagingUnitQty());
        i.setBundlePrice(d.bundlePrice());
        i.setBuyingPrice(d.buyingPrice());
        i.setMinStockLevel(d.minStockLevel());
        // Variant parent is linked in phase 2 (after all items exist).
        i.setVariantOfItemId(null);
        i.setVariantName(d.variantName());
        i.setActive(d.active());
        String typeId = d.itemTypeId();
        i.setItemTypeId(typeId != null && itemTypeIds.containsKey(typeId)
            ? typeId
            : fallbackItemTypeId);
    }

    private static void applyTaxRate(TaxRate t, MasterDataSnapshot.TaxRateData d) {
        t.setName(d.name());
        t.setRatePercent(d.ratePercent());
        t.setInclusive(d.inclusive());
        t.setActive(d.active());
        // The eTIMS code rides along so till-side sales capture it like the cloud does.
        t.setEtimsTaxCode(d.etimsTaxCode());
    }

    private static String slugify(String name) {
        if (name == null || name.isBlank()) {
            return "category";
        }
        return name.trim()
            .toLowerCase(java.util.Locale.ROOT)
            .replaceAll("[^a-z0-9]+", "-")
            .replaceAll("(^-|-$)", "");
    }

    private static boolean isUnauthorized(Exception e) {
        // Structural status beats message matching. A future cloud wording
        // change must not turn an expired token into a "bad gateway" that
        // skips the refresh and leaves the till parked on the banner.
        if (e instanceof RestClientResponseException r) {
            return r.getStatusCode().value() == 401;
        }
        if (e instanceof ResponseStatusException rse) {
            return rse.getStatusCode().value() == 401;
        }
        String message = e.getMessage();
        return message != null
            && (message.contains("401") || message.contains("Unauthorized"));
    }
}
