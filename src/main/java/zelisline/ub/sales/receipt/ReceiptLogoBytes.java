package zelisline.ub.sales.receipt;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;

import javax.imageio.ImageIO;

/**
 * Shop logo bytes for a thermal slip. A typed QR code wins; with the QR field
 * blank the printer draws this mark in that spot. Relative {@code /media/...}
 * paths are the desktop store. https URLs are the cloud CDN.
 */
final class ReceiptLogoBytes {

    private static final int MAX_BYTES = 1_500_000;
    private static final Duration CONNECT = Duration.ofSeconds(2);
    private static final Duration READ = Duration.ofSeconds(3);
    /** Tall enough to read on 203 dpi paper, short enough to leave the sale. */
    private static final int MAX_HEIGHT_DOTS = 128;

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(CONNECT)
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    private static final ConcurrentHashMap<String, byte[]> CACHE = new ConcurrentHashMap<>();

    private ReceiptLogoBytes() {
    }

    /** Image file bytes, or null when the logo cannot be read. */
    static byte[] read(String url) {
        if (url == null || url.isBlank()) {
            return null;
        }
        String key = url.trim();
        byte[] cached = CACHE.get(key);
        if (cached != null) {
            return cached;
        }
        byte[] loaded = load(key);
        if (loaded == null || loaded.length == 0) {
            return null;
        }
        if (CACHE.size() > 32) {
            CACHE.clear();
        }
        CACHE.put(key, loaded);
        return loaded;
    }

    /**
     * GS v 0 raster, centred on the head. Null when the file is not a picture
     * or the mark would print as a blank band.
     */
    static byte[] toEscPos(byte[] imageBytes, int paperDots) {
        if (imageBytes == null || imageBytes.length == 0 || paperDots < 64) {
            return null;
        }
        BufferedImage src;
        try {
            src = ImageIO.read(new ByteArrayInputStream(imageBytes));
        } catch (IOException e) {
            return null;
        }
        if (src == null || src.getWidth() < 1 || src.getHeight() < 1) {
            return null;
        }
        int maxW = Math.max(64, (paperDots * 7) / 10);
        double scale = Math.min(maxW / (double) src.getWidth(), MAX_HEIGHT_DOTS / (double) src.getHeight());
        int w = Math.max(8, (int) Math.round(src.getWidth() * scale));
        int h = Math.max(8, (int) Math.round(src.getHeight() * scale));
        BufferedImage scaled = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = scaled.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.drawImage(src, 0, 0, w, h, null);
        g.dispose();

        boolean invert = mostlyLight(scaled);
        int widthBytes = paperDots / 8;
        int offsetX = Math.max(0, (paperDots - w) / 2);
        byte[] dots = new byte[widthBytes * h];
        int black = 0;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                if (!printsBlack(scaled.getRGB(x, y), invert)) {
                    continue;
                }
                int bitX = offsetX + x;
                if (bitX < 0 || bitX >= paperDots) {
                    continue;
                }
                dots[y * widthBytes + (bitX / 8)] |= (byte) (0x80 >> (bitX % 8));
                black++;
            }
        }
        if (black < 12) {
            return null;
        }
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream(dots.length + 16);
            out.write(new byte[] {0x1B, 0x61, 0x01});
            out.write(0x1D);
            out.write(0x76);
            out.write(0x30);
            out.write(0x00);
            out.write(widthBytes & 0xFF);
            out.write((widthBytes >> 8) & 0xFF);
            out.write(h & 0xFF);
            out.write((h >> 8) & 0xFF);
            out.write(dots);
            out.write(new byte[] {0x1B, 0x61, 0x00});
            out.write('\n');
            return out.toByteArray();
        } catch (IOException e) {
            return null;
        }
    }

    private static boolean mostlyLight(BufferedImage image) {
        int dark = 0;
        int light = 0;
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                int px = image.getRGB(x, y);
                if (((px >>> 24) & 0xFF) < 32) {
                    continue;
                }
                if (luminance(px) < 140) {
                    dark++;
                } else {
                    light++;
                }
            }
        }
        return dark * 4 < light && light > 20;
    }

    private static boolean printsBlack(int px, boolean invert) {
        int alpha = (px >>> 24) & 0xFF;
        if (alpha < 32) {
            return false;
        }
        int lum = luminance(px);
        return invert ? lum >= 140 : lum < 160;
    }

    private static int luminance(int px) {
        int r = (px >> 16) & 0xFF;
        int g = (px >> 8) & 0xFF;
        int b = px & 0xFF;
        return (r * 30 + g * 59 + b * 11) / 100;
    }

    private static byte[] load(String url) {
        try {
            if (url.startsWith("/")) {
                return readLocal(url);
            }
            if (!url.startsWith("http://") && !url.startsWith("https://")) {
                return null;
            }
            byte[] bytes = download(url);
            if (bytes == null) {
                return null;
            }
            if (decodes(bytes)) {
                return bytes;
            }
            String png = cloudinaryPng(url);
            if (png == null) {
                return null;
            }
            byte[] converted = download(png);
            return converted != null && decodes(converted) ? converted : null;
        } catch (Exception e) {
            return null;
        }
    }

    private static byte[] readLocal(String url) throws IOException {
        String path = url;
        int q = path.indexOf('?');
        if (q >= 0) {
            path = path.substring(0, q);
        }
        String base = System.getProperty("kiosk.media.local.public-base", "/media");
        if (base.isBlank()) {
            base = "/media";
        }
        if (!base.startsWith("/")) {
            base = "/" + base;
        }
        if (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        String prefix = base + "/";
        if (!path.startsWith(prefix) || path.contains("..")) {
            return null;
        }
        String rel = path.substring(prefix.length());
        if (rel.isBlank()) {
            return null;
        }
        Path root = mediaRoot();
        Path file = root.resolve(rel).normalize();
        if (!file.startsWith(root) || !Files.isRegularFile(file)) {
            return null;
        }
        long size = Files.size(file);
        if (size <= 0 || size > MAX_BYTES) {
            return null;
        }
        return Files.readAllBytes(file);
    }

    private static Path mediaRoot() {
        String set = System.getProperty("kiosk.media.local.dir");
        if (set != null && !set.isBlank()) {
            return Path.of(set).toAbsolutePath().normalize();
        }
        String appData = System.getenv("APP_DATA");
        if (appData != null && !appData.isBlank()) {
            return Path.of(appData, "media").toAbsolutePath().normalize();
        }
        return Path.of(System.getProperty("user.home"), ".palmart", "media").toAbsolutePath().normalize();
    }

    private static byte[] download(String url) {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(READ)
                    .header("Accept", "image/png,image/jpeg,image/gif,image/*")
                    .GET()
                    .build();
            HttpResponse<byte[]> response = HTTP.send(request, HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                return null;
            }
            byte[] body = response.body();
            if (body == null || body.length == 0 || body.length > MAX_BYTES) {
                return null;
            }
            return body;
        } catch (Exception e) {
            return null;
        }
    }

    private static boolean decodes(byte[] bytes) {
        try {
            return ImageIO.read(new ByteArrayInputStream(bytes)) != null;
        } catch (IOException e) {
            return false;
        }
    }

    /** Cloudinary stores some logos as WebP, which the JDK cannot decode. */
    private static String cloudinaryPng(String url) {
        String marker = "/image/upload/";
        int i = url.indexOf(marker);
        if (i < 0) {
            return null;
        }
        String rest = url.substring(i + marker.length());
        if (rest.startsWith("f_png")) {
            return null;
        }
        return url.substring(0, i) + marker + "f_png/" + rest;
    }

    /** Used by tests that paint a mark without a file. */
    static byte[] png(BufferedImage image) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return out.toByteArray();
    }

    static BufferedImage solid(int size, Color color, boolean transparent) {
        BufferedImage image = new BufferedImage(
                size,
                size,
                transparent ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        g.setColor(color);
        g.fillRect(0, 0, size, size);
        g.dispose();
        return image;
    }
}
