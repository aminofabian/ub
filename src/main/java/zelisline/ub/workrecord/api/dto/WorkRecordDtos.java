package zelisline.ub.workrecord.api.dto;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** Request and response shapes for the staff work record and references (ADR 0063). */
public final class WorkRecordDtos {

    private WorkRecordDtos() {
    }

    /** What Kiosk recorded about this person's work at this shop. Not editable by them. */
    public record WorkFacts(
            String name,
            String email,
            String phone,
            String shopName,
            String branchName,
            String roleName,
            String title,
            LocalDate startDate,
            boolean stillWorking,
            long shiftsWorked
    ) {
    }

    public record ExperienceItem(
            @Size(max = 120) String role,
            @Size(max = 120) String place,
            @Size(max = 20) String from,
            @Size(max = 20) String to,
            @Size(max = 500) String notes
    ) {
    }

    public record EducationItem(
            @Size(max = 160) String course,
            @Size(max = 160) String school,
            @Size(max = 20) String year
    ) {
    }

    public record WorkProfileResponse(
            WorkFacts facts,
            String headline,
            String summary,
            List<String> skills,
            List<ExperienceItem> experience,
            List<EducationItem> education,
            Instant updatedAt
    ) {
    }

    public record UpdateWorkProfileRequest(
            @Size(max = 160) String headline,
            @Size(max = 2000) String summary,
            @Size(max = 20) List<@Size(max = 40) String> skills,
            @Size(max = 10) List<@Valid ExperienceItem> experience,
            @Size(max = 10) List<@Valid EducationItem> education
    ) {
    }

    public record RefereeCandidate(String userId, String name, String roleName) {
    }

    public record RequestReferenceRequest(
            @NotBlank @Size(max = 36) String refereeUserId,
            @Size(max = 500) String note
    ) {
    }

    public record IncludeOnCvRequest(Boolean includeOnCv) {
    }

    /** One of my references. Contact details only when the referee agreed to share them. */
    public record MyReferenceResponse(
            String id,
            String refereeUserId,
            String refereeName,
            String refereeTitle,
            String status,
            String requestNote,
            String referenceText,
            boolean shareContact,
            String refereePhone,
            String refereeEmail,
            boolean includeOnCv,
            Instant requestedAt,
            Instant respondedAt
    ) {
    }

    /** A request addressed to me as referee. */
    public record ReferenceRequestResponse(
            String id,
            String staffUserId,
            String staffName,
            String staffRoleName,
            LocalDate staffStartDate,
            long staffShiftsWorked,
            String status,
            String requestNote,
            String referenceText,
            String refereeTitle,
            boolean shareContact,
            Instant requestedAt,
            Instant respondedAt
    ) {
    }

    public record WriteReferenceRequest(
            @NotBlank @Size(min = 20, max = 3000) String text,
            @Size(max = 120) String refereeTitle,
            Boolean shareContact
    ) {
    }
}
