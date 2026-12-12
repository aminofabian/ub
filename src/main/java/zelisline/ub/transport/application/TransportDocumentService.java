package zelisline.ub.transport.application;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import lombok.RequiredArgsConstructor;
import zelisline.ub.audit.AuditEventTypes;
import zelisline.ub.audit.application.AuditEventBuilder;
import zelisline.ub.audit.application.AuditEventPublisher;
import zelisline.ub.audit.domain.AuditEventActorType;
import zelisline.ub.audit.domain.AuditEventCategory;
import zelisline.ub.audit.domain.AuditEventSeverity;
import zelisline.ub.platform.media.CloudinaryUploadResult;
import zelisline.ub.platform.media.MediaStore;
import zelisline.ub.transport.api.dto.TransportFleetDtos.VehicleDocumentIssue;
import zelisline.ub.transport.api.dto.TransportFleetDtos.VehicleDocumentRequest;
import zelisline.ub.transport.api.dto.TransportFleetDtos.VehicleDocumentResponse;
import zelisline.ub.transport.api.dto.TransportFleetDtos.VehicleRoadWorthiness;
import zelisline.ub.transport.domain.Vehicle;
import zelisline.ub.transport.domain.VehicleDocument;
import zelisline.ub.transport.repository.VehicleDocumentRepository;
import zelisline.ub.transport.repository.VehicleRepository;

/**
 * The papers that let a vehicle work: insurance, PSV, inspection, permit (transport scope §4, M3
 * of the M1–M10 ladder). A document is never overwritten — replacing one deactivates the old row
 * and writes a new one, so history survives — and a retired vehicle's papers are read-only.
 *
 * <p>"Today" is always the Nairobi date: a paper that expires on the 30th is valid through the 30th.
 */
@Service
@RequiredArgsConstructor
public class TransportDocumentService {

    private static final Logger log = LoggerFactory.getLogger(TransportDocumentService.class);

    private static final ZoneId NAIROBI = ZoneId.of("Africa/Nairobi");
    private static final long MAX_FILE_BYTES = 8L * 1024 * 1024;
    private static final int DEFAULT_WARNING_DAYS = 30;

    private final VehicleRepository vehicles;
    private final VehicleDocumentRepository documents;
    private final TransportGate gate;
    private final TransportSettingsService settingsService;
    private final MediaStore mediaStore;
    private final AuditEventPublisher auditEventPublisher;
    private final AuditEventBuilder auditEventBuilder;

    @Transactional(readOnly = true)
    public List<VehicleDocumentResponse> list(String businessId, String vehicleId) {
        gate.requireEnabled(businessId);
        Vehicle vehicle = requireVehicle(businessId, vehicleId);
        int warningDays = warningDays(businessId);
        LocalDate today = LocalDate.now(NAIROBI);
        return documents
                .findByBusinessIdAndVehicleIdAndActiveTrueOrderByDocTypeAsc(businessId, vehicle.getId())
                .stream()
                .map(doc -> toResponse(doc, today, warningDays))
                .toList();
    }

    @Transactional
    public VehicleDocumentResponse add(String businessId, String userId, String vehicleId, VehicleDocumentRequest request) {
        gate.requireEnabled(businessId);
        Vehicle vehicle = requireEditableVehicle(businessId, vehicleId);
        VehicleDocument doc = new VehicleDocument();
        doc.setBusinessId(businessId);
        doc.setVehicleId(vehicle.getId());
        apply(doc, request);
        VehicleDocument saved = documents.save(doc);
        audit(businessId, userId, AuditEventTypes.TRANSPORT_DOCUMENT_ADDED, saved, null);
        return toResponse(saved, LocalDate.now(NAIROBI), warningDays(businessId));
    }

    /**
     * Replaces a paper: the old row goes inactive and a new one carries the new facts. Fields left
     * out are copied from the paper being replaced, so a renewal only has to give the new dates.
     */
    @Transactional
    public VehicleDocumentResponse replace(String businessId, String userId, String documentId, VehicleDocumentRequest request) {
        gate.requireEnabled(businessId);
        VehicleDocument old = requireDocument(businessId, documentId);
        Vehicle vehicle = requireEditableVehicle(businessId, old.getVehicleId());

        VehicleDocument replacement = new VehicleDocument();
        replacement.setBusinessId(businessId);
        replacement.setVehicleId(vehicle.getId());
        replacement.setDocType(request.docType() == null ? old.getDocType() : request.docType());
        replacement.setNumber(request.number() == null ? old.getNumber() : request.number());
        replacement.setIssuer(request.issuer() == null ? old.getIssuer() : request.issuer());
        replacement.setIssuedOn(request.issuedOn() == null ? old.getIssuedOn() : request.issuedOn());
        replacement.setExpiresOn(request.expiresOn() == null ? old.getExpiresOn() : request.expiresOn());
        replacement.setNotes(request.notes() == null ? old.getNotes() : request.notes());
        replacement.setFileKey(old.getFileKey());
        replacement.setFileUrl(old.getFileUrl());
        validateDates(replacement);

        old.setActive(false);
        documents.save(old);
        VehicleDocument saved = documents.save(replacement);
        audit(businessId, userId, AuditEventTypes.TRANSPORT_DOCUMENT_REPLACED, saved, old.getId());
        return toResponse(saved, LocalDate.now(NAIROBI), warningDays(businessId));
    }

    /** Attaches the scan or photo. Images only: the media store is an image store, and a phone photo is the norm. */
    @Transactional
    public VehicleDocumentResponse attachFile(
            String businessId, String userId, String documentId, byte[] bytes, String filename) {
        gate.requireEnabled(businessId);
        VehicleDocument doc = requireDocument(businessId, documentId);
        requireEditableVehicle(businessId, doc.getVehicleId());
        if (bytes == null || bytes.length == 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The file is empty.");
        }
        if (bytes.length > MAX_FILE_BYTES) {
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "Keep the file under 8 MB.");
        }
        if (!mediaStore.isConfigured()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "File storage is not configured.");
        }
        String folder = "transport/" + businessId + "/documents";
        CloudinaryUploadResult uploaded = mediaStore.uploadImageToFolder(bytes, filename, folder, false);
        if (uploaded == null || uploaded.secureUrl() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "The file could not be stored. Try again.");
        }
        doc.setFileKey(uploaded.publicId());
        doc.setFileUrl(uploaded.secureUrl());
        VehicleDocument saved = documents.save(doc);
        // The file itself is not audited; the fact that one was attached is.
        audit(businessId, userId, AuditEventTypes.TRANSPORT_DOCUMENT_FILE_ATTACHED, saved, null);
        return toResponse(saved, LocalDate.now(NAIROBI), warningDays(businessId));
    }

    /** A manager confirms the paper is what it claims to be. */
    @Transactional
    public VehicleDocumentResponse verify(String businessId, String userId, String documentId) {
        gate.requireEnabled(businessId);
        VehicleDocument doc = requireDocument(businessId, documentId);
        requireEditableVehicle(businessId, doc.getVehicleId());
        doc.setVerifiedBy(userId);
        doc.setVerifiedAt(java.time.Instant.now());
        VehicleDocument saved = documents.save(doc);
        audit(businessId, userId, AuditEventTypes.TRANSPORT_DOCUMENT_VERIFIED, saved, null);
        return toResponse(saved, LocalDate.now(NAIROBI), warningDays(businessId));
    }

    /** Papers expiring within {@code days} (default: the tenant's warning window), soonest first. */
    @Transactional(readOnly = true)
    public List<VehicleDocumentResponse> expiring(String businessId, Integer days) {
        gate.requireEnabled(businessId);
        int window = days == null ? warningDays(businessId) : Math.min(Math.max(days, 1), 365);
        LocalDate today = LocalDate.now(NAIROBI);
        return documents
                .findByBusinessIdAndActiveTrueAndExpiresOnBetween(businessId, today, today.plusDays(window))
                .stream()
                .sorted(java.util.Comparator.comparing(VehicleDocument::getExpiresOn))
                .map(doc -> toResponse(doc, today, warningDays(businessId)))
                .toList();
    }

    /**
     * Which vehicles can legally carry passengers today. A vehicle is not road-legal when a paper
     * that gates it has expired, or when it has no current gating paper at all. A specific missing
     * type is not an error on its own: which papers gate dispatch is a legal question the owner
     * still has to confirm (scope §9.8), so this reports what it can prove and says why.
     */
    @Transactional(readOnly = true)
    public List<VehicleRoadWorthiness> roadWorthiness(String businessId) {
        gate.requireEnabled(businessId);
        LocalDate today = LocalDate.now(NAIROBI);
        int warningDays = warningDays(businessId);
        boolean blocking = settingsService.get(businessId).isBlockDispatchOnExpiredDocument();
        Map<String, List<VehicleDocument>> byVehicle = documents.findByBusinessIdAndActiveTrue(businessId)
                .stream()
                .filter(VehicleDocument::isRoadLegalType)
                .collect(Collectors.groupingBy(VehicleDocument::getVehicleId));

        List<VehicleRoadWorthiness> out = new ArrayList<>();
        for (Vehicle vehicle : vehicles.findByBusinessIdOrderByRegistrationAsc(businessId)) {
            if (vehicle.isRetired()) {
                continue;
            }
            List<VehicleDocument> papers = byVehicle.getOrDefault(vehicle.getId(), List.of());
            List<VehicleDocumentIssue> issues = new ArrayList<>();
            boolean anyCurrent = false;
            for (VehicleDocument paper : papers) {
                String state = stateOf(paper, today, warningDays);
                if ("EXPIRED".equals(state)) {
                    issues.add(new VehicleDocumentIssue(paper.getDocType(), paper.getNumber(), paper.getExpiresOn(), state));
                } else {
                    anyCurrent = true;
                    if ("EXPIRING".equals(state)) {
                        issues.add(new VehicleDocumentIssue(paper.getDocType(), paper.getNumber(), paper.getExpiresOn(), state));
                    }
                }
            }
            boolean roadLegal = anyCurrent && issues.stream().noneMatch(i -> "EXPIRED".equals(i.state()));
            out.add(new VehicleRoadWorthiness(
                    vehicle.getId(), vehicle.getRegistration(), roadLegal, papers.size(), blocking, issues));
        }
        return out;
    }

    // ------------------------------------------------------------------ helpers

    private Vehicle requireVehicle(String businessId, String vehicleId) {
        return vehicles.findByIdAndBusinessId(vehicleId, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "No such vehicle."));
    }

    private Vehicle requireEditableVehicle(String businessId, String vehicleId) {
        Vehicle vehicle = requireVehicle(businessId, vehicleId);
        if (vehicle.isRetired()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "This vehicle is retired: its papers are kept for history and cannot be changed.");
        }
        return vehicle;
    }

    private VehicleDocument requireDocument(String businessId, String documentId) {
        return documents.findByIdAndBusinessId(documentId, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "No such document."));
    }

    private int warningDays(String businessId) {
        int days = settingsService.get(businessId).getDocumentWarningDays();
        return days <= 0 ? DEFAULT_WARNING_DAYS : days;
    }

    private static String stateOf(VehicleDocument doc, LocalDate today, int warningDays) {
        if (doc.getExpiresOn() == null) {
            return null;
        }
        if (doc.getExpiresOn().isBefore(today)) {
            return "EXPIRED";
        }
        return doc.getExpiresOn().isAfter(today.plusDays(warningDays)) ? "VALID" : "EXPIRING";
    }

    private static void apply(VehicleDocument doc, VehicleDocumentRequest request) {
        doc.setDocType(request.docType());
        doc.setNumber(trimToNull(request.number()));
        doc.setIssuer(trimToNull(request.issuer()));
        doc.setIssuedOn(request.issuedOn());
        doc.setExpiresOn(request.expiresOn());
        doc.setNotes(trimToNull(request.notes()));
        validateDates(doc);
    }

    private static void validateDates(VehicleDocument doc) {
        if (doc.getIssuedOn() != null && doc.getExpiresOn() != null
                && doc.getExpiresOn().isBefore(doc.getIssuedOn())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "The expiry cannot be before the issue date.");
        }
    }

    private VehicleDocumentResponse toResponse(VehicleDocument doc, LocalDate today, int warningDays) {
        return new VehicleDocumentResponse(
                doc.getId(),
                doc.getVehicleId(),
                doc.getDocType(),
                doc.getNumber(),
                doc.getIssuer(),
                doc.getIssuedOn(),
                doc.getExpiresOn(),
                doc.getFileUrl(),
                doc.isActive(),
                stateOf(doc, today, warningDays));
    }

    private void audit(String businessId, String userId, String eventType, VehicleDocument doc, String replacedId) {
        try {
            auditEventPublisher.publish(auditEventBuilder
                    .builder(AuditEventCategory.SYSTEM, eventType, AuditEventSeverity.INFO)
                    .businessId(businessId)
                    .actor(userId, AuditEventActorType.USER)
                    .target("vehicle_document", doc.getId())
                    .targetLabel(doc.getDocType() + (doc.getNumber() == null ? "" : " " + doc.getNumber()))
                    .source("transport")
                    .metadata(replacedId == null ? null : Map.of("replacedDocumentId", replacedId))
                    .newState(new AuditDocumentState(doc.getDocType(), doc.getNumber(), doc.getExpiresOn()))
                    .build());
        } catch (Exception ex) {
            log.warn("Failed to audit {} business={} document={}: {}", eventType, businessId, doc.getId(), ex.toString());
        }
    }

    /** What an audit entry records about a paper — no file, no URL, no owner phone. */
    private record AuditDocumentState(String docType, String number, LocalDate expiresOn) {}

    private static String trimToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    /** Exposed for the settings screen: the tenant's expiry warning window. */
    public int warningWindow(String businessId) {
        return warningDays(businessId);
    }
}
