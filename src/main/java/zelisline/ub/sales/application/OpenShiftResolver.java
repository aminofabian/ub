package zelisline.ub.sales.application;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import lombok.RequiredArgsConstructor;
import zelisline.ub.platform.web.SetupRequiredException;
import zelisline.ub.platform.web.SetupRequirement;
import zelisline.ub.sales.SalesConstants;
import zelisline.ub.sales.domain.Shift;
import zelisline.ub.sales.domain.ShiftTillTransfer;
import zelisline.ub.sales.repository.ShiftRepository;
import zelisline.ub.sales.repository.ShiftTillTransferRepository;
import zelisline.ub.tenancy.application.FeatureFlagService;
import zelisline.ub.till.application.TillDeviceService;
import zelisline.ub.till.repository.TillDeviceRepository;

/**
 * Resolves the open cash-drawer shift for a branch register.
 *
 * <p>When {@code X-Till-Device-Id} is present, uniqueness and lookups are per
 * {@code (business, branch, tillDeviceKey)}. Requests without a till key use the
 * legacy shared branch shift ({@code till_device_key IS NULL}). Lookups with a till
 * key fall back to that shared shift so in-flight legacy opens keep working.
 */
@Service
@RequiredArgsConstructor
public class OpenShiftResolver {

    private static final Pattern DEVICE_KEY_PATTERN =
            Pattern.compile("^[A-Za-z0-9._-]{8,64}$");

    private final ShiftRepository shiftRepository;
    private final ShiftTillTransferRepository shiftTillTransferRepository;
    private final TillDeviceRepository tillDeviceRepository;
    private final FeatureFlagService featureFlagService;

    /**
     * Normalizes a header/body till key. Returns {@code null} when blank.
     * Invalid non-blank keys are rejected.
     */
    public String normalizeTillDeviceKey(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String key = raw.trim();
        if (!DEVICE_KEY_PATTERN.matcher(key).matches()) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Invalid " + TillDeviceService.TILL_DEVICE_HEADER
                            + " (must be 8–64 characters: letters, digits, ._-)");
        }
        return key;
    }

    /**
     * Till key to store on a newly opened shift. When the shop opts into trusted tills
     * ({@code till.require_trusted}) and the branch already has registered devices, the
     * device must be among them. Otherwise any signed-in till may open a shift; the key
     * is still stored so sales stay attributed.
     */
    public String resolveTillKeyForOpen(String businessId, String branchId, String headerKey) {
        String key = normalizeTillDeviceKey(headerKey);
        if (!featureFlagService.isTillRequireTrusted(businessId)) {
            return key;
        }
        if (tillDeviceRepository.existsByBusinessIdAndBranchIdAndRevokedAtIsNull(businessId, branchId)) {
            if (key == null
                    || !tillDeviceRepository.existsByBusinessIdAndBranchIdAndDeviceKeyAndRevokedAtIsNull(
                            businessId, branchId, key)) {
                throw new SetupRequiredException(
                        HttpStatus.FORBIDDEN,
                        SetupRequirement.TILL,
                        TillDeviceService.TILL_DEVICE_NOT_REGISTERED_DETAIL);
            }
        }
        return key;
    }

    /**
     * The failure for a sale (or cart checkout) that found no open shift.
     *
     * <p>A device the branch does not trust cannot open a shift either, so that is reported
     * first: the cashier needs the "register this till" prompt, not an "open a shift" one
     * that would only fail again on the next step.
     *
     * @param reason the human-readable text, kept as it was so older clients that match on
     *               the message keep working
     */
    public SetupRequiredException noOpenShift(
            String businessId, String branchId, String headerKey, String reason) {
        try {
            resolveTillKeyForOpen(businessId, branchId, headerKey);
        } catch (SetupRequiredException untrustedTill) {
            return untrustedTill;
        }
        return new SetupRequiredException(HttpStatus.CONFLICT, SetupRequirement.SHIFT, reason);
    }

    public Optional<Shift> findOpen(String businessId, String branchId, String tillDeviceKey) {
        String key = normalizeTillDeviceKey(tillDeviceKey);
        if (key != null) {
            Optional<Shift> forTill = shiftRepository.findByBusinessIdAndBranchIdAndTillDeviceKeyAndStatus(
                    businessId, branchId, key, SalesConstants.SHIFT_STATUS_OPEN);
            if (forTill.isPresent()) {
                return forTill;
            }
            return shiftRepository.findByBusinessIdAndBranchIdAndTillDeviceKeyIsNullAndStatus(
                    businessId, branchId, SalesConstants.SHIFT_STATUS_OPEN);
        }
        return shiftRepository.findByBusinessIdAndBranchIdAndTillDeviceKeyIsNullAndStatus(
                businessId, branchId, SalesConstants.SHIFT_STATUS_OPEN);
    }

    public Optional<Shift> findOpenForUpdate(String businessId, String branchId, String tillDeviceKey) {
        String key = normalizeTillDeviceKey(tillDeviceKey);
        if (key != null) {
            Optional<Shift> forTill = shiftRepository.findByBusinessIdAndBranchIdAndTillDeviceKeyAndStatusForUpdate(
                    businessId, branchId, key, SalesConstants.SHIFT_STATUS_OPEN);
            if (forTill.isPresent()) {
                return forTill;
            }
            return shiftRepository.findByBusinessIdAndBranchIdAndTillDeviceKeyIsNullAndStatusForUpdate(
                    businessId, branchId, SalesConstants.SHIFT_STATUS_OPEN);
        }
        return shiftRepository.findByBusinessIdAndBranchIdAndTillDeviceKeyIsNullAndStatusForUpdate(
                businessId, branchId, SalesConstants.SHIFT_STATUS_OPEN);
    }

    /**
     * The open shift that was on this till when a sale was rung up, and has since been moved to
     * another device (power cut, broken till). A sale the old till queued offline replays later
     * under its own till id; it belongs on the drawer it was sold into, not on whatever this till
     * has now, and must not fail because this till has nothing open.
     *
     * <p>Empty when there is no sale time, the shift is closed, or the shift was not on this till
     * at that moment. Live sales on the old till after the move never match.
     */
    public Optional<Shift> findMovedAwayAt(
            String businessId, String branchId, String tillDeviceKey, Instant soldAt) {
        String key = normalizeTillDeviceKey(tillDeviceKey);
        if (key == null || soldAt == null) {
            return Optional.empty();
        }
        List<ShiftTillTransfer> moves = shiftTillTransferRepository.findMovesAwayFromTillSince(
                businessId, branchId, key, soldAt, PageRequest.of(0, 1));
        if (moves.isEmpty()) {
            return Optional.empty();
        }
        String shiftId = moves.get(0).getShiftId();
        return shiftRepository.findByIdAndBusinessId(shiftId, businessId)
                .filter(s -> SalesConstants.SHIFT_STATUS_OPEN.equals(s.getStatus()))
                // An old move record must not route a sale onto a till's shift (ADR 0077 S4).
                .filter(s -> !s.isMirrored())
                .filter(s -> branchId.equals(s.getBranchId()))
                .filter(s -> !s.getOpenedAt().isAfter(soldAt))
                .filter(s -> key.equals(tillAt(s, soldAt)));
    }

    /** Row-locked re-read of a shift found by {@link #findMovedAwayAt}; empty once it closed. */
    public Optional<Shift> lockIfStillOpen(String businessId, String shiftId) {
        return shiftRepository.findByIdAndBusinessIdForUpdate(shiftId, businessId)
                .filter(s -> SalesConstants.SHIFT_STATUS_OPEN.equals(s.getStatus()))
                .filter(s -> !s.isMirrored());
    }

    /** Which till a shift sat on at a moment, replaying its moves from the till it opened on. */
    private String tillAt(Shift s, Instant at) {
        List<ShiftTillTransfer> history = shiftTillTransferRepository.findByShiftIdOrderByTransferredAtAsc(s.getId());
        if (history.isEmpty()) {
            return s.getTillDeviceKey();
        }
        String till = history.get(0).getFromTillKey();
        for (ShiftTillTransfer move : history) {
            if (move.getTransferredAt().isAfter(at)) {
                break;
            }
            till = move.getToTillKey();
        }
        return till;
    }

    public boolean hasOpenConflict(String businessId, String branchId, String tillDeviceKey) {
        String key = normalizeTillDeviceKey(tillDeviceKey);
        if (key != null) {
            return shiftRepository
                    .findByBusinessIdAndBranchIdAndTillDeviceKeyAndStatus(
                            businessId, branchId, key, SalesConstants.SHIFT_STATUS_OPEN)
                    .isPresent();
        }
        return shiftRepository
                .findByBusinessIdAndBranchIdAndTillDeviceKeyIsNullAndStatus(
                        businessId, branchId, SalesConstants.SHIFT_STATUS_OPEN)
                .isPresent();
    }

    public static String conflictMessage(String tillDeviceKey) {
        return tillDeviceKey != null && !tillDeviceKey.isBlank()
                ? "Shift already open for this till"
                : "Shift already open for branch";
    }
}
