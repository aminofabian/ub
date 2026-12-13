package zelisline.ub.sales.application;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import zelisline.ub.sales.domain.Shift;

/**
 * On the cloud, a shift a Kiosk Desktop till uploaded ({@link Shift#isMirrored()})
 * belongs to that till: it re-sends the shift and overwrites the cloud's figures,
 * and changes made online never reach it. So the cloud refuses to close it
 * (an owner or admin may still close or void it from Shifts — see {@code ShiftService}),
 * edit its float, take drawouts from it, or void, refund or re-tender its sales
 * (ADR 0077 S4). Always a no-op on a till, where {@code mirrored} is never set.
 */
final class TillShiftGuard {

    static final String SHIFT_DETAIL =
            "This shift belongs to the shop computer. Close or change it there.";
    static final String SALE_DETAIL =
            "This sale was rung up on the shop computer. Void, refund or change it there.";

    private TillShiftGuard() {
    }

    static void assertNotTillsShift(Shift shift) {
        if (shift != null && shift.isMirrored()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, SHIFT_DETAIL);
        }
    }

    static void assertNotTillsSale(Shift saleShift) {
        if (saleShift != null && saleShift.isMirrored()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, SALE_DETAIL);
        }
    }
}
