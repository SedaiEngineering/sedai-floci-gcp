package io.floci.gcp.services.gcs;

import com.google.storage.v2.Bucket;
import com.google.storage.v2.GetBucketRequest;
import com.google.storage.v2.StorageGrpc;
import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import io.quarkus.test.common.http.TestHTTPResource;
import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A lifecycle set through the JSON API (as Terraform does) is read back over gRPC (as the Cloud Storage Java client
 * does), so a client reading buckets over gRPC sees the bucket's rules.
 */
@QuarkusTest
class GcsBucketLifecycleGrpcIntegrationTest {

    private static final String PROJECT = "lifecycle-grpc-project";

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
    void aBucketCreatedWithoutALifecycleHasNoneOverGrpc() {
        createBucket(Map.of("name", "lifecycle-grpc-none"));

        assertFalse(getBucket("lifecycle-grpc-none").hasLifecycle());
    }

    @Test
    void lifecycleRulesSetThroughTheJsonApiAreReadBackOverGrpc() {
        createBucket(Map.of(
                "name", "lifecycle-grpc-rules",
                "lifecycle", Map.of("rule", List.of(
                        Map.of("action", Map.of("type", "SetStorageClass", "storageClass", "NEARLINE"),
                                "condition", Map.of("age", 30)),
                        Map.of("action", Map.of("type", "Delete"),
                                "condition", Map.of("age", 365, "matchesPrefix", List.of("tmp/"),
                                        "isLive", true))))));

        Bucket bucket = getBucket("lifecycle-grpc-rules");

        assertTrue(bucket.hasLifecycle());
        List<Bucket.Lifecycle.Rule> rules = bucket.getLifecycle().getRuleList();
        assertEquals(2, rules.size());

        Bucket.Lifecycle.Rule toNearline = rules.get(0);
        assertEquals("SetStorageClass", toNearline.getAction().getType());
        assertEquals("NEARLINE", toNearline.getAction().getStorageClass());
        assertEquals(30, toNearline.getCondition().getAgeDays());
        assertTrue(toNearline.getCondition().getMatchesPrefixList().isEmpty());

        Bucket.Lifecycle.Rule deleteTmp = rules.get(1);
        assertEquals("Delete", deleteTmp.getAction().getType());
        assertEquals(365, deleteTmp.getCondition().getAgeDays());
        assertEquals(List.of("tmp/"), deleteTmp.getCondition().getMatchesPrefixList());
        assertTrue(deleteTmp.getCondition().getIsLive());
    }

    private static void createBucket(Map<String, Object> body) {
        given()
                .contentType("application/json")
                .body(body)
                .when().post("/storage/v1/b?project=" + PROJECT)
                .then().statusCode(200);
    }

    private Bucket getBucket(String bucketId) {
        return storage.getBucket(GetBucketRequest.newBuilder().setName("projects/_/buckets/" + bucketId).build());
    }
}
