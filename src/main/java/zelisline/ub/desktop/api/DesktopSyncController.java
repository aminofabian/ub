package zelisline.ub.desktop.api;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import zelisline.ub.catalog.domain.Category;
import zelisline.ub.catalog.domain.Item;
import zelisline.ub.catalog.domain.ItemImage;
import zelisline.ub.catalog.domain.ItemType;
import zelisline.ub.catalog.repository.CategoryRepository;
import zelisline.ub.catalog.repository.ItemImageRepository;
import zelisline.ub.catalog.repository.ItemRepository;
import zelisline.ub.catalog.repository.ItemTypeRepository;
import zelisline.ub.credits.domain.CreditAccount;
import zelisline.ub.credits.domain.Customer;
import zelisline.ub.credits.domain.CustomerPhone;
import zelisline.ub.credits.repository.CreditAccountRepository;
import zelisline.ub.credits.repository.CustomerPhoneRepository;
import zelisline.ub.credits.repository.CustomerRepository;
import zelisline.ub.desktop.api.dto.AuditEventPushAck;
import zelisline.ub.desktop.api.dto.AuditEventPushRequest;
import zelisline.ub.desktop.api.dto.CloudCustomerSyncSnapshot;
import zelisline.ub.desktop.api.dto.CloudSalesSnapshot;
import zelisline.ub.desktop.api.dto.GroceryInvoiceSyncAck;
import zelisline.ub.desktop.api.dto.GroceryInvoiceSyncSnapshot;
import zelisline.ub.desktop.api.dto.InventoryMovementPushAck;
import zelisline.ub.desktop.api.dto.InventoryMovementPushRequest;
import zelisline.ub.desktop.api.dto.InventoryMovementSyncSnapshot;
import zelisline.ub.desktop.api.dto.MasterDataSnapshot;
import zelisline.ub.desktop.api.dto.MessageReplyPushAck;
import zelisline.ub.desktop.api.dto.MessageReplyPushRequest;
import zelisline.ub.desktop.api.dto.MessageSyncSnapshot;
import zelisline.ub.desktop.api.dto.OrderPadSyncAck;
import zelisline.ub.desktop.api.dto.OrderPadSyncSnapshot;
import zelisline.ub.desktop.api.dto.ShiftSyncAck;
import zelisline.ub.desktop.api.dto.ShiftSyncRequest;
import zelisline.ub.desktop.api.dto.StockReconcileSnapshot;
import zelisline.ub.desktop.api.dto.SupplySyncAck;
import zelisline.ub.desktop.api.dto.SupplySyncSnapshot;
import zelisline.ub.desktop.api.dto.WebOrderSyncAck;
import zelisline.ub.desktop.api.dto.WebOrderSyncSnapshot;
import zelisline.ub.desktop.application.DesktopSyncIngestService;
import zelisline.ub.identity.domain.User;
import zelisline.ub.identity.repository.RoleRepository;
import zelisline.ub.identity.repository.UserItemTypeRepository;
import zelisline.ub.identity.repository.UserRepository;
import zelisline.ub.messages.api.dto.ContactMessageReplyRequest;
import zelisline.ub.messages.api.dto.ContactMessageReplyResponse;
import zelisline.ub.messages.application.ContactMessageService;
import zelisline.ub.messages.domain.ContactMessage;
import zelisline.ub.messages.domain.ContactMessageReply;
import zelisline.ub.messages.repository.ContactMessageReplyRepository;
import zelisline.ub.messages.repository.ContactMessageRepository;
import zelisline.ub.pricing.domain.TaxRate;
import zelisline.ub.pricing.repository.TaxRateRepository;
import zelisline.ub.purchasing.domain.RawPurchaseLine;
import zelisline.ub.purchasing.domain.RawPurchaseSession;
import zelisline.ub.purchasing.domain.StockMovement;
import zelisline.ub.purchasing.domain.SupplierInvoice;
import zelisline.ub.purchasing.domain.SupplierInvoiceLine;
import zelisline.ub.purchasing.repository.RawPurchaseLineRepository;
import zelisline.ub.purchasing.repository.RawPurchaseSessionRepository;
import zelisline.ub.purchasing.repository.StockMovementRepository;
import zelisline.ub.inventory.domain.OrderPadItem;
import zelisline.ub.inventory.repository.OrderPadItemRepository;
import zelisline.ub.grocery.domain.GroceryInvoice;
import zelisline.ub.grocery.domain.GroceryInvoiceLine;
import zelisline.ub.grocery.repository.GroceryInvoiceLineRepository;
import zelisline.ub.grocery.repository.GroceryInvoiceRepository;
import zelisline.ub.purchasing.repository.SupplierInvoiceLineRepository;
import zelisline.ub.purchasing.repository.SupplierInvoiceRepository;
import zelisline.ub.sales.domain.Sale;
import zelisline.ub.sales.domain.SaleItem;
import zelisline.ub.sales.domain.SalePayment;
import zelisline.ub.sales.domain.Shift;
import zelisline.ub.sales.repository.SaleItemRepository;
import zelisline.ub.sales.repository.SalePaymentRepository;
import zelisline.ub.sales.repository.SaleRepository;
import zelisline.ub.sales.repository.ShiftRepository;
import zelisline.ub.storefront.domain.WebOrder;
import zelisline.ub.wholesale.domain.SalesOrder;
import zelisline.ub.wholesale.domain.SalesOrderLine;
import zelisline.ub.wholesale.repository.SalesOrderRepository;
import zelisline.ub.wholesale.repository.SalesOrderLineRepository;
import zelisline.ub.desktop.api.dto.SalesOrderSyncSnapshot;
import zelisline.ub.desktop.api.dto.TradeActionSyncSnapshot;
import zelisline.ub.desktop.application.DesktopTradeActionIngestService;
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
import zelisline.ub.storefront.domain.WebOrderLine;
import zelisline.ub.storefront.repository.WebOrderLineRepository;
import zelisline.ub.storefront.repository.WebOrderRepository;
import zelisline.ub.suppliers.domain.Supplier;
import zelisline.ub.suppliers.domain.SupplierContact;
import zelisline.ub.suppliers.repository.SupplierContactRepository;
import zelisline.ub.suppliers.repository.SupplierRepository;
import zelisline.ub.platform.security.CurrentTenantUser;
import zelisline.ub.tenancy.api.TenantRequestIds;
import zelisline.ub.tenancy.domain.Branch;
import zelisline.ub.tenancy.domain.Business;
import zelisline.ub.tenancy.repository.BranchRepository;
import zelisline.ub.tenancy.repository.BusinessRepository;

/**
 * Master-data export consumed by the desktop "connect" flow
 * (see {@code DesktopConnectService}).
 *
 * <p>Authenticated like any other API call: the caller must hold a valid JWT
 * for the business, and the tenant is resolved from the standard
 * {@code X-Tenant-Id} / host resolution — so a desktop client that signs in
 * with the shop owner's credentials can pull the snapshot with the same
 * headers the web app uses.
 */
@RestController
@RequestMapping("/api/v1/desktop/sync")
@RequiredArgsConstructor
public class DesktopSyncController {

    /** Storefront customer roles that must not be mirrored onto the till. */
    private static final java.util.Set<String> NON_TILL_ROLE_KEYS = java.util.Set.of("buyer");

    private final org.springframework.security.access.PermissionEvaluator permissionEvaluator;
    private final BusinessRepository businessRepository;
    private final zelisline.ub.tenancy.repository.DomainMappingRepository domainMappingRepository;
    private final BranchRepository branchRepository;
    private final CategoryRepository categoryRepository;
    private final ItemRepository itemRepository;
    private final zelisline.ub.purchasing.repository.SupplierPaymentAllocationRepository supplierPaymentAllocationRepository;
    private final ItemImageRepository itemImageRepository;
    private final ItemTypeRepository itemTypeRepository;
    private final TaxRateRepository taxRateRepository;
    private final UserRepository userRepository;
    private final RoleRepository roleRepository;
    private final UserItemTypeRepository userItemTypeRepository;
    private final DesktopSyncIngestService ingestService;
    private final SaleRepository saleRepository;
    private final SaleItemRepository saleItemRepository;
    private final SalePaymentRepository salePaymentRepository;
    private final ShiftRepository shiftRepository;
    private final zelisline.ub.sales.repository.CashDrawoutRepository cashDrawoutRepository;
    private final CustomerRepository customerRepository;
    private final CustomerPhoneRepository customerPhoneRepository;
    private final CreditAccountRepository creditAccountRepository;
    private final ContactMessageService contactMessageService;
    private final ContactMessageReplyRepository contactMessageReplyRepository;
    private final ContactMessageRepository contactMessageRepository;
    private final SupplierRepository supplierRepository;
    private final SupplierContactRepository supplierContactRepository;
    private final RawPurchaseSessionRepository rawPurchaseSessionRepository;
    private final RawPurchaseLineRepository rawPurchaseLineRepository;
    private final SupplierInvoiceRepository supplierInvoiceRepository;
    private final SupplierInvoiceLineRepository supplierInvoiceLineRepository;
    private final WebOrderRepository webOrderRepository;
    private final WebOrderLineRepository webOrderLineRepository;
    private final SalesOrderRepository salesOrderRepository;
    private final SalesOrderLineRepository salesOrderLineRepository;
    private final DesktopTradeActionIngestService tradeActionIngestService;
    private final TradeAccountRepository tradeAccountRepository;
    private final SalesInvoiceRepository salesInvoiceRepository;
    private final SalesReceiptRepository salesReceiptRepository;
    private final SalesCreditNoteRepository salesCreditNoteRepository;
    private final StockMovementRepository stockMovementRepository;
    private final OrderPadItemRepository orderPadItemRepository;
    private final GroceryInvoiceRepository groceryInvoiceRepository;
    private final GroceryInvoiceLineRepository groceryInvoiceLineRepository;
    private final zelisline.ub.pharmacy.application.DesktopTillPolicy desktopTillPolicy;

    private static final Logger log = LoggerFactory.getLogger(DesktopSyncController.class);

    /**
     * Full catalog + staff + settings snapshot for a till's first pull and
     * periodic refresh.
     *
     * <p>Any signed-in staff member of the shop may pull the snapshot, so a
     * cashier can connect a till. Staff {@code passwordHash}/{@code pinHash}
     * (needed for offline sign-in) are included only for callers who can list
     * users (owner/admin/manager); everyone else receives the staff list with
     * the hashes blanked, so a cashier token cannot download credential hashes
     * for offline cracking. Staff without a local hash sign in on the till the
     * first time while online (see {@code DesktopCloudCredentialVerifier}).
     */
    @GetMapping("/master-data")
    public MasterDataSnapshot masterData(HttpServletRequest request) {
        CurrentTenantUser.require(request);
        final boolean includeCredentialHashes = permissionEvaluator.hasPermission(
            org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication(),
            null,
            "users.list");
        String businessId = TenantRequestIds.resolveBusinessId(request);
        Business business = businessRepository
            .findByIdAndDeletedAtIsNull(businessId)
            .orElseThrow(() ->
                new ResponseStatusException(
                    HttpStatus.NOT_FOUND,
                    "Business not found"
                )
            );
        // A shop with marked medicines cannot put its catalogue on a desktop till (ADR 0033 B5):
        // the till would sell them with no dispensing check. Uploads from a till stay open.
        desktopTillPolicy.assertDesktopTillAllowed(businessId);

        List<Item> items = itemRepository.findByBusinessIdAndDeletedAtIsNull(businessId);
        List<String> itemIds = items.stream().map(Item::getId).toList();
        List<ItemImage> images = itemIds.isEmpty()
            ? List.of()
            : itemImageRepository.findByItemIdIn(
                itemIds,
                Sort.by("itemId").and(Sort.by("sortOrder")).and(Sort.by("id"))
            );

        return new MasterDataSnapshot(
            new MasterDataSnapshot.BusinessData(
                business.getId(),
                business.getName(),
                business.getSlug(),
                business.getCurrency(),
                business.getCountryCode(),
                business.getTimezone(),
                business.getSettings(),
                business.getSubscriptionTier(),
                business.getSubscriptionBillingStatus() == null
                    ? null
                    : business.getSubscriptionBillingStatus().name(),
                business.getCurrentPeriodEnd(),
                domainMappingRepository
                    .findByBusinessIdAndDeletedAtIsNull(businessId)
                    .stream()
                    .filter(d -> d.isPrimary() && d.isActive())
                    .map(zelisline.ub.tenancy.domain.DomainMapping::getDomain)
                    .findFirst()
                    .orElse(null)
            ),
            branchRepository
                .findByBusinessIdAndDeletedAtIsNullOrderByNameAsc(businessId)
                .stream()
                .map(DesktopSyncController::toBranch)
                .toList(),
            categoryRepository
                .findByBusinessIdOrderByPositionAsc(businessId)
                .stream()
                .map(DesktopSyncController::toCategory)
                .toList(),
            items.stream().map(DesktopSyncController::toItem).toList(),
            taxRateRepository
                .findByBusinessIdAndActiveIsTrueOrderByNameAsc(businessId)
                .stream()
                .map(DesktopSyncController::toTaxRate)
                .toList(),
            itemTypeRepository
                .findByBusinessIdOrderBySortOrderAsc(businessId)
                .stream()
                .map(DesktopSyncController::toItemType)
                .toList(),
            userRepository
                .findByBusinessIdAndDeletedAtIsNull(businessId)
                .stream()
                .map(u -> toStaff(u, includeCredentialHashes))
                .filter(s -> s.roleKey() == null || !NON_TILL_ROLE_KEYS.contains(s.roleKey()))
                .toList(),
            images.stream().map(DesktopSyncController::toImage).toList(),
            supplierRepository
                .findAllByBusinessIdNotDeleted(businessId)
                .stream()
                .map(this::toSupplier)
                .toList(),
            // Tombstones bounded to the last 90 days so the list stays small
            // while still catching a till that syncs monthly.
            supplierRepository.findDeletedIdsSince(
                businessId, Instant.now().minus(java.time.Duration.ofDays(90)))
        );
    }

    private static MasterDataSnapshot.BranchData toBranch(Branch b) {
        return new MasterDataSnapshot.BranchData(
            b.getId(),
            b.getName(),
            b.getAddress(),
            b.getReceiptSettings(),
            b.isActive()
        );
    }

    /**
     * Stock movements the cloud has recorded for this shop since the till's
     * cursor — online-storefront sales, cloud purchases, stocktakes and manual
     * adjustments. The till replays these onto its own count; because it is the
     * source of truth for what it sold, it skips the movements it originated
     * (see {@code DesktopSyncPullService.applyCloudMovement}).
     */
    @GetMapping("/inventory-movements")
    public InventoryMovementSyncSnapshot inventoryMovements(
            HttpServletRequest request,
            @RequestParam("since") String since,
            @RequestParam(value = "sinceId", required = false, defaultValue = "") String sinceId,
            @RequestParam(value = "limit", required = false, defaultValue = "500") int limit) {
        String businessId = TenantRequestIds.resolveBusinessId(request);
        Instant sinceInstant;
        try {
            sinceInstant = Instant.parse(since);
        } catch (RuntimeException e) {
            throw new ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "since must be an ISO-8601 instant"
            );
        }
        int size = Math.max(1, Math.min(limit, 1000));
        List<StockMovement> rows = stockMovementRepository.findForDesktopSync(
            businessId,
            sinceInstant,
            sinceId == null ? "" : sinceId,
            PageRequest.of(0, size)
        );
        return new InventoryMovementSyncSnapshot(
            rows.stream().map(DesktopSyncController::toMovementData).toList()
        );
    }

    private static InventoryMovementSyncSnapshot.MovementData toMovementData(StockMovement m) {
        return new InventoryMovementSyncSnapshot.MovementData(
            m.getId(),
            m.getItemId(),
            m.getBranchId(),
            m.getQuantityDelta(),
            m.getMovementType(),
            m.getReferenceType(),
            m.getReferenceId(),
            m.getCreatedAt()
        );
    }

    /**
     * One-time reconcile: adopt the till's authoritative stock on the cloud so
     * a mirror that drifted before desktop stock sync existed is corrected.
     */
    @PostMapping("/stock-reconcile")
    public int stockReconcile(
            HttpServletRequest request,
            @Valid @RequestBody StockReconcileSnapshot body) {
        String businessId = TenantRequestIds.resolveBusinessId(request);
        return ingestService.reconcileStock(businessId, body);
    }

    /**
     * Till → cloud: standalone stock actions the till recorded after the stock
     * baseline (stock-level edits, stock-take results, spoilage/wastage).
     * Idempotent on the till's movement id; returns accepted and rejected ids
     * so the till can stamp only what the online shop actually adopted.
     */
    @PostMapping("/inventory-movements")
    public InventoryMovementPushAck ingestInventoryMovements(
            @Valid @RequestBody InventoryMovementPushRequest body,
            HttpServletRequest request) {
        String businessId = TenantRequestIds.resolveBusinessId(request);
        return ingestService.ingestInventoryMovements(businessId, body);
    }

    /**
     * Order-pad lines changed on the online shop since the till's cursor,
     * including tombstones so a removed line is removed on the till too.
     */
    @GetMapping("/order-pad")
    public OrderPadSyncSnapshot orderPad(
            @RequestParam(defaultValue = "1970-01-01T00:00:00Z") String since,
            @RequestParam(value = "sinceId", required = false, defaultValue = "") String sinceId,
            @RequestParam(value = "limit", required = false, defaultValue = "500") int limit,
            HttpServletRequest request) {
        String businessId = TenantRequestIds.resolveBusinessId(request);
        Instant cursor;
        try {
            cursor = Instant.parse(since);
        } catch (RuntimeException e) {
            throw new ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "since must be an ISO-8601 instant"
            );
        }
        int size = Math.max(1, Math.min(limit, 1000));
        List<OrderPadItem> rows = orderPadItemRepository.findForDesktopSync(
            businessId,
            cursor,
            sinceId == null ? "" : sinceId,
            PageRequest.of(0, size)
        );
        return new OrderPadSyncSnapshot(rows.stream().map(DesktopSyncController::toOrderPadData).toList());
    }

    /**
     * Till → cloud order-pad lines (creates, edits and tombstones). Idempotent
     * by the till's line id; returns accepted and rejected ids.
     */
    @PostMapping("/order-pad")
    public OrderPadSyncAck ingestOrderPad(
            @Valid @RequestBody OrderPadSyncSnapshot body,
            HttpServletRequest request) {
        String businessId = TenantRequestIds.resolveBusinessId(request);
        return ingestService.ingestOrderPad(businessId, body);
    }

    private static OrderPadSyncSnapshot.OrderPadData toOrderPadData(OrderPadItem o) {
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

    /**
     * Forwarded (non-remote) grocery invoices changed on the online shop since
     * the till's cursor. The same bill can then be paid on the desktop.
     */
    @GetMapping("/grocery-invoices")
    public GroceryInvoiceSyncSnapshot groceryInvoices(
            @RequestParam(defaultValue = "1970-01-01T00:00:00Z") String since,
            @RequestParam(value = "sinceId", required = false, defaultValue = "") String sinceId,
            @RequestParam(value = "limit", required = false, defaultValue = "200") int limit,
            HttpServletRequest request) {
        String businessId = TenantRequestIds.resolveBusinessId(request);
        Instant cursor;
        try {
            cursor = Instant.parse(since);
        } catch (RuntimeException e) {
            throw new ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "since must be an ISO-8601 instant"
            );
        }
        int size = Math.max(1, Math.min(limit, 200));
        List<GroceryInvoice> rows = groceryInvoiceRepository.findForDesktopSync(
            businessId,
            cursor,
            sinceId == null ? "" : sinceId,
            PageRequest.of(0, size)
        );
        List<GroceryInvoiceSyncSnapshot.InvoiceData> data = rows.stream()
            .map(inv -> toGroceryInvoiceData(
                inv,
                groceryInvoiceLineRepository.findByInvoiceIdOrderByLineIndex(inv.getId())))
            .toList();
        return new GroceryInvoiceSyncSnapshot(data);
    }

    /** Till → cloud forwarded invoices (pending, locks, paid, cancelled, expired). */
    @PostMapping("/grocery-invoices")
    public GroceryInvoiceSyncAck ingestGroceryInvoices(
            @Valid @RequestBody GroceryInvoiceSyncSnapshot body,
            HttpServletRequest request) {
        String businessId = TenantRequestIds.resolveBusinessId(request);
        return ingestService.ingestGroceryInvoices(businessId, body);
    }

    private static GroceryInvoiceSyncSnapshot.InvoiceData toGroceryInvoiceData(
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
            lines.stream()
                .map(l -> new GroceryInvoiceSyncSnapshot.LineData(
                    l.getId(),
                    l.getItemId(),
                    l.getItemName(),
                    l.getLineIndex(),
                    l.getQuantity(),
                    l.getUnitName(),
                    l.getUnitPrice(),
                    l.getLineTotal()))
                .toList()
        );
    }

    private static MasterDataSnapshot.CategoryData toCategory(Category c) {
        return new MasterDataSnapshot.CategoryData(
            c.getId(),
            c.getName(),
            c.getSlug(),
            c.getDescription(),
            c.getParentId(),
            c.getPosition(),
            c.getDefaultTaxRateId(),
            c.getDefaultMarkupPct(),
            c.isActive()
        );
    }

    private static MasterDataSnapshot.ItemData toItem(Item i) {
        return new MasterDataSnapshot.ItemData(
            i.getId(),
            i.getSku(),
            i.getBarcode(),
            i.getPluCode(),
            i.getName(),
            i.getDescription(),
            i.getCategoryId(),
            i.getUnitType(),
            i.isStocked(),
            i.getCurrentStock(),
            i.getPackagingUnitName(),
            i.getPackagingUnitQty(),
            i.getBundlePrice(),
            i.getBuyingPrice(),
            i.getMinStockLevel(),
            i.getVariantOfItemId(),
            i.getVariantName(),
            i.isActive(),
            i.getItemTypeId()
        );
    }

    private static MasterDataSnapshot.ItemTypeData toItemType(ItemType t) {
        return new MasterDataSnapshot.ItemTypeData(
            t.getId(),
            t.getTypeKey(),
            t.getLabel(),
            t.getIcon(),
            t.getColor(),
            t.getSortOrder(),
            t.isActive(),
            t.isDefault(),
            t.getDefaultMarkupPct()
        );
    }

    private static MasterDataSnapshot.TaxRateData toTaxRate(TaxRate t) {
        return new MasterDataSnapshot.TaxRateData(
            t.getId(),
            t.getName(),
            t.getRatePercent(),
            t.isInclusive(),
            t.isActive(),
            t.getEtimsTaxCode()
        );
    }

    private MasterDataSnapshot.StaffData toStaff(User u, boolean includeCredentialHashes) {
        String roleKey = u.getRoleId() == null
            ? null
            : roleRepository.findByIdAndDeletedAtIsNull(u.getRoleId())
                .map(zelisline.ub.identity.domain.Role::getRoleKey)
                .orElse(null);
        return new MasterDataSnapshot.StaffData(
            u.getId(),
            u.getBranchId(),
            u.getName(),
            u.getEmail(),
            u.getPhone(),
            u.getStatus(),
            roleKey,
            includeCredentialHashes ? u.getPasswordHash() : null,
            includeCredentialHashes ? u.getPinHash() : null,
            userItemTypeRepository.findItemTypeIdsByUserId(u.getId())
        );
    }

    private static MasterDataSnapshot.ImageData toImage(ItemImage img) {
        return new MasterDataSnapshot.ImageData(
            img.getId(),
            img.getItemId(),
            img.getContentType(),
            img.getSortOrder(),
            img.getFormat(),
            img.getSecureUrl(),
            img.getAltText(),
            img.getWidth(),
            img.getHeight(),
            img.getBytes()
        );
    }

    private MasterDataSnapshot.SupplierData toSupplier(Supplier s) {
        return new MasterDataSnapshot.SupplierData(
            s.getId(),
            s.getName(),
            s.getCode(),
            s.getSupplierType(),
            s.getVatPin(),
            s.isTaxExempt(),
            s.getCreditTermsDays(),
            s.getCreditLimit(),
            s.getStatus(),
            s.getNotes(),
            s.getPaymentMethodPreferred(),
            s.getPaymentDetails(),
            s.getPayoutType(),
            s.getPayoutPhone(),
            s.getPayoutTillNumber(),
            s.getPayoutPaybillNumber(),
            s.getPayoutPaybillAccount(),
            s.getPrepaymentBalance(),
            "active".equalsIgnoreCase(s.getStatus()),
            s.getDefaultMarkupPct(),
            supplierContactRepository
                .findBySupplierIdOrderByPrimaryContactDescNameAsc(s.getId())
                .stream()
                .map(DesktopSyncController::toSupplierContact)
                .toList()
        );
    }

    private static MasterDataSnapshot.SupplierContactData toSupplierContact(SupplierContact c) {
        return new MasterDataSnapshot.SupplierContactData(
            c.getId(),
            c.getName(),
            c.getRoleLabel(),
            c.getPhone(),
            c.getEmail(),
            c.isPrimaryContact()
        );
    }

    /**
     * Ingest till-forwarded audit events into this shop's cloud audit log (the
     * "up" direction of sync). Idempotent by event id; {@code businessId} comes
     * from the authenticated session, never the payload — see
     * {@link DesktopSyncIngestService#ingestAuditEvents}.
     */
    @PostMapping("/audit-events")
    @PreAuthorize("hasPermission(null, 'audit.read')")
    public AuditEventPushAck ingestAuditEvents(
            @Valid @RequestBody AuditEventPushRequest request,
            HttpServletRequest http) {
        String businessId = TenantRequestIds.resolveBusinessId(http);
        return ingestService.ingestAuditEvents(businessId, request);
    }

    /**
     * Ingest till-uploaded shifts (the "up" direction of sync). Idempotent —
     * see {@link DesktopSyncIngestService}.
     */
    @PostMapping("/shifts")
    public ShiftSyncAck ingestShifts(
            @Valid @RequestBody ShiftSyncRequest request,
            HttpServletRequest http) {
        String businessId = TenantRequestIds.resolveBusinessId(http);
        if ((request.shifts() == null || request.shifts().isEmpty())
                && (request.customers() == null || request.customers().isEmpty())
                && (request.suppliers() == null || request.suppliers().isEmpty())) {
            throw new ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "Batch is empty — provide at least one shift, customer, or supplier"
            );
        }
        return ingestService.ingest(businessId, request);
    }

    /**
     * Cloud → till shift pull: shifts changed at/after {@code since} (web POS
     * and other tills), with their drawouts, so a till can show them with real
     * figures. Sales travel separately. Each till skips its own shifts.
     */
    @GetMapping("/shifts")
    public zelisline.ub.desktop.api.dto.CloudShiftsSnapshot cloudShifts(
            @RequestParam(defaultValue = "1970-01-01T00:00:00Z") String since,
            HttpServletRequest request) {
        String businessId = TenantRequestIds.resolveBusinessId(request);
        Instant cursor = parseCursor(since);
        List<zelisline.ub.sales.domain.Shift> shifts = shiftRepository
            .findForDesktopSyncPull(businessId, cursor, PageRequest.of(0, 500));
        java.util.Map<String, List<zelisline.ub.sales.domain.CashDrawout>> drawoutsByShift = shifts.isEmpty()
            ? java.util.Map.of()
            : cashDrawoutRepository
                .findByShiftIdIn(shifts.stream().map(zelisline.ub.sales.domain.Shift::getId).toList())
                .stream()
                .collect(java.util.stream.Collectors.groupingBy(zelisline.ub.sales.domain.CashDrawout::getShiftId));
        List<ShiftSyncRequest.ShiftData> rows = shifts
            .stream()
            .map(s -> new ShiftSyncRequest.ShiftData(
                s.getId(),
                s.getBranchId(),
                s.getTillDeviceKey(),
                s.getStatus(),
                s.getOpenedBy(),
                s.getOpeningCash(),
                s.getExpectedClosingCash(),
                s.getCountedClosingCash(),
                s.getClosingVariance(),
                s.getOpeningNotes(),
                s.getClosingNotes(),
                s.getVarianceReason(),
                s.isBlindClosing(),
                s.isAutoManaged(),
                s.getOpenedAt(),
                s.getClosedAt(),
                s.getCashTakenOut(),
                null,
                zelisline.ub.desktop.application.DrawoutMirrorWriter.toDataList(
                    drawoutsByShift.getOrDefault(s.getId(), List.of())),
                s.getUpdatedAt()))
            .toList();
        return new zelisline.ub.desktop.api.dto.CloudShiftsSnapshot(rows);
    }

    /**
     * Cloud → till sales pull (the "down" direction of sync): every sale made
     * at/after {@code since} (web POS, other tills), with items + payments, so
     * the till can mirror remote sales into its local database. Idempotent on
     * the till side (it skips ids it already has).
     */
    @GetMapping("/sales")
    public CloudSalesSnapshot cloudSales(
            @RequestParam(defaultValue = "1970-01-01T00:00:00Z") String since,
            HttpServletRequest request) {
        String businessId = TenantRequestIds.resolveBusinessId(request);
        Instant cursor = parseCursor(since);
        List<Sale> sales = saleRepository
            .findByBusinessIdAndSoldAtGreaterThanEqualOrderBySoldAtAsc(
                businessId, cursor, PageRequest.of(0, 500));
        return toSalesSnapshot(businessId, sales);
    }

    /**
     * Cloud → till: sales whose row changed at/after {@code since} (payment
     * corrections, voids, refunds made online), oldest change first, so a till
     * can update its copies. Same shape as {@code GET /sales}.
     */
    @GetMapping("/sales/changed")
    public CloudSalesSnapshot changedCloudSales(
            @RequestParam String since,
            HttpServletRequest request) {
        String businessId = TenantRequestIds.resolveBusinessId(request);
        Instant cursor = parseCursor(since);
        List<Sale> sales = saleRepository.findChangedForDesktopPull(
            businessId, cursor, PageRequest.of(0, 500));
        return toSalesSnapshot(businessId, sales);
    }

    private CloudSalesSnapshot toSalesSnapshot(String businessId, List<Sale> sales) {
        // Batch-load shifts so each sale carries its shift's openedAt (the till
        // needs it to create the placeholder shift the FK requires).
        List<String> shiftIds = sales.stream().map(Sale::getShiftId).distinct().toList();
        Map<String, Shift> shifts = shiftIds.isEmpty()
            ? Map.of()
            : shiftRepository.findAllById(shiftIds).stream()
                .collect(Collectors.toMap(Shift::getId, s -> s));

        List<CloudSalesSnapshot.CloudSaleData> data = sales.stream()
            .map(s -> toCloudSale(s, shifts.get(s.getShiftId())))
            .toList();
        // Only the customers this page's sales reference, so the payload no
        // longer carries the whole directory every pull. Directory freshness
        // now comes from the dedicated customer delta (GET /customers).
        java.util.Set<String> customerIds = sales.stream()
            .map(Sale::getCustomerId)
            .filter(java.util.Objects::nonNull)
            .collect(Collectors.toSet());
        List<CloudSalesSnapshot.CloudCustomerData> customers =
            loadCloudCustomers(businessId, customerIds);
        return new CloudSalesSnapshot(data, customers);
    }

    /**
     * Cloud → till customer-directory delta: customers (with phones + live
     * credit) changed at/after {@code since}, so a customer or credit edit with
     * no accompanying sale still reaches the till.
     */
    @GetMapping("/customers")
    public CloudCustomerSyncSnapshot cloudCustomers(
            @RequestParam("since") String since,
            @RequestParam(value = "limit", required = false, defaultValue = "500") int limit,
            HttpServletRequest request) {
        String businessId = TenantRequestIds.resolveBusinessId(request);
        Instant cursor = parseCursor(since);
        int size = Math.max(1, Math.min(limit, 1000));
        List<Customer> customers = customerRepository.findChangedSince(
            businessId, cursor, PageRequest.of(0, size));
        List<String> ids = customers.stream().map(Customer::getId).toList();
        Map<String, List<CustomerPhone>> phones = ids.isEmpty()
            ? Map.of()
            : customerPhoneRepository.findByCustomerIdIn(ids).stream()
                .collect(Collectors.groupingBy(CustomerPhone::getCustomerId));
        Map<String, CreditAccount> credit = ids.isEmpty()
            ? Map.of()
            : creditAccountRepository.findByCustomerIdIn(ids).stream()
                .collect(Collectors.toMap(CreditAccount::getCustomerId, a -> a));
        List<CloudSalesSnapshot.CloudCustomerData> data = customers.stream()
            .map(c -> toCloudCustomer(c, phones.getOrDefault(c.getId(), List.of()), credit.get(c.getId())))
            .toList();
        return new CloudCustomerSyncSnapshot(data, customerActivityCursor(customers, phones, credit));
    }

    /** Newest activity across a customer page's row, phones and credit. */
    private static Instant customerActivityCursor(
            List<Customer> customers,
            Map<String, List<CustomerPhone>> phones,
            Map<String, CreditAccount> credit) {
        Instant max = null;
        for (Customer c : customers) {
            max = later(max, c.getUpdatedAt());
            for (CustomerPhone p : phones.getOrDefault(c.getId(), List.of())) {
                max = later(max, p.getCreatedAt());
            }
            CreditAccount a = credit.get(c.getId());
            if (a != null) {
                max = later(max, a.getUpdatedAt());
            }
        }
        return max;
    }

    private static Instant later(Instant current, Instant candidate) {
        if (candidate == null) {
            return current;
        }
        return current == null || candidate.isAfter(current) ? candidate : current;
    }

    /**
     * Cloud → till message pull: the shop's TENANT-scope Talk to Us messages
     * active strictly after {@code since} — created after it, or holding a reply
     * created after it (activity cursor). Ordered by activity ascending, each
     * carrying its full reply thread, so the till pages through and advances its
     * cursor to the newest activity timestamp seen with no gaps.
     */
    @GetMapping("/messages")
    public MessageSyncSnapshot syncMessages(
            @RequestParam(defaultValue = "1970-01-01T00:00:00Z") String since,
            @RequestParam(defaultValue = "100") int limit,
            HttpServletRequest request) {
        String businessId = TenantRequestIds.resolveBusinessId(request);
        Instant cursor = parseCursor(since);
        int capped = Math.max(1, Math.min(limit, 200));
        List<String> ids = contactMessageRepository.findActiveSinceIds(businessId, cursor, capped);
        if (ids.isEmpty()) {
            return new MessageSyncSnapshot(List.of());
        }
        Map<String, List<ContactMessageReply>> repliesByMessage = contactMessageReplyRepository
            .findByContactMessageIdInOrderByCreatedAtAsc(ids)
            .stream()
            .collect(Collectors.groupingBy(ContactMessageReply::getContactMessageId));
        List<MessageSyncSnapshot.MessageSyncData> data = contactMessageRepository
            .findAllById(ids)
            .stream()
            .sorted(Comparator.comparing(ContactMessage::getCreatedAt))
            .map(m -> toMessageData(m, repliesByMessage.getOrDefault(m.getId(), List.of())))
            .toList();
        return new MessageSyncSnapshot(data);
    }

    private static MessageSyncSnapshot.MessageSyncData toMessageData(
            ContactMessage m, List<ContactMessageReply> replies) {
        return new MessageSyncSnapshot.MessageSyncData(
            m.getId(),
            m.getName(),
            m.getEmail(),
            m.getPhone(),
            m.getBody(),
            m.getStatus().name(),
            m.getReadAt(),
            m.getSourcePath(),
            m.getCreatedAt(),
            replies.stream().map(DesktopSyncController::toReplyData).toList());
    }

    private static MessageSyncSnapshot.ReplySyncData toReplyData(ContactMessageReply r) {
        return new MessageSyncSnapshot.ReplySyncData(
            r.getId(),
            r.getChannel().name(),
            r.getBody(),
            r.getOutcome(),
            r.getDetail(),
            r.getSentByUserId(),
            r.getCreatedAt());
    }

    /** Live customer directory for the till: name/phones + current credit state. */
    /** Customers referenced by a sales page (so each sale's FK resolves till-side). */
    private List<CloudSalesSnapshot.CloudCustomerData> loadCloudCustomers(
            String businessId, java.util.Collection<String> customerIds) {
        if (customerIds == null || customerIds.isEmpty()) {
            return List.of();
        }
        List<Customer> customers = customerRepository
            .findByIdInAndBusinessIdAndDeletedAtIsNull(customerIds, businessId);
        List<String> ids = customers.stream().map(Customer::getId).toList();
        Map<String, List<CustomerPhone>> phones = customerPhoneRepository.findByCustomerIdIn(ids).stream()
            .collect(Collectors.groupingBy(CustomerPhone::getCustomerId));
        Map<String, CreditAccount> credit = creditAccountRepository.findByCustomerIdIn(ids).stream()
            .collect(Collectors.toMap(CreditAccount::getCustomerId, a -> a));
        return customers.stream()
            .map(c -> toCloudCustomer(c, phones.getOrDefault(c.getId(), List.of()), credit.get(c.getId())))
            .toList();
    }

    private static CloudSalesSnapshot.CloudCustomerData toCloudCustomer(
            Customer customer,
            List<CustomerPhone> phones,
            CreditAccount creditAccount) {
        List<CloudSalesSnapshot.CloudCustomerPhoneData> phoneData = phones.stream()
            .map(p -> new CloudSalesSnapshot.CloudCustomerPhoneData(
                p.getId(), p.getPhone(), p.isPrimary()))
            .toList();
        CloudSalesSnapshot.CloudCreditAccountData creditData = creditAccount == null
            ? null
            : new CloudSalesSnapshot.CloudCreditAccountData(
                creditAccount.getBalanceOwed(),
                creditAccount.getWalletBalance(),
                creditAccount.getLoyaltyPoints(),
                creditAccount.getCreditLimit(),
                creditAccount.isCreditSuspended(),
                creditAccount.getCreditSettingsChangedAt());
        return new CloudSalesSnapshot.CloudCustomerData(
            customer.getId(),
            customer.getName(),
            customer.getEmail(),
            customer.getNotes(),
            phoneData,
            creditData
        );
    }

    private CloudSalesSnapshot.CloudSaleData toCloudSale(Sale sale, Shift shift) {
        List<CloudSalesSnapshot.CloudSaleItemData> items = saleItemRepository
            .findBySaleIdOrderByLineIndexAsc(sale.getId())
            .stream()
            .map(DesktopSyncController::toCloudItem)
            .toList();
        List<CloudSalesSnapshot.CloudSalePaymentData> payments = salePaymentRepository
            .findBySaleIdOrderBySortOrderAsc(sale.getId())
            .stream()
            .map(DesktopSyncController::toCloudPayment)
            .toList();
        return new CloudSalesSnapshot.CloudSaleData(
            sale.getId(),
            sale.getBranchId(),
            sale.getShiftId(),
            shift != null ? shift.getOpenedAt() : null,
            sale.getStatus(),
            sale.getIdempotencyKey(),
            sale.getGrandTotal(),
            sale.getTaxTotal(),
            sale.getCashReceived(),
            sale.getSoldBy(),
            sale.getCustomerId(),
            sale.getSoldAt(),
            sale.getVoidedAt(),
            sale.getVoidNotes(),
            sale.getRefundedTotal(),
            sale.getReceiptNo(),
            items,
            payments,
            sale.getUpdatedAt()
        );
    }

    private static CloudSalesSnapshot.CloudSaleItemData toCloudItem(SaleItem item) {
        return new CloudSalesSnapshot.CloudSaleItemData(
            item.getId(),
            item.getLineIndex(),
            item.getLineKind(),
            item.getLineLabel(),
            item.getDisplayName(),
            item.getItemId(),
            item.getQuantity(),
            item.getUnitPrice(),
            item.getLineTotal(),
            item.getUnitCost(),
            item.getCostTotal(),
            item.getProfit(),
            item.getRegularUnitPrice(),
            item.getDiscountAmount(),
            item.getDiscountId(),
            item.getDiscountName(),
            item.getTaxCode(),
            item.getTaxRatePercent(),
            item.getTaxAmount()
        );
    }

    private static CloudSalesSnapshot.CloudSalePaymentData toCloudPayment(SalePayment payment) {
        return new CloudSalesSnapshot.CloudSalePaymentData(
            payment.getId(),
            payment.getMethod(),
            payment.getAmount(),
            payment.getReference(),
            payment.getSortOrder()
        );
    }

    private static Instant parseCursor(String since) {
        try {
            return Instant.parse(since.trim());
        } catch (Exception e) {
            throw new ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "since must be an ISO-8601 instant (e.g. 2026-08-20T00:00:00Z)"
            );
        }
    }

    /**
     * Ingest replies queued on a desktop till (the "up" direction of the message
     * relay): the cloud sends each one through the shop's configured providers
     * and acknowledges per reply. Idempotent by reply id, so a retried push after
     * a partial failure never double-sends
     * (docs/scopes/DESKTOP_MESSAGES_SCOPE.md §7.3).
     */
    @PostMapping("/message-replies")
    public MessageReplyPushAck ingestMessageReplies(
            @Valid @RequestBody MessageReplyPushRequest request,
            HttpServletRequest http) {
        String businessId = TenantRequestIds.resolveBusinessId(http);
        if (request.replies() == null || request.replies().isEmpty()) {
            throw new ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "Batch is empty — provide at least one reply"
            );
        }
        List<MessageReplyPushAck.MessageReplyPushResult> results = new ArrayList<>();
        for (MessageReplyPushRequest.MessageReplyPushItem item : request.replies()) {
            results.add(ingestReply(businessId, item));
        }
        return new MessageReplyPushAck(results);
    }

    private MessageReplyPushAck.MessageReplyPushResult ingestReply(
            String businessId,
            MessageReplyPushRequest.MessageReplyPushItem item) {
        // Idempotent: a retried push after a network blip must not re-send a
        // reply the cloud already acknowledged — return the existing outcome.
        ContactMessageReply existing = contactMessageReplyRepository
            .findById(item.replyId())
            .orElse(null);
        if (existing != null) {
            return new MessageReplyPushAck.MessageReplyPushResult(
                existing.getId(),
                existing.getOutcome(),
                existing.getDetail(),
                existing.getCreatedAt());
        }
        try {
            ContactMessageReplyResponse resp = contactMessageService.replyTenant(
                businessId,
                item.contactMessageId(),
                new ContactMessageReplyRequest(item.channel(), item.body()),
                item.sentByUserId(),
                item.replyId());
            return new MessageReplyPushAck.MessageReplyPushResult(
                resp.id(), resp.outcome(), resp.detail(), resp.createdAt());
        } catch (ResponseStatusException e) {
            String detail = e.getReason() != null && !e.getReason().isBlank()
                ? e.getReason()
                : e.getMessage();
            return new MessageReplyPushAck.MessageReplyPushResult(item.replyId(), "failed", detail, null);
        } catch (Exception e) {
            // One bad item must never block the rest of the batch.
            log.warn(
                "[DesktopSync] message-reply ingest failed for {}: {}",
                item.replyId(), e.getMessage());
            return new MessageReplyPushAck.MessageReplyPushResult(
                item.replyId(), "failed", truncate(e.getMessage()), null);
        }
    }

    /**
     * Ingest till-uploaded supplies (Path B sessions + invoices, the "up"
     * direction of the supplies sync). Idempotent — see
     * {@link DesktopSyncIngestService}.
     */
    @PostMapping("/supplies")
    public SupplySyncAck ingestSupplies(
            @Valid @RequestBody SupplySyncSnapshot request,
            HttpServletRequest http) {
        String businessId = TenantRequestIds.resolveBusinessId(http);
        if (request.supplies() == null || request.supplies().isEmpty()) {
            throw new ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "Batch is empty — provide at least one supply session"
            );
        }
        return ingestService.ingestSupplies(businessId, request);
    }

    /**
     * Cloud → till supplies pull: Path B sessions posted on the cloud at/after
     * {@code since}, with lines + the resulting supplier invoice, so the till
     * can mirror web-entered supplies. Idempotent on the till side.
     */
    @GetMapping("/supplies")
    public SupplySyncSnapshot cloudSupplies(
            @RequestParam(defaultValue = "1970-01-01T00:00:00Z") String since,
            HttpServletRequest request) {
        String businessId = TenantRequestIds.resolveBusinessId(request);
        Instant cursor = parseCursor(since);
        List<RawPurchaseSession> sessions = rawPurchaseSessionRepository
            .findForDesktopSyncPull(businessId, cursor, PageRequest.of(0, 500));

        List<SupplySyncSnapshot.SupplyData> data = sessions.stream()
            .map(this::toSupplyData)
            .toList();
        return new SupplySyncSnapshot(data);
    }

    /**
     * Till → cloud: paid totals for the till's recent supplier bills, so the
     * till's supplies list shows bills paid online as paid (ADR 0071). Only
     * bills of the caller's business are answered.
     */
    @PostMapping("/supplier-invoice-payments")
    public zelisline.ub.desktop.api.dto.SupplierInvoicePaymentsSnapshot supplierInvoicePayments(
            @Valid @RequestBody zelisline.ub.desktop.api.dto.SupplierInvoicePaymentsRequest body,
            HttpServletRequest request) {
        String businessId = TenantRequestIds.resolveBusinessId(request);
        if (body.invoiceIds().isEmpty()) {
            return new zelisline.ub.desktop.api.dto.SupplierInvoicePaymentsSnapshot(List.of());
        }
        List<zelisline.ub.desktop.api.dto.SupplierInvoicePaymentsSnapshot.InvoicePaid> rows =
            supplierPaymentAllocationRepository
                .sumPaidByInvoiceIds(businessId, java.util.Set.copyOf(body.invoiceIds()))
                .stream()
                .map(r -> new zelisline.ub.desktop.api.dto.SupplierInvoicePaymentsSnapshot.InvoicePaid(
                    (String) r[0], (java.math.BigDecimal) r[1]))
                .toList();
        return new zelisline.ub.desktop.api.dto.SupplierInvoicePaymentsSnapshot(rows);
    }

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
        // posted one is the authoritative document.
        SupplierInvoice invoice = supplierInvoiceRepository
            .findByRawPurchaseSessionIdOrderByCreatedAtDesc(session.getId())
            .stream()
            .findFirst()
            .orElse(null);
        return new SupplySyncSnapshot.SupplyData(
            session.getId(),
            session.getSupplierId(),
            session.getBranchId(),
            session.getReceivedAt(),
            session.getStatus(),
            session.getNotes(),
            session.getUpdatedAt(),
            lines,
            invoice == null ? null : toInvoiceData(invoice)
        );
    }

    private SupplySyncSnapshot.InvoiceData toInvoiceData(SupplierInvoice invoice) {
        List<SupplySyncSnapshot.InvoiceLineData> lines = supplierInvoiceLineRepository
            .findByInvoiceIdOrderBySortOrderAsc(invoice.getId())
            .stream()
            .map(l -> new SupplySyncSnapshot.InvoiceLineData(
                l.getId(),
                l.getDescription(),
                l.getItemId(),
                l.getQty(),
                l.getUnitCost(),
                l.getLineTotal(),
                l.getSortOrder(),
                l.getRawLineId()))
            .toList();
        return new SupplySyncSnapshot.InvoiceData(
            invoice.getId(),
            invoice.getInvoiceNumber(),
            invoice.getInvoiceDate(),
            invoice.getDueDate(),
            invoice.getSubtotal(),
            invoice.getTaxTotal(),
            invoice.getGrandTotal(),
            invoice.getStatus(),
            invoice.getNotes(),
            lines,
            invoice.getCreatedAt()
        );
    }

    /**
     * Ingest till-side web-order fulfillment confirmations (the "up" direction
     * of the orders sync). See {@link DesktopSyncIngestService}.
     */
    @PostMapping("/web-orders")
    public WebOrderSyncAck ingestWebOrders(
            @Valid @RequestBody WebOrderSyncSnapshot request,
            HttpServletRequest http) {
        String businessId = TenantRequestIds.resolveBusinessId(http);
        if (request.orders() == null || request.orders().isEmpty()) {
            throw new ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "Batch is empty — provide at least one web order"
            );
        }
        return ingestService.ingestWebOrders(businessId, request);
    }

    /**
     * Cloud → till web-orders pull: every order touched at/after {@code since}
     * (status + fulfillment status + lines), so the cashier sees online-shop
     * orders — including "paid, awaiting confirmation" — right at the till.
     * Idempotent on the till side (it upserts by order id).
     */
    @GetMapping("/web-orders")
    public WebOrderSyncSnapshot cloudWebOrders(
            @RequestParam(defaultValue = "1970-01-01T00:00:00Z") String since,
            HttpServletRequest request) {
        String businessId = TenantRequestIds.resolveBusinessId(request);
        Instant cursor = parseCursor(since);
        List<WebOrder> orders = webOrderRepository
            .findForDesktopSyncPull(businessId, cursor, PageRequest.of(0, 500));

        List<WebOrderSyncSnapshot.OrderData> data = orders.stream()
            .map(this::toWebOrderData)
            .toList();
        return new WebOrderSyncSnapshot(data);
    }

    /**
     * Cloud -> till supplier-trade pull (S1): every trade order touched at/after
     * {@code since}, with its lines, so a supplier sees "to answer" and "to
     * dispatch" at the counter. Read-only on the till until the action push (S2).
     * Idempotent on the till side (it upserts by order id).
     */
    @GetMapping("/trade-orders")
    public SalesOrderSyncSnapshot cloudTradeOrders(
            @RequestParam(defaultValue = "1970-01-01T00:00:00Z") String since,
            HttpServletRequest request) {
        String businessId = TenantRequestIds.resolveBusinessId(request);
        Instant cursor = parseCursor(since);
        List<SalesOrder> orders = salesOrderRepository
            .findForDesktopSyncPull(businessId, cursor, PageRequest.of(0, 500));
        List<SalesOrderSyncSnapshot.OrderData> data = orders.stream()
            .map(this::toTradeOrderData)
            .toList();
        return new SalesOrderSyncSnapshot(data);
    }

    /**
     * Till -> cloud: apply queued supplier-trade actions (S2). Each is applied through the cloud's own
     * SalesOrderService, idempotent by action id. Returns one outcome per action; an action that hits a
     * transient error is simply left out, so the till keeps it pending and retries.
     */
    @PostMapping("/trade-actions")
    public TradeActionSyncSnapshot.Ack ingestTradeActions(
            @Valid @RequestBody TradeActionSyncSnapshot request,
            HttpServletRequest httpRequest) {
        String businessId = TenantRequestIds.resolveBusinessId(httpRequest);
        List<TradeActionSyncSnapshot.Outcome> outcomes = new java.util.ArrayList<>();
        if (request.actions() != null) {
            for (TradeActionSyncSnapshot.Action action : request.actions()) {
                try {
                    outcomes.add(tradeActionIngestService.applyOne(businessId, action));
                } catch (Exception e) {
                    // Transient: do not log it, do not report it -- the till retries next flush.
                    log.warn("[DesktopSync] trade action {} deferred: {}", action.id(), e.getMessage());
                }
            }
        }
        return new TradeActionSyncSnapshot.Ack(outcomes);
    }

    /** Cloud -> till: buyer accounts touched at/after the cursor (S3). */
    @GetMapping("/trade-accounts")
    public TradeAccountSyncSnapshot cloudTradeAccounts(
            @RequestParam(defaultValue = "1970-01-01T00:00:00Z") String since,
            HttpServletRequest request) {
        String businessId = TenantRequestIds.resolveBusinessId(request);
        List<TradeAccount> rows = tradeAccountRepository
            .findForDesktopSyncPull(businessId, parseCursor(since), PageRequest.of(0, 500));
        return new TradeAccountSyncSnapshot(rows.stream().map(a -> new TradeAccountSyncSnapshot.AccountData(
            a.getId(), a.getBusinessId(), a.getPhoneKey(), a.getBuyerPhone(), a.getBuyerName(),
            a.getBusinessName(), a.getNote(), a.getStatus(), a.getCreditLimit(), a.getTermsDays(),
            a.getBuyerBusinessId(), a.getDiscountPercent(), a.getCreatedAt(), a.getUpdatedAt())).toList());
    }

    /** Cloud -> till: invoices (with receipts and credit notes) touched at/after the cursor (S3). */
    @GetMapping("/trade-invoices")
    public SalesInvoiceSyncSnapshot cloudTradeInvoices(
            @RequestParam(defaultValue = "1970-01-01T00:00:00Z") String since,
            HttpServletRequest request) {
        String businessId = TenantRequestIds.resolveBusinessId(request);
        List<SalesInvoice> rows = salesInvoiceRepository
            .findForDesktopSyncPull(businessId, parseCursor(since), PageRequest.of(0, 500));
        return new SalesInvoiceSyncSnapshot(rows.stream().map(this::toInvoiceData).toList());
    }

    private SalesInvoiceSyncSnapshot.InvoiceData toInvoiceData(SalesInvoice inv) {
        List<SalesInvoiceSyncSnapshot.ReceiptData> receipts = salesReceiptRepository
            .findByInvoiceIdAndBusinessIdOrderByCreatedAtAsc(inv.getId(), inv.getBusinessId())
            .stream()
            .map(r -> new SalesInvoiceSyncSnapshot.ReceiptData(
                r.getId(), r.getAmount(), r.getMethod(), r.getReference(), r.getReceivedOn(), r.getCreatedAt()))
            .toList();
        List<SalesInvoiceSyncSnapshot.CreditNoteData> notes = salesCreditNoteRepository
            .findByInvoiceIdAndBusinessIdOrderByCreatedAtAsc(inv.getId(), inv.getBusinessId())
            .stream()
            .map(n -> new SalesInvoiceSyncSnapshot.CreditNoteData(
                n.getId(), n.getAmount(), n.getReason(), n.getCreatedAt()))
            .toList();
        return new SalesInvoiceSyncSnapshot.InvoiceData(
            inv.getId(), inv.getBusinessId(), inv.getSalesOrderId(), inv.getInvoiceNo(), inv.getStatus(),
            inv.getCurrency(), inv.getTotal(), inv.getAmountPaid(), inv.getAmountCredited(), inv.getCostOfGoods(),
            inv.getIssuedOn(), inv.getDueOn(), inv.getBuyerName(), inv.getBuyerBusinessName(), inv.getBuyerPhone(),
            inv.getCreatedAt(), inv.getUpdatedAt(), receipts, notes);
    }

    private SalesOrderSyncSnapshot.OrderData toTradeOrderData(SalesOrder order) {
        List<SalesOrderSyncSnapshot.LineData> lines = salesOrderLineRepository
            .findByOrderIdAndBusinessIdOrderByLineIndexAsc(order.getId(), order.getBusinessId())
            .stream()
            .map(l -> new SalesOrderSyncSnapshot.LineData(
                l.getId(),
                l.getItemId(),
                l.getItemName(),
                l.getQuantity(),
                l.getUnitPrice(),
                l.getLineTotal(),
                l.getLineIndex(),
                l.getStatus(),
                l.getAcceptedQty()))
            .toList();
        return new SalesOrderSyncSnapshot.OrderData(
            order.getId(),
            order.getBusinessId(),
            order.getBranchId(),
            order.getStatus(),
            order.getSource(),
            order.getCurrency(),
            order.getTotal(),
            order.getBuyerName(),
            order.getBuyerPhone(),
            order.getBuyerEmail(),
            order.getBuyerBusinessName(),
            order.getBuyerBusinessId(),
            order.getBuyerPhoneKey(),
            order.getPaymentTerms(),
            order.getTradeAccountId(),
            order.isOverCreditLimit(),
            order.getNotes(),
            order.getAnsweredAt(),
            order.getDispatchedAt(),
            order.getCreatedAt(),
            order.getUpdatedAt(),
            lines
        );
    }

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

    private static String truncate(String value) {
        if (value == null) {
            return null;
        }
        return value.length() <= 1000 ? value : value.substring(0, 1000);
    }
}
