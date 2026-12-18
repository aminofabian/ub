package zelisline.ub.ai.api;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import zelisline.ub.ai.api.dto.PurchaseOrderSlipReadResponse;
import zelisline.ub.ai.api.dto.ReadPurchaseOrderSlipRequest;
import zelisline.ub.ai.application.PurchaseOrderSlipReaderService;
import zelisline.ub.platform.security.CurrentTenantUser;

@Validated
@RestController
@RequestMapping("/api/v1/ai/purchase-order-slips")
@RequiredArgsConstructor
public class PurchaseOrderSlipController {

    private final PurchaseOrderSlipReaderService slipReaderService;

    @PostMapping("/read")
    @PreAuthorize("hasPermission(null, 'purchasing.path_a.write')")
    public PurchaseOrderSlipReadResponse read(
            @Valid @RequestBody ReadPurchaseOrderSlipRequest body,
            HttpServletRequest request
    ) {
        CurrentTenantUser.requireHuman(request);
        return slipReaderService.read(body);
    }
}
