package com.buyology.ecommerce.infrastructure.external;

import com.buyology.ecommerce.infrastructure.catalogue.CatalogueVersionService;
import com.buyology.ecommerce.infrastructure.catalogue.CatalogueVersionView;
import com.buyology.ecommerce.infrastructure.catalogue.MutableClock;
import com.buyology.ecommerce.infrastructure.catalogue.RedisCatalogueVersionStore;
import com.buyology.ecommerce.infrastructure.config.ContaboProperties;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.mock.web.MockMultipartFile;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Public image URLs: the same on every replica for six days without asking each other, valid for
 * SigV4's full seven, and new the moment the picture at a key is replaced. Real signing, offline.
 */
class ContaboStableImageUrlTest {

    private static final String BUCKET = "test-bucket";
    private static final String KEY = "products/9f1c/photo.jpg";
    private static final DateTimeFormatter AMZ_DATE = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);

    private final S3Presigner presigner = S3Presigner.builder()
            .region(Region.US_EAST_1)
            .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("test-key", "test-secret")))
            .endpointOverride(URI.create("https://cdn.example.test"))
            .serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(true).build())
            .build();

    /** One Redis, shared by both replicas below, kept in a map. */
    private final Map<String, String> redisData = new ConcurrentHashMap<>();
    private final AtomicBoolean redisDown = new AtomicBoolean();
    private final StringRedisTemplate redis = fakeRedis();

    private final long windowStart = ContaboObjectService.windowStart(KEY, Instant.parse("2026-12-04T10:00:00Z").getEpochSecond());
    private final MutableClock clock = new MutableClock(Instant.ofEpochSecond(windowStart).plus(Duration.ofHours(1)));

    private final CatalogueVersionService versionsA = versionsReadingTheSharedEpoch();
    private final CatalogueVersionService versionsB = versionsReadingTheSharedEpoch();
    private final ContaboObjectService replicaA = replica(versionsA);
    private final ContaboObjectService replicaB = replica(versionsB);

    @AfterEach
    void close() {
        presigner.close();
    }

    private ContaboObjectService replica(CatalogueVersionService versions) {
        ContaboProperties properties = new ContaboProperties();
        properties.setBucketName(BUCKET);
        properties.setPublicUrl("https://storage.example.test/" + BUCKET);
        properties.setAccessKey("test-key");
        properties.setSecretKey("test-secret");
        ContaboObjectService service = new ContaboObjectService(mock(S3Client.class), presigner, presigner, properties,
                mock(WatermarkService.class), redis, clock);
        service.setCatalogueVersions(versions);
        return service;
    }

    /** What each replica reads every second: the shared image epoch, through the catalogue version. */
    private CatalogueVersionService versionsReadingTheSharedEpoch() {
        CatalogueVersionService versions = mock(CatalogueVersionService.class);
        when(versions.isTrusted()).thenAnswer(call -> !redisDown.get());
        when(versions.snapshot()).thenAnswer(call -> new CatalogueVersionView.Snapshot(1, Instant.EPOCH, 0,
                Long.parseLong(redisData.getOrDefault(RedisCatalogueVersionStore.IMAGE_EPOCH_KEY, "0"))));
        return versions;
    }

    @SuppressWarnings("unchecked")
    private StringRedisTemplate fakeRedis() {
        StringRedisTemplate template = mock(StringRedisTemplate.class);
        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(template.opsForValue()).thenReturn(values);
        when(values.get(anyString())).thenAnswer(call -> {
            if (redisDown.get()) throw new IllegalStateException("redis down");
            return redisData.get(call.<String>getArgument(0));
        });
        when(template.delete(anyString())).thenAnswer(call -> redisData.remove(call.<String>getArgument(0)) != null);
        // The REVISE script, as Redis would run it.
        when(template.execute(any(RedisScript.class), anyList(), any(), any())).thenAnswer(call -> {
            if (redisDown.get()) throw new IllegalStateException("redis down");
            List<String> keys = call.getArgument(1);
            long revision = Long.parseLong(call.getArgument(2));
            long current = Long.parseLong(redisData.getOrDefault(keys.get(0), "0"));
            if (current >= revision) revision = current + 1;
            redisData.put(keys.get(0), String.valueOf(revision));
            redisData.merge(keys.get(1), "1", (a, b) -> String.valueOf(Long.parseLong(a) + 1));
            return revision;
        });
        return template;
    }

    private static String param(String url, String name) {
        for (String pair : URI.create(url).getRawQuery().split("&")) {
            int eq = pair.indexOf('=');
            if (pair.substring(0, eq).equals(name)) return URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8);
        }
        return null;
    }

    private static Instant signedAt(String url) {
        return Instant.from(AMZ_DATE.parse(param(url, "X-Amz-Date")));
    }

    // ── Stable ───────────────────────────────────────────────────────────────

    @Test
    void bothReplicasHandOutTheSameUrlWithoutAskingEachOther() {
        String a = replicaA.getPresignedUrl(KEY);
        redisDown.set(true); // not even a shared read is needed for this
        String b = replicaB.getPresignedUrl(KEY);

        assertThat(a).isEqualTo(b);
        assertThat(signedAt(a)).isEqualTo(Instant.ofEpochSecond(windowStart));
        assertThat(param(a, "X-Amz-Expires")).isEqualTo("604800");
        assertThat(param(a, "response-cache-control")).isEqualTo("public, max-age=604800, immutable");
        assertThat(a).startsWith("https://cdn.example.test/" + BUCKET + "/" + KEY + "?");
    }

    @Test
    void theUrlHoldsForTheWholeWindowAndTurnsOverAtItsEnd() {
        String first = replicaA.getPresignedUrl(KEY);
        clock.advance(Duration.ofDays(5).plusHours(22));
        assertThat(replicaB.getPresignedUrl(KEY)).isEqualTo(first);

        clock.set(Instant.ofEpochSecond(windowStart).plus(Duration.ofDays(6)));
        String next = replicaA.getPresignedUrl(KEY);
        assertThat(next).isNotEqualTo(first);
        assertThat(signedAt(next)).isEqualTo(Instant.ofEpochSecond(windowStart).plus(Duration.ofDays(6)));
        assertThat(replicaB.getPresignedUrl(KEY)).isEqualTo(next);
    }

    @Test
    void aUrlIsNeverHandedOutWithLessThanADayLeft() {
        Instant lastUse = Instant.ofEpochSecond(windowStart).plus(Duration.ofDays(6)).minusSeconds(1);
        clock.set(lastUse);
        String url = replicaA.getPresignedUrl(KEY);
        Instant expires = signedAt(url).plusSeconds(Long.parseLong(param(url, "X-Amz-Expires")));
        assertThat(Duration.between(lastUse, expires)).isGreaterThanOrEqualTo(Duration.ofDays(1));
    }

    @Test
    void windowsAreStaggeredAcrossKeysSoTheCatalogueDoesNotTurnOverAtOnce() {
        long now = Instant.parse("2026-12-04T10:00:00Z").getEpochSecond();
        long distinct = java.util.stream.IntStream.range(0, 50)
                .mapToLong(i -> ContaboObjectService.windowStart("products/" + i + "/a.jpg", now))
                .distinct().count();
        assertThat(distinct).isGreaterThan(40);
        assertThat(ContaboObjectService.windowStart(KEY, now)).isLessThanOrEqualTo(now)
                .isGreaterThan(now - Duration.ofDays(6).toSeconds());
    }

    @Test
    void theFixedTimeSignatureIsExactlyWhatTheSdkProducesAtThatTime() {
        GetObjectRequest request = GetObjectRequest.builder().bucket(BUCKET).key(KEY)
                .responseCacheControl(ContaboObjectService.IMAGE_CACHE_CONTROL).build();
        String sdk = presigner.presignGetObject(b -> b.signatureDuration(Duration.ofDays(7)).getObjectRequest(request))
                .url().toString();

        String ours = new StableUrlSigner(presigner, "test-key", "test-secret")
                .sign(request, signedAt(sdk), Duration.ofDays(7));

        assertThat(ours).isEqualTo(sdk);
    }

    @Test
    void withoutTheSecretKeyItStillSignsJustNotStably() {
        ContaboProperties properties = new ContaboProperties();
        properties.setBucketName(BUCKET);
        properties.setPublicUrl("https://storage.example.test/" + BUCKET);
        ContaboObjectService service = new ContaboObjectService(mock(S3Client.class), presigner, presigner, properties,
                mock(WatermarkService.class), redis, clock);
        String url = service.getPresignedUrl(KEY);
        assertThat(param(url, "X-Amz-Expires")).isEqualTo("604800");
        assertThat(param(url, "response-cache-control")).isEqualTo("public, max-age=604800, immutable");
    }

    // ── A replaced picture gets a new URL at once ────────────────────────────

    @Test
    void replacingAPictureChangesItsUrlOnBothReplicasAtOnce() {
        String before = replicaA.getPresignedUrl(KEY);
        assertThat(replicaB.getPresignedUrl(KEY)).isEqualTo(before);
        clock.advance(Duration.ofHours(2));

        replicaA.uploadBytes(KEY, new byte[]{1, 2, 3}, "image/jpeg");

        String afterA = replicaA.getPresignedUrl(KEY);
        String afterB = replicaB.getPresignedUrl(KEY);
        assertThat(afterA).isNotEqualTo(before);
        assertThat(signedAt(afterA)).isEqualTo(clock.instant().truncatedTo(java.time.temporal.ChronoUnit.SECONDS));
        assertThat(afterB).as("the other replica drops its copy when the image epoch moves").isEqualTo(afterA);
        verify(versionsA).bumpAfterCommit("product image " + KEY);
    }

    @Test
    void twoReplacementsInOneSecondStillGetTwoUrls() {
        replicaA.deleteFile(KEY);
        String first = replicaA.getPresignedUrl(KEY);
        replicaB.uploadBytes(KEY, new byte[]{4}, "image/jpeg");
        String second = replicaA.getPresignedUrl(KEY);
        assertThat(second).isNotEqualTo(first);
        assertThat(replicaB.getPresignedUrl(KEY)).isEqualTo(second);
    }

    @Test
    void aBannerReplacedThroughTheStreamingUploadAlsoGetsANewUrl() {
        String banner = "banners/home/hero.webp";
        String before = replicaA.getPresignedUrl(banner);
        clock.advance(Duration.ofMinutes(3));

        replicaB.uploadFile(banner, new MockMultipartFile("file", "hero.webp", "image/webp", new byte[]{9}));

        assertThat(replicaA.getPresignedUrl(banner)).isNotEqualTo(before);
        verify(versionsB, never()).bumpAfterCommit("product image " + banner);
    }

    @Test
    void aCopyOntoAKeyCountsAsReplacingIt() {
        String before = replicaA.getPresignedUrl(KEY);
        clock.advance(Duration.ofMinutes(1));
        replicaA.copyObject("staging/upload.jpg", KEY);
        assertThat(replicaA.getPresignedUrl(KEY)).isNotEqualTo(before);
    }

    @Test
    void withRedisDownAReplacementStillShowsOnThisReplicaAndNothingFails() {
        String before = replicaA.getPresignedUrl(KEY);
        redisDown.set(true);
        clock.advance(Duration.ofMinutes(1));

        replicaA.uploadBytes(KEY, new byte[]{1}, "image/jpeg");

        assertThat(replicaA.getPresignedUrl(KEY)).isNotEqualTo(before);
        assertThat(replicaB.getPresignedUrl(KEY)).as("the other replica cannot hear of it until Redis returns")
                .isEqualTo(before);
    }

    // ── Private files are untouched ──────────────────────────────────────────

    @Test
    void privateFilesKeepTheirShortSeparateLinks() {
        String avatar = replicaA.getPresignedUrl("users/1/avatar/1.webp");
        assertThat(param(avatar, "X-Amz-Expires")).isEqualTo("7200");
        assertThat(param(avatar, "response-content-type")).isEqualTo("image/webp");
        assertThat(param(avatar, "response-cache-control")).isNull();
        assertThat(param(replicaA.getPresignedUrl("support/1/a.pdf"), "X-Amz-Expires")).isEqualTo("7200");
        assertThat(redisData).isEmpty();
    }
}
