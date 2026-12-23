package io.floci.gcp.services.gcs;

import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;

@QuarkusTest
class GcsBucketAutoclassRestIntegrationTest {

    private static final String PROJECT = "autoclass-rest-project";

    @Test
    void aBucketCreatedWithoutAutoclassHasNone() {
        createBucket(Map.of("name", "autoclass-rest-none"))
                .body("autoclass", nullValue());
        given().when().get("/storage/v1/b/autoclass-rest-none")
                .then().statusCode(200)
                .body("autoclass", nullValue());
    }

    @Test
    void aBucketCanBeCreatedWithAutoclass() {
        createBucket(Map.of("name", "autoclass-rest-create",
                "autoclass", Map.of("enabled", true, "terminalStorageClass", "ARCHIVE")))
                .body("autoclass.enabled", equalTo(true))
                .body("autoclass.terminalStorageClass", equalTo("ARCHIVE"))
                .body("autoclass.toggleTime", notNullValue())
                .body("autoclass.terminalStorageClassUpdateTime", notNullValue());
    }

    @Test
    void autoclassPatchedOnIsStoredAndListedUnchanged() {
        String bucket = "autoclass-rest-patch";
        createBucket(Map.of("name", bucket));

        given()
                .contentType("application/json")
                .body("{\"autoclass\":{\"enabled\":true,\"terminalStorageClass\":\"ARCHIVE\"}}")
                .when().patch("/storage/v1/b/" + bucket)
                .then().statusCode(200)
                .body("autoclass.enabled", equalTo(true))
                .body("autoclass.terminalStorageClass", equalTo("ARCHIVE"))
                .body("metageneration", equalTo("2"));

        Map<String, Object> firstRead = autoclass(bucket);
        assertEquals(firstRead, autoclass(bucket));
        given().when().get("/storage/v1/b?project=" + PROJECT)
                .then().statusCode(200)
                .body("items.findAll { it.name == '" + bucket + "' }.autoclass.terminalStorageClass",
                        hasItem("ARCHIVE"));

        // Toggling it off moves the toggle time and keeps the terminal class.
        given()
                .contentType("application/json")
                .body("{\"autoclass\":{\"enabled\":false}}")
                .when().patch("/storage/v1/b/" + bucket)
                .then().statusCode(200)
                .body("autoclass.enabled", equalTo(false))
                .body("autoclass.terminalStorageClass", equalTo("ARCHIVE"))
                .body("autoclass.terminalStorageClassUpdateTime",
                        equalTo(firstRead.get("terminalStorageClassUpdateTime")));
    }

    @Test
    void wrongAutoclassValuesAreRefusedAndLeaveTheBucketAsItWas() {
        String bucket = "autoclass-rest-invalid";
        createBucket(Map.of("name", bucket));

        patch(bucket, "{\"autoclass\":\"on\"}")
                .body("error.message", equalTo("Invalid value for field 'autoclass': expected an object"));
        patch(bucket, "{\"autoclass\":{\"enabled\":\"yes\"}}")
                .body("error.message", equalTo("Invalid value for field 'autoclass.enabled': expected a boolean"));
        patch(bucket, "{\"autoclass\":{\"enabled\":true,\"terminalStorageClass\":\"COLDLINE\"}}")
                .body("error.errors[0].reason", equalTo("invalid"));
        patch(bucket, "{\"storageClass\":\"NEARLINE\",\"autoclass\":{\"enabled\":true}}")
                .body("error.errors[0].reason", equalTo("invalid"));

        given().when().get("/storage/v1/b/" + bucket)
                .then().statusCode(200)
                .body("autoclass", nullValue())
                .body("storageClass", equalTo("STANDARD"))
                .body("metageneration", equalTo("1"));
    }

    private static io.restassured.response.ValidatableResponse createBucket(Map<String, Object> body) {
        return given()
                .contentType("application/json")
                .body(body)
                .when().post("/storage/v1/b?project=" + PROJECT)
                .then().statusCode(200);
    }

    private static io.restassured.response.ValidatableResponse patch(String bucket, String body) {
        return given()
                .contentType("application/json")
                .body(body)
                .when().patch("/storage/v1/b/" + bucket)
                .then().statusCode(400);
    }

    private static Map<String, Object> autoclass(String bucket) {
        return given().when().get("/storage/v1/b/" + bucket)
                .then().statusCode(200)
                .extract().jsonPath().getMap("autoclass");
    }
}
