package com.buyology.ecommerce.common.utils;

import com.buyology.ecommerce.common.exception.FileValidationException;

import javax.imageio.ImageIO;
import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.util.Iterator;
import java.util.Locale;
import java.util.Set;

/**
 * The one way an uploaded image gets decoded.
 *
 * <p>{@code ImageIO.read} allocates whatever the file's header asks for, and the header belongs to
 * whoever sent the file. A 69-byte PNG declaring 30000x30000 asks for gigabytes, the container runs
 * with {@code -XX:+ExitOnOutOfMemoryError}, and the public membership form used to decode uploads
 * before checking anything else. A handful of those at once took a replica down with no account.
 *
 * <p>Two limits, doing different jobs. {@link #MAX_PIXELS} refuses a file from its header, before a
 * single pixel exists. It has to sit above any genuine photo, which is too high to protect the heap
 * by itself: a 200-megapixel decode is 600 MB to 1.6 GB, and ten of those overlap easily. So nothing
 * that only needs to look at an image holds all of it: {@link #readForInspection} decodes every
 * pixel but keeps a subsampled copy of at most {@link #DECODE_BUDGET_PIXELS}, which costs the same
 * few megabytes however large the upload claims to be. That only holds for a reader that works through
 * a file as it goes, so {@link #DECODABLE_FORMATS} is what is decoded at all.
 */
public final class BoundedImageReader {

    /**
     * Largest image accepted anywhere.
     *
     * <p>Picked from the hardware rather than from a round number. The biggest shots a phone takes
     * today are the 200-megapixel modes on Samsung, Xiaomi and vivo flagships, 16320x12240, which is
     * 199.8 megapixels, and the common 50-megapixel Pixel mode is already over a 50 million cap at
     * 8160x6144. This leaves room for the next sensor up without letting in anything a camera makes.
     */
    public static final long MAX_PIXELS = 256_000_000L;

    /** Longest edge accepted. A one-row image passes a pixel count and still costs one huge row. */
    private static final int MAX_EDGE = 65_535;

    /**
     * Largest WebP accepted. The plugin's lossless decoder builds the whole raster however little of
     * it was asked for, so subsampling saves nothing there and this bounds the heap instead. Cameras
     * do not shoot WebP, so nothing genuine is near it.
     */
    private static final long MAX_WEBP_PIXELS = 64_000_000L;

    /** Most pixels a decode keeps when it only has to look at the image: 32 MB at the worst depth. */
    private static final long DECODE_BUDGET_PIXELS = 4_000_000L;

    /**
     * What gets decoded at all, by reader format name: the readers that work through a file a row at a
     * time, and WebP at its own cap. Anything else reads as if no reader existed.
     *
     * <p>A list, because nothing here can ask a reader what it will allocate. The JDK's TIFF reader builds
     * a raster for a whole strip whatever subsampling asks for, and the file says what a strip is: 192
     * bytes declaring one 16000x16000 strip are inside the pixel cap, cost 743 MB and ended a 256 MB JVM.
     * The bytes pick the reader, not the name, so that file reached it as licence.png. Nothing needs TIFF
     * or BMP decoded: they are stored as sent, and an AI estimate gets the original.
     */
    private static final Set<String> DECODABLE_FORMATS = Set.of("jpeg", "png", "gif", "webp");

    /**
     * Most scans of a progressive JPEG to decode. Encoders write about ten, and a longer file only loses
     * refinement here. Each scan is a full pass over the image and costs the sender 33 bytes, so a 10 MB
     * document could otherwise hold a thread for days.
     */
    private static final int MAX_PROGRESSIVE_PASSES = 16;

    private BoundedImageReader() {
    }

    /**
     * Decodes for checks that do not need every pixel: integrity, transparency, and shrinking a photo
     * for the AI estimates. The result is subsampled when the image is over the budget, so callers
     * must read its dimensions rather than assume them.
     *
     * @return the image, or null when the bytes are not a format decoded here, like {@code ImageIO.read}
     * @throws FileValidationException if the header declares more than {@link #MAX_PIXELS}
     */
    public static BufferedImage readForInspection(InputStream in) throws IOException {
        return decode(in, MAX_PIXELS, DECODE_BUDGET_PIXELS);
    }

    /**
     * Decodes every pixel, for a caller that has to write the image back out. Memory scales with
     * {@code maxPixels}, so pick it for what this caller really handles.
     *
     * @return the image, or null when the bytes are not a format decoded here, like {@code ImageIO.read}
     * @throws FileValidationException if the header declares more than {@code maxPixels}
     */
    public static BufferedImage readFullSize(InputStream in, long maxPixels) throws IOException {
        return decode(in, maxPixels, Long.MAX_VALUE);
    }

    /**
     * Refuses an over-sized image from its header alone, decoding nothing.
     *
     * <p>A header that cannot be read is let through. This runs on files that are stored rather than
     * decoded, including formats not decoded here such as HEIC and TIFF, and an odd but genuine photo
     * must not be refused for a limit it may well be inside. Nothing is lost: every decode goes through
     * this class, and one that cannot read the header does not decode.
     *
     * @throws FileValidationException if the header declares more than {@link #MAX_PIXELS}
     */
    public static void requireWithinPixelCap(InputStream in) {
        try (ImageInputStream stream = ImageIO.createImageInputStream(in)) {
            ImageReader reader = stream == null ? null : firstReader(stream);
            if (reader == null) return;
            try {
                reader.setInput(stream, true, true);
                measure(reader, MAX_PIXELS);
            } finally {
                reader.dispose();
            }
        } catch (FileValidationException tooLarge) {
            throw tooLarge;
        } catch (IOException | RuntimeException unreadableHeader) {
            // Let through: see above.
        }
    }

    // Package-private so the subsampling can be tested without building a huge image.
    static BufferedImage decode(InputStream in, long maxPixels, long decodeBudgetPixels) throws IOException {
        try (ImageInputStream stream = ImageIO.createImageInputStream(in)) {
            ImageReader reader = stream == null ? null : firstReader(stream);
            if (reader == null) return null;
            try {
                reader.setInput(stream, true, true);
                long pixels = measure(reader, maxPixels);
                ImageReadParam param = reader.getDefaultReadParam();
                param.setSourceProgressivePasses(0, MAX_PROGRESSIVE_PASSES);
                if (pixels > decodeBudgetPixels) {
                    int step = (int) Math.ceil(Math.sqrt((double) pixels / decodeBudgetPixels));
                    param.setSourceSubsampling(step, step, 0, 0);
                    if ("jpeg".equalsIgnoreCase(reader.getFormatName())) {
                        param.setSourceProgressivePasses(0, jpegPassesWhenSubsampling(pixels));
                    }
                }
                return reader.read(0, param);
            } finally {
                reader.dispose();
            }
        }
    }

    /**
     * Scans worth decoding when only a small copy is kept. A 541-byte progressive JPEG declaring
     * 16000x16000 took half a minute of CPU at ten scans, and past the first, a scan of an image that size
     * holds nothing a 2000-pixel copy can show. JPEG only: an interlaced PNG short of its passes has holes.
     */
    static int jpegPassesWhenSubsampling(long pixels) {
        return (int) Math.max(1, Math.min(MAX_PROGRESSIVE_PASSES, MAX_PIXELS / pixels));
    }

    private static ImageReader firstReader(ImageInputStream stream) throws IOException {
        Iterator<ImageReader> readers = ImageIO.getImageReaders(stream);
        while (readers.hasNext()) {
            ImageReader reader = readers.next();
            if (DECODABLE_FORMATS.contains(reader.getFormatName().toLowerCase(Locale.ROOT))) {
                return reader;
            }
            reader.dispose();
        }
        return null;
    }

    /** Reads the declared size, and throws if it is over the limit. Allocates nothing for pixels. */
    private static long measure(ImageReader reader, long maxPixels) throws IOException {
        long width = reader.getWidth(0);
        long height = reader.getHeight(0);
        long limit = "webp".equalsIgnoreCase(reader.getFormatName())
                ? Math.min(maxPixels, MAX_WEBP_PIXELS)
                : maxPixels;
        if (width * height > limit || width > MAX_EDGE || height > MAX_EDGE) {
            throw new FileValidationException(
                    "This image is too large. Please upload a smaller version of it.");
        }
        return width * height;
    }
}
