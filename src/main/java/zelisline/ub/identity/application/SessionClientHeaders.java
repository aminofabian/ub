package zelisline.ub.identity.application;

import jakarta.servlet.http.HttpServletRequest;
import zelisline.ub.identity.domain.UserSession;

/**
 * Client-originated hint for what kind of session is being asked for.
 *
 * <p>A desktop till calls the online shop's login/refresh endpoints from its
 * local backend, never from a browser. It marks those calls so the cloud can
 * keep the till's link alive across restarts (see
 * {@link UserSession#isDesktopTill()}). The header alone grants nothing: the
 * caller still has to authenticate with valid credentials.
 */
public final class SessionClientHeaders {

    /** Set to {@link #DESKTOP_TILL} by the desktop till's online-shop calls. */
    public static final String SESSION_KIND_HEADER = "X-Kiosk-Session-Kind";

    public static final String DESKTOP_TILL = UserSession.CLIENT_KIND_DESKTOP;

    private SessionClientHeaders() {
    }

    public static boolean isDesktopTill(HttpServletRequest request) {
        if (request == null) {
            return false;
        }
        String value = request.getHeader(SESSION_KIND_HEADER);
        return value != null && DESKTOP_TILL.equalsIgnoreCase(value.trim());
    }
}
