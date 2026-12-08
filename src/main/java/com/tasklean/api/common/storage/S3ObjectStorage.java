package com.tasklean.api.common.storage;

import com.tasklean.api.config.StorageProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.http.SdkHttpMethod;
import software.amazon.awssdk.http.SdkHttpRequest;
import software.amazon.awssdk.http.auth.aws.signer.AwsV4FamilyHttpSigner;
import software.amazon.awssdk.http.auth.aws.signer.AwsV4HttpSigner;
import software.amazon.awssdk.http.auth.spi.signer.HttpSigner;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Utilities;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.PutObjectPresignRequest;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;

/**
 * The {@link ObjectStorage} port over any S3-compatible bucket — Cloudflare R2 in production,
 * LocalStack in dev, told apart only by {@code storage.*} config.
 *
 * <p>A signed URL is a credential: it carries the authority to write or read one object for as
 * long as it lives, so one is never logged, only the key it was signed for.
 *
 * <p>Download URLs are signed here rather than by the presigner, which offers no way to say when
 * a signature is dated - and that is what makes one reusable.
 */
@Slf4j
@Component
public class S3ObjectStorage implements ObjectStorage {

    private final S3Client s3Client;
    private final S3Presigner s3Presigner;
    private final S3Utilities s3Utilities;
    private final AwsCredentialsProvider credentialsProvider;
    private final StorageProperties properties;
    private final Clock clock;

    /** The {@code max-age} a download URL carries, fixed at signing time. Zero means none. */
    private final long cacheableSeconds;

    public S3ObjectStorage(S3Client s3Client, S3Presigner s3Presigner, S3Utilities s3Utilities,
                           AwsCredentialsProvider credentialsProvider,
                           StorageProperties properties, Clock clock) {
        this.s3Client = s3Client;
        this.s3Presigner = s3Presigner;
        this.s3Utilities = s3Utilities;
        this.credentialsProvider = credentialsProvider;
        this.properties = properties;
        this.clock = clock;

        long window = properties.getDownloadCacheWindow().toSeconds();
        long ttl = properties.getDownloadTtl().toSeconds();
        // A URL dated to the start of its window is at worst that much older than the caller who
        // receives it, so a window as long as the TTL would hand out one already dead.
        if (window >= ttl) {
            throw new IllegalStateException(
                    "storage.download-cache-window (" + window + "s) must be under "
                            + "storage.download-ttl (" + ttl + "s)");
        }
        this.cacheableSeconds = Math.max(0, ttl - window);
    }

    @Override
    public String presignUpload(String key, String contentType, long contentLength) {
        // Both are part of the signature, so the bucket itself refuses a mismatched upload -
        // the size cap is enforced before any bytes reach us, not after.
        PutObjectRequest put = PutObjectRequest.builder()
                .bucket(properties.getBucket())
                .key(key)
                .contentType(contentType)
                .contentLength(contentLength)
                .build();

        String url = s3Presigner.presignPutObject(PutObjectPresignRequest.builder()
                .signatureDuration(properties.getUploadTtl())
                .putObjectRequest(put)
                .build()).url().toString();
        log.debug("Signed an upload URL: key={}", key);
        return url;
    }

    @Override
    public String presignDownload(String key) {
        // Dated to the start of the window rather than to now, so the same key signs to the same
        // string for every caller inside it - a URL that differs per call is never a cache hit.
        // Nothing is stored to achieve that: the same inputs simply give the same signature.
        SdkHttpRequest.Builder request = SdkHttpRequest.builder()
                .method(SdkHttpMethod.GET)
                .uri(objectUri(key));
        if (cacheableSeconds > 0) {
            // A signed query parameter, so it is fixed for the URL's whole life - which is why it
            // is the worst-case life left rather than the full TTL. Private, never public: a shared
            // proxy must not keep one household's photo and serve it to the next caller.
            request.appendRawQueryParameter("response-cache-control",
                    "private, max-age=" + cacheableSeconds);
        }

        String url = AwsV4HttpSigner.create().sign(signing -> signing
                .identity(credentialsProvider.resolveCredentials())
                .request(request.build())
                .payload(null)
                .putProperty(AwsV4HttpSigner.REGION_NAME, properties.getRegion())
                .putProperty(AwsV4FamilyHttpSigner.SERVICE_SIGNING_NAME, "s3")
                .putProperty(AwsV4FamilyHttpSigner.AUTH_LOCATION,
                        AwsV4FamilyHttpSigner.AuthLocation.QUERY_STRING)
                .putProperty(AwsV4FamilyHttpSigner.EXPIRATION_DURATION, properties.getDownloadTtl())
                .putProperty(AwsV4FamilyHttpSigner.PAYLOAD_SIGNING_ENABLED, false)
                .putProperty(HttpSigner.SIGNING_CLOCK, Clock.fixed(windowStart(), ZoneOffset.UTC)))
                .request().getUri().toString();
        log.debug("Signed a download URL: key={}", key);
        return url;
    }

    // Path-style and virtual-host buckets address an object differently and escape a key the same
    // way the bucket expects, so the SDK answers this rather than string building.
    private URI objectUri(String key) {
        return URI.create(s3Utilities
                .getUrl(url -> url.bucket(properties.getBucket()).key(key)).toString());
    }

    // The instant the window began, which every caller inside it signs against.
    private Instant windowStart() {
        long window = properties.getDownloadCacheWindow().toSeconds();
        return Instant.ofEpochSecond(clock.instant().getEpochSecond() / window * window);
    }

    @Override
    public Optional<StoredObject> head(String key) {
        try {
            HeadObjectResponse response = s3Client.headObject(HeadObjectRequest.builder()
                    .bucket(properties.getBucket())
                    .key(key)
                    .build());
            return Optional.of(new StoredObject(response.contentType(), response.contentLength()));
        } catch (NoSuchKeyException e) {
            return Optional.empty();
        }
    }

    @Override
    public Optional<byte[]> readPrefix(String key, int count) {
        GetObjectRequest get = GetObjectRequest.builder()
                .bucket(properties.getBucket())
                .key(key)
                // A ranged read, so checking a magic number never downloads a whole photo.
                .range("bytes=0-" + (count - 1))
                .build();

        try (ResponseInputStream<GetObjectResponse> stream = s3Client.getObject(get)) {
            return Optional.of(stream.readAllBytes());
        } catch (NoSuchKeyException e) {
            return Optional.empty();
        } catch (IOException e) {
            throw new UncheckedIOException("Could not read object prefix: " + key, e);
        }
    }

    @Override
    public void delete(String key) {
        s3Client.deleteObject(DeleteObjectRequest.builder()
                .bucket(properties.getBucket())
                .key(key)
                .build());
        log.info("Deleted a stored object: key={}", key);
    }
}
