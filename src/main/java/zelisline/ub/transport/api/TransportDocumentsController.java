package zelisline.ub.transport.api;

import java.util.List;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import zelisline.ub.platform.security.CurrentTenantUser;
import zelisline.ub.platform.security.TenantPrincipal;
import zelisline.ub.tenancy.api.TenantRequestIds;
import zelisline.ub.transport.api.dto.TransportFleetDtos.VehicleDocumentRequest;
import zelisline.ub.transport.api.dto.TransportFleetDtos.VehicleDocumentResponse;
import zelisline.ub.transport.api.dto.TransportFleetDtos.VehicleRoadWorthiness;
import zelisline.ub.transport.application.TransportDocumentService;

import java.io.IOException;

/**
 * Vehicle papers: what is on file, what is about to expire, and whether a vehicle may carry
 * passengers today (transport scope §4/§8, milestone M2).
 */
@Validated
@RestController
@RequestMapping("/api/v1/transport")
@RequiredArgsConstructor
public class TransportDocumentsController {

    private static final String READ = "hasPermission(null, 'transport.fleet.read')"
            + " or hasPermission(null, 'transport.settings.manage')"
            + " or hasPermission(null, 'transport.trips.dispatch')";
    private static final String MANAGE = "hasPermission(null, 'transport.fleet.manage')";

    private final TransportDocumentService documentService;

    @GetMapping("/vehicles/{id}/documents")
    @PreAuthorize(READ)
    public List<VehicleDocumentResponse> transportVehicleDocuments(@PathVariable String id, HttpServletRequest request) {
        return documentService.list(TenantRequestIds.resolveBusinessId(request), id);
    }

    @PostMapping("/vehicles/{id}/documents")
    @PreAuthorize(MANAGE)
    public VehicleDocumentResponse transportAddDocument(
            @PathVariable String id, @Valid @RequestBody VehicleDocumentRequest body, HttpServletRequest request) {
        TenantPrincipal caller = CurrentTenantUser.requireHuman(request);
        return documentService.add(TenantRequestIds.resolveBusinessId(request), caller.userId(), id, body);
    }

    /** Renews a paper: the old row goes inactive, a new one carries the new dates. */
    @PostMapping("/documents/{documentId}/replace")
    @PreAuthorize(MANAGE)
    public VehicleDocumentResponse transportReplaceDocument(
            @PathVariable String documentId,
            @Valid @RequestBody VehicleDocumentRequest body,
            HttpServletRequest request) {
        TenantPrincipal caller = CurrentTenantUser.requireHuman(request);
        return documentService.replace(TenantRequestIds.resolveBusinessId(request), caller.userId(), documentId, body);
    }

    /** Attaches a photo or scan of the paper (images only, up to 8 MB). */
    @PostMapping(value = "/documents/{documentId}/file", consumes = "multipart/form-data")
    @PreAuthorize(MANAGE)
    public VehicleDocumentResponse transportAttachDocumentFile(
            @PathVariable String documentId,
            @RequestPart("file") MultipartFile file,
            HttpServletRequest request) throws IOException {
        TenantPrincipal caller = CurrentTenantUser.requireHuman(request);
        String filename = file.getOriginalFilename() == null ? "document" : file.getOriginalFilename();
        return documentService.attachFile(
                TenantRequestIds.resolveBusinessId(request), caller.userId(), documentId,
                file.getBytes(), filename);
    }

    @PostMapping("/documents/{documentId}/verify")
    @PreAuthorize(MANAGE)
    public VehicleDocumentResponse transportVerifyDocument(
            @PathVariable String documentId, HttpServletRequest request) {
        TenantPrincipal caller = CurrentTenantUser.requireHuman(request);
        return documentService.verify(TenantRequestIds.resolveBusinessId(request), caller.userId(), documentId);
    }

    /** What expires within the tenant's warning window (or a window the caller names). */
    @GetMapping("/documents/expiring")
    @PreAuthorize(READ)
    public List<VehicleDocumentResponse> transportExpiringDocuments(
            @RequestParam(required = false) Integer days, HttpServletRequest request) {
        return documentService.expiring(TenantRequestIds.resolveBusinessId(request), days);
    }

    /** Which vehicles can legally carry passengers today, and why not when they cannot. */
    @GetMapping("/vehicles/road-worthiness")
    @PreAuthorize(READ)
    public List<VehicleRoadWorthiness> transportRoadWorthiness(HttpServletRequest request) {
        return documentService.roadWorthiness(TenantRequestIds.resolveBusinessId(request));
    }
}
