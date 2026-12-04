package zelisline.ub.till.application;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import lombok.RequiredArgsConstructor;
import zelisline.ub.identity.domain.User;
import zelisline.ub.identity.repository.UserRepository;
import zelisline.ub.tenancy.domain.Branch;
import zelisline.ub.tenancy.repository.BranchRepository;
import zelisline.ub.till.api.dto.ReportTillPrinterStatusRequest;
import zelisline.ub.till.domain.TillPrinterStatus;
import zelisline.ub.till.repository.TillPrinterStatusRepository;

/**
 * Receipt-printer status per browser till (ADR 0065). The Cashier reports after
 * a print or a printer pick; the super-admin console reads it.
 *
 * <p>Reports are latest-state upserts, so a duplicate is harmless. A report older
 * than the stored one (replayed late, or from a till whose clock runs behind)
 * only moves the last-printed / last-failed times forward; it never replaces
 * the current outcome.
 */
@Service
@RequiredArgsConstructor
public class TillPrinterStatusService {

    public static final int DEFAULT_SUMMARY_DAYS = 90;
    private static final int MAX_DAYS = 365;
    private static final int MAX_FAILURE = 191;
    private static final Pattern DEVICE_KEY_PATTERN = Pattern.compile("^[A-Za-z0-9._-]{8,64}$");
    private static final Set<String> FAILING = Set.of("failed", "bridge_down");

    private final TillPrinterStatusRepository repository;
    private final BranchRepository branchRepository;
    private final UserRepository userRepository;

    /** Per-till state as the console shows it. */
    public record TillPrinterRow(
            String deviceKey,
            String branchId,
            String branchName,
            String lastUserId,
            String lastUserName,
            String connection,
            String printerName,
            String bridgeVersion,
            String bridgePlatform,
            String lastOutcome,
            String lastFailure,
            Instant reportedAt,
            Instant lastPrintedAt,
            Instant lastFailedAt) {}

    /** Per-business counts of tills by their latest outcome. */
    public record TillPrinterTotals(
            String businessId,
            int tills,
            int printing,
            int failing,
            int configured,
            int noPrinter,
            Instant lastPrintedAt) {}

    @Transactional
    public void report(
            String businessId,
            String userId,
            String headerDeviceKey,
            String branchId,
            ReportTillPrinterStatusRequest request
    ) {
        String deviceKey = headerDeviceKey == null ? "" : headerDeviceKey.trim();
        if (!DEVICE_KEY_PATTERN.matcher(deviceKey).matches()) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, TillDeviceService.TILL_DEVICE_HEADER + " is required");
        }
        String branch = blankToNull(branchId);
        if (branch != null) {
            branchRepository
                    .findByIdAndBusinessIdAndDeletedAtIsNull(branch, businessId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Branch not found"));
        }

        Instant now = Instant.now();
        Instant at = request.reportedAt().isAfter(now) ? now : request.reportedAt();
        String outcome = request.outcome();

        TillPrinterStatus row = repository
                .findByBusinessIdAndDeviceKey(businessId, deviceKey)
                .orElseGet(() -> {
                    TillPrinterStatus fresh = new TillPrinterStatus();
                    fresh.setBusinessId(businessId);
                    fresh.setDeviceKey(deviceKey);
                    return fresh;
                });

        if ("printed".equals(outcome)) {
            row.setLastPrintedAt(later(row.getLastPrintedAt(), at));
        } else if (FAILING.contains(outcome)) {
            row.setLastFailedAt(later(row.getLastFailedAt(), at));
        }

        boolean stale = row.getReportedAt() != null && at.isBefore(row.getReportedAt());
        if (!stale) {
            row.setReportedAt(at);
            row.setLastOutcome(outcome);
            row.setConnectionType(request.connection());
            row.setPrinterName("none".equals(request.connection()) ? null : blankToNull(request.printerName()));
            row.setPrinterPort("network".equals(request.connection()) ? request.printerPort() : null);
            row.setLastFailure("failed".equals(outcome) ? truncate(blankToNull(request.failure())) : null);
            row.setLastUserId(userId);
            if (branch != null) {
                row.setBranchId(branch);
            }
            // A report without bridge details (no printer chosen) keeps the last known ones.
            if (blankToNull(request.bridgeVersion()) != null) {
                row.setBridgeVersion(request.bridgeVersion().trim());
            }
            if (blankToNull(request.bridgePlatform()) != null) {
                row.setBridgePlatform(request.bridgePlatform().trim());
            }
        }
        repository.save(row);
    }

    /** Every till of one business, most recent report first. */
    @Transactional(readOnly = true)
    public List<TillPrinterRow> listFor(String businessId) {
        List<TillPrinterStatus> rows = repository.findByBusinessIdOrderByReportedAtDesc(businessId);
        Map<String, String> branchNames = new HashMap<>();
        for (String id : rows.stream().map(TillPrinterStatus::getBranchId).filter(b -> b != null).collect(Collectors.toSet())) {
            branchRepository.findByIdAndBusinessIdAndDeletedAtIsNull(id, businessId)
                    .map(Branch::getName)
                    .ifPresent(name -> branchNames.put(id, name));
        }
        Map<String, String> userNames = userRepository
                .findAllById(rows.stream().map(TillPrinterStatus::getLastUserId).filter(u -> u != null).collect(Collectors.toSet()))
                .stream()
                .filter(u -> businessId.equals(u.getBusinessId()))
                .collect(Collectors.toMap(User::getId, TillPrinterStatusService::displayName, (a, b) -> a));
        return rows.stream()
                .map(r -> new TillPrinterRow(
                        r.getDeviceKey(),
                        r.getBranchId(),
                        branchNames.get(r.getBranchId()),
                        r.getLastUserId(),
                        userNames.get(r.getLastUserId()),
                        r.getConnectionType(),
                        r.getPrinterName(),
                        r.getBridgeVersion(),
                        r.getBridgePlatform(),
                        r.getLastOutcome(),
                        r.getLastFailure(),
                        r.getReportedAt(),
                        r.getLastPrintedAt(),
                        r.getLastFailedAt()))
                .toList();
    }

    /** Counts per business over tills that reported in the last {@code days}. */
    @Transactional(readOnly = true)
    public List<TillPrinterTotals> totals(int days) {
        Instant since = Instant.now().minus(clampDays(days), ChronoUnit.DAYS);
        Map<String, List<TillPrinterStatus>> byBusiness = repository.findByReportedAtGreaterThanEqual(since)
                .stream()
                .collect(Collectors.groupingBy(TillPrinterStatus::getBusinessId));
        List<TillPrinterTotals> out = new ArrayList<>(byBusiness.size());
        byBusiness.forEach((businessId, rows) -> {
            int printing = 0;
            int failing = 0;
            int configured = 0;
            int noPrinter = 0;
            Instant lastPrinted = null;
            for (TillPrinterStatus r : rows) {
                switch (r.getLastOutcome()) {
                    case "printed" -> printing++;
                    case "failed", "bridge_down" -> failing++;
                    case "configured" -> configured++;
                    case "no_printer" -> noPrinter++;
                    default -> { }
                }
                lastPrinted = later(lastPrinted, r.getLastPrintedAt());
            }
            out.add(new TillPrinterTotals(businessId, rows.size(), printing, failing, configured, noPrinter, lastPrinted));
        });
        return out;
    }

    public static int clampDays(Integer days) {
        if (days == null) {
            return DEFAULT_SUMMARY_DAYS;
        }
        return Math.min(Math.max(days, 1), MAX_DAYS);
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

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static String truncate(String s) {
        return s == null || s.length() <= MAX_FAILURE ? s : s.substring(0, MAX_FAILURE);
    }

    private static String displayName(User user) {
        String name = user.getName();
        return name != null && !name.isBlank() ? name.trim() : user.getEmail();
    }
}
