package zelisline.ub.till.application;

import java.time.Instant;
import java.util.Set;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import lombok.RequiredArgsConstructor;
import zelisline.ub.tenancy.application.FeatureFlagService;
import zelisline.ub.tenancy.repository.BranchRepository;
import zelisline.ub.till.api.dto.PatchTillDeviceRequest;
import zelisline.ub.till.api.dto.RegisterTillDeviceRequest;
import zelisline.ub.till.api.dto.TillDeviceListResponse;
import zelisline.ub.till.api.dto.TillDeviceResponse;
import zelisline.ub.till.domain.TillDevice;
import zelisline.ub.till.repository.TillDeviceRepository;

@Service
@RequiredArgsConstructor
public class TillDeviceService {

    public static final String TILL_DEVICE_HEADER = "X-Till-Device-Id";

    /**
     * RFC 9457 detail when PIN login is blocked because the branch has registered
     * tills and this browser is not among them.
     */
    public static final String TILL_DEVICE_NOT_REGISTERED_DETAIL =
            "This till is not registered for this branch. We asked the shop owner to tap a link and register this computer. Try your PIN again after they do.";

    private static final Pattern DEVICE_KEY_PATTERN =
            Pattern.compile("^[A-Za-z0-9._-]{8,64}$");

    private final TillDeviceRepository tillDeviceRepository;
    private final BranchRepository branchRepository;
    private final FeatureFlagService featureFlagService;

    @Transactional
    public TillDeviceResponse register(
            String businessId,
            String userId,
            String branchId,
            RegisterTillDeviceRequest request,
            String headerDeviceKey
    ) {
        String deviceKey = resolveDeviceKey(request.deviceKey(), headerDeviceKey);
        String label = resolveLabel(request.label(), deviceKey);

        branchRepository
                .findByIdAndBusinessIdAndDeletedAtIsNull(branchId, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Branch not found"));

        TillDevice row = tillDeviceRepository
                .findByBusinessIdAndBranchIdAndDeviceKey(businessId, branchId, deviceKey)
                .orElseGet(TillDevice::new);

        boolean wasRevoked = row.getRevokedAt() != null;
        boolean isNew = row.getId() == null || row.getId().isBlank();

        row.setBusinessId(businessId);
        row.setBranchId(branchId);
        row.setDeviceKey(deviceKey);
        row.setLabel(label);
        if (request.cashierTemplate() != null && !request.cashierTemplate().isBlank()) {
            row.setCashierTemplate(resolveCashierTemplate(request.cashierTemplate()));
        } else if (isNew || row.getCashierTemplate() == null || row.getCashierTemplate().isBlank()) {
            row.setCashierTemplate("shelf");
        }
        row.setRegisteredBy(userId);
        if (isNew || wasRevoked) {
            row.setRegisteredAt(Instant.now());
        }
        row.setRevokedAt(null);
        row.setUpdatedAt(Instant.now());

        return toResponse(tillDeviceRepository.save(row));
    }

    @Transactional(readOnly = true)
    public TillDeviceListResponse list(
            String businessId,
            String branchId,
            boolean includeRevoked
    ) {
        branchRepository
                .findByIdAndBusinessIdAndDeletedAtIsNull(branchId, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Branch not found"));

        List<TillDevice> rows = includeRevoked
                ? tillDeviceRepository.findByBusinessIdAndBranchIdOrderByRegisteredAtDesc(
                        businessId, branchId)
                : tillDeviceRepository.findByBusinessIdAndBranchIdAndRevokedAtIsNullOrderByRegisteredAtDesc(
                        businessId, branchId);

        return new TillDeviceListResponse(rows.stream().map(this::toResponse).toList());
    }

    @Transactional(readOnly = true)
    public TillDeviceResponse findMe(
            String businessId,
            String branchId,
            String headerDeviceKey
    ) {
        String deviceKey = resolveDeviceKey(null, headerDeviceKey);
        branchRepository
                .findByIdAndBusinessIdAndDeletedAtIsNull(branchId, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Branch not found"));
        TillDevice row = tillDeviceRepository
                .findByBusinessIdAndBranchIdAndDeviceKeyAndRevokedAtIsNull(businessId, branchId, deviceKey)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Till device not registered"));
        return toResponse(row);
    }

    @Transactional
    public TillDeviceResponse patch(
            String businessId,
            String id,
            PatchTillDeviceRequest request
    ) {
        TillDevice row = tillDeviceRepository
                .findByIdAndBusinessId(id.trim(), businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Till device not found"));
        if (row.getRevokedAt() != null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Till device not found");
        }
        if (request.cashierTemplate() != null && !request.cashierTemplate().isBlank()) {
            row.setCashierTemplate(resolveCashierTemplate(request.cashierTemplate()));
        }
        row.setUpdatedAt(Instant.now());
        return toResponse(tillDeviceRepository.save(row));
    }

    @Transactional
    public TillDeviceResponse patchMe(
            String businessId,
            String branchId,
            String headerDeviceKey,
            PatchTillDeviceRequest request
    ) {
        String deviceKey = resolveDeviceKey(null, headerDeviceKey);
        TillDevice row = tillDeviceRepository
                .findByBusinessIdAndBranchIdAndDeviceKeyAndRevokedAtIsNull(businessId, branchId, deviceKey)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Till device not registered"));
        return patch(businessId, row.getId(), request);
    }

    @Transactional
    public void revoke(String businessId, String id) {
        int updated = tillDeviceRepository.revoke(id.trim(), businessId, Instant.now());
        if (updated == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Till device not found");
        }
    }

    /** Clear revoke so PIN login works on this computer again. */
    @Transactional
    public TillDeviceResponse reactivate(String businessId, String id, String actorUserId) {
        TillDevice row = tillDeviceRepository
                .findByIdAndBusinessId(id.trim(), businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Till device not found"));
        if (row.getRevokedAt() == null) {
            return toResponse(row);
        }
        row.setRevokedAt(null);
        row.setRegisteredAt(Instant.now());
        if (actorUserId != null && !actorUserId.isBlank()) {
            row.setRegisteredBy(actorUserId.trim());
        }
        row.setUpdatedAt(Instant.now());
        return toResponse(tillDeviceRepository.save(row));
    }

    /**
     * Permissions that mean a person works a till: selling, voiding, refunding, opening or closing
     * a shift, holding carts. The trusted-till rule exists to keep a short PIN from being used to
     * do those things on a device the owner has not approved.
     */
    private static final Set<String> TILL_WORK_PERMISSIONS = Set.of(
            "sales.sell", "sales.refund.create", "sales.void.any", "sales.void.own", "sales.payment.adjust",
            "sales.weighed.refund", "shifts.open", "shifts.close", "shifts.update", "pos.drafts.write");

    /**
     * Whether the trusted-till rule applies to someone holding these permissions. A person who
     * can do none of the till's work (a barber who signs in on their own phone only to see their
     * earnings) is not using a till, so there is no till to register.
     */
    public static boolean worksATill(Collection<String> permissionKeys) {
        if (permissionKeys == null) {
            return true;
        }
        for (String key : permissionKeys) {
            if (key != null && TILL_WORK_PERMISSIONS.contains(key.trim().toLowerCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    /**
     * Opt-in trusted-till policy for PIN login:
     * <ul>
     *   <li>If {@code till.require_trusted} is off → allow (default).</li>
     *   <li>If the branch has <em>no</em> active registered tills → allow.</li>
     *   <li>If it has one or more → require {@code deviceKey} to match an active row.</li>
     * </ul>
     */
    @Transactional(readOnly = true)
    public void assertPinLoginAllowed(String businessId, String branchId, String deviceKey) {
        if (!featureFlagService.isTillRequireTrusted(businessId)) {
            return;
        }
        if (!tillDeviceRepository.existsByBusinessIdAndBranchIdAndRevokedAtIsNull(businessId, branchId)) {
            return;
        }
        String key = deviceKey != null ? deviceKey.trim() : "";
        if (key.isEmpty()
                || !tillDeviceRepository.existsByBusinessIdAndBranchIdAndDeviceKeyAndRevokedAtIsNull(
                        businessId, branchId, key)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, TILL_DEVICE_NOT_REGISTERED_DETAIL);
        }
    }

    static String resolveDeviceKey(String bodyKey, String headerKey) {
        String fromBody = bodyKey != null ? bodyKey.trim() : "";
        String fromHeader = headerKey != null ? headerKey.trim() : "";
        String key = !fromBody.isEmpty() ? fromBody : fromHeader;
        if (key.isEmpty()) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "deviceKey required (body or " + TILL_DEVICE_HEADER + ")"
            );
        }
        if (!DEVICE_KEY_PATTERN.matcher(key).matches()) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "deviceKey must be 8–64 characters (letters, digits, ._-)"
            );
        }
        return key;
    }

    static String resolveLabel(String rawLabel, String deviceKey) {
        String label = rawLabel != null ? rawLabel.trim() : "";
        if (!label.isEmpty()
                && !label.equalsIgnoreCase(deviceKey)
                && !isRawDeviceId(label)) {
            return label.length() > 80 ? label.substring(0, 80) : label;
        }
        String compact = deviceKey.replace("-", "");
        String shortId = compact.length() > 8 ? compact.substring(0, 8) : compact;
        return "Till " + shortId.toLowerCase(Locale.ROOT);
    }

    private static boolean isRawDeviceId(String value) {
        return value.matches("(?i)[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
                || value.matches("(?i)[0-9a-f]{32}");
    }

    static String resolveCashierTemplate(String raw) {
        String value = raw != null ? raw.trim().toLowerCase(Locale.ROOT) : "";
        if (value.isEmpty() || "shelf".equals(value)) {
            return "shelf";
        }
        if ("ledger".equals(value)) {
            return "ledger";
        }
        if ("counter".equals(value)) {
            return "counter";
        }
        if ("tables".equals(value)) {
            // The bar till: one open bill per table, down a side rail.
            return "tables";
        }
        if ("floor".equals(value)) {
            // The queue-and-chairs till of a service business.
            return "floor";
        }
        throw new ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "cashierTemplate must be shelf, ledger, counter, tables, or floor"
        );
    }

    private TillDeviceResponse toResponse(TillDevice entity) {
        String template = entity.getCashierTemplate();
        if (template == null || template.isBlank()) {
            template = "shelf";
        }
        return new TillDeviceResponse(
                entity.getId(),
                entity.getBranchId(),
                entity.getDeviceKey(),
                entity.getLabel(),
                template,
                entity.getRegisteredBy(),
                entity.getRegisteredAt(),
                entity.getRevokedAt()
        );
    }
}
