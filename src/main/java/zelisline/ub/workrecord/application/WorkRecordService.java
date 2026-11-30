package zelisline.ub.workrecord.application;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import lombok.RequiredArgsConstructor;
import zelisline.ub.identity.application.StaffPhoneRequestService;
import zelisline.ub.identity.domain.Role;
import zelisline.ub.identity.domain.User;
import zelisline.ub.identity.domain.UserStatus;
import zelisline.ub.identity.repository.RoleRepository;
import zelisline.ub.identity.repository.UserRepository;
import zelisline.ub.notifications.NotificationTypes;
import zelisline.ub.notifications.application.NotificationService;
import zelisline.ub.notifications.application.NotificationTemplateRenderer;
import zelisline.ub.payroll.domain.EmploymentStatus;
import zelisline.ub.payroll.domain.StaffProfile;
import zelisline.ub.payroll.repository.StaffProfileRepository;
import zelisline.ub.tenancy.domain.Branch;
import zelisline.ub.tenancy.domain.Business;
import zelisline.ub.tenancy.repository.BranchRepository;
import zelisline.ub.tenancy.repository.BusinessRepository;
import zelisline.ub.workrecord.api.dto.WorkRecordDtos.EducationItem;
import zelisline.ub.workrecord.api.dto.WorkRecordDtos.ExperienceItem;
import zelisline.ub.workrecord.api.dto.WorkRecordDtos.MyReferenceResponse;
import zelisline.ub.workrecord.api.dto.WorkRecordDtos.RefereeCandidate;
import zelisline.ub.workrecord.api.dto.WorkRecordDtos.ReferenceRequestResponse;
import zelisline.ub.workrecord.api.dto.WorkRecordDtos.UpdateWorkProfileRequest;
import zelisline.ub.workrecord.api.dto.WorkRecordDtos.WorkFacts;
import zelisline.ub.workrecord.api.dto.WorkRecordDtos.WorkProfileResponse;
import zelisline.ub.workrecord.domain.StaffCvProfile;
import zelisline.ub.workrecord.domain.StaffReference;
import zelisline.ub.workrecord.repository.StaffCvProfileRepository;
import zelisline.ub.workrecord.repository.StaffReferenceRepository;

/**
 * A staff member's private work record and the references they ask for (ADR 0063). Facts come
 * from Kiosk; the rest is theirs. Referees are owners/admins of the same shop (users.update).
 */
@Service
@RequiredArgsConstructor
public class WorkRecordService {

    /** Who may be asked for a reference: the people who manage staff at this shop. */
    public static final String REFEREE_PERMISSION = StaffPhoneRequestService.APPROVE_PERMISSION;
    /** After a decline, the same referee is not asked again for this long. */
    private static final java.time.Duration REASK_AFTER_DECLINE = java.time.Duration.ofDays(30);
    private static final ZoneId NAIROBI = ZoneId.of("Africa/Nairobi");
    private static final List<String> VISIBLE_TO_STAFF = List.of(
            StaffReference.STATUS_REQUESTED, StaffReference.STATUS_WRITTEN, StaffReference.STATUS_DECLINED);
    private static final List<String> OPEN_FOR_REFEREE = List.of(
            StaffReference.STATUS_REQUESTED, StaffReference.STATUS_WRITTEN);
    private static final Logger log = LoggerFactory.getLogger(WorkRecordService.class);

    private final StaffCvProfileRepository cvRepository;
    private final StaffReferenceRepository referenceRepository;
    private final UserRepository userRepository;
    private final RoleRepository roleRepository;
    private final StaffProfileRepository staffProfileRepository;
    private final BusinessRepository businessRepository;
    private final BranchRepository branchRepository;
    private final NotificationService notificationService;
    private final NotificationTemplateRenderer templateRenderer;
    private final ObjectMapper objectMapper;

    // —— Work record ——

    @Transactional(readOnly = true)
    public WorkProfileResponse getWorkProfile(String businessId, String userId) {
        User user = requireUser(businessId, userId);
        Optional<StaffCvProfile> cv = cvRepository.findByBusinessIdAndUserId(businessId, userId);
        return new WorkProfileResponse(
                facts(businessId, user),
                cv.map(StaffCvProfile::getHeadline).orElse(null),
                cv.map(StaffCvProfile::getSummary).orElse(null),
                readList(cv.map(StaffCvProfile::getSkillsJson).orElse(null), new TypeReference<List<String>>() { }),
                readList(cv.map(StaffCvProfile::getExperienceJson).orElse(null),
                        new TypeReference<List<ExperienceItem>>() { }),
                readList(cv.map(StaffCvProfile::getEducationJson).orElse(null),
                        new TypeReference<List<EducationItem>>() { }),
                cv.map(StaffCvProfile::getUpdatedAt).orElse(null));
    }

    @Transactional
    public WorkProfileResponse updateWorkProfile(String businessId, String userId, UpdateWorkProfileRequest body) {
        requireUser(businessId, userId);
        StaffCvProfile cv = cvRepository.findByBusinessIdAndUserId(businessId, userId).orElseGet(() -> {
            StaffCvProfile fresh = new StaffCvProfile();
            fresh.setBusinessId(businessId);
            fresh.setUserId(userId);
            return fresh;
        });
        cv.setHeadline(blankToNull(body.headline()));
        cv.setSummary(blankToNull(body.summary()));
        cv.setSkillsJson(writeList(cleanSkills(body.skills())));
        cv.setExperienceJson(writeList(body.experience() == null ? List.of()
                : body.experience().stream().filter(e -> e != null
                        && (notBlank(e.role()) || notBlank(e.place()))).toList()));
        cv.setEducationJson(writeList(body.education() == null ? List.of()
                : body.education().stream().filter(e -> e != null
                        && (notBlank(e.course()) || notBlank(e.school()))).toList()));
        cvRepository.save(cv);
        return getWorkProfile(businessId, userId);
    }

    private WorkFacts facts(String businessId, User user) {
        Optional<StaffProfile> profile = staffProfileRepository.findByBusinessIdAndUserId(businessId, user.getId());
        String shopName = businessRepository.findById(businessId).map(Business::getName).orElse(null);
        String branchName = user.getBranchId() == null ? null
                : branchRepository.findByIdAndBusinessIdAndDeletedAtIsNull(user.getBranchId(), businessId)
                        .map(Branch::getName).orElse(null);
        String roleName = roleRepository.findById(user.getRoleId()).map(Role::getName).orElse(null);
        LocalDate start = profile.map(StaffProfile::getStartDate).orElse(null);
        if (start == null && user.getCreatedAt() != null) {
            start = LocalDate.ofInstant(user.getCreatedAt(), NAIROBI);
        }
        boolean stillWorking = profile.map(p -> !EmploymentStatus.TERMINATED.equals(p.getEmploymentStatus()))
                .orElse(true);
        return new WorkFacts(
                displayName(user, profile.orElse(null)),
                user.getEmail(),
                user.getPhone(),
                shopName,
                branchName,
                roleName,
                profile.map(StaffProfile::getTitle).orElse(null),
                start,
                stillWorking,
                cvRepository.countShiftsOpenedBy(businessId, user.getId()));
    }

    // —— References: the staff member's side ——

    @Transactional(readOnly = true)
    public List<RefereeCandidate> refereeCandidates(String businessId, String userId) {
        List<RefereeCandidate> out = new ArrayList<>();
        for (String id : userRepository.findIdsWithPermission(businessId, REFEREE_PERMISSION)) {
            if (id.equals(userId)) {
                continue;
            }
            userRepository.findById(id)
                    .filter(u -> businessId.equals(u.getBusinessId()) && u.getDeletedAt() == null)
                    .ifPresent(u -> out.add(new RefereeCandidate(
                            u.getId(),
                            u.getName(),
                            roleRepository.findById(u.getRoleId()).map(Role::getName).orElse(null))));
        }
        return out;
    }

    @Transactional(readOnly = true)
    public List<MyReferenceResponse> myReferences(String businessId, String userId) {
        return referenceRepository
                .findByBusinessIdAndUserIdAndStatusInOrderByRequestedAtDesc(businessId, userId, VISIBLE_TO_STAFF)
                .stream()
                .map(r -> toMine(businessId, r))
                .toList();
    }

    @Transactional
    public MyReferenceResponse requestReference(String businessId, String userId, String refereeUserId, String note) {
        User staff = requireUser(businessId, userId);
        String refereeId = refereeUserId.trim();
        if (refereeId.equals(userId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Ask someone else for a reference");
        }
        if (!userRepository.findIdsWithPermission(businessId, REFEREE_PERMISSION).contains(refereeId)) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "Choose an owner or admin of this shop as your referee");
        }
        if (referenceRepository.existsByBusinessIdAndUserIdAndRefereeUserIdAndStatus(
                businessId, userId, refereeId, StaffReference.STATUS_REQUESTED)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "You already asked them. Wait for their answer");
        }
        if (referenceRepository.existsByBusinessIdAndUserIdAndRefereeUserIdAndStatusAndRespondedAtAfter(
                businessId, userId, refereeId, StaffReference.STATUS_DECLINED,
                Instant.now().minus(REASK_AFTER_DECLINE))) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT, "They declined recently. Ask someone else, or try again next month");
        }
        StaffReference row = new StaffReference();
        row.setBusinessId(businessId);
        row.setUserId(userId);
        row.setRefereeUserId(refereeId);
        row.setStatus(StaffReference.STATUS_REQUESTED);
        row.setRequestNote(blankToNull(note));
        referenceRepository.save(row);

        Map<String, String> vars = new LinkedHashMap<>();
        vars.put("staffName", displayName(staff, null));
        vars.put("shopName", shopName(businessId));
        notify(businessId, refereeId, NotificationTypes.STAFF_REFERENCE_REQUESTED, row.getId(), vars,
                "/users?references=1");
        return toMine(businessId, row);
    }

    @Transactional
    public MyReferenceResponse setIncludeOnCv(String businessId, String userId, String referenceId, boolean include) {
        StaffReference row = requireOwn(businessId, userId, referenceId);
        if (include && !StaffReference.STATUS_WRITTEN.equals(row.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Only a written reference can go on your CV");
        }
        row.setIncludeOnCv(include);
        referenceRepository.save(row);
        return toMine(businessId, row);
    }

    @Transactional
    public void withdraw(String businessId, String userId, String referenceId) {
        StaffReference row = requireOwn(businessId, userId, referenceId);
        row.setStatus(StaffReference.STATUS_WITHDRAWN);
        row.setIncludeOnCv(false);
        referenceRepository.save(row);
    }

    // —— References: the referee's side ——

    @Transactional(readOnly = true)
    public List<ReferenceRequestResponse> requestsForReferee(String businessId, String refereeUserId) {
        return referenceRepository
                .findByBusinessIdAndRefereeUserIdAndStatusInOrderByRequestedAtDesc(
                        businessId, refereeUserId, OPEN_FOR_REFEREE)
                .stream()
                .map(r -> toRefereeView(businessId, r))
                .toList();
    }

    @Transactional
    public ReferenceRequestResponse write(
            String businessId,
            String refereeUserId,
            String referenceId,
            String text,
            String refereeTitle,
            boolean shareContact
    ) {
        StaffReference row = requireAddressedTo(businessId, refereeUserId, referenceId);
        if (!OPEN_FOR_REFEREE.contains(row.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This request is closed");
        }
        User referee = requireUser(businessId, refereeUserId);
        String trimmed = text == null ? "" : text.trim();
        if (trimmed.length() < 20) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Write at least a sentence or two");
        }
        boolean edit = StaffReference.STATUS_WRITTEN.equals(row.getStatus());
        row.setStatus(StaffReference.STATUS_WRITTEN);
        row.setReferenceText(trimmed);
        if (edit) {
            // The staff member must see the new text before it goes back on their CV.
            row.setIncludeOnCv(false);
        }
        row.setRefereeTitle(blankToNull(refereeTitle));
        row.setRefereeName(displayName(referee, null));
        row.setShareContact(shareContact);
        row.setRespondedAt(Instant.now());
        referenceRepository.save(row);

        Map<String, String> vars = new LinkedHashMap<>();
        vars.put("refereeName", row.getRefereeName());
        vars.put("shopName", shopName(businessId));
        notify(businessId, row.getUserId(), NotificationTypes.STAFF_REFERENCE_WRITTEN,
                row.getId() + ":" + row.getRespondedAt().toEpochMilli(), vars, "/my-profile?tab=cv");
        return toRefereeView(businessId, row);
    }

    @Transactional
    public void decline(String businessId, String refereeUserId, String referenceId) {
        StaffReference row = requireAddressedTo(businessId, refereeUserId, referenceId);
        if (!StaffReference.STATUS_REQUESTED.equals(row.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This request was already answered");
        }
        row.setStatus(StaffReference.STATUS_DECLINED);
        row.setRespondedAt(Instant.now());
        referenceRepository.save(row);
    }

    // —— Helpers ——

    private MyReferenceResponse toMine(String businessId, StaffReference r) {
        Optional<User> referee = userRepository.findById(r.getRefereeUserId())
                .filter(u -> businessId.equals(u.getBusinessId()) && u.getDeletedAt() == null);
        String name = r.getRefereeName() != null ? r.getRefereeName()
                : referee.map(u -> displayName(u, null)).orElse(null);
        boolean written = StaffReference.STATUS_WRITTEN.equals(r.getStatus());
        boolean share = written && r.isShareContact();
        return new MyReferenceResponse(
                r.getId(),
                r.getRefereeUserId(),
                name,
                r.getRefereeTitle(),
                r.getStatus(),
                r.getRequestNote(),
                written ? r.getReferenceText() : null,
                share,
                share ? referee.map(User::getPhone).orElse(null) : null,
                share ? referee.map(User::getEmail).orElse(null) : null,
                written && r.isIncludeOnCv(),
                r.getRequestedAt(),
                r.getRespondedAt());
    }

    private ReferenceRequestResponse toRefereeView(String businessId, StaffReference r) {
        Optional<User> staff = userRepository.findById(r.getUserId())
                .filter(u -> businessId.equals(u.getBusinessId()));
        Optional<StaffProfile> profile = staffProfileRepository.findByBusinessIdAndUserId(businessId, r.getUserId());
        LocalDate start = profile.map(StaffProfile::getStartDate)
                .orElse(staff.map(User::getCreatedAt).filter(Objects::nonNull)
                        .map(i -> LocalDate.ofInstant(i, NAIROBI)).orElse(null));
        return new ReferenceRequestResponse(
                r.getId(),
                r.getUserId(),
                staff.map(u -> displayName(u, profile.orElse(null))).orElse("Former staff"),
                staff.flatMap(u -> roleRepository.findById(u.getRoleId())).map(Role::getName).orElse(null),
                start,
                cvRepository.countShiftsOpenedBy(businessId, r.getUserId()),
                r.getStatus(),
                r.getRequestNote(),
                r.getReferenceText(),
                r.getRefereeTitle(),
                r.isShareContact(),
                r.getRequestedAt(),
                r.getRespondedAt());
    }

    private StaffReference requireOwn(String businessId, String userId, String referenceId) {
        return referenceRepository.findByIdAndBusinessId(referenceId, businessId)
                .filter(r -> userId.equals(r.getUserId()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Reference not found"));
    }

    private StaffReference requireAddressedTo(String businessId, String refereeUserId, String referenceId) {
        return referenceRepository.findByIdAndBusinessId(referenceId, businessId)
                .filter(r -> refereeUserId.equals(r.getRefereeUserId()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Request not found"));
    }

    private User requireUser(String businessId, String userId) {
        return userRepository.findById(userId)
                .filter(u -> businessId.equals(u.getBusinessId()) && u.getDeletedAt() == null)
                .filter(u -> u.statusAsEnum() == UserStatus.ACTIVE)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "User not found"));
    }

    private void notify(
            String businessId,
            String recipientId,
            String type,
            String referenceId,
            Map<String, String> vars,
            String actionUrl
    ) {
        try {
            NotificationTemplateRenderer.RenderedNotification rendered =
                    templateRenderer.render(businessId, type, vars);
            Map<String, Object> payload = new LinkedHashMap<>(vars);
            payload.put("title", rendered.title());
            payload.put("body", rendered.body());
            payload.put("referenceId", referenceId.split(":")[0]);
            payload.put("actionUrl", actionUrl);
            notificationService.tryInsertDedupeForUser(
                    businessId,
                    recipientId,
                    type,
                    type + ":" + referenceId + ":" + recipientId,
                    rendered.category(),
                    rendered.priority(),
                    objectMapper.writeValueAsString(payload));
        } catch (JsonProcessingException ex) {
            log.warn("Reference {} saved but {} was not sent: {}", referenceId, type, ex.toString());
        }
    }

    private String shopName(String businessId) {
        return businessRepository.findById(businessId)
                .map(Business::getName)
                .filter(n -> n != null && !n.isBlank())
                .orElse("the shop");
    }

    private static String displayName(User user, StaffProfile profile) {
        if (profile != null && notBlank(profile.getDisplayName())) {
            return profile.getDisplayName().trim();
        }
        if (notBlank(user.getName())) {
            return user.getName().trim();
        }
        return notBlank(user.getEmail()) ? user.getEmail().trim() : "Staff member";
    }

    private static List<String> cleanSkills(List<String> skills) {
        if (skills == null) {
            return List.of();
        }
        return skills.stream()
                .filter(Objects::nonNull)
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .distinct()
                .toList();
    }

    private <T> List<T> readList(String json, TypeReference<List<T>> type) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            List<T> list = objectMapper.readValue(json, type);
            return list == null ? List.of() : list;
        } catch (JsonProcessingException ex) {
            log.warn("Unreadable work record list ({})", ex.getClass().getSimpleName());
            return List.of();
        }
    }

    private String writeList(List<?> list) {
        try {
            return objectMapper.writeValueAsString(list == null ? List.of() : list);
        } catch (JsonProcessingException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Could not save that list");
        }
    }

    private static boolean notBlank(String s) {
        return s != null && !s.isBlank();
    }

    private static String blankToNull(String s) {
        return notBlank(s) ? s.trim() : null;
    }
}
