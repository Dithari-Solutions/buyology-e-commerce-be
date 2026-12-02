package com.buyology.ecommerce.infrastructure.external;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;

import static com.buyology.ecommerce.common.utils.ImageFixtures.encode;
import static com.buyology.ecommerce.common.utils.ImageFixtures.pngDeclaring;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Product photos are stamped with the Dithari logo, in the jar at the same path and pixel size as the
 * Buyology stamp it replaced, so position, scale and opacity draw it exactly where the old one went.
 * {@code watermark.logo} can point at another image; anything unusable falls back to the shipped stamp.
 */
class WatermarkLogoTest {

    private static final Color PHOTO = new Color(60, 60, 60);

    private static BufferedImage shippedStamp() throws IOException {
        try (InputStream in = WatermarkLogoTest.class.getResourceAsStream("/report/watermark-logo.png")) {
            assertNotNull(in, "the stamp must ship on the classpath");
            return ImageIO.read(in);
        }
    }

    /** A flat opaque photo, as PNG so that nothing but the stamp changes a pixel. */
    private static byte[] photo(int width, int height) {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        g.setColor(PHOTO);
        g.fillRect(0, 0, width, height);
        g.dispose();
        return encode(image, "png");
    }

    private static BufferedImage stamped(WatermarkService service, byte[] png) throws IOException {
        var result = service.apply(png, "image/png").orElseThrow();
        assertEquals("image/png", result.contentType());
        return ImageIO.read(new ByteArrayInputStream(result.bytes()));
    }

    /** The rectangle the stamp changed: {x, y, width, height}, or null when it changed nothing. */
    private static int[] changedBox(BufferedImage image) {
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, maxX = -1, maxY = -1;
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                if ((image.getRGB(x, y) & 0xFFFFFF) != (PHOTO.getRGB() & 0xFFFFFF)) {
                    minX = Math.min(minX, x); minY = Math.min(minY, y);
                    maxX = Math.max(maxX, x); maxY = Math.max(maxY, y);
                }
            }
        }
        return maxX < 0 ? null : new int[]{minX, minY, maxX - minX + 1, maxY - minY + 1};
    }

    @Test
    void theShippedStampIsTheDithariLogoAtTheOldStampsSize() throws IOException {
        BufferedImage stamp = shippedStamp();

        assertEquals(209, stamp.getWidth());
        assertEquals(44, stamp.getHeight());
        assertTrue(stamp.getColorModel().hasAlpha(), "light ink on transparent, like the old stamp");
        int inked = 0, notWhite = 0;
        for (int y = 0; y < stamp.getHeight(); y++) {
            for (int x = 0; x < stamp.getWidth(); x++) {
                int argb = stamp.getRGB(x, y);
                if ((argb >>> 24) > 200) {
                    inked++;
                    int r = (argb >> 16) & 0xFF, g = (argb >> 8) & 0xFF, b = argb & 0xFF;
                    if (r < 230 || g < 230 || b < 230) notWhite++;
                }
            }
        }
        assertTrue(inked > 1_000, "a solid logo, not an empty image: " + inked);
        assertEquals(0, notWhite, "white only: the Buyology stamp had a yellow wave");
        for (int[] corner : new int[][]{{0, 0}, {208, 0}, {0, 43}, {208, 43}}) {
            assertEquals(0, stamp.getRGB(corner[0], corner[1]) >>> 24, "transparent corners");
        }
    }

    @Test
    void aSampleProductPhotoIsStampedWhereAndAsLargeAsBefore() throws IOException {
        BufferedImage out = stamped(new WatermarkService(true, 0.55f, 0.20, 0.03), photo(1000, 500));

        // 20% of the width, the stamp's 209:44 shape, centred: the box the Buyology stamp used.
        int[] box = changedBox(out);
        assertNotNull(box, "the photo was stamped");
        assertTrue(box[0] >= 400 && box[0] + box[2] <= 600, "within the 200 px wide centre: " + box[0] + "+" + box[2]);
        assertTrue(box[1] >= 229 && box[1] + box[3] <= 271, "within the 42 px high centre: " + box[1] + "+" + box[3]);
        assertTrue(box[2] >= 180, "the logo spans most of that width: " + box[2]);
        // White at 55% over the grey: 0.55 * 255 + 0.45 * 60 = 167. Never brighter, so the opacity held.
        int brightest = 0;
        for (int y = box[1]; y < box[1] + box[3]; y++) {
            for (int x = box[0]; x < box[0] + box[2]; x++) {
                brightest = Math.max(brightest, (out.getRGB(x, y) >> 16) & 0xFF);
            }
        }
        assertTrue(brightest >= 155 && brightest <= 170, "55% white: " + brightest);
    }

    @Test
    void aConfiguredStampIsDrawnInstead(@TempDir Path dir) throws IOException {
        BufferedImage red = new BufferedImage(100, 100, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = red.createGraphics();
        g.setColor(Color.RED);
        g.fillRect(0, 0, 100, 100);
        g.dispose();
        Path file = dir.resolve("stamp.png");
        Files.write(file, encode(red, "png"));

        BufferedImage out = stamped(new WatermarkService(true, 1.0f, 0.20, 0.03, file.toUri().toString()), photo(1000, 500));

        assertArrayEquals(new int[]{400, 150, 200, 200}, changedBox(out), "a square stamp, 200 px, centred");
        assertEquals(Color.RED.getRGB(), out.getRGB(500, 250));
    }

    @Test
    void aConfiguredStampThatCannotBeReadFallsBackToTheShippedOne(@TempDir Path dir) throws IOException {
        Path missing = dir.resolve("missing.png");
        Path oversized = dir.resolve("oversized.png");
        Files.write(oversized, pngDeclaring(5_000, 5_000)); // a header past the stamp's pixel cap

        for (Path stamp : new Path[]{missing, oversized}) {
            BufferedImage out = stamped(new WatermarkService(true, 0.55f, 0.20, 0.03, stamp.toUri().toString()),
                    photo(1000, 500));
            int[] box = changedBox(out);
            assertNotNull(box, stamp.getFileName() + ": still stamped");
            assertTrue(box[3] <= 42, stamp.getFileName() + ": with the shipped 209:44 stamp, not a square: " + box[3]);
        }
    }

    @Test
    void onlyClasspathAndFileLocationsAreUsed() {
        assertEquals(WatermarkService.DEFAULT_LOGO, WatermarkService.logoLocation(null));
        assertEquals(WatermarkService.DEFAULT_LOGO, WatermarkService.logoLocation("   "), "compose passes unset as empty");
        assertEquals(WatermarkService.DEFAULT_LOGO, WatermarkService.logoLocation("https://example.com/stamp.png"),
                "nothing is fetched on the upload path");
        assertEquals("file:/opt/dithari/stamp.png", WatermarkService.logoLocation(" file:/opt/dithari/stamp.png "));
        assertEquals("classpath:report/logo.png", WatermarkService.logoLocation("classpath:report/logo.png"));
    }

    @Test
    void switchedOffNothingIsStamped() {
        assertTrue(new WatermarkService(false, 0.55f, 0.20, 0.03).apply(photo(100, 50), "image/png").isEmpty());
    }
}
