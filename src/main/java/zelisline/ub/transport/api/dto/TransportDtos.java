package zelisline.ub.transport.api.dto;

import java.math.BigDecimal;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;

/** The transport API's request and response shapes. Kept beside the controller, like the other modules. */
public final class TransportDtos {

    private TransportDtos() {}

    /**
     * How one transport business runs. {@code collectionsRequireVerification} is on by default:
     * revenue posts on verification, not on a crew's declaration (transport scope §3.3).
     */
    public record TransportSettingsResponse(
            int dayStartsAtMinute,
            /** {@code NONE}, {@code FIXED_DAILY} or {@code PERCENT} — a management control, not a posting. */
            String targetModel,
            /** The daily target when the model is {@code FIXED_DAILY}; null otherwise. */
            BigDecimal defaultCrewTarget,
            /** The crew commission when the model is {@code PERCENT}; null otherwise. */
            BigDecimal defaultCrewCommissionPercent,
            boolean collectionsRequireVerification,
            boolean blockDispatchOnExpiredDocument,
            /** How many days before expiry a paper starts showing as expiring. */
            int documentWarningDays,
            /** {@code MATATU}, {@code TUK_TUK}, {@code COACH}, {@code SCHOOL}, {@code TOUR} or {@code TAXI}. */
            String defaultTransportCategory) {
    }

    /** A null field is left as it is; an empty category clears it. */
    public record TransportSettingsRequest(
            @Min(0) @Max(1439) Integer dayStartsAtMinute,
            @Pattern(regexp = "NONE|FIXED_DAILY|PERCENT") String targetModel,
            @DecimalMin("0") @DecimalMax("10000000") BigDecimal defaultCrewTarget,
            @DecimalMin("0") @DecimalMax("100") BigDecimal defaultCrewCommissionPercent,
            Boolean collectionsRequireVerification,
            Boolean blockDispatchOnExpiredDocument,
            @Min(1) @Max(365) Integer documentWarningDays,
            @Pattern(regexp = "|MATATU|TUK_TUK|COACH|SCHOOL|TOUR|TAXI") String defaultTransportCategory) {
    }

    /** One setup step a transport tenant still has to do before the day's work is possible. */
    public record TransportSetupStep(
            /** Stable machine key: {@code fleet}, {@code routes}, {@code fares} or {@code crew}. */
            String key,
            String label,
            String detail,
            boolean done) {
    }

    /**
     * What stands between the tenant and its first trip. {@code ready} is true only when every step
     * is done; the list is ordered, and the first unfinished step is the one to show.
     */
    public record TransportSetupStatusResponse(boolean ready, java.util.List<TransportSetupStep> steps) {
    }
}
