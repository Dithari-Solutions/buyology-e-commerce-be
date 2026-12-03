package com.buyology.ecommerce.infrastructure.external;

import com.buyology.ecommerce.infrastructure.catalogue.CatalogueVersionService;
import com.buyology.ecommerce.infrastructure.catalogue.RedisCatalogueVersionStore;
import com.buyology.ecommerce.infrastructure.config.ContaboProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.*;
import org.springframework.beans.factory.annotation.Qualifier;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;
import software.amazon.awssdk.services.s3.presigner.model.PutObjectPresignRequest;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

@Service
public class ContaboObjectService {

    // Object-key prefixes whose images we brand with the (Dithari) watermark.
    // ONLY product catalog images are watermarked. Story, banner, news (marketing/
    // editorial) and users/ (avatars), refunds/ (evidence), documents (licenses)
    // must NOT be altered.
    private static final List<String> WATERMARK_PREFIXES = List.of("products/");

    /**
     * Key prefixes whose URLs are held steady rather than re-signed per call.
     *
     * <p>These are the images every visitor is shown, and a signature that changes on each
     * render defeats every cache between the object store and the screen. The home banner was
     * the clearest case: signed fresh on every page render, so the largest image on the busiest
     * page was downloaded from storage and re-encoded for each visitor, every time.
     *
     * <p>They are all replaceable at the same key, which is what kept them off this list
     * before. That is handled properly now — {@link #evictPresignedUrl(String)} drops the
     * cached URL the moment an object is overwritten or deleted.
     */
    private static final List<String> CACHEABLE_PREFIXES =
            List.of("products/", "banners/", "stories/", "news/");

    /**
     * Prefixes holding one person's or one business's files. Nothing a courier hands us belongs
     * under any of these, whatever else it may be.
     */
    private static final List<String> PRIVATE_FILE_PREFIXES = List.of(
            "documents/", "suppliers/", "refunds/", "support/", "sell-requests/", "repairs/",
            "b2b-requests/", "users/", "revenue-exports/", "distributor-proofs/");

    /**
     * What a signed link to a private file is served as, going by its key.
     *
     * <p>Uploads used to be stored under whatever type the client declared, so old objects can still
     * say text/html, and a signed link would then render them as a page on a Buyology hostname. The
     * signature therefore carries the type, overriding what is stored, and these are the ones a
     * browser only ever shows as a picture or a document. Anything else, SVG and HTML included, is
     * signed as a download instead. This is an override rather than attachment on every private
     * link because the website and dashboard both open these photos in a new tab from their
     * thumbnails, and a download there would be a step backwards for customers and staff alike.
     */
    private static final Map<String, String> INLINE_SAFE_TYPES = Map.ofEntries(
            Map.entry("jpg", "image/jpeg"), Map.entry("jpeg", "image/jpeg"), Map.entry("jfif", "image/jpeg"),
            Map.entry("png", "image/png"), Map.entry("gif", "image/gif"), Map.entry("webp", "image/webp"),
            Map.entry("heic", "image/heic"), Map.entry("heif", "image/heif"), Map.entry("avif", "image/avif"),
            Map.entry("bmp", "image/bmp"), Map.entry("tif", "image/tiff"), Map.entry("tiff", "image/tiff"),
            Map.entry("pdf", "application/pdf"));

    /**
     * Stable image URLs.
     *
     * <p>Everything between the object store and the screen (browser, Cloudflare, the website's
     * image optimiser) keys on the full URL, signature included. A URL that changes is a fresh
     * download and a fresh encode, so a public image's URL is held identical for as long as SigV4
     * allows, on every replica, without the replicas having to agree through anything:
     * <ul>
     *   <li>Each key has its own fixed {@link #REUSE_WINDOW} of six days, offset by a hash of the key
     *       so the catalogue's URLs do not all turn over in the same second.</li>
     *   <li>Its URL is signed AS IF at the window's start ({@link StableUrlSigner}), for the SigV4
     *       maximum of seven days. Every replica computes the same instant, so every replica produces
     *       the same URL, byte for byte, with Redis or without it. It is handed out until the window
     *       ends, when it still has a day to run, which covers a page rendered just before.</li>
     *   <li>When the object at a key is replaced or deleted, the key gets a REVISION, the moment of
     *       the change, kept in Redis ({@link #REVISION_PREFIX}) until its window ends. A URL is signed
     *       at the later of window start and revision, so the new picture has a new URL at once and no
     *       cache anywhere can answer it with the old bytes. Writing a revision also bumps a shared
     *       counter ({@link RedisCatalogueVersionStore#IMAGE_EPOCH_KEY}) that every replica reads
     *       each second with the catalogue version, and on which they drop the URLs they hold.</li>
     * </ul>
     * A URL's bytes therefore never change, which is what makes {@link #IMAGE_CACHE_CONTROL} safe.
     */
    static final Duration REUSE_WINDOW = Duration.ofDays(6);
    static final Duration SIGNATURE_VALIDITY = StableUrlSigner.MAX_VALIDITY;
    /**
     * Served with every public image (baked into the signed URL as response-cache-control).
     *
     * <p>Seven days, the most a URL can live, and immutable, because the bytes at a URL never change:
     * a replaced picture gets a new URL (see above), and a URL is retired within six days anyway.
     * It was six hours, matching a six-hour signature, which made every browser re-download every
     * product photo each time it came back after a few hours. The cost: a deleted image stays in
     * browsers and at the edge for up to a week after it disappears from every page. Removing one for
     * legal reasons needs a Cloudflare purge of its URL, as it did for the six hours before.
     */
    static final String IMAGE_CACHE_CONTROL =
            "public, max-age=" + Duration.ofDays(7).toSeconds() + ", immutable";
    private static final int PRESIGN_CACHE_MAX_ENTRIES = 20_000;
    /** Per-key revision markers. v2: the v1 entries held whole URLs and simply expire unused. */
    static final String REVISION_PREFIX = "img:rev:v2:";
    /** The previous scheme's shared URLs, still read by a replica on the old build during a deploy. */
    private static final String LEGACY_PRESIGN_PREFIX = "img:presign:v1:";
    /**
     * How long a URL is held without word from Redis: if it is down, another replica's replacement
     * of a picture cannot be heard, so the URL is looked at again soon rather than for days.
     */
    private static final Duration UNSYNCED_REUSE = Duration.ofMinutes(5);
    /** Signing never claims a time further ahead than this, whatever a revision says. */
    private static final long MAX_FUTURE_SECONDS = 300;

    /**
     * Records a revision: never earlier than one already recorded, and one second later when two
     * changes land in the same second, so each replacement gets its own URL. Bumps the image epoch.
     */
    private static final RedisScript<Long> REVISE = new DefaultRedisScript<>(
            "local current = tonumber(redis.call('GET', KEYS[1]) or '0') "
                    + "local revision = tonumber(ARGV[1]) "
                    + "if current >= revision then revision = current + 1 end "
                    + "redis.call('SET', KEYS[1], revision, 'EX', tonumber(ARGV[2])) "
                    + "redis.call('INCR', KEYS[2]) "
                    + "return revision",
            Long.class);

    private static final Logger log = LoggerFactory.getLogger(ContaboObjectService.class);

    /** A URL this replica hands out until {@code reuseUntil}, or until the image epoch moves. */
    private record CachedUrl(String url, long reuseUntilMillis, long imageEpoch) {}

    private final Map<String, CachedUrl> presignedUrlCache = new ConcurrentHashMap<>();
    /** This replica's own replacements, in epoch seconds: what it knows when Redis does not answer. */
    private final Map<String, Long> localRevisions = new ConcurrentHashMap<>();

    private final S3Client s3Client;
    private final S3Presigner s3Presigner;
    /** Signs browser-facing GET URLs, for the CDN hostname when one is configured. */
    private final S3Presigner cdnPresigner;
    private final ContaboProperties properties;
    private final WatermarkService watermarkService;
    private final StringRedisTemplate redis;
    private final StableUrlSigner stableSigner;
    private final Clock clock;
    /** Optional: the shared image epoch, and catalogue bumps when a product picture changes. */
    private volatile CatalogueVersionService catalogueVersions;
    private volatile long lastRedisWarnMillis = Long.MIN_VALUE / 2;

    @Autowired
    public ContaboObjectService(S3Client s3Client, S3Presigner s3Presigner,
                                @Qualifier("cdnPresigner") S3Presigner cdnPresigner,
                                ContaboProperties properties, WatermarkService watermarkService,
                                StringRedisTemplate redis) {
        this(s3Client, s3Presigner, cdnPresigner, properties, watermarkService, redis, Clock.systemUTC());
    }

    ContaboObjectService(S3Client s3Client, S3Presigner s3Presigner, S3Presigner cdnPresigner,
                         ContaboProperties properties, WatermarkService watermarkService,
                         StringRedisTemplate redis, Clock clock) {
        this.s3Client = s3Client;
        this.s3Presigner = s3Presigner;
        this.cdnPresigner = cdnPresigner;
        this.properties = properties;
        this.watermarkService = watermarkService;
        this.redis = redis;
        this.clock = clock;
        this.stableSigner = new StableUrlSigner(cdnPresigner, properties.getAccessKey(), properties.getSecretKey());
    }

    @Autowired(required = false)
    public void setCatalogueVersions(CatalogueVersionService catalogueVersions) {
        this.catalogueVersions = catalogueVersions;
    }

    /**
     * Uploads a file to Contabo S3 and returns the S3 key.
     * Path format: products/{uuid}/{filename}
     *
     * Catalog/marketing images (see {@link #WATERMARK_PREFIXES}) are stamped with
     * the Dithari logo before upload. If watermarking changes the format (e.g.
     * WebP→PNG) the returned key's extension is updated to match, so callers that
     * persist the returned key stay consistent. Watermarking fails open: any issue
     * uploads the original bytes unchanged.
     */
    public String uploadFile(String key, MultipartFile file) {
        return uploadFile(key, file, file.getContentType());
    }

    /**
     * As {@link #uploadFile(String, MultipartFile)}, stored under {@code contentType} instead of
     * whatever the client declared. Customer files come through here, with the type decided from
     * their bytes by {@code FileValidationUtils.inspectCustomerImage}.
     */
    public String uploadFile(String key, MultipartFile file, String contentType) {
        try {
            if (shouldWatermark(key, contentType)) {
                byte[] original = file.getBytes();
                var watermarked = watermarkService.apply(original, contentType);
                if (watermarked.isPresent()) {
                    String finalKey = withExtension(key, watermarked.get().extension());
                    putBytes(finalKey, watermarked.get().bytes(), watermarked.get().contentType());
                    return finalKey;
                }
                // Not processed (unsupported format / decode failure) — upload as-is.
                putBytes(key, original, contentType);
                return key;
            }

            // Non-watermarked path (videos, avatars, documents, …): stream directly
            // so large files aren't buffered into memory.
            PutObjectRequest putObjectRequest = PutObjectRequest.builder()
                    .bucket(properties.getBucketName())
                    .key(key)
                    .contentType(contentType)
                    .build();

            s3Client.putObject(putObjectRequest, RequestBody.fromInputStream(file.getInputStream(), file.getSize()));
            // Banners, stories and news come this way: replacing one at the same key must change its URL.
            evictPresignedUrl(key);

            return key; // Return the KEY instead of the URL
        } catch (IOException e) {
            throw new RuntimeException("Failed to upload file to Contabo S3: " + key, e);
        }
    }

    private boolean shouldWatermark(String key, String contentType) {
        if (!watermarkService.isEnabled() || key == null || contentType == null) {
            return false;
        }
        if (!contentType.toLowerCase().startsWith("image/")) {
            return false; // never touch videos or documents
        }
        return WATERMARK_PREFIXES.stream().anyMatch(key::startsWith);
    }

    /** Replaces the key's file extension (e.g. on WebP→PNG re-encode). Keeps it if unchanged. */
    private static String withExtension(String key, String newExt) {
        int slash = key.lastIndexOf('/');
        int dot = key.lastIndexOf('.');
        if (dot <= slash) {
            return key + "." + newExt; // no existing extension
        }
        String current = key.substring(dot + 1).toLowerCase();
        if (current.equals(newExt.toLowerCase())) {
            return key;
        }
        return key.substring(0, dot + 1) + newExt;
    }

    private void putBytes(String key, byte[] data, String contentType) {
        PutObjectRequest putObjectRequest = PutObjectRequest.builder()
                .bucket(properties.getBucketName())
                .key(key)
                .contentType(contentType)
                .build();
        s3Client.putObject(putObjectRequest, RequestBody.fromBytes(data));
        evictPresignedUrl(key);
    }

    /**
     * Uploads raw bytes (e.g. a generated report) to Contabo S3 and returns the S3 key.
     * Use this for in-memory content that isn't a {@link MultipartFile}.
     */
    public String uploadBytes(String key, byte[] data, String contentType) {
        PutObjectRequest putObjectRequest = PutObjectRequest.builder()
                .bucket(properties.getBucketName())
                .key(key)
                .contentType(contentType)
                .build();

        s3Client.putObject(putObjectRequest, RequestBody.fromBytes(data));
        evictPresignedUrl(key);
        return key;
    }

    /**
     * Reads an object's raw bytes. Used server-side when the bytes themselves are needed
     * rather than a URL — e.g. base64-encoding repair photos for the Claude vision call.
     * Returns null when the key is blank or the object cannot be read, so callers on a
     * best-effort path don't have to catch.
     */
    public byte[] downloadBytes(String key) {
        if (key == null || key.isBlank()) {
            return null;
        }
        try {
            return s3Client.getObjectAsBytes(GetObjectRequest.builder()
                    .bucket(properties.getBucketName())
                    .key(key.trim())
                    .build()).asByteArray();
        } catch (Exception e) {
            return null;
        }
    }

    /** Best-effort content type for an object key, derived from its extension. */
    public static String contentTypeForKey(String key) {
        String lower = key == null ? "" : key.toLowerCase();
        if (lower.endsWith(".png")) return "image/png";
        if (lower.endsWith(".webp")) return "image/webp";
        if (lower.endsWith(".gif")) return "image/gif";
        return "image/jpeg";
    }

    /**
     * Presigned URL that forces a browser download (Content-Disposition: attachment)
     * with the given file name. Use for generated files like revenue exports.
     */
    public String getPresignedDownloadUrl(String key, String fileName) {
        if (key == null || key.isBlank()) {
            return null;
        }
        String safeName = (fileName == null ? "download" : fileName).replace("\"", "").replace("\n", "").replace("\r", "");
        GetObjectRequest getObjectRequest = GetObjectRequest.builder()
                .bucket(properties.getBucketName())
                .key(key)
                .responseContentDisposition("attachment; filename=\"" + safeName + "\"")
                .build();

        GetObjectPresignRequest presignRequest = GetObjectPresignRequest.builder()
                .signatureDuration(Duration.ofHours(2))
                .getObjectRequest(getObjectRequest)
                .build();

        // Origin, not the CDN: this is an admin file export, not an image a browser renders.
        return s3Presigner.presignGetObject(presignRequest).url().toString();
    }

    /**
     * Generates a presigned URL for a given S3 key or existing full URL.
     *
     * <p>This signs whatever it is handed, so it is for keys the server chose. A stored value a client
     * could have shaped goes through {@link #getPresignedUrlsUnder} or
     * {@link #getPresignedCourierUrl} instead.
     */
    public String getPresignedUrl(String key) {
        if (key == null || key.isBlank()) {
            return null;
        }
        String cleanKey = objectKeyOf(key);
        return cleanKey == null ? key : signKey(cleanKey); // null: an external URL, returned as is
    }

    /**
     * Signs the entries of a stored newline-joined key list, keeping only those under {@code prefix}.
     *
     * <p>Sell, repair and support requests keep their photo keys in one newline-joined column, and
     * those keys used to end in the client's own file name. A name containing a line feed therefore
     * split into a second entry of the customer's choosing, and it was signed along with the first:
     * a two-hour link to any trade licence or refund photo whose key they knew, or an external URL
     * loading in a staff browser. New keys are generated, but the rows already written stay, so the
     * reader has to hold the line too. Every real entry sits under the one prefix its service writes,
     * which is what makes the check safe for old records.
     */
    public List<String> getPresignedUrlsUnder(String prefix, String storedKeys) {
        List<String> urls = new ArrayList<>();
        if (storedKeys == null || storedKeys.isBlank()) {
            return urls;
        }
        for (String entry : storedKeys.split("\n")) {
            if (entry.isBlank()) continue;
            String cleanKey = objectKeyOf(entry.trim());
            if (cleanKey != null && isKeyUnder(cleanKey, prefix)) {
                urls.add(signKey(cleanKey));
            } else {
                log.warn("Refused to sign a stored entry outside {}", prefix);
            }
        }
        return urls;
    }

    /** True when {@code key} really sits under {@code prefix}: no walking out of it with "..". */
    public static boolean isKeyUnder(String key, String prefix) {
        if (key == null || !key.startsWith(prefix)) {
            return false;
        }
        for (String segment : key.split("/")) {
            if (segment.equals("..") || segment.equals(".")) return false;
        }
        return true;
    }

    /**
     * Signs a proof-photo value supplied by a courier or the courier service.
     *
     * <p>The value arrives over the wire and the format of honest ones is not known here, because the
     * courier service keeps its own conventions. So this cannot insist on a prefix without risking
     * blanking real proof photos. What it can do is refuse the prefixes that hold other people's
     * files, which is the part that mattered: any key the sender knew came back as a signed link.
     */
    public String getPresignedCourierUrl(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String cleanKey = objectKeyOf(value);
        if (cleanKey == null) {
            return value; // An external URL, returned as is
        }
        if (PRIVATE_FILE_PREFIXES.stream().anyMatch(cleanKey::startsWith)) {
            log.warn("Refused to sign a courier proof value under a private prefix");
            return null;
        }
        return signKey(cleanKey);
    }

    /** The object key behind a stored key or full URL, or null when the URL is not ours. */
    private String objectKeyOf(String key) {
        // If it's already a full URL, extract the path/key part
        String cleanKey = key;
        if (key.startsWith("http")) {
            // Remove the base URL part (e.g., publicUrl + bucketName) to get just the key
            String baseUrl = properties.getPublicUrl();
            if (key.contains(baseUrl)) {
                cleanKey = key.substring(key.indexOf(baseUrl) + baseUrl.length());
                if (cleanKey.startsWith("/")) {
                    cleanKey = cleanKey.substring(1);
                }
            } else if (key.contains(properties.getBucketName())) {
                // Fallback: extract everything after the bucket name
                cleanKey = key.substring(key.indexOf(properties.getBucketName()) + properties.getBucketName().length());
                if (cleanKey.startsWith("/")) {
                    cleanKey = cleanKey.substring(1);
                }
            } else {
                return null;
            }
        }

        // Strip any existing query string — the presigner adds its own
        int queryIdx = cleanKey.indexOf('?');
        if (queryIdx != -1) {
            cleanKey = cleanKey.substring(0, queryIdx);
        }
        return cleanKey;
    }

    private String signKey(String cleanKey) {
        // Public catalogue and editorial imagery gets the long-lived, cacheable URL. Private
        // assets (avatars, refund evidence, licences, support attachments) do not: they are seen
        // by one person, so a stable URL buys nothing, and a leaked one would stay valid.
        if (!isPubliclyCacheable(cleanKey)) {
            return presignPrivate(cleanKey);
        }

        long now = clock.millis();
        long epoch = imageEpoch();
        if (presignedUrlCache.size() > PRESIGN_CACHE_MAX_ENTRIES) {
            sweep(now, epoch);
        }

        // The in-memory copy is the fast path — a product list asks for fifty of these, and none
        // of them should cost a Redis round trip once this host has seen the key.
        CachedUrl local = presignedUrlCache.get(cleanKey);
        if (local != null && now < local.reuseUntilMillis() && local.imageEpoch() == epoch) {
            return local.url();
        }

        // Deliberately NOT inside compute(): that holds a bin lock, and this does network I/O.
        // Two threads racing the same key is harmless: both compute the same URL.
        CachedUrl resolved = resolve(cleanKey, now, epoch);
        presignedUrlCache.put(cleanKey, resolved);
        return resolved.url();
    }

    /** The URL for a public key now: signed at its window's start, or at its revision if later. */
    private CachedUrl resolve(String key, long nowMillis, long epoch) {
        long nowSeconds = Math.floorDiv(nowMillis, 1000);
        long windowStart = windowStart(key, nowSeconds);
        long windowEnd = windowStart + REUSE_WINDOW.toSeconds();

        boolean heardRedis = true;
        Long shared = null;
        try {
            String value = redis.opsForValue().get(REVISION_PREFIX + key);
            shared = value == null ? null : Long.valueOf(value);
        } catch (RuntimeException redisUnavailable) {
            heardRedis = false;
            warnRedis("read the image revision of " + key, redisUnavailable);
        }
        long signedAt = windowStart;
        for (Long revision : new Long[]{shared, localRevisions.get(key)}) {
            if (revision != null && revision > signedAt && revision <= nowSeconds + MAX_FUTURE_SECONDS) {
                signedAt = revision;
            }
        }

        long reuseUntil = windowEnd * 1000;
        CatalogueVersionService versions = catalogueVersions;
        if (!heardRedis || versions == null || !versions.isTrusted()) {
            // Without the epoch, another replica's replacement would go unheard: look again soon.
            reuseUntil = Math.min(reuseUntil, nowMillis + UNSYNCED_REUSE.toMillis());
        }
        return new CachedUrl(signPublic(key, Instant.ofEpochSecond(signedAt)), reuseUntil, epoch);
    }

    /**
     * The start of the key's current reuse window, in epoch seconds. Windows are a fixed grid offset
     * per key by its hash; String.hashCode is specified, so every JVM agrees.
     */
    static long windowStart(String key, long nowSeconds) {
        long window = REUSE_WINDOW.toSeconds();
        long offset = Math.floorMod(key.hashCode(), window);
        return nowSeconds - Math.floorMod(nowSeconds - offset, window);
    }

    /** Signs a public image deterministically; the presigner's own URL if that is not possible. */
    private String signPublic(String key, Instant signedAt) {
        GetObjectRequest request = GetObjectRequest.builder()
                .bucket(properties.getBucketName())
                .key(key)
                .responseCacheControl(IMAGE_CACHE_CONTROL)
                .build();
        try {
            String stable = stableSigner.sign(request, signedAt, SIGNATURE_VALIDITY);
            if (stable != null) {
                return stable;
            }
        } catch (RuntimeException e) {
            log.warn("Could not sign {} at a fixed time, signing it now instead: {}", key, e.toString());
        }
        // Valid for seven days from now, and handed out for at most six: still sound, only not
        // identical across replicas.
        return presignGet(request, SIGNATURE_VALIDITY);
    }

    private long imageEpoch() {
        CatalogueVersionService versions = catalogueVersions;
        try {
            return versions == null ? 0 : versions.snapshot().imageEpoch();
        } catch (RuntimeException e) {
            return 0;
        }
    }

    /** Bounds memory: drops URLs past their reuse or from an old epoch, and revisions past their window. */
    private void sweep(long nowMillis, long epoch) {
        presignedUrlCache.values().removeIf(c -> c.reuseUntilMillis() <= nowMillis || c.imageEpoch() != epoch);
        if (presignedUrlCache.size() > PRESIGN_CACHE_MAX_ENTRIES) {
            presignedUrlCache.clear(); // A flood of distinct keys; every URL is recomputable.
        }
        long nowSeconds = Math.floorDiv(nowMillis, 1000);
        localRevisions.entrySet().removeIf(e -> e.getValue() < windowStart(e.getKey(), nowSeconds));
    }

    private static boolean isPubliclyCacheable(String cleanKey) {
        return CACHEABLE_PREFIXES.stream().anyMatch(cleanKey::startsWith);
    }

    /**
     * Gives a key a new URL from now on, because its object was written or removed.
     *
     * <p>Called whenever an object is written or removed. Without it, replacing a banner would
     * leave visitors on the image it replaced for as long as the old URL is cached anywhere, up to
     * a week: the cost of making these URLs stable, paid back at the one moment it matters. A
     * product picture also bumps the catalogue version, because catalogue pages cached with the old
     * URL in them have to be rebuilt.
     */
    private void evictPresignedUrl(String key) {
        if (key == null || key.isBlank()) return;
        String cleanKey = objectKeyOf(key.trim());
        if (cleanKey == null) return;
        presignedUrlCache.remove(cleanKey);
        if (!isPubliclyCacheable(cleanKey)) return;

        long nowSeconds = Math.floorDiv(clock.millis(), 1000);
        long revision = localRevisions.merge(cleanKey, nowSeconds,
                (previous, now) -> previous >= now ? previous + 1 : now);
        long ttl = windowStart(cleanKey, nowSeconds) + REUSE_WINDOW.toSeconds() - nowSeconds + 3600;
        try {
            Long recorded = redis.execute(REVISE,
                    List.of(REVISION_PREFIX + cleanKey, RedisCatalogueVersionStore.IMAGE_EPOCH_KEY),
                    String.valueOf(revision), String.valueOf(ttl));
            if (recorded != null && recorded > revision) {
                localRevisions.merge(cleanKey, recorded, Math::max);
            }
            // A replica still on the previous build reads whole URLs from here; until none does,
            // keep dropping them.
            redis.delete(LEGACY_PRESIGN_PREFIX + cleanKey);
        } catch (RuntimeException redisUnavailable) {
            // This replica uses its own revision at once; the other one hears of the change when
            // its catalogue reloads after Redis returns. Nothing here is worth failing an upload over.
            warnRedis("record the image revision of " + cleanKey, redisUnavailable);
        }
        presignedUrlCache.remove(cleanKey);
        if (cleanKey.startsWith("products/")) {
            CatalogueVersionService versions = catalogueVersions;
            if (versions != null) {
                versions.bumpAfterCommit("product image " + cleanKey);
            }
        }
    }

    private void warnRedis(String what, RuntimeException e) {
        long now = clock.millis();
        if (now - lastRedisWarnMillis >= 60_000) {
            lastRedisWarnMillis = now;
            log.warn("Could not {} in Redis; image URLs fall back to this replica's own knowledge: {}",
                    what, e.toString());
        }
    }

    /**
     * A link to a private file that lasts only {@code ttl} (capped at two hours), signed like every other
     * private file. For distributor bank-transfer proofs, which are payment documents: a forwarded link
     * should stop working within minutes.
     */
    public String getShortLivedPrivateUrl(String key, Duration ttl) {
        if (key == null || key.isBlank()) {
            return null;
        }
        String cleanKey = objectKeyOf(key);
        if (cleanKey == null) {
            return null;
        }
        Duration capped = ttl == null || ttl.isNegative() || ttl.isZero() || ttl.compareTo(Duration.ofHours(2)) > 0
                ? Duration.ofHours(2) : ttl;
        GetObjectRequest.Builder getObjectRequest = GetObjectRequest.builder()
                .bucket(properties.getBucketName())
                .key(cleanKey);
        String inlineType = inlineSafeType(cleanKey);
        if (inlineType != null) {
            getObjectRequest.responseContentType(inlineType);
        } else {
            getObjectRequest.responseContentDisposition("attachment");
        }
        return presignGet(getObjectRequest.build(), capped);
    }

    /** Signs a private file so it can only ever arrive as a picture, a PDF or a download. */
    private String presignPrivate(String cleanKey) {
        GetObjectRequest.Builder getObjectRequest = GetObjectRequest.builder()
                .bucket(properties.getBucketName())
                .key(cleanKey);
        String inlineType = inlineSafeType(cleanKey);
        if (inlineType != null) {
            getObjectRequest.responseContentType(inlineType);
        } else {
            getObjectRequest.responseContentDisposition("attachment");
        }
        return presignGet(getObjectRequest.build(), Duration.ofHours(2));
    }

    private static String inlineSafeType(String key) {
        int slash = key.lastIndexOf('/');
        int dot = key.lastIndexOf('.');
        if (dot <= slash) {
            // Order proofs used to be written with no extension. They are photos, and customers open
            // them from their order page, so they keep opening rather than turn into downloads.
            return key.startsWith("orders/") ? "image/jpeg" : null;
        }
        return INLINE_SAFE_TYPES.get(key.substring(dot + 1).toLowerCase(Locale.ROOT));
    }

    private String presignGet(GetObjectRequest getObjectRequest, Duration signatureTtl) {
        GetObjectPresignRequest presignRequest = GetObjectPresignRequest.builder()
                .signatureDuration(signatureTtl)
                .getObjectRequest(getObjectRequest)
                .build();

        // Every browser-facing image URL comes from here, so this is the single place the CDN
        // hostname has to be applied.
        return cdnPresigner.presignGetObject(presignRequest).url().toString();
    }

    /**
     * Generates a presigned PUT URL so a client (browser) can upload a file
     * directly to Contabo S3, bypassing the application server and any edge
     * body-size limits. The client MUST send the exact same Content-Type that
     * is signed here, and nothing else, or the upload will be rejected.
     */
    public String generatePresignedUploadUrl(String key, String contentType, Duration expiry) {
        PutObjectRequest objectRequest = PutObjectRequest.builder()
                .bucket(properties.getBucketName())
                .key(key)
                .contentType(contentType)
                .build();

        PutObjectPresignRequest presignRequest = PutObjectPresignRequest.builder()
                .signatureDuration(expiry)
                .putObjectRequest(objectRequest)
                .build();

        return s3Presigner.presignPutObject(presignRequest).url().toString();
    }

    /**
     * Server-side copy of an object within the same bucket (no data is streamed
     * through this application). Used to move a staged upload into its final key.
     */
    public void copyObject(String sourceKey, String destinationKey) {
        CopyObjectRequest copyRequest = CopyObjectRequest.builder()
                .sourceBucket(properties.getBucketName())
                .sourceKey(sourceKey)
                .destinationBucket(properties.getBucketName())
                .destinationKey(destinationKey)
                .build();

        s3Client.copyObject(copyRequest);
        evictPresignedUrl(destinationKey);
    }

    /**
     * Deletes a single file from Contabo S3.
     */
    public void deleteFile(String key) {
        DeleteObjectRequest deleteObjectRequest = DeleteObjectRequest.builder()
                .bucket(properties.getBucketName())
                .key(key)
                .build();
        s3Client.deleteObject(deleteObjectRequest);
        evictPresignedUrl(key);
    }

    /**
     * Deletes all objects with a given prefix (simulating folder deletion).
     * Prefix format: products/{uuid}/
     */
    public void deleteFolder(String prefix) {
        if (!prefix.endsWith("/")) {
            prefix += "/";
        }

        ListObjectsV2Request listRequest = ListObjectsV2Request.builder()
                .bucket(properties.getBucketName())
                .prefix(prefix)
                .build();

        ListObjectsV2Response listResponse = s3Client.listObjectsV2(listRequest);

        if (!listResponse.contents().isEmpty()) {
            List<ObjectIdentifier> identifiers = listResponse.contents().stream()
                    .map(obj -> ObjectIdentifier.builder().key(obj.key()).build())
                    .collect(Collectors.toList());

            DeleteObjectsRequest deleteRequest = DeleteObjectsRequest.builder()
                    .bucket(properties.getBucketName())
                    .delete(Delete.builder().objects(identifiers).build())
                    .build();

            s3Client.deleteObjects(deleteRequest);
            identifiers.forEach(id -> evictPresignedUrl(id.key()));
        }
    }
}
