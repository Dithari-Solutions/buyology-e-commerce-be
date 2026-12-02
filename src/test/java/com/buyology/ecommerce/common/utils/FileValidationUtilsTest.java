package com.buyology.ecommerce.common.utils;

import com.buyology.ecommerce.common.exception.FileValidationException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockMultipartFile;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

import static com.buyology.ecommerce.common.utils.ImageFixtures.encode;
import static com.buyology.ecommerce.common.utils.ImageFixtures.encoded;
import static com.buyology.ecommerce.common.utils.ImageFixtures.isoFile;
import static com.buyology.ecommerce.common.utils.ImageFixtures.pngDeclaring;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FileValidationUtilsTest {

    // RIFF....WEBP container header (enough for the magic-byte check).
    private static byte[] webpBytes() {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        b.writeBytes(new byte[]{'R', 'I', 'F', 'F'});
        b.writeBytes(new byte[]{0, 0, 0, 0});
        b.writeBytes(new byte[]{'W', 'E', 'B', 'P'});
        b.writeBytes(new byte[]{'V', 'P', '8', ' '}); // padding
        return b.toByteArray();
    }

    private static byte[] pdfBytes() {
        return "%PDF-1.4\n%âãÏÓ\n1 0 obj".getBytes();
    }

    // ── Image content-type spoofing ──────────────────────────────────────────

    @Test
    void rejectsScriptDisguisedAsPng() {
        // .png extension + forged image/png MIME but the body is a script.
        MockMultipartFile f = new MockMultipartFile(
                "file", "evil.png", "image/png", "<script>alert(1)</script>".getBytes());
        assertThrows(FileValidationException.class, () -> FileValidationUtils.validateImage(f));
    }

    @Test
    void rejectsBinaryWithWrongMagicAsPng() {
        // Forged MIME/extension, but bytes are neither image nor script — magic check fails.
        MockMultipartFile f = new MockMultipartFile(
                "file", "fake.png", "image/png", new byte[]{0x00, 0x01, 0x02, 0x03, 0x04, 0x05});
        assertThrows(FileValidationException.class, () -> FileValidationUtils.validateImage(f));
    }

    @Test
    void acceptsRealWebpImage() {
        MockMultipartFile f = new MockMultipartFile("file", "ok.webp", "image/webp", webpBytes());
        assertDoesNotThrow(() -> FileValidationUtils.validateImage(f));
    }

    // ── Document validation ──────────────────────────────────────────────────

    @Test
    void acceptsRealPdfDocument() {
        MockMultipartFile f = new MockMultipartFile("file", "license.pdf", "application/pdf", pdfBytes());
        assertDoesNotThrow(() -> FileValidationUtils.validateDocument(f));
    }

    @Test
    void rejectsNonPdfDisguisedAsPdf() {
        MockMultipartFile f = new MockMultipartFile(
                "file", "evil.pdf", "application/pdf", "GIF89a not really a pdf".getBytes());
        assertThrows(FileValidationException.class, () -> FileValidationUtils.validateDocument(f));
    }

    @Test
    void rejectsDisallowedDocumentExtension() {
        MockMultipartFile f = new MockMultipartFile(
                "file", "payload.exe", "application/octet-stream", pdfBytes());
        assertThrows(FileValidationException.class, () -> FileValidationUtils.validateDocument(f));
    }

    @Test
    void rejectsWebpDocumentThatIsNotReallyWebp() {
        MockMultipartFile f = new MockMultipartFile(
                "file", "license.webp", "image/webp", "just some text, not a picture".getBytes());
        assertThrows(FileValidationException.class, () -> FileValidationUtils.validateDocument(f));
    }

    @Test
    void acceptsRealWebpDocument() {
        MockMultipartFile f = new MockMultipartFile("file", "license.webp", "image/webp", webpBytes());
        assertDoesNotThrow(() -> FileValidationUtils.validateDocument(f));
    }

    // ── Decompression bombs ──────────────────────────────────────────────────

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"bmp", "tiff"})
    void refusesAnotherFormatWearingADocumentImagesName(String format) {
        // The file's bytes pick the reader, so the name "licence.png" kept nothing out of the decoders.
        byte[] bytes = ImageFixtures.encoded(format, 8, 8);

        assertThrows(FileValidationException.class, () -> FileValidationUtils.validateDocument(
                new MockMultipartFile("file", "licence.png", "image/png", bytes)));
    }

    @Test
    void refusesDocumentThatDeclaresAnEnormousImage() {
        MockMultipartFile f = new MockMultipartFile(
                "file", "license.png", "image/png", pngDeclaring(30_000, 30_000));
        FileValidationException e = assertThrows(FileValidationException.class,
                () -> FileValidationUtils.validateDocument(f));
        assertTrue(e.getMessage().contains("too large"), e.getMessage());
    }

    @Test
    void refusesImageThatDeclaresAnEnormousSize() {
        MockMultipartFile f = new MockMultipartFile(
                "file", "photo.png", "image/png", pngDeclaring(30_000, 30_000));
        assertThrows(FileValidationException.class, () -> FileValidationUtils.validateImage(f));
    }

    @Test
    void refusesSupplierImageThatDeclaresAnEnormousSize() {
        MockMultipartFile f = new MockMultipartFile(
                "file", "product.png", "image/png", pngDeclaring(30_000, 30_000));
        assertThrows(FileValidationException.class, () -> FileValidationUtils.validateSupplierProductImage(f));
    }

    @Test
    void stillAcceptsARealImageAboveTheDecodeBudget() {
        // 6 megapixels: subsampled for the check, and the upload itself is untouched.
        MockMultipartFile f = new MockMultipartFile("file", "photo.jpg", "image/jpeg", encoded("jpeg", 3_000, 2_000));
        assertDoesNotThrow(() -> FileValidationUtils.validateImage(f));
    }

    @Test
    void aRealGifStillPassesTheIntegrityDecode() {
        MockMultipartFile f = new MockMultipartFile("file", "a.gif", "image/gif", encoded("gif", 64, 48));
        assertDoesNotThrow(() -> FileValidationUtils.validateImage(f));
    }

    /** Subsampling must not change the answer the transparency heuristic gives. */
    @Test
    void transparencyCheckSeesThroughSubsamplingInBothDirections() {
        BufferedImage cutOut = new BufferedImage(3_000, 2_000, BufferedImage.TYPE_INT_ARGB);
        for (int y = 500; y < 1_500; y++) {
            for (int x = 500; x < 2_500; x++) {
                cutOut.setRGB(x, y, 0xFF336699);
            }
        }
        assertDoesNotThrow(() -> FileValidationUtils.validateSupplierProductImage(
                new MockMultipartFile("file", "ok.png", "image/png", encode(cutOut, "png"))));

        BufferedImage opaque = new BufferedImage(3_000, 2_000, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 2_000; y++) {
            for (int x = 0; x < 3_000; x++) {
                opaque.setRGB(x, y, 0xFF336699);
            }
        }
        assertThrows(FileValidationException.class, () -> FileValidationUtils.validateSupplierProductImage(
                new MockMultipartFile("file", "flat.png", "image/png", encode(opaque, "png"))));
    }

    // ── Customer photos ──────────────────────────────────────────────────────

    private static FileValidationUtils.CustomerImage inspect(String name, String declaredType, byte[] bytes) {
        return FileValidationUtils.inspectCustomerImage(new MockMultipartFile("images", name, declaredType, bytes));
    }

    /** The whole point of the check: the app sends these, and nothing server-side can decode them. */
    @Test
    void iphoneHeicPassesAndIsStoredAsHeic() {
        byte[] heic = isoFile("heic", "mif1", "heic");
        assertEquals(new FileValidationUtils.CustomerImage("image/heic", "heic"), inspect("IMG_0001.HEIC", "image/heic", heic));
        // Android and older web clients may not label it at all.
        assertEquals(new FileValidationUtils.CustomerImage("image/heic", "heic"), inspect("IMG_0001.heic", "", heic));
        assertEquals(new FileValidationUtils.CustomerImage("image/heic", "heic"), inspect("photo", "application/octet-stream", heic));
    }

    @Test
    void heicFromEncodersThatLeadWithTheGenericBrandStillPasses() {
        assertEquals("image/heic", inspect("a.heic", "image/heic", isoFile("mif1", "heic")).contentType());
        assertEquals("image/heic", inspect("a.heif", "image/heif", isoFile("msf1", "hevc")).contentType());
    }

    @Test
    void plainHeifAndAvifPass() {
        assertEquals(new FileValidationUtils.CustomerImage("image/heif", "heif"), inspect("a.heif", "image/heif", isoFile("mif1", "miaf")));
        assertEquals(new FileValidationUtils.CustomerImage("image/avif", "avif"), inspect("a.avif", "image/avif", isoFile("avif", "mif1", "miaf")));
    }

    @Test
    void everyOtherFormatAPersonCanPickPasses() {
        assertEquals("image/jpeg", inspect("a.jpg", "image/jpeg", encoded("jpeg", 8, 8)).contentType());
        assertEquals("image/png", inspect("a.png", "image/png", encoded("png", 8, 8)).contentType());
        assertEquals("image/gif", inspect("a.gif", "image/gif", encoded("gif", 8, 8)).contentType());
        assertEquals("image/bmp", inspect("a.bmp", "image/bmp", encoded("bmp", 8, 8)).contentType());
        assertEquals("image/tiff", inspect("a.tif", "image/tiff", encoded("tiff", 8, 8)).contentType());
        assertEquals("image/webp", inspect("a.webp", "image/webp", webpBytes()).contentType());
    }

    @Test
    void theStoredTypeComesFromTheBytesNotTheClient() {
        assertEquals(new FileValidationUtils.CustomerImage("image/png", "png"),
                inspect("page.html", "text/html", encoded("png", 8, 8)));
        assertEquals(new FileValidationUtils.CustomerImage("image/jpeg", "jpg"),
                inspect("x.heic", "image/heic", encoded("jpeg", 8, 8)));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "<!DOCTYPE html><html><body>Sign in</body></html>",
            "<html><script>alert(1)</script></html>",
            "<?xml version=\"1.0\"?><svg xmlns=\"http://www.w3.org/2000/svg\"/>",
            "<svg xmlns=\"http://www.w3.org/2000/svg\" onload=\"alert(1)\"/>",
            "%PDF-1.7 not a photo",
            "plain text"
    })
    void anythingElseIsRefusedWhateverItClaimsToBe(String body) {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        assertThrows(FileValidationException.class, () -> inspect("photo.jpg", "image/jpeg", bytes));
        assertThrows(FileValidationException.class, () -> inspect("page.html", "text/html", bytes));
        assertThrows(FileValidationException.class, () -> inspect("a.svg", "image/svg+xml", bytes));
    }

    @Test
    void aVideoSharingHeicsContainerIsNotAPhoto() {
        assertThrows(FileValidationException.class, () -> inspect("a.mp4", "video/mp4", isoFile("isom", "iso2", "mp41")));
        assertThrows(FileValidationException.class, () -> inspect("a.mov", "video/quicktime", isoFile("qt  ")));
        assertThrows(FileValidationException.class, () -> inspect("a.heic", "image/heic", isoFile("mp42", "isom")));
    }

    @Test
    void refusesAFileOverThePerFileCap() {
        MockMultipartFile tooBig = new MockMultipartFile("images", "a.jpg", "image/jpeg", encoded("jpeg", 8, 8)) {
            @Override
            public long getSize() {
                return 64L * 1024 * 1024 + 1;
            }
        };
        assertThrows(FileValidationException.class, () -> FileValidationUtils.inspectCustomerImage(tooBig));
    }

    @Test
    void acceptsAFileExactlyAtThePerFileCap() {
        MockMultipartFile atTheCap = new MockMultipartFile("images", "a.jpg", "image/jpeg", encoded("jpeg", 8, 8)) {
            @Override
            public long getSize() {
                return 64L * 1024 * 1024;
            }
        };
        assertDoesNotThrow(() -> FileValidationUtils.inspectCustomerImage(atTheCap));
    }

    @Test
    void refusesACustomerImageThatDeclaresAnEnormousSize() {
        assertThrows(FileValidationException.class, () -> inspect("a.png", "image/png", pngDeclaring(30_000, 30_000)));
    }

    @Test
    void refusesAnEmptyCustomerImage() {
        assertThrows(FileValidationException.class, () -> inspect("a.jpg", "image/jpeg", new byte[0]));
        assertThrows(FileValidationException.class, () -> FileValidationUtils.inspectCustomerImage(null));
    }

    /**
     * The script scan reads binary as text, so a photo edited by a script, whose metadata says
     * "python", is refused by it. That must not cost a customer their refund evidence.
     */
    @Test
    void aPhotoWhoseMetadataMentionsAScriptLanguageIsStillAPhoto() {
        ByteArrayOutputStream tagged = new ByteArrayOutputStream();
        tagged.writeBytes(encoded("jpeg", 8, 8));
        tagged.writeBytes("Software: python-pillow".getBytes(StandardCharsets.UTF_8));
        assertEquals("image/jpeg", inspect("a.jpg", "image/jpeg", tagged.toByteArray()).contentType());
    }

    // ── Filename sanitization ────────────────────────────────────────────────

    @Test
    void sanitizeStripsPathTraversal() {
        // Directory components are dropped entirely — only a safe basename survives.
        assertEquals("passwd", FileValidationUtils.sanitizeFilename("../../etc/passwd"));
        assertEquals("file.png", FileValidationUtils.sanitizeFilename("/abs/path/file.png"));
    }

    @Test
    void sanitizeReplacesUnsafeCharsAndStripsLeadingDots() {
        assertEquals("my_file.png", FileValidationUtils.sanitizeFilename("my file.png"));
        assertEquals("file", FileValidationUtils.sanitizeFilename(".."));
        assertEquals("file", FileValidationUtils.sanitizeFilename(null));
    }
}
