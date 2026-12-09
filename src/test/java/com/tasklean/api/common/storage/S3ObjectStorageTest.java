package com.tasklean.api.common.storage;

import com.tasklean.api.config.StorageProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.S3Utilities;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.PresignedPutObjectRequest;
import software.amazon.awssdk.services.s3.presigner.model.PutObjectPresignRequest;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class S3ObjectStorageTest {

    @Mock
    private S3Client s3Client;

    @Mock
    private S3Presigner s3Presigner;

    // Not a mock: the bucket name and the TTLs it carries are what the requests are built from.
    private final StorageProperties properties = new StorageProperties();

    private S3ObjectStorage storage;

    private static final String KEY = "group-photo/abc.png";
    private static final String BUCKET = "tasklean-test";

    // Movable, because what is being tested is which side of a window boundary a call lands on.
    private Instant now = Instant.parse("2026-12-08T12:00:00Z");

    private final Clock clock = new Clock() {
        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    };

    // Not mocks: a download URL is signed here rather than by the presigner, so what is under
    // test is the real signature. Keys that sign nothing real, against an endpoint never called.
    private final S3Utilities s3Utilities = S3Utilities.builder()
            .endpoint(URI.create("https://bucket.example"))
            .region(Region.of("auto"))
            .s3Configuration(S3Configuration.builder().pathStyleAccessEnabled(true).build())
            .build();

    private final AwsCredentialsProvider credentials = StaticCredentialsProvider.create(
            AwsBasicCredentials.create("test-key", "test-secret"));

    @BeforeEach
    void setUp() {
        properties.setBucket(BUCKET);
        properties.setRegion("auto");
        properties.setUploadTtl(Duration.ofMinutes(5));
        properties.setDownloadTtl(Duration.ofMinutes(15));
        properties.setDownloadCacheWindow(Duration.ofSeconds(450));
        storage = new S3ObjectStorage(s3Client, s3Presigner, s3Utilities, credentials,
                properties, clock);
    }

    private String queryParam(String url, String name) {
        return java.util.Arrays.stream(url.substring(url.indexOf('?') + 1).split("&"))
                .filter(pair -> pair.startsWith(name + "="))
                .map(pair -> pair.substring(name.length() + 1))
                .findFirst().orElse(null);
    }

    private void stubPutPresign() throws Exception {
        PresignedPutObjectRequest signed = mock(PresignedPutObjectRequest.class);
        when(signed.url()).thenReturn(URI.create("https://bucket.example/put").toURL());
        when(s3Presigner.presignPutObject(any(PutObjectPresignRequest.class))).thenReturn(signed);
    }

    private ResponseInputStream<GetObjectResponse> objectOf(byte[] bytes) {
        return new ResponseInputStream<>(GetObjectResponse.builder().build(),
                new ByteArrayInputStream(bytes));
    }

    @Test
    void presignUpload_signsTheExactTypeAndLength() throws Exception {
        stubPutPresign();

        storage.presignUpload(KEY, "image/png", 2048L);

        // The cap is only enforced by the bucket because both are inside the signature; dropping
        // either would silently move that enforcement to nowhere.
        ArgumentCaptor<PutObjectPresignRequest> request =
                ArgumentCaptor.forClass(PutObjectPresignRequest.class);
        verify(s3Presigner).presignPutObject(request.capture());
        assertThat(request.getValue().putObjectRequest().contentType()).isEqualTo("image/png");
        assertThat(request.getValue().putObjectRequest().contentLength()).isEqualTo(2048L);
    }

    @Test
    void presignUpload_usesTheBucketAndKeyAndUploadTtl() throws Exception {
        stubPutPresign();

        String url = storage.presignUpload(KEY, "image/png", 2048L);

        ArgumentCaptor<PutObjectPresignRequest> request =
                ArgumentCaptor.forClass(PutObjectPresignRequest.class);
        verify(s3Presigner).presignPutObject(request.capture());
        assertThat(request.getValue().putObjectRequest().bucket()).isEqualTo(BUCKET);
        assertThat(request.getValue().putObjectRequest().key()).isEqualTo(KEY);
        assertThat(request.getValue().signatureDuration()).isEqualTo(Duration.ofMinutes(5));
        assertThat(url).isEqualTo("https://bucket.example/put");
    }

    @Test
    void presignDownload_signsTheKeyForTheDownloadTtl() {
        String url = storage.presignDownload(KEY);

        assertThat(url).startsWith("https://bucket.example/" + BUCKET + "/" + KEY + "?");
        assertThat(queryParam(url, "X-Amz-Expires")).isEqualTo("900");
        assertThat(queryParam(url, "X-Amz-Signature")).isNotBlank();
        // The presigner signs uploads only: it cannot be told when to date a signature, which is
        // the whole reason a download is signed here instead.
        verifyNoInteractions(s3Presigner);
    }

    @Test
    void presignDownload_isDatedToTheStartOfItsWindow() {
        now = Instant.parse("2026-12-08T12:03:21Z");

        String url = storage.presignDownload(KEY);

        Instant signedAt = Instant.from(
                DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC)
                        .parse(queryParam(url, "X-Amz-Date")));
        // On a window boundary and not after now: that is what makes two callers agree without
        // anything being remembered between their calls.
        assertThat(signedAt.getEpochSecond() % 450).isZero();
        assertThat(signedAt).isBeforeOrEqualTo(now);
    }

    @Test
    void presignDownload_twiceInsideOneWindow_isTheSameUrl() {
        String first = storage.presignDownload(KEY);
        now = now.plusSeconds(449);
        String second = storage.presignDownload(KEY);

        // Byte-identical is the whole point: a URL that differs per call can never be a cache hit.
        assertThat(second).isEqualTo(first);
    }

    @Test
    void presignDownload_pastTheWindow_isADifferentUrl() {
        String first = storage.presignDownload(KEY);
        now = now.plusSeconds(451);
        String second = storage.presignDownload(KEY);

        assertThat(second).isNotEqualTo(first);
    }

    @Test
    void presignDownload_differentKeysInOneWindow_signDifferently() {
        String one = storage.presignDownload(KEY);
        String other = storage.presignDownload("task-photo/other.png");

        assertThat(other).isNotEqualTo(one);
    }

    @Test
    void presignDownload_carriesAPrivateMaxAgeThatOutlivesNoSignature() {
        String url = storage.presignDownload(KEY);

        // Worst case, a URL is handed out a whole window after it was dated, so the max-age a
        // browser is told must be what is left then - never the full TTL.
        long maxAge = properties.getDownloadTtl().toSeconds()
                - properties.getDownloadCacheWindow().toSeconds();
        assertThat(url).contains("response-cache-control=private%2C%20max-age%3D" + maxAge);
        assertThat(maxAge).isLessThanOrEqualTo(
                properties.getDownloadTtl().toSeconds()
                        - properties.getDownloadCacheWindow().toSeconds());
    }

    @Test
    void presignDownload_signsTheCacheControlRatherThanAppendingIt() {
        String url = storage.presignDownload(KEY);

        // Inside the signature, so nothing can be bolted on afterwards: an appended parameter
        // makes the bucket answer 403, which is why an ETag cannot be carried this way.
        assertThat(queryParam(url, "X-Amz-SignedHeaders")).isNotBlank();
        assertThat(url.indexOf("response-cache-control"))
                .isLessThan(url.indexOf("X-Amz-Signature"));
    }

    @Test
    void construction_aWindowAsLongAsTheTtl_isRefused() {
        properties.setDownloadCacheWindow(Duration.ofMinutes(15));

        assertThatThrownBy(() -> new S3ObjectStorage(s3Client, s3Presigner, s3Utilities,
                credentials, properties, clock))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("must be under");
    }

    @Test
    void head_existingObject_reportsItsTypeAndLength() {
        when(s3Client.headObject(any(HeadObjectRequest.class))).thenReturn(
                HeadObjectResponse.builder().contentType("image/png").contentLength(2048L).build());

        Optional<StoredObject> stored = storage.head(KEY);

        assertThat(stored).contains(new StoredObject("image/png", 2048L));
    }

    @Test
    void head_missingObject_isEmptyRatherThanThrowing() {
        when(s3Client.headObject(any(HeadObjectRequest.class)))
                .thenThrow(NoSuchKeyException.builder().build());

        // The attach path reads this as "the upload never arrived", so it must not be an exception.
        assertThat(storage.head(KEY)).isEmpty();
    }

    @Test
    void readPrefix_asksForOnlyTheLeadingBytes() {
        when(s3Client.getObject(any(GetObjectRequest.class)))
                .thenReturn(objectOf(new byte[]{1, 2, 3}));

        storage.readPrefix(KEY, 12);

        // Inclusive, so 12 bytes is 0-11: an off-by-one here breaks the magic-number check.
        ArgumentCaptor<GetObjectRequest> request = ArgumentCaptor.forClass(GetObjectRequest.class);
        verify(s3Client).getObject(request.capture());
        assertThat(request.getValue().range()).isEqualTo("bytes=0-11");
    }

    @Test
    void readPrefix_existingObject_returnsTheBytesRead() {
        byte[] prefix = {(byte) 0x89, 'P', 'N', 'G'};
        when(s3Client.getObject(any(GetObjectRequest.class))).thenReturn(objectOf(prefix));

        assertThat(storage.readPrefix(KEY, 12)).contains(prefix);
    }

    @Test
    void readPrefix_missingObject_isEmptyRatherThanThrowing() {
        when(s3Client.getObject(any(GetObjectRequest.class)))
                .thenThrow(NoSuchKeyException.builder().build());

        assertThat(storage.readPrefix(KEY, 12)).isEmpty();
    }

    @Test
    void readPrefix_readFails_throwsRatherThanLookingLikeAMissingObject() {
        when(s3Client.getObject(any(GetObjectRequest.class))).thenReturn(
                new ResponseInputStream<>(GetObjectResponse.builder().build(), new InputStream() {
                    @Override
                    public int read() throws IOException {
                        throw new IOException("connection reset");
                    }
                }));

        // Empty would mean "never uploaded", which would turn a bucket glitch into a 400 the
        // caller cannot fix by uploading again.
        assertThatThrownBy(() -> storage.readPrefix(KEY, 12)).isInstanceOf(UncheckedIOException.class);
    }

    @Test
    void delete_removesTheKeyFromTheConfiguredBucket() {
        storage.delete(KEY);

        ArgumentCaptor<DeleteObjectRequest> request =
                ArgumentCaptor.forClass(DeleteObjectRequest.class);
        verify(s3Client).deleteObject(request.capture());
        assertThat(request.getValue().bucket()).isEqualTo(BUCKET);
        assertThat(request.getValue().key()).isEqualTo(KEY);
    }
}
