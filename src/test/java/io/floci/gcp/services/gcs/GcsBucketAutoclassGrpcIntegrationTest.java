package io.floci.gcp.services.gcs;

import com.google.protobuf.FieldMask;
import com.google.protobuf.Timestamp;
import com.google.storage.v2.Bucket;
import com.google.storage.v2.CreateBucketRequest;
import com.google.storage.v2.GetBucketRequest;
import com.google.storage.v2.ListBucketsRequest;
import com.google.storage.v2.StorageGrpc;
import com.google.storage.v2.UpdateBucketRequest;
import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.quarkus.test.common.http.TestHTTPResource;
import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.time.Instant;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@QuarkusTest
class GcsBucketAutoclassGrpcIntegrationTest {

    private static final String PROJECT = "projects/autoclass-grpc-project";

    @TestHTTPResource
    URI endpoint;

    private ManagedChannel channel;
    private StorageGrpc.StorageBlockingStub storage;

    @BeforeEach
    void openChannel() {
        channel = ManagedChannelBuilder.forAddress(endpoint.getHost(), endpoint.getPort()).usePlaintext().build();
        storage = StorageGrpc.newBlockingStub(channel);
    }

    @AfterEach
    void closeChannel() throws InterruptedException {
        channel.shutdownNow().awaitTermination(5, TimeUnit.SECONDS);
    }

    @Test
    void aBucketCreatedWithoutAutoclassHasNone() {
        Bucket created = createBucket("autoclass-grpc-none", Bucket.newBuilder());

        assertFalse(created.hasAutoclass());
        assertFalse(getBucket(created.getName()).hasAutoclass());
    }

    @Test
    void autoclassEnabledAsAClientSendsItIsStoredAndReadBackUnchanged() {
        Bucket before = getBucket(createBucket("autoclass-grpc-enable", Bucket.newBuilder()).getName());

        // The whole bucket from GetBucket, with storage_class and autoclass named in the mask.
        UpdateBucketRequest enable = UpdateBucketRequest.newBuilder()
                .setBucket(before.toBuilder().setStorageClass("STANDARD").setAutoclass(Bucket.Autoclass.newBuilder()
                        .setEnabled(true).setTerminalStorageClass("ARCHIVE")))
                .setUpdateMask(FieldMask.newBuilder().addPaths("storage_class").addPaths("autoclass"))
                .build();
        Bucket updated = storage.updateBucket(enable);

        assertTrue(updated.hasAutoclass());
        assertTrue(updated.getAutoclass().getEnabled());
        assertEquals("ARCHIVE", updated.getAutoclass().getTerminalStorageClass());
        assertTrue(updated.getAutoclass().hasToggleTime());
        assertTrue(updated.getAutoclass().hasTerminalStorageClassUpdateTime());
        assertEquals("STANDARD", updated.getStorageClass());

        Bucket firstRead = getBucket(before.getName());
        Bucket secondRead = getBucket(before.getName());
        assertEquals(updated.getAutoclass(), firstRead.getAutoclass());
        assertEquals(firstRead.getAutoclass(), secondRead.getAutoclass());
        assertEquals(updated.getAutoclass(), listedBucket(before.getName()).getAutoclass());

        // The same configuration again changes nothing it tracks, so both times are kept.
        Bucket again = storage.updateBucket(enable.toBuilder()
                .setBucket(enable.getBucket().toBuilder().setMetageneration(secondRead.getMetageneration()))
                .build());
        assertEquals(updated.getAutoclass(), again.getAutoclass());
    }

    @Test
    void theTerminalClassDefaultsToNearlineAndChangingItKeepsTheToggleTime() {
        Bucket created = createBucket("autoclass-grpc-terminal", Bucket.newBuilder());
        Bucket enabled = storage.updateBucket(UpdateBucketRequest.newBuilder()
                .setBucket(Bucket.newBuilder().setName(created.getName())
                        .setAutoclass(Bucket.Autoclass.newBuilder().setEnabled(true)))
                .setUpdateMask(FieldMask.newBuilder().addPaths("autoclass"))
                .build());
        assertEquals("NEARLINE", enabled.getAutoclass().getTerminalStorageClass());

        Bucket archived = storage.updateBucket(UpdateBucketRequest.newBuilder()
                .setBucket(Bucket.newBuilder().setName(created.getName())
                        .setAutoclass(Bucket.Autoclass.newBuilder().setTerminalStorageClass("ARCHIVE")))
                .setUpdateMask(FieldMask.newBuilder().addPaths("autoclass.terminal_storage_class"))
                .build());

        assertTrue(archived.getAutoclass().getEnabled());
        assertEquals("ARCHIVE", archived.getAutoclass().getTerminalStorageClass());
        assertEquals(enabled.getAutoclass().getToggleTime(), archived.getAutoclass().getToggleTime());
        assertFalse(instant(archived.getAutoclass().getTerminalStorageClassUpdateTime())
                .isBefore(instant(enabled.getAutoclass().getTerminalStorageClassUpdateTime())));
    }

    @Test
    void aBucketCanBeCreatedWithAutoclass() {
        Bucket created = createBucket("autoclass-grpc-create", Bucket.newBuilder()
                .setAutoclass(Bucket.Autoclass.newBuilder().setEnabled(true).setTerminalStorageClass("ARCHIVE")));

        assertTrue(created.getAutoclass().getEnabled());
        assertEquals("ARCHIVE", created.getAutoclass().getTerminalStorageClass());
        assertEquals(created.getAutoclass(), getBucket(created.getName()).getAutoclass());
    }

    @Test
    void aTerminalClassOtherThanNearlineOrArchiveIsRefused() {
        Bucket created = createBucket("autoclass-grpc-coldline", Bucket.newBuilder());

        StatusRuntimeException refused = assertThrows(StatusRuntimeException.class, () -> storage.updateBucket(
                UpdateBucketRequest.newBuilder()
                        .setBucket(Bucket.newBuilder().setName(created.getName()).setAutoclass(
                                Bucket.Autoclass.newBuilder().setEnabled(true).setTerminalStorageClass("COLDLINE")))
                        .setUpdateMask(FieldMask.newBuilder().addPaths("autoclass"))
                        .build()));

        assertEquals(Status.Code.INVALID_ARGUMENT, refused.getStatus().getCode());
        assertFalse(getBucket(created.getName()).hasAutoclass());
    }

    @Test
    void autoclassIsRefusedOnABucketWhoseDefaultClassIsNotStandard() {
        Bucket created = createBucket("autoclass-grpc-nearline", Bucket.newBuilder().setStorageClass("NEARLINE"));

        StatusRuntimeException refused = assertThrows(StatusRuntimeException.class, () -> storage.updateBucket(
                UpdateBucketRequest.newBuilder()
                        .setBucket(Bucket.newBuilder().setName(created.getName())
                                .setAutoclass(Bucket.Autoclass.newBuilder().setEnabled(true)))
                        .setUpdateMask(FieldMask.newBuilder().addPaths("autoclass"))
                        .build()));

        assertEquals(Status.Code.INVALID_ARGUMENT, refused.getStatus().getCode());
        Bucket unchanged = getBucket(created.getName());
        assertFalse(unchanged.hasAutoclass());
        assertEquals("NEARLINE", unchanged.getStorageClass());
    }

    private Bucket createBucket(String bucketId, Bucket.Builder bucket) {
        return storage.createBucket(CreateBucketRequest.newBuilder()
                .setParent("projects/_")
                .setBucketId(bucketId)
                .setBucket(bucket.setProject(PROJECT))
                .build());
    }

    private Bucket getBucket(String bucketName) {
        return storage.getBucket(GetBucketRequest.newBuilder().setName(bucketName).build());
    }

    private Bucket listedBucket(String bucketName) {
        return storage.listBuckets(ListBucketsRequest.newBuilder().setParent(PROJECT).build())
                .getBucketsList().stream()
                .filter(bucket -> bucket.getName().equals(bucketName))
                .findFirst()
                .orElseThrow();
    }

    private static Instant instant(Timestamp timestamp) {
        return Instant.ofEpochSecond(timestamp.getSeconds(), timestamp.getNanos());
    }
}
