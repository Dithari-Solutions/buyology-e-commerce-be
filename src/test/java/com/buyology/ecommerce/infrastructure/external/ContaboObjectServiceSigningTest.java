package com.buyology.ecommerce.infrastructure.external;

import com.buyology.ecommerce.infrastructure.config.ContaboProperties;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.mock.web.MockMultipartFile;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

import java.net.URI;
import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * What a signed link lets a browser do. Uses a real presigner, because the query string it produces
 * is the entire behaviour under test. Signing is offline: nothing here touches the network.
 */
class ContaboObjectServiceSigningTest {

    private static final String BUCKET = "test-bucket";
    private static final String PUBLIC_URL = "https://storage.example.test/" + BUCKET;

    private final S3Client s3 = mock(S3Client.class);
    private final S3Presigner presigner = S3Presigner.builder()
            .region(Region.EU_CENTRAL_1)
            .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("test-key", "test-secret")))
            .endpointOverride(URI.create("https://storage.example.test"))
            .serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(true).build())
            .build();
    private final StringRedisTemplate redis = redisThatKnowsNothing();
    private final ContaboObjectService service =
            new ContaboObjectService(s3, presigner, presigner, properties(), mock(WatermarkService.class), redis);

    private static ContaboProperties properties() {
        ContaboProperties properties = new ContaboProperties();
        properties.setBucketName(BUCKET);
        properties.setPublicUrl(PUBLIC_URL);
        return properties;
    }

    @SuppressWarnings("unchecked")
    private static StringRedisTemplate redisThatKnowsNothing() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(values.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);
        return redis;
    }

    @AfterEach
    void closePresigner() {
        presigner.close();
    }

    // ── What a private link serves ───────────────────────────────────────────

    @Test
    void aPrivatePhotoIsForcedToItsImageTypeSoItStillOpensInATab() {
        assertThat(service.getPresignedUrl("repairs/1/image.jpg"))
                .contains("response-content-type=image%2Fjpeg")
                .doesNotContain("response-content-disposition");
        assertThat(service.getPresignedUrl("sell-requests/1/IMG_0001.HEIC"))
                .contains("response-content-type=image%2Fheic");
        assertThat(service.getPresignedUrl("refunds/1/2_photo.png"))
                .contains("response-content-type=image%2Fpng");
        assertThat(service.getPresignedUrl("users/1/avatar/1.webp"))
                .contains("response-content-type=image%2Fwebp");
    }

    @Test
    void aTradeLicencePdfStillOpensInATab() {
        assertThat(service.getPresignedUrl("documents/b2b-licenses/1/license.pdf"))
                .contains("response-content-type=application%2Fpdf")
                .doesNotContain("response-content-disposition");
    }

    /** Stored before uploads were checked, so its object may well say text/html. */
    @Test
    void anythingThatCouldRunIsDownloadedNotRendered() {
        for (String key : List.of("support/1/page.html", "repairs/1/fake.HTM", "sell-requests/1/logo.svg",
                "b2b-requests/1/page.xhtml", "support/1/no-extension", "support/1.jpg/no-extension")) {
            assertThat(service.getPresignedUrl(key)).as(key)
                    .contains("response-content-disposition=attachment")
                    .doesNotContain("response-content-type");
        }
    }

    @Test
    void oldOrderProofsWithNoExtensionKeepOpeningInATab() {
        assertThat(service.getPresignedUrl("orders/1/pickup-2"))
                .contains("response-content-type=image%2Fjpeg")
                .doesNotContain("response-content-disposition");
    }

    @Test
    void publicCatalogueImagesAreSignedAsBefore() {
        assertThat(service.getPresignedUrl("products/1/photo.jpg"))
                .contains("response-cache-control")
                .doesNotContain("response-content-type")
                .doesNotContain("response-content-disposition");
    }

    @Test
    void anExternalAvatarIsLeftAlone() {
        String google = "https://lh3.googleusercontent.com/a/photo";
        assertThat(service.getPresignedUrl(google)).isEqualTo(google);
    }

    // ── Reading a newline-joined key list ────────────────────────────────────

    @Test
    void anOldRowKeepsEveryRealPhoto() {
        List<String> urls = service.getPresignedUrlsUnder("sell-requests/",
                "sell-requests/1/IMG 0001.HEIC\nsell-requests/2/my photo (1).jpg\n\n  sell-requests/3/a..b.png  ");

        assertThat(urls).hasSize(3);
    }

    @Test
    void aSmuggledSecondKeyIsNotSigned() {
        List<String> urls = service.getPresignedUrlsUnder("sell-requests/",
                "sell-requests/1/a.jpg\ndocuments/b2b-licenses/9/license.pdf");

        assertThat(urls).hasSize(1);
        assertThat(urls.get(0)).contains("sell-requests/1/a.jpg").doesNotContain("license");
    }

    @Test
    void aSmuggledExternalUrlIsDroppedNotPassedThrough() {
        List<String> urls = service.getPresignedUrlsUnder("repairs/",
                "repairs/1/a.jpg\nhttp://evil.example/track.gif\nhttps://evil.example/x.jpg");

        assertThat(urls).hasSize(1);
        assertThat(urls.get(0)).doesNotContain("evil.example");
    }

    @Test
    void aKeyCannotWalkOutOfItsPrefix() {
        assertThat(service.getPresignedUrlsUnder("support/", "support/../documents/b2b-licenses/9/l.pdf")).isEmpty();
        assertThat(service.getPresignedUrlsUnder("support/", "support/./x/../../users/1/a.jpg")).isEmpty();
    }

    @Test
    void aPrefixMustMatchAsAWholeFolder() {
        assertThat(service.getPresignedUrlsUnder("support/", "support-private/1/a.jpg")).isEmpty();
    }

    @Test
    void aFullUrlInOurOwnBucketIsStillRecognised() {
        List<String> urls = service.getPresignedUrlsUnder("repairs/", PUBLIC_URL + "/repairs/1/a.jpg?old=signature");

        assertThat(urls).hasSize(1);
        assertThat(urls.get(0)).contains("/repairs/1/a.jpg").doesNotContain("old=signature");
    }

    @Test
    void aFullUrlToAnotherPrefixInOurBucketIsNot() {
        assertThat(service.getPresignedUrlsUnder("repairs/", PUBLIC_URL + "/documents/b2b-licenses/9/l.pdf")).isEmpty();
    }

    @Test
    void noKeysMeansNoLinks() {
        assertThat(service.getPresignedUrlsUnder("repairs/", null)).isEmpty();
        assertThat(service.getPresignedUrlsUnder("repairs/", "  ")).isEmpty();
    }

    // ── Courier proof values ─────────────────────────────────────────────────

    @Test
    void aCourierCannotBeHandedALinkToSomeoneElsesFile() {
        for (String value : List.of("documents/b2b-licenses/9/license.pdf", "refunds/1/a.jpg", "users/1/avatar/1.jpg",
                "suppliers/1/trade-license-a.pdf", "support/1/a.jpg", "sell-requests/1/a.jpg", "repairs/1/a.jpg",
                "b2b-requests/1/a.jpg", "revenue-exports/platform/2026/a.csv",
                PUBLIC_URL + "/documents/b2b-licenses/9/license.pdf")) {
            assertThat(service.getPresignedCourierUrl(value)).as(value).isNull();
        }
    }

    @Test
    void aRealProofPhotoStillSigns() {
        assertThat(service.getPresignedCourierUrl("delivery-proofs/1/door.jpg")).contains("delivery-proofs/1/door.jpg");
        assertThat(service.getPresignedCourierUrl("orders/1/pickup-2.jpg")).contains("orders/1/pickup-2.jpg");
        assertThat(service.getPresignedCourierUrl("orders/1/pickup-2")).contains("orders/1/pickup-2");
    }

    @Test
    void aProofValueFromAnotherHostIsPassedThroughAsBefore() {
        String external = "https://courier.example/proof/1.jpg";
        assertThat(service.getPresignedCourierUrl(external)).isEqualTo(external);
        assertThat(service.getPresignedCourierUrl(null)).isNull();
        assertThat(service.getPresignedCourierUrl(" ")).isNull();
    }

    // ── Storing ──────────────────────────────────────────────────────────────

    @Test
    void theServerChosenTypeIsTheOneStored() {
        MockMultipartFile file = new MockMultipartFile("images", "page.html", "text/html", new byte[]{1, 2, 3});

        service.uploadFile("support/1/image.png", file, "image/png");

        assertThat(storedRequest().contentType()).isEqualTo("image/png");
    }

    @Test
    void uploadsThatDoNotChooseKeepTheValidatedTypeTheyCameWith() {
        MockMultipartFile file = new MockMultipartFile("file", "license.pdf", "application/pdf", new byte[]{1, 2, 3});

        service.uploadFile("documents/b2b-licenses/1/license.pdf", file);

        assertThat(storedRequest().contentType()).isEqualTo("application/pdf");
    }

    private PutObjectRequest storedRequest() {
        ArgumentCaptor<PutObjectRequest> request = ArgumentCaptor.forClass(PutObjectRequest.class);
        verify(s3).putObject(request.capture(), any(RequestBody.class));
        return request.getValue();
    }
}
