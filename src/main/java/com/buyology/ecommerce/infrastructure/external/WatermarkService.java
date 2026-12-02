package com.buyology.ecommerce.infrastructure.external;

import java.awt.AlphaComposite;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.Optional;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;

import com.buyology.ecommerce.common.utils.BoundedImageReader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.core.io.ResourceLoader;
import org.springframework.stereotype.Service;

/**
 * Stamps the Dithari logo onto uploaded catalog/marketing images so the assets
 * are visibly ours. The stamp is {@link #DEFAULT_LOGO} (white on transparent, 209 x 44)
 * unless {@code watermark.logo} names another image. Photos uploaded before the Dithari
 * stamp shipped keep the Buyology one they were given: the stamp is baked into the file.
 *
 * The logo is drawn semi-transparently in the center, scaled
 * relative to the image width. Transparency is always preserved: any source with an
 * alpha channel is emitted as PNG, never JPEG (JPEG cannot store alpha — transparent
 * pixels would flatten to black). Opaque JPEGs stay JPEG; WebP
 * (which ImageIO cannot write) is re-encoded to PNG. Anything we can't decode
 * (animated GIF, unknown formats, or a WebP plugin that failed to load) is left
 * untouched — {@link #apply} returns empty and the caller uploads the original.
 * It never throws: watermarking must never block an upload.
 */
@Service
public class WatermarkService {

    private static final Logger log = LoggerFactory.getLogger(WatermarkService.class);
    /** The stamp in the jar: the Dithari logo, white on transparent, the size of the Buyology stamp it replaced. */
    static final String DEFAULT_LOGO = "classpath:report/watermark-logo.png";

    /** A stamp is a small image: one declaring more pixels than this is refused, not decoded. */
    private static final long LOGO_MAX_PIXELS = 4_000_000L;

    private static final ResourceLoader RESOURCES = new DefaultResourceLoader(WatermarkService.class.getClassLoader());

    /**
     * Most pixels this will decode. Lower than the upload cap because stamping needs the whole image
     * in memory twice over, once as read and once as the canvas. Above the 48 and 50 megapixel modes
     * of current phones, which is as big as a product shot gets; anything larger is uploaded
     * unstamped, like any other image this cannot process.
     */
    private static final long MAX_PIXELS = 64_000_000L;

    private final boolean enabled;
    private final float opacity;   // 0..1
    private final double scale;    // logo width as a fraction of the image width
    private final double margin;   // margin from the edges as a fraction of image width

    /** Where the stamp is read from: a classpath: or file: location. See {@link #logoLocation}. */
    private final String logoLocation;

    private volatile BufferedImage logo;
    private volatile boolean logoLoadFailed;

    /** With the stamp in the jar. */
    public WatermarkService(boolean enabled, float opacity, double scale, double margin) {
        this(enabled, opacity, scale, margin, DEFAULT_LOGO);
    }

    @Autowired
    public WatermarkService(
            @Value("${watermark.enabled:true}") boolean enabled,
            @Value("${watermark.opacity:0.55}") float opacity,
            @Value("${watermark.scale:0.20}") double scale,
            @Value("${watermark.margin:0.03}") double margin,
            @Value("${watermark.logo:" + DEFAULT_LOGO + "}") String logoLocation) {
        this.logoLocation = logoLocation(logoLocation);
        this.enabled = enabled;
        this.opacity = clamp(opacity, 0.05f, 1f);
        this.scale = Math.max(0.02, Math.min(scale, 1.0));
        this.margin = Math.max(0.0, Math.min(margin, 0.25));
        // Register classpath ImageIO plugins (e.g. TwelveMonkeys WebP) under the
        // application classloader — required inside a Spring Boot fat jar.
        try {
            ImageIO.scanForPlugins();
        } catch (Throwable t) {
            log.warn("ImageIO.scanForPlugins() failed: {}", t.toString());
        }
    }

    public boolean isEnabled() {
        return enabled;
    }

    /** The watermarked result: bytes plus the (possibly changed) content type and extension. */
    public record Result(byte[] bytes, String contentType, String extension) {}

    /**
     * Apply the watermark to an image. Returns empty when watermarking is disabled,
     * the format is unsupported, or anything goes wrong — in which case the caller
     * should upload the original bytes unchanged.
     */
    public Optional<Result> apply(byte[] input, String contentType) {
        if (!enabled || input == null || input.length == 0) {
            return Optional.empty();
        }
        String fmt = formatOf(contentType);
        if (fmt == null) {
            return Optional.empty(); // not a format we watermark (gif/video/unknown)
        }
        try {
            BufferedImage src = BoundedImageReader.readFullSize(new ByteArrayInputStream(input), MAX_PIXELS);
            if (src == null) {
                // e.g. WebP without a registered reader — leave the upload untouched.
                log.debug("Watermark skipped: could not decode {} image", contentType);
                return Optional.empty();
            }

            // Keep transparency: a source with an alpha channel is rendered onto a
            // transparent ARGB canvas and emitted as PNG. JPEG cannot store alpha, so
            // forcing a transparent image through the JPEG path would flatten its
            // transparent pixels to black — never do that. Only opaque sources stay JPEG.
            boolean hasAlpha = src.getColorModel().hasAlpha();
            boolean asJpeg = "jpeg".equals(fmt) && !hasAlpha;
            int type = asJpeg ? BufferedImage.TYPE_INT_RGB : BufferedImage.TYPE_INT_ARGB;
            BufferedImage canvas = new BufferedImage(src.getWidth(), src.getHeight(), type);

            Graphics2D g = canvas.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.drawImage(src, 0, 0, null);
            drawLogo(g, canvas.getWidth(), canvas.getHeight());
            g.dispose();

            if (asJpeg) {
                return Optional.of(new Result(encodeJpeg(canvas), "image/jpeg", "jpg"));
            }
            return Optional.of(new Result(encodePng(canvas), "image/png", "png"));
        } catch (Throwable t) {
            log.warn("Watermarking failed for {} — uploading original. Cause: {}", contentType, t.toString());
            return Optional.empty();
        }
    }

    // ── Internals ─────────────────────────────────────────────────────────────

    private void drawLogo(Graphics2D g, int imgW, int imgH) {
        BufferedImage l = logo();
        if (l == null) return;

        int targetW = (int) Math.round(imgW * scale);
        if (targetW < 8) return; // too small to bother
        int targetH = (int) Math.round((double) l.getHeight() / l.getWidth() * targetW);
        if (targetH < 1 || targetH > imgH) return;

        // Center the logo on the image.
        int x = (imgW - targetW) / 2;
        int y = (imgH - targetH) / 2;
        if (x < 0) x = 0;
        if (y < 0) y = 0;

        var previous = g.getComposite();
        g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, opacity));
        g.drawImage(l, x, y, targetW, targetH, null);
        g.setComposite(previous);
    }

    /**
     * The stamp to read: the configured location, or {@link #DEFAULT_LOGO} when the setting is blank (compose
     * passes an unset variable as "") or is not a classpath: or file: location. Nothing is fetched over the
     * network: a stamp read on the upload path must not depend on another server.
     */
    static String logoLocation(String configured) {
        String location = configured == null ? "" : configured.trim();
        if (location.isEmpty()) {
            return DEFAULT_LOGO;
        }
        if (location.startsWith("classpath:") || location.startsWith("file:")) {
            return location;
        }
        log.warn("watermark.logo must be a classpath: or file: location; using {}", DEFAULT_LOGO);
        return DEFAULT_LOGO;
    }

    /**
     * Lazily load + cache the logo. A configured stamp that cannot be read falls back to the one in the
     * jar; null only if neither can be read (watermark then no-ops).
     */
    private BufferedImage logo() {
        if (logo == null && !logoLoadFailed) {
            synchronized (this) {
                if (logo == null && !logoLoadFailed) {
                    BufferedImage loaded = load(logoLocation);
                    if (loaded == null && !DEFAULT_LOGO.equals(logoLocation)) {
                        loaded = load(DEFAULT_LOGO);
                    }
                    logo = loaded;
                    logoLoadFailed = loaded == null;
                }
            }
        }
        return logo;
    }

    /**
     * Reads a stamp through {@link BoundedImageReader}, like every other image here: it can come from a
     * file on the host. Null when it cannot be read.
     */
    private static BufferedImage load(String location) {
        try (var in = RESOURCES.getResource(location).getInputStream()) {
            BufferedImage loaded = BoundedImageReader.readFullSize(in, LOGO_MAX_PIXELS);
            if (loaded == null) {
                log.warn("Watermark logo {} could not be decoded", location);
            }
            return loaded;
        } catch (Exception e) {
            log.warn("Watermark logo {} not found: {}", location, e.getMessage());
            return null;
        }
    }

    private static byte[] encodePng(BufferedImage image) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return out.toByteArray();
    }

    private static byte[] encodeJpeg(BufferedImage image) throws Exception {
        ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg").next();
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            try (ImageOutputStream ios = ImageIO.createImageOutputStream(baos)) {
                writer.setOutput(ios);
                ImageWriteParam param = writer.getDefaultWriteParam();
                if (param.canWriteCompressed()) {
                    param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                    param.setCompressionQuality(0.9f);
                }
                writer.write(null, new IIOImage(image, null, null), param);
            }
            return baos.toByteArray();
        } finally {
            writer.dispose();
        }
    }

    /** Maps a content type to the watermarkable format key, or null if we don't watermark it. */
    private static String formatOf(String contentType) {
        if (contentType == null) return null;
        return switch (contentType.toLowerCase()) {
            case "image/jpeg", "image/jpg" -> "jpeg";
            case "image/png" -> "png";
            case "image/webp" -> "webp";
            default -> null; // gif, video/*, application/pdf, etc.
        };
    }

    private static float clamp(float v, float lo, float hi) {
        return Math.max(lo, Math.min(v, hi));
    }
}
