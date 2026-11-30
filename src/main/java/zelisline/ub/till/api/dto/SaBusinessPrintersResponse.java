package zelisline.ub.till.api.dto;

import java.util.List;

import zelisline.ub.platform.installs.DesktopInstallService.DesktopPrinterRow;
import zelisline.ub.till.application.TillPrinterStatusService.TillPrinterRow;

/** Every till printer one tenant has reported (super-admin business page, ADR 0065). */
public record SaBusinessPrintersResponse(
        List<TillPrinterRow> tills,
        List<DesktopPrinterRow> desktopInstalls
) {
}
