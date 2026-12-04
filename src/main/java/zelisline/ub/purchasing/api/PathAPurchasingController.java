package zelisline.ub.purchasing.api;

import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import zelisline.ub.platform.security.CurrentTenantUser;
import zelisline.ub.platform.security.TenantPrincipal;
import zelisline.ub.purchasing.api.dto.AddPathAPurchaseOrderLineRequest;
import zelisline.ub.purchasing.api.dto.CreatePathAPurchaseOrderRequest;
import zelisline.ub.purchasing.api.dto.NotifyPurchaseOrderRequest;
import zelisline.ub.purchasing.api.dto.NotifyPurchaseOrderResponse;
import zelisline.ub.purchasing.api.dto.PathAPurchaseOrderDetailResponse;
import zelisline.ub.purchasing.api.dto.PathAPurchaseOrderLineResponse;
import zelisline.ub.purchasing.api.dto.PathAPurchaseOrderListRow;
import zelisline.ub.purchasing.api.dto.PostGoodsReceiptRequest;
import zelisline.ub.purchasing.api.dto.PostGoodsReceiptResponse;
import zelisline.ub.purchasing.api.dto.PostGrnSupplierInvoiceRequest;
import zelisline.ub.purchasing.api.dto.PostGrnSupplierInvoiceResponse;
import zelisline.ub.purchasing.api.dto.UpdatePathAPurchaseOrderLineRequest;
import zelisline.ub.purchasing.api.dto.PathAPurchaseOrderSupplierResponse;
import zelisline.ub.purchasing.application.PathAPurchaseService;
import zelisline.ub.purchasing.application.PurchaseOrderNotifyService;
import zelisline.ub.marketplace.application.MarketplacePurchaseOrderService;
import zelisline.ub.tenancy.api.TenantRequestIds;
import zelisline.ub.tenancy.application.BranchResolutionService;

@Validated
@RestController
@RequestMapping("/api/v1/purchasing/path-a")
@RequiredArgsConstructor
public class PathAPurchasingController {

    private final PathAPurchaseService pathAPurchaseService;

    /**
     * Supplier engagement: notes a person's own work after a save. Optional and never able to fail the save;
     * absent in a controller slice test.
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private zelisline.ub.wholesale.application.SupplierContributionService supplierContributionService;
    private final PurchaseOrderNotifyService purchaseOrderNotifyService;
    private final MarketplacePurchaseOrderService marketplacePurchaseOrderService;
    private final BranchResolutionService branchResolutionService;
    private final zelisline.ub.catalog.application.DepartmentScopeService departmentScopeService;
    private final zelisline.ub.purchasing.repository.PurchaseOrderLineRepository purchaseOrderLineRepository;

    @PostMapping("/purchase-orders")
    @PreAuthorize("hasPermission(null, 'purchasing.path_a.write')")
    @ResponseStatus(HttpStatus.CREATED)
    public PathAPurchaseOrderDetailResponse createPurchaseOrder(
            @Valid @RequestBody CreatePathAPurchaseOrderRequest body,
            HttpServletRequest request
    ) {
        TenantPrincipal principal = CurrentTenantUser.requireHuman(request);
        String validatedBranch = branchResolutionService.requireBranchForLockedRole(
                principal.roleId(), principal.branchId(), body.branchId());
        CreatePathAPurchaseOrderRequest safe = new CreatePathAPurchaseOrderRequest(
                body.supplierId(), validatedBranch, body.expectedDate(), body.poNumber(), body.notes());
        return pathAPurchaseService.createPurchaseOrder(TenantRequestIds.resolveBusinessId(request), safe);
    }

    /**
     * `status` accepts one value or a comma-separated list (`status=sent,draft`)
     * so a board that shows several columns costs one round trip.
     */
    @GetMapping("/purchase-orders")
    @PreAuthorize("hasPermission(null, 'purchasing.path_a.read')")
    public List<PathAPurchaseOrderListRow> listPurchaseOrders(
            @RequestParam(required = false) String supplierId,
            @RequestParam(required = false) List<String> status,
            HttpServletRequest request
    ) {
        CurrentTenantUser.require(request);
        String businessId = TenantRequestIds.resolveBusinessId(request);
        List<PathAPurchaseOrderListRow> rows = pathAPurchaseService.listPurchaseOrders(businessId, supplierId, status);
        java.util.Optional<java.util.Set<String>> scope = departmentScopeService.currentScope();
        if (scope.isEmpty() || rows.isEmpty()) {
            return rows;
        }
        // A person limited to departments sees the orders that carry their products, and empty drafts (ADR 0070).
        List<zelisline.ub.purchasing.domain.PurchaseOrderLine> lines =
                purchaseOrderLineRepository.findByPurchaseOrderIdIn(rows.stream().map(PathAPurchaseOrderListRow::id).toList());
        java.util.Set<String> mine = departmentScopeService.itemsInScope(
                businessId, scope.get(), lines.stream().map(line -> line.getItemId()).toList());
        java.util.Set<String> withLines = new java.util.HashSet<>();
        java.util.Set<String> visible = new java.util.HashSet<>();
        for (zelisline.ub.purchasing.domain.PurchaseOrderLine line : lines) {
            withLines.add(line.getPurchaseOrderId());
            if (mine.contains(line.getItemId())) {
                visible.add(line.getPurchaseOrderId());
            }
        }
        return rows.stream().filter(row -> visible.contains(row.id()) || !withLines.contains(row.id())).toList();
    }

    @GetMapping("/purchase-orders/{purchaseOrderId}")
    @PreAuthorize("hasPermission(null, 'purchasing.path_a.read')")
    public PathAPurchaseOrderDetailResponse getPurchaseOrder(
            @PathVariable String purchaseOrderId,
            HttpServletRequest request
    ) {
        CurrentTenantUser.require(request);
        return pathAPurchaseService.getPurchaseOrder(TenantRequestIds.resolveBusinessId(request), purchaseOrderId);
    }

    @PostMapping("/purchase-orders/{purchaseOrderId}/lines")
    @PreAuthorize("hasPermission(null, 'purchasing.path_a.write')")
    @ResponseStatus(HttpStatus.CREATED)
    public PathAPurchaseOrderLineResponse addLine(
            @PathVariable String purchaseOrderId,
            @Valid @RequestBody AddPathAPurchaseOrderLineRequest body,
            HttpServletRequest request
    ) {
        CurrentTenantUser.require(request);
        departmentScopeService.assertItemsInScope(TenantRequestIds.resolveBusinessId(request), List.of(body.itemId()));
        return pathAPurchaseService.addPurchaseOrderLine(
                TenantRequestIds.resolveBusinessId(request),
                purchaseOrderId,
                body
        );
    }

    @PatchMapping("/purchase-orders/{purchaseOrderId}/lines/{lineId}")
    @PreAuthorize("hasPermission(null, 'purchasing.path_a.write')")
    public PathAPurchaseOrderLineResponse updateLine(
            @PathVariable String purchaseOrderId,
            @PathVariable String lineId,
            @Valid @RequestBody UpdatePathAPurchaseOrderLineRequest body,
            HttpServletRequest request
    ) {
        CurrentTenantUser.require(request);
        departmentScopeService.assertItemsInScope(
                TenantRequestIds.resolveBusinessId(request),
                purchaseOrderLineRepository.findById(lineId).map(line -> List.of(line.getItemId())).orElse(List.of()));
        return pathAPurchaseService.updatePurchaseOrderLine(
                TenantRequestIds.resolveBusinessId(request),
                purchaseOrderId,
                lineId,
                body
        );
    }

    @DeleteMapping("/purchase-orders/{purchaseOrderId}/lines/{lineId}")
    @PreAuthorize("hasPermission(null, 'purchasing.path_a.write')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteLine(
            @PathVariable String purchaseOrderId,
            @PathVariable String lineId,
            HttpServletRequest request
    ) {
        CurrentTenantUser.require(request);
        departmentScopeService.assertItemsInScope(
                TenantRequestIds.resolveBusinessId(request),
                purchaseOrderLineRepository.findById(lineId).map(line -> List.of(line.getItemId())).orElse(List.of()));
        pathAPurchaseService.deletePurchaseOrderLine(
                TenantRequestIds.resolveBusinessId(request),
                purchaseOrderId,
                lineId
        );
    }

    @PostMapping("/purchase-orders/{purchaseOrderId}/send")
    @PreAuthorize("hasPermission(null, 'purchasing.path_a.write')")
    public PathAPurchaseOrderDetailResponse send(
            @PathVariable String purchaseOrderId,
            HttpServletRequest request
    ) {
        CurrentTenantUser.require(request);
        return pathAPurchaseService.sendPurchaseOrder(TenantRequestIds.resolveBusinessId(request), purchaseOrderId);
    }

    @PostMapping("/purchase-orders/{purchaseOrderId}/send-to-supplier")
    @PreAuthorize("hasPermission(null, 'purchasing.path_a.write')")
    public PathAPurchaseOrderDetailResponse sendToSupplier(
            @PathVariable String purchaseOrderId,
            HttpServletRequest request
    ) {
        CurrentTenantUser.require(request);
        return marketplacePurchaseOrderService.sendToSupplier(
                TenantRequestIds.resolveBusinessId(request), purchaseOrderId);
    }

    /**
     * Optional WhatsApp / SMS copy of the order list to the admin and/or the supplier.
     * Delivery problems come back per recipient in the body; they are never an HTTP error.
     */
    @PostMapping("/purchase-orders/{purchaseOrderId}/notify")
    @PreAuthorize("hasPermission(null, 'purchasing.path_a.write')")
    public NotifyPurchaseOrderResponse notifyParties(
            @PathVariable String purchaseOrderId,
            @Valid @RequestBody NotifyPurchaseOrderRequest body,
            HttpServletRequest request
    ) {
        CurrentTenantUser.require(request);
        return purchaseOrderNotifyService.notifyParties(
                TenantRequestIds.resolveBusinessId(request), purchaseOrderId, body);
    }

    @GetMapping("/purchase-orders/{purchaseOrderId}/supplier-response")
    @PreAuthorize("hasPermission(null, 'purchasing.path_a.read')")
    public PathAPurchaseOrderSupplierResponse supplierResponse(
            @PathVariable String purchaseOrderId,
            HttpServletRequest request
    ) {
        CurrentTenantUser.require(request);
        return marketplacePurchaseOrderService.getSupplierResponse(
                TenantRequestIds.resolveBusinessId(request), purchaseOrderId);
    }

    @PostMapping("/purchase-orders/{purchaseOrderId}/cancel")
    @PreAuthorize("hasPermission(null, 'purchasing.path_a.write')")
    public PathAPurchaseOrderDetailResponse cancel(
            @PathVariable String purchaseOrderId,
            HttpServletRequest request
    ) {
        CurrentTenantUser.require(request);
        return pathAPurchaseService.cancelPurchaseOrder(TenantRequestIds.resolveBusinessId(request), purchaseOrderId);
    }

    /**
     * Physical arrival only — crates at the door. Does not raise stock.
     * Unpack quantities via POST /goods-receipts.
     */
    @PostMapping("/purchase-orders/{purchaseOrderId}/mark-arrived")
    @PreAuthorize("hasPermission(null, 'purchasing.path_a.write')")
    public PathAPurchaseOrderDetailResponse markArrived(
            @PathVariable String purchaseOrderId,
            HttpServletRequest request
    ) {
        CurrentTenantUser.require(request);
        return pathAPurchaseService.markPurchaseOrderArrived(
                TenantRequestIds.resolveBusinessId(request), purchaseOrderId);
    }

    @PostMapping("/goods-receipts")
    @PreAuthorize("hasPermission(null, 'purchasing.path_a.write')")
    public PostGoodsReceiptResponse postGoodsReceipt(
            @Valid @RequestBody PostGoodsReceiptRequest body,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest request
    ) {
        TenantPrincipal principal = CurrentTenantUser.requireHuman(request);
        String validatedBranch = branchResolutionService.requireBranchForLockedRole(
                principal.roleId(), principal.branchId(), body.branchId());
        PostGoodsReceiptRequest safe = new PostGoodsReceiptRequest(
                body.purchaseOrderId(), validatedBranch, body.receivedAt(), body.notes(), body.lines(),
                body.overrideArrival());
        String businessId = TenantRequestIds.resolveBusinessId(request);
        // Receiving puts stock on the shelf: only products of the caller's departments (ADR 0070).
        java.util.Set<String> receiving = body.lines().stream().map(line -> line.purchaseOrderLineId()).collect(java.util.stream.Collectors.toSet());
        departmentScopeService.assertItemsInScope(
                businessId,
                purchaseOrderLineRepository.findAllById(receiving).stream().map(line -> line.getItemId()).toList());
        java.util.Set<String> notOrderable = supplierContributionService == null
                ? null
                : supplierContributionService.notYetOrderableForPurchaseOrderLines(
                        businessId, body.lines().stream().map(line -> line.purchaseOrderLineId()).toList());
        PostGoodsReceiptResponse saved = pathAPurchaseService.postGoodsReceipt(businessId, safe, idempotencyKey);
        if (notOrderable != null) {
            supplierContributionService.recordMadeOrderable(businessId, principal.userId(), notOrderable);
        }
        return saved;
    }

    @PostMapping("/goods-receipts/{goodsReceiptId}/supplier-invoice")
    @PreAuthorize("hasPermission(null, 'purchasing.path_a.write')")
    public PostGrnSupplierInvoiceResponse postSupplierInvoice(
            @PathVariable String goodsReceiptId,
            @Valid @RequestBody PostGrnSupplierInvoiceRequest body,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest request
    ) {
        CurrentTenantUser.require(request);
        return pathAPurchaseService.postSupplierInvoiceForGrn(
                TenantRequestIds.resolveBusinessId(request),
                goodsReceiptId,
                body,
                idempotencyKey
        );
    }
}
