package zelisline.ub.till.application;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import lombok.RequiredArgsConstructor;
import zelisline.ub.platform.installs.DesktopInstallService;
import zelisline.ub.platform.installs.DesktopInstallService.DesktopPrinterRow;
import zelisline.ub.till.api.dto.SaBusinessPrintersResponse;
import zelisline.ub.till.api.dto.SaPrinterSummaryResponse;
import zelisline.ub.till.application.TillPrinterStatusService.TillPrinterTotals;

/**
 * Super-admin view of tenants' receipt printers (ADR 0065): browser tills from
 * {@code till_printer_status} plus Kiosk Desktop installs from their check-in.
 */
@Service
@RequiredArgsConstructor
public class SaPrinterOverviewService {

    private final TillPrinterStatusService tillPrinterStatusService;
    private final DesktopInstallService desktopInstallService;

    @Transactional(readOnly = true)
    public List<SaPrinterSummaryResponse> summary(int days) {
        int window = TillPrinterStatusService.clampDays(days);
        Map<String, TillPrinterTotals> tills = new HashMap<>();
        for (TillPrinterTotals t : tillPrinterStatusService.totals(window)) {
            tills.put(t.businessId(), t);
        }
        Map<String, int[]> desktop = new HashMap<>();
        Instant since = Instant.now().minus(window, ChronoUnit.DAYS);
        for (DesktopPrinterRow d : desktopInstallService.printersSeenSince(since)) {
            int[] counts = desktop.computeIfAbsent(d.cloudBusinessId(), id -> new int[2]);
            counts[0]++;
            if (Boolean.TRUE.equals(d.printerConfigured())) {
                counts[1]++;
            }
        }
        java.util.Set<String> ids = new java.util.HashSet<>(tills.keySet());
        ids.addAll(desktop.keySet());
        return ids.stream()
                .map(id -> {
                    TillPrinterTotals t = tills.get(id);
                    int[] d = desktop.getOrDefault(id, new int[2]);
                    return t == null
                            ? new SaPrinterSummaryResponse(id, 0, 0, 0, 0, 0, null, d[0], d[1])
                            : new SaPrinterSummaryResponse(id, t.tills(), t.printing(), t.failing(),
                                    t.configured(), t.noPrinter(), t.lastPrintedAt(), d[0], d[1]);
                })
                .toList();
    }

    /** The caller must have checked that the business exists. */
    @Transactional(readOnly = true)
    public SaBusinessPrintersResponse forBusiness(String businessId) {
        return new SaBusinessPrintersResponse(
                tillPrinterStatusService.listFor(businessId),
                desktopInstallService.printersFor(businessId));
    }
}
