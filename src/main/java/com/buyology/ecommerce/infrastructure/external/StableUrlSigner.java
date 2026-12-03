package com.buyology.ecommerce.infrastructure.external;

import software.amazon.awssdk.http.SdkHttpRequest;
import software.amazon.awssdk.http.auth.aws.signer.AwsV4FamilyHttpSigner;
import software.amazon.awssdk.http.auth.aws.signer.AwsV4HttpSigner;
import software.amazon.awssdk.http.auth.spi.signer.HttpSigner;
import software.amazon.awssdk.identity.spi.AwsCredentialsIdentity;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.PresignedGetObjectRequest;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

/**
 * Signs a GET URL as if at a chosen instant, so two replicas signing the same object for the same
 * instant produce the same URL, byte for byte, without asking each other.
 *
 * <p>The SDK's presigner always signs at the current time and offers no clock override. So the
 * request is first built by that presigner, which fixes everything the URL contains apart from the
 * signature: host (the CDN name), path style, encoding, the response-* parameters. Its signature
 * parameters are then removed and the request is signed again with the SDK's own SigV4 signer, which
 * does take a clock. Region, service and access key come from the presigner's own credential scope,
 * so the second signature matches what the presigner would have produced at that instant; a unit test
 * holds the two equal.
 *
 * <p>Only the secret key comes from outside (ContaboProperties, which is also what the presigner was
 * built from). When it is missing, or the presigner signed with another key or a session token, this
 * returns null and the caller uses the presigner's own URL: valid, just not stable.
 */
final class StableUrlSigner {

    /** SigV4's limit for a presigned URL. */
    static final Duration MAX_VALIDITY = Duration.ofDays(7);

    private static final List<String> AUTH_PARAMETERS = List.of("X-Amz-Algorithm", "X-Amz-Credential",
            "X-Amz-Date", "X-Amz-Expires", "X-Amz-SignedHeaders", "X-Amz-Signature", "X-Amz-Security-Token");

    private final S3Presigner presigner;
    private final String accessKey;
    private final String secretKey;
    private final AwsV4HttpSigner signer = AwsV4HttpSigner.create();

    StableUrlSigner(S3Presigner presigner, String accessKey, String secretKey) {
        this.presigner = presigner;
        this.accessKey = accessKey;
        this.secretKey = secretKey;
    }

    /**
     * The URL for {@code request}, signed at {@code signedAt} (whole seconds) and valid for
     * {@code validity} from then; null when it cannot be signed deterministically.
     */
    String sign(GetObjectRequest request, Instant signedAt, Duration validity) {
        if (accessKey == null || accessKey.isBlank() || secretKey == null || secretKey.isBlank()) return null;
        PresignedGetObjectRequest presigned = presigner.presignGetObject(b -> b
                .signatureDuration(validity)
                .getObjectRequest(request));
        SdkHttpRequest built = presigned.httpRequest();
        if (built.firstMatchingRawQueryParameter("X-Amz-Security-Token").isPresent()) return null;
        String[] scope = credentialScope(built);
        if (scope == null || !accessKey.equals(scope[0])) return null;

        SdkHttpRequest.Builder unsigned = built.toBuilder();
        AUTH_PARAMETERS.forEach(unsigned::removeQueryParameter);
        Clock at = Clock.fixed(signedAt.truncatedTo(java.time.temporal.ChronoUnit.SECONDS), ZoneOffset.UTC);
        AwsCredentialsIdentity identity = AwsCredentialsIdentity.create(accessKey, secretKey);
        SdkHttpRequest signed = signer.sign(r -> r
                .identity(identity)
                .request(unsigned.build())
                .putProperty(AwsV4HttpSigner.REGION_NAME, scope[2])
                .putProperty(AwsV4FamilyHttpSigner.SERVICE_SIGNING_NAME, scope[3])
                .putProperty(AwsV4FamilyHttpSigner.AUTH_LOCATION, AwsV4FamilyHttpSigner.AuthLocation.QUERY_STRING)
                .putProperty(AwsV4FamilyHttpSigner.EXPIRATION_DURATION, validity)
                .putProperty(AwsV4FamilyHttpSigner.PAYLOAD_SIGNING_ENABLED, false)
                .putProperty(AwsV4FamilyHttpSigner.DOUBLE_URL_ENCODE, false)
                .putProperty(AwsV4FamilyHttpSigner.NORMALIZE_PATH, false)
                .putProperty(HttpSigner.SIGNING_CLOCK, at)).request();
        return signed.getUri().toString();
    }

    /** {@code AKID/yyyymmdd/region/service/aws4_request}, split; null when absent or malformed. */
    private static String[] credentialScope(SdkHttpRequest request) {
        String credential = request.firstMatchingRawQueryParameter("X-Amz-Credential").orElse(null);
        if (credential == null) return null;
        String[] parts = credential.split("/");
        return parts.length == 5 ? parts : null;
    }
}
