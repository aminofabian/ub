package zelisline.ub.identity.application;

/**
 * Turns a stored {@code User-Agent} into the kind of device a tenant signed in
 * from, for the super-admin device view. No dependency: the few families our
 * tenants use are matched by substring.
 *
 * <p>Known blind spots: iPadOS 13+ Safari asks for the desktop site and reports
 * itself as a Mac, so an iPad usually reads as a computer. Sessions relayed by
 * the Next.js server before it forwarded the browser's agent carry the server's
 * own agent ({@code node}) and read as {@link Kind#UNKNOWN}.
 */
public final class DeviceClassifier {

    /** Wire values are the lowercase names. */
    public enum Kind {
        PHONE, TABLET, COMPUTER, MOBILE_APP, DESKTOP_APP, UNKNOWN;

        public String wire() {
            return name().toLowerCase(java.util.Locale.ROOT);
        }
    }

    public record Device(Kind kind, String os, String browser) {}

    private static final Device UNKNOWN = new Device(Kind.UNKNOWN, null, null);

    private DeviceClassifier() {
    }

    public static Device classify(String userAgent) {
        if (userAgent == null || userAgent.isBlank()) {
            return UNKNOWN;
        }
        String ua = userAgent.trim();
        String lower = ua.toLowerCase(java.util.Locale.ROOT);

        // Kiosk Desktop's cloud sync signs in with the JDK client.
        if (lower.startsWith("java-http-client") || lower.startsWith("java/")) {
            return new Device(Kind.DESKTOP_APP, null, null);
        }
        // React Native / Expo apps: OkHttp on Android, CFNetwork on iOS.
        if (lower.startsWith("okhttp")) {
            return new Device(Kind.MOBILE_APP, "Android", null);
        }
        if (lower.contains("cfnetwork") && lower.contains("darwin")) {
            return new Device(Kind.MOBILE_APP, "iOS", null);
        }
        if (!lower.startsWith("mozilla/")) {
            // node, undici, curl, scripts — not a person's device we can name.
            return UNKNOWN;
        }

        String browser = browser(lower);
        if (lower.contains("ipad")) {
            return new Device(Kind.TABLET, "iPadOS", browser);
        }
        if (lower.contains("iphone") || lower.contains("ipod")) {
            return new Device(Kind.PHONE, "iOS", browser);
        }
        if (lower.contains("android")) {
            // Android phones put "Mobile" in the agent; tablets leave it out.
            Kind kind = lower.contains("mobile") ? Kind.PHONE : Kind.TABLET;
            return new Device(kind, "Android", browser);
        }
        if (lower.contains("cros")) {
            return new Device(Kind.COMPUTER, "ChromeOS", browser);
        }
        if (lower.contains("windows")) {
            return new Device(Kind.COMPUTER, "Windows", browser);
        }
        if (lower.contains("macintosh") || lower.contains("mac os x")) {
            return new Device(Kind.COMPUTER, "macOS", browser);
        }
        if (lower.contains("linux") || lower.contains("x11")) {
            return new Device(Kind.COMPUTER, "Linux", browser);
        }
        return new Device(Kind.UNKNOWN, null, browser);
    }

    private static String browser(String lower) {
        if (lower.contains("samsungbrowser/")) {
            return "Samsung Internet";
        }
        if (lower.contains("edg/") || lower.contains("edga/") || lower.contains("edgios/")) {
            return "Edge";
        }
        if (lower.contains("opr/") || lower.contains("opera")) {
            return "Opera";
        }
        if (lower.contains("crios/") || lower.contains("chrome/")) {
            return "Chrome";
        }
        if (lower.contains("fxios/") || lower.contains("firefox/")) {
            return "Firefox";
        }
        if (lower.contains("safari/")) {
            return "Safari";
        }
        return null;
    }
}
