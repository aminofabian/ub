package zelisline.ub.transport.application;

import java.math.BigDecimal;
import java.math.RoundingMode;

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
import zelisline.ub.transport.api.dto.TransportDtos.TransportSettingsRequest;
import zelisline.ub.transport.api.dto.TransportDtos.TransportSettingsResponse;
import zelisline.ub.transport.domain.TransportSettings;
import zelisline.ub.transport.repository.TransportSettingsRepository;

/**
 * How one transport business runs (transport scope §4): when its service day starts, what a crew is
 * measured against, whether a declared collection needs verification, whether an expired document
 * blocks a dispatch, and its default category.
 *
 * <p>A business with no row has none of them saved, which is how every transport tenant starts. The
 * row is created on the first write, inside the same transaction, so nothing has to be seeded at
 * signup and a first read never 404s.
 */
@Service
@RequiredArgsConstructor
public class TransportSettingsService {

    private static final Logger log = LoggerFactory.getLogger(TransportSettingsService.class);

    private static final BigDecimal MAX_TARGET = new BigDecimal("10000000");
    private static final BigDecimal MAX_PERCENT = new BigDecimal("100");

    private final TransportSettingsRepository repository;
    private final TransportGate gate;
    private final AuditEventPublisher auditEventPublisher;
    private final AuditEventBuilder auditEventBuilder;

    /** The saved settings, or a blank set for a business that has saved none. Never null, never saved. */
    @Transactional(readOnly = true)
    public TransportSettings get(String businessId) {
        return repository.findById(businessId).orElseGet(() -> {
            TransportSettings blank = new TransportSettings();
            blank.setBusinessId(businessId);
            return blank;
        });
    }

    @Transactional(readOnly = true)
    public TransportSettingsResponse read(String businessId) {
        gate.requireEnabled(businessId);
        return toResponse(get(businessId));
    }

    /** A null field leaves that setting as it is; an empty category clears it. */
    @Transactional
    public TransportSettingsResponse update(String businessId, String userId, TransportSettingsRequest request) {
        gate.requireEnabled(businessId);
        TransportSettings settings = get(businessId);
        TransportSettingsResponse before = toResponse(settings);

        if (request.dayStartsAtMinute() != null) {
            settings.setDayStartsAtMinute(request.dayStartsAtMinute());
        }
        if (request.targetModel() != null) {
            settings.setTargetModel(request.targetModel());
        }
        if (request.defaultCrewTarget() != null) {
            settings.setDefaultCrewTarget(money(request.defaultCrewTarget(), MAX_TARGET, "crew target"));
        }
        if (request.defaultCrewCommissionPercent() != null) {
            BigDecimal percent = money(request.defaultCrewCommissionPercent(), MAX_PERCENT, "crew commission");
            settings.setDefaultCrewCommissionPercent(percent == null ? null
                    : percent.setScale(2, RoundingMode.HALF_UP));
        }
        if (request.collectionsRequireVerification() != null) {
            settings.setCollectionsRequireVerification(request.collectionsRequireVerification());
        }
        if (request.blockDispatchOnExpiredDocument() != null) {
            settings.setBlockDispatchOnExpiredDocument(request.blockDispatchOnExpiredDocument());
        }
        if (request.documentWarningDays() != null) {
            settings.setDocumentWarningDays(request.documentWarningDays());
        }
        if (request.defaultTransportCategory() != null) {
            settings.setDefaultTransportCategory(
                    request.defaultTransportCategory().isBlank() ? null : request.defaultTransportCategory());
        }

        // Note: the very first save inserts this business's row. A concurrent first save (a
        // double-tapped Save) can lose the race on the primary key and surface a 500; the UI disables
        // the button while saving. Settings are not money, so this is accepted for now rather than
        // adding an upsert path the rest of the codebase does not use.
        TransportSettingsResponse after = toResponse(repository.save(settings));
        audit(businessId, userId, before, after);
        return after;
    }

    private void audit(String businessId, String userId, TransportSettingsResponse before, TransportSettingsResponse after) {
        if (before.equals(after)) {
            return;
        }
        try {
            auditEventPublisher.publish(auditEventBuilder
                    .builder(AuditEventCategory.SYSTEM, AuditEventTypes.TRANSPORT_SETTINGS_UPDATED,
                            AuditEventSeverity.INFO)
                    .businessId(businessId)
                    .actor(userId, AuditEventActorType.USER)
                    .target("transport_settings", businessId)
                    .source("transport")
                    .oldState(before)
                    .newState(after)
                    .build());
        } catch (Exception ex) {
            log.warn("Failed to audit transport settings change business={}: {}", businessId, ex.toString());
        }
    }

    /** Zero means "none" for a target or a commission, and is stored as null so nothing divides by it. */
    private static BigDecimal money(BigDecimal value, BigDecimal max, String what) {
        if (value.compareTo(max) > 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Check the " + what);
        }
        return value.signum() <= 0 ? null : value.setScale(2, RoundingMode.HALF_UP);
    }

    private static TransportSettingsResponse toResponse(TransportSettings s) {
        return new TransportSettingsResponse(
                s.getDayStartsAtMinute(),
                s.getTargetModel(),
                s.getDefaultCrewTarget(),
                s.getDefaultCrewCommissionPercent(),
                s.isCollectionsRequireVerification(),
                s.isBlockDispatchOnExpiredDocument(),
                s.getDocumentWarningDays(),
                s.getDefaultTransportCategory());
    }
}
