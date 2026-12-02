package com.buyology.ecommerce.common.utils;

import com.buyology.ecommerce.common.exception.FileValidationException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static com.buyology.ecommerce.common.utils.ImageFixtures.encoded;
import static com.buyology.ecommerce.common.utils.ImageFixtures.flatPng;
import static com.buyology.ecommerce.common.utils.ImageFixtures.pngDeclaring;
import static com.buyology.ecommerce.common.utils.ImageFixtures.webpDeclaring;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

/**
 * An image's header is the sender's to write, so what it declares must never decide how much heap
 * gets allocated. These pin the two limits, and that genuine photos stay inside both.
 */
class BoundedImageReaderTest {

    private static InputStream stream(byte[] bytes) {
        return new ByteArrayInputStream(bytes);
    }

    // ── Refused from the header ──────────────────────────────────────────────

    @Test
    void refusesFromTheHeaderAPngThatWouldExhaustTheHeap() {
        assertThatThrownBy(() -> BoundedImageReader.readForInspection(stream(pngDeclaring(30_000, 30_000))))
                .isInstanceOf(FileValidationException.class)
                .hasMessageContaining("too large");
    }

    @Test
    void refusesAOneRowImageThatPassesThePixelCount() {
        assertThatThrownBy(() -> BoundedImageReader.readForInspection(stream(pngDeclaring(200_000_000, 1))))
                .isInstanceOf(FileValidationException.class);
    }

    @Test
    void refusesAWebpAboveItsOwnLowerCapBecauseItsDecoderCannotSubsample() {
        assertThatThrownBy(() -> BoundedImageReader.requireWithinPixelCap(stream(webpDeclaring(16_000, 16_000))))
                .isInstanceOf(FileValidationException.class);
        assertThatCode(() -> BoundedImageReader.requireWithinPixelCap(stream(webpDeclaring(8_000, 8_000))))
                .doesNotThrowAnyException();
    }

    @Test
    void aFullSizeReadHonoursTheLimitItWasGiven() {
        assertThatThrownBy(() -> BoundedImageReader.readFullSize(stream(encoded("png", 100, 100)), 1_000))
                .isInstanceOf(FileValidationException.class);
    }

    // ── Genuine photos ───────────────────────────────────────────────────────

    /** Width and height of the largest modes on phones in customers' hands. */
    @Test
    void passesEveryGenuinePhoneResolution() {
        List<int[]> sensors = List.of(
                new int[]{16_320, 12_240},  // 200 MP: Galaxy Ultra, Xiaomi, vivo
                new int[]{12_000, 9_000},   // 108 MP
                new int[]{8_160, 6_144},    // 50 MP: Pixel, over a round 50 million
                new int[]{8_064, 6_048},    // 48 MP: iPhone
                new int[]{16_384, 3_800});  // the widest panorama modes
        for (int[] sensor : sensors) {
            assertThatCode(() -> BoundedImageReader.requireWithinPixelCap(stream(pngDeclaring(sensor[0], sensor[1]))))
                    .as("%dx%d", sensor[0], sensor[1])
                    .doesNotThrowAnyException();
        }
    }

    @Test
    void readsAnOrdinaryImageAtFullSize() throws IOException {
        BufferedImage image = BoundedImageReader.readForInspection(stream(encoded("png", 64, 48)));

        assertThat(image.getWidth()).isEqualTo(64);
        assertThat(image.getHeight()).isEqualTo(48);

        BufferedImage jpeg = BoundedImageReader.readForInspection(stream(encoded("jpeg", 64, 48)));
        assertThat(jpeg.getWidth()).isEqualTo(64);
    }

    /** Reading the size first must not spoil the read that follows, in any format we decode. */
    @ParameterizedTest
    @ValueSource(strings = {"png", "jpeg", "gif"})
    void measuresAndThenDecodesEveryFormat(String format) throws IOException {
        byte[] bytes = encoded(format, 64, 48);

        BufferedImage full = BoundedImageReader.readForInspection(stream(bytes));
        assertThat(full.getWidth()).isEqualTo(64);
        assertThat(full.getHeight()).isEqualTo(48);

        BufferedImage subsampled = BoundedImageReader.decode(stream(bytes), BoundedImageReader.MAX_PIXELS, 100);
        assertThat(subsampled.getWidth()).isLessThan(64);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "UklGRiIAAABXRUJQVlA4IBYAAAAwAQCdASoBAAEADsD+JaQAA3AAAAAA", // lossy
            "UklGRhoAAABXRUJQVlA4TA0AAAAvAAAAEAcQERGIiP4HAA=="          // lossless
    })
    void decodesWebpThroughThePlugin(String base64) throws IOException {
        BufferedImage image = BoundedImageReader.readForInspection(stream(Base64.getDecoder().decode(base64)));

        assertThat(image.getWidth()).isEqualTo(1);
        assertThat(image.getHeight()).isEqualTo(1);
    }

    @Test
    void aFullSizeReadKeepsEveryPixelBelowItsLimit() throws IOException {
        BufferedImage image = BoundedImageReader.readFullSize(stream(encoded("png", 100, 80)), 8_000);

        assertThat(image.getWidth()).isEqualTo(100);
        assertThat(image.getHeight()).isEqualTo(80);
    }

    // ── The decode budget ────────────────────────────────────────────────────

    @Test
    void subsamplesAnImageOverTheBudgetAndKeepsItsShape() throws IOException {
        BufferedImage image = BoundedImageReader.decode(stream(encoded("png", 400, 200)),
                BoundedImageReader.MAX_PIXELS, 800);

        assertThat((long) image.getWidth() * image.getHeight()).isLessThanOrEqualTo(800);
        assertThat(image.getWidth()).isEqualTo(image.getHeight() * 2);
    }

    /**
     * The attack that stays under the cap: a few kilobytes that decode to 243 MB. Run this one with
     * -Xmx200m to see the point of it, where a full decode cannot even allocate the raster.
     */
    @Test
    void keepsASubsampledCopyOfABigImageRatherThanTheWholeRaster() throws IOException {
        byte[] bomb = flatPng(9_000, 9_000);
        assertThat(bomb.length).isLessThan(1_000_000);

        BufferedImage image = BoundedImageReader.readForInspection(stream(bomb));

        assertThat((long) image.getWidth() * image.getHeight()).isLessThanOrEqualTo(4_000_000);
    }

    /**
     * The one that got under both limits: 192 bytes inside the pixel cap, and the JDK's TIFF reader
     * builds a raster for a whole strip whatever subsampling asks for. It runs in a JVM of its own, with
     * a heap too small for that and the container's flag, because only that shows the process dying.
     */
    @Test
    void aOneStripTiffCannotEndASmallJvm() throws Exception {
        Process jvm = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Xmx128m", "-XX:+ExitOnOutOfMemoryError", "-Djava.awt.headless=true",
                "-cp", System.getProperty("java.class.path"), TiffBomb.class.getName())
                .redirectErrorStream(true)
                .start();
        String output = new String(jvm.getInputStream().readAllBytes());

        assertThat(jvm.waitFor(60, TimeUnit.SECONDS)).isTrue();
        assertThat(jvm.exitValue()).as(output).isZero();
    }

    /** What the JVM above runs: the upload check a public form uses, on a TIFF wearing a PNG's name. */
    static final class TiffBomb {
        public static void main(String[] args) {
            byte[] bomb = ImageFixtures.oneStripTiff(16_000, 16_000, 8, 3);
            try {
                FileValidationUtils.validateDocument(
                        new org.springframework.mock.web.MockMultipartFile("file", "licence.png", "image/png", bomb));
            } catch (FileValidationException refused) {
                System.exit(0);
            }
            System.exit(1);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"tiff", "bmp"})
    void formatsNotKnownToStreamReadAsUnreadableEvenWhenGenuine(String format) throws IOException {
        byte[] genuine = encoded(format, 64, 48);

        assertThat(BoundedImageReader.readForInspection(stream(genuine))).isNull();
        assertThat(BoundedImageReader.readFullSize(stream(genuine), 8_000)).isNull();
        assertThatCode(() -> BoundedImageReader.requireWithinPixelCap(stream(genuine)))
                .as("stored, not decoded, so it needs no size check")
                .doesNotThrowAnyException();
    }

    /** Each scan of a progressive JPEG is a full pass over the image, and a scan costs 33 bytes. */
    @Test
    void repeatedScansCannotBuyUnlimitedDecoding() {
        byte[] bomb = ImageFixtures.progressiveJpegOf(1_000, 30_000);
        assertThat(bomb.length).isLessThan(2_000_000);

        BufferedImage image = assertTimeoutPreemptively(Duration.ofSeconds(30),
                () -> BoundedImageReader.readForInspection(stream(bomb)));

        assertThat(image.getWidth()).isEqualTo(1_000);
    }

    @Test
    void aGenuineProgressiveJpegStillDecodesToItsLastScan() throws IOException {
        BufferedImage photo = new BufferedImage(160, 120, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < photo.getHeight(); y++) {
            for (int x = 0; x < photo.getWidth(); x++) {
                photo.setRGB(x, y, (x * 7 % 256) << 16 | (y * 5 % 256) << 8 | (x * y % 256));
            }
        }
        byte[] jpeg = ImageFixtures.progressiveJpeg(photo);

        BufferedImage bounded = BoundedImageReader.readForInspection(stream(jpeg));
        BufferedImage whole = javax.imageio.ImageIO.read(stream(jpeg));

        for (int y = 0; y < whole.getHeight(); y++) {
            for (int x = 0; x < whole.getWidth(); x++) {
                assertThat(bounded.getRGB(x, y)).isEqualTo(whole.getRGB(x, y));
            }
        }
    }

    /** A scan of a big photo costs what the whole of a small one does, and a small copy keeps no fine detail. */
    @Test
    void aSubsampledJpegGetsFewerScansTheBiggerItClaimsToBe() {
        assertThat(BoundedImageReader.jpegPassesWhenSubsampling(5_000_000)).isEqualTo(16);
        assertThat(BoundedImageReader.jpegPassesWhenSubsampling(50_000_000)).isEqualTo(5);
        assertThat(BoundedImageReader.jpegPassesWhenSubsampling(BoundedImageReader.MAX_PIXELS)).isEqualTo(1);
    }

    // ── Bytes that are not an image ──────────────────────────────────────────

    @Test
    void behavesLikeImageIoForBytesNoReaderRecognises() throws IOException {
        assertThat(BoundedImageReader.readForInspection(stream("not an image".getBytes()))).isNull();
    }

    @Test
    void aPhotoItCannotMeasureIsNotRefused() {
        // A HEIC start, a truncated JPEG: nothing here can read their size, and that proves nothing.
        assertThatCode(() -> BoundedImageReader.requireWithinPixelCap(stream(ImageFixtures.isoFile("heic", "mif1"))))
                .doesNotThrowAnyException();
        assertThatCode(() -> BoundedImageReader.requireWithinPixelCap(
                stream(new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0})))
                .doesNotThrowAnyException();
    }

    // ── The rule itself ──────────────────────────────────────────────────────

    /**
     * Every uploaded image is decoded through this class, and that only stays true if nobody adds a
     * plain ImageIO.read back. No exceptions: the watermark stamp, which watermark.logo can now point at a
     * file on the host, is read through it as well.
     */
    @Test
    void nothingDecodesAnUploadWithPlainImageIo() throws IOException {
        Path sources = Path.of("src/main/java");
        try (Stream<Path> files = Files.walk(sources)) {
            List<String> offenders = files
                    .filter(file -> file.toString().endsWith(".java"))
                    // macOS writes binary "._" sidecars next to sources on non-APFS volumes.
                    .filter(file -> !file.getFileName().toString().startsWith("._"))
                    .filter(file -> !file.endsWith("BoundedImageReader.java"))
                    .filter(BoundedImageReaderTest::decodesWithPlainImageIo)
                    .map(Path::toString)
                    .toList();
            assertThat(offenders).isEmpty();
        }
    }

    private static boolean decodesWithPlainImageIo(Path file) {
        try {
            String source = Files.readString(file);
            return source.contains("ImageIO.read(");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
