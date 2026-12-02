package com.buyology.ecommerce.infrastructure.external;

import org.junit.jupiter.api.Test;

import static com.buyology.ecommerce.common.utils.ImageFixtures.encoded;
import static com.buyology.ecommerce.common.utils.ImageFixtures.flatPng;
import static com.buyology.ecommerce.common.utils.ImageFixtures.pngDeclaring;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Stamping needs the whole image in memory, twice. Above the limit the image goes up unstamped, the
 * same way anything else this cannot process does, because watermarking must never block an upload.
 */
class WatermarkServicePixelCapTest {

    private final WatermarkService service = new WatermarkService(true, 0.55f, 0.20, 0.03);

    @Test
    void stampsAnOrdinaryProductPhoto() {
        assertThat(service.apply(encoded("jpeg", 200, 100), "image/jpeg")).isPresent();
        assertThat(service.apply(encoded("png", 200, 100), "image/png")).isPresent();
    }

    @Test
    void leavesAnImageOverTheCapUnstampedRatherThanDecodingIt() {
        // Just over 64 megapixels, and fully valid: without the cap this decodes and comes back stamped.
        assertThat(service.apply(flatPng(8_100, 8_100), "image/png")).isEmpty();
    }

    @Test
    void neverThrowsOnABomb() {
        assertThat(service.apply(pngDeclaring(30_000, 30_000), "image/png")).isEmpty();
    }
}
