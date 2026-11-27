package com.example.ykdsummer.storefront;

import static org.assertj.core.api.Assertions.assertThat;
import com.example.ykdsummer.common.security.SafeRemoteMediaClient;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayOutputStream;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

/** Opt-in real HTTP/LLM/asset-store verification in separate guest journeys; never triggers try-on. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.config.additional-location=file:src/main/resources/",
        "app.persistence.enabled=true", "oss.image.enabled=true",
        "app.storefront.enabled=true", "app.storefront.secure-cookie=false", "app.admin.enabled=false",
        "ilink.enabled=false", "app.reminder.enabled=false", "app.production-reliability.required=false",
        "app.storefront.store-code=auto-board-validation", "app.storefront.store-name=自动拼接验证",
        "app.storefront.device-id=ba9478b8-80d4-4e2d-9f77-f590579346a1",
        "app.storefront.device-code=auto-board-probe",
        "app.storefront.device-activation-token=auto-board-live-probe-token-20260930"})
@EnabledIfEnvironmentVariable(named = "STOREFRONT_AUTO_BOARD_LIVE_TEST", matches = "true")
class StorefrontAutoBoardLiveProbeTest {
    @LocalServerPort int port;
    @Autowired ObjectMapper json;
    private HttpClient client;
    private String csrf;
    private String journey;

    @Test @Timeout(360)
    void catalogSelectionsAutomaticallyReturnABoardThatSurvivesTimelineReload() throws Exception {
        startGuest();
        try {
            var tops = message("TOPS", null);
            var complementary = select(tops.path("attachments").get(0).path("selectionAction"));
            assertThat(complementary.path("reply").path("attachments").size()).isPositive();
            var board = select(complementary.path("reply").path("attachments").get(0).path("selectionAction"));
            verifyBoard(board);
            System.out.println("AUTO_BOARD_LIVE catalog=true history=true protectedAsset=true");
        } finally { endGuest(); }
    }

    @Test @Timeout(450)
    void ownPhotoOffersExactDirectionChoicesAndSelectionAutomaticallyReturnsTheExtractedBoard() throws Exception {
        startGuest();
        try {
            var consent = request("GET", "/journeys/" + journey + "/photo-consent", null);
            request("POST", "/journeys/" + journey + "/photo-consent", json.writeValueAsString(
                    Map.of("consentVersion", consent.path("consentVersion").asText(), "granted", true)));
            var remote = SafeRemoteMediaClient.production(HttpClient.newHttpClient());
            byte[] photo = remote.downloadImage("https://images.pexels.com/photos/6520931/pexels-photo-6520931.jpeg?auto=compress&cs=tinysrgb&w=900",
                    Duration.ofSeconds(20), 5 * 1024 * 1024, Set.of()).bytes();
            var recognized = message("MY_CLOTHES", photo);
            var currentPhoto = request("GET", "/person-photo", null);
            assertThat(currentPhoto.path("available").asBoolean()).isTrue();
            assertThat(currentPhoto.path("readyForTryOn").asBoolean()).as(currentPhoto.path("guidance").asText()).isTrue();
            assertThat(recognized.path("actions").size()).as(recognized.path("text").asText()).isPositive();
            String choice = recognized.path("actions").get(0).path("id").asText();
            assertThat(choice).startsWith("OWN_MATCH|");
            var candidates = await(request("POST", "/actions/workflow", json.writeValueAsString(Map.of("actionId", choice))));
            assertThat(candidates.path("reply").path("attachments").size()).as(candidates.toString()).isPositive();
            var board = select(candidates.path("reply").path("attachments").get(0).path("selectionAction"));
            verifyBoard(board);
            assertThat(board.path("nextActions").toString()).contains("用刚才的照片试穿");
            var reused = await(request("POST", "/messages/from-current-photo", json.writeValueAsString(
                    Map.of("photoId", currentPhoto.path("photoId").asText()))));
            assertThat(reused.path("actions").toString()).contains("OWN_MATCH|");
            assertThat(request("GET", "/person-photo", null).path("photoId").asText()).isEqualTo(currentPhoto.path("photoId").asText());
            System.out.println("AUTO_BOARD_LIVE ownPhoto=true exactChoice=true extractedBoard=true history=true firstPhotoTemplate=true reuseWithoutUpload=true");
        } finally { endGuest(); }
    }

    private void startGuest() throws Exception {
        client = HttpClient.newBuilder().cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL)).build();
        csrf = "";
        request("POST", "/device/activate", "{\"activationToken\":\"auto-board-live-probe-token-20260930\"}");
        var session = request("POST", "/sessions/guest", "{}");
        csrf = session.path("csrfToken").asText();
        journey = session.path("journeyId").asText();
        assertThat(csrf).isNotBlank();
    }

    private void endGuest() throws Exception {
        request("POST", "/sessions/logout", "{}");
    }

    private JsonNode message(String scenario, byte[] photo) throws Exception {
        String boundary = "Probe" + UUID.randomUUID().toString().replace("-", "");
        var body = new ByteArrayOutputStream();
        body.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"scenarioId\"\r\n\r\n" + scenario + "\r\n").getBytes(StandardCharsets.UTF_8));
        if (photo != null) {
            body.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"images\"; filename=\"public-person.jpg\"\r\nContent-Type: image/jpeg\r\n\r\n").getBytes(StandardCharsets.UTF_8));
            body.write(photo);
            body.write("\r\n".getBytes(StandardCharsets.UTF_8));
        }
        body.write(("--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        var response = client.send(builder("/messages").header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray())).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as(response.body()).isEqualTo(202);
        return await(json.readTree(response.body()));
    }

    private JsonNode select(JsonNode action) throws Exception {
        assertThat(action).isNotNull();
        return await(request("POST", "/actions/select", json.writeValueAsString(Map.of("action", action))));
    }

    private JsonNode await(JsonNode queued) throws Exception {
        String id = queued.path("requestId").asText();
        assertThat(id).isNotBlank();
        long until = System.nanoTime() + Duration.ofSeconds(210).toNanos();
        while (System.nanoTime() < until) {
            var state = request("GET", "/requests/" + id, null);
            if (List.of("COMPLETE", "FAILED").contains(state.path("state").asText())) {
                assertThat(state.path("httpStatus").asInt()).as(state.toString()).isEqualTo(200);
                return state.path("response");
            }
            Thread.sleep(500);
        }
        throw new AssertionError("Auto board operation did not complete in 210 seconds");
    }

    private void verifyBoard(JsonNode result) throws Exception {
        var attachments = result.path("reply").path("attachments");
        assertThat(attachments.size()).as(result.toString()).isPositive();
        var board = attachments.get(0);
        assertThat(board.path("selectionRank").asInt()).isZero();
        String path = board.path("dataUrl").asText();
        assertThat(path).startsWith("/api/storefront/timeline-assets/");
        var image = client.send(builder(path.substring("/api/storefront".length())).GET().build(), HttpResponse.BodyHandlers.ofByteArray());
        assertThat(image.statusCode()).isEqualTo(200);
        assertThat(image.body().length).isGreaterThan(1000);
        var timeline = request("GET", "/timeline", null);
        assertThat(timeline.toString()).contains(path);
        assertThat(result.path("nextActions").toString()).contains("TRY_ON_PHOTO");
    }

    private JsonNode request(String method, String path, String body) throws Exception {
        var builder = builder(path);
        var request = body == null ? builder.GET().build() : builder.header("Content-Type", "application/json")
                .method(method, HttpRequest.BodyPublishers.ofString(body)).build();
        var response = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as("HTTP %s %s: %s", method, path, response.body()).isBetween(200, 299);
        return response.body().isBlank() ? json.createObjectNode() : json.readTree(response.body());
    }

    private HttpRequest.Builder builder(String path) {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/storefront" + path))
                .timeout(Duration.ofSeconds(30)).header("X-Storefront-Request-ID", UUID.randomUUID().toString());
        if (!csrf.isBlank()) builder.header(StorefrontController.CSRF_HEADER, csrf);
        return builder;
    }
}
