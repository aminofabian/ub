package zelisline.ub.identity.application;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import lombok.RequiredArgsConstructor;
import zelisline.ub.identity.api.dto.SaTenantDeviceResponse;
import zelisline.ub.identity.api.dto.SaTenantDeviceSummaryResponse;
import zelisline.ub.identity.domain.User;
import zelisline.ub.identity.repository.UserRepository;
import zelisline.ub.identity.repository.UserSessionRepository;
import zelisline.ub.identity.repository.UserSessionRepository.DeviceUsageRow;

/**
 * Which devices each tenant's users sign in from, for the super-admin console.
 * Read-only over {@code user_sessions}: every sign-in stores the caller's
 * {@code User-Agent}, and a refresh overwrites it with the latest one.
 *
 * <p>Includes super-admin impersonation sessions (nothing on the session row
 * marks them), so an operator who signed in as the tenant shows up as one of
 * the tenant's devices.
 */
@Service
@RequiredArgsConstructor
public class SaTenantDeviceService {

    public static final int DEFAULT_DAYS = 30;
    private static final int MAX_DAYS = 365;

    private final UserSessionRepository userSessionRepository;
    private final UserRepository userRepository;

    /** Per tenant: how many users signed in with each kind of device. */
    @Transactional(readOnly = true)
    public List<SaTenantDeviceSummaryResponse> summary(int days) {
        Map<String, Map<DeviceClassifier.Kind, Set<String>>> users = new HashMap<>();
        Map<String, Instant> lastSeen = new HashMap<>();
        for (DeviceUsageRow row : userSessionRepository.findDeviceUsageSince(since(days))) {
            DeviceClassifier.Kind kind = DeviceClassifier.classify(row.getUserAgent()).kind();
            users.computeIfAbsent(row.getBusinessId(), id -> new HashMap<>())
                    .computeIfAbsent(kind, k -> new HashSet<>())
                    .add(row.getUserId());
            lastSeen.merge(row.getBusinessId(), row.getLastSeenAt(), SaTenantDeviceService::later);
        }
        List<SaTenantDeviceSummaryResponse> out = new ArrayList<>(users.size());
        users.forEach((businessId, byKind) -> {
            Map<String, Integer> counts = new LinkedHashMap<>();
            for (DeviceClassifier.Kind kind : DeviceClassifier.Kind.values()) {
                Set<String> ids = byKind.get(kind);
                if (ids != null) {
                    counts.put(kind.wire(), ids.size());
                }
            }
            out.add(new SaTenantDeviceSummaryResponse(businessId, counts, lastSeen.get(businessId)));
        });
        return out;
    }

    /**
     * One row per user and device (kind + OS + browser), newest first. The
     * caller must have checked that the business exists.
     */
    @Transactional(readOnly = true)
    public List<SaTenantDeviceResponse> devicesFor(String businessId, int days) {
        Map<DeviceKey, Acc> merged = new LinkedHashMap<>();
        for (DeviceUsageRow row : userSessionRepository.findDeviceUsageForBusinessSince(businessId, since(days))) {
            DeviceClassifier.Device device = DeviceClassifier.classify(row.getUserAgent());
            DeviceKey key = new DeviceKey(row.getUserId(), device);
            merged.computeIfAbsent(key, k -> new Acc()).add(row);
        }
        Map<String, String> names = userRepository
                .findAllById(merged.keySet().stream().map(DeviceKey::userId).collect(Collectors.toSet()))
                .stream()
                .filter(u -> businessId.equals(u.getBusinessId()))
                .collect(Collectors.toMap(User::getId, SaTenantDeviceService::displayName, (a, b) -> a));
        return merged.entrySet().stream()
                .map(e -> new SaTenantDeviceResponse(
                        e.getKey().userId(),
                        names.get(e.getKey().userId()),
                        e.getKey().device().kind().wire(),
                        e.getKey().device().os(),
                        e.getKey().device().browser(),
                        e.getValue().firstSeenAt,
                        e.getValue().lastSeenAt,
                        e.getValue().sessions))
                .sorted(Comparator.comparing(SaTenantDeviceResponse::lastSeenAt,
                        Comparator.nullsLast(Comparator.reverseOrder())))
                .toList();
    }

    public static int clampDays(Integer days) {
        if (days == null) {
            return DEFAULT_DAYS;
        }
        return Math.min(Math.max(days, 1), MAX_DAYS);
    }

    private static Instant since(int days) {
        return Instant.now().minus(clampDays(days), ChronoUnit.DAYS);
    }

    private static Instant later(Instant a, Instant b) {
        if (a == null) {
            return b;
        }
        if (b == null) {
            return a;
        }
        return a.isAfter(b) ? a : b;
    }

    private static Instant earlier(Instant a, Instant b) {
        if (a == null) {
            return b;
        }
        if (b == null) {
            return a;
        }
        return a.isBefore(b) ? a : b;
    }

    private static String displayName(User user) {
        String name = user.getName();
        return name != null && !name.isBlank() ? name.trim() : user.getEmail();
    }

    private record DeviceKey(String userId, DeviceClassifier.Device device) {
        DeviceKey {
            Objects.requireNonNull(device);
        }
    }

    private static final class Acc {
        Instant firstSeenAt;
        Instant lastSeenAt;
        long sessions;

        void add(DeviceUsageRow row) {
            firstSeenAt = earlier(firstSeenAt, row.getFirstSeenAt());
            lastSeenAt = later(lastSeenAt, row.getLastSeenAt());
            sessions += row.getSessionCount() == null ? 0 : row.getSessionCount();
        }
    }
}
