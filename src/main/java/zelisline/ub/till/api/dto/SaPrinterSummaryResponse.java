package zelisline.ub.till.api.dto;

import java.time.Instant;

/**
 * One tenant's receipt printers at a glance (super-admin businesses list,
 * ADR 0065). Browser tills are counted by their latest reported outcome;
 * desktop installs by what their last check-in said.
 */
public record SaPrinterSummaryResponse(
        String businessId,
        /** Browser tills that reported in the window. */
        int tills,
        /** Their latest outcome: a receipt printed. */
        int printing,
        /** Latest outcome: print failed, or the Print Bridge was not running. */
        int failing,
        /** Picked a printer, nothing printed since. */
        int configured,
        /** Tried to print with no printer set on that till. */
        int noPrinter,
        Instant lastPrintedAt,
        /** Kiosk Desktop installs connected to this tenant, seen in the window. */
        int desktopInstalls,
        /** Of those, how many have a printer set up. */
        int desktopWithPrinter
) {
}
