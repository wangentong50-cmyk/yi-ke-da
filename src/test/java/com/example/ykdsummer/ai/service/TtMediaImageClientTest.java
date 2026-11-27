package com.example.ykdsummer.ai.service;

import com.example.ykdsummer.ai.config.ImageFallbackProperties;
import com.example.ykdsummer.common.security.SafeRemoteMediaClient;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.*;
import java.net.*;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import static org.assertj.core.api.Assertions.*;

class TtMediaImageClientTest {
    HttpServer server;TtMediaImageClient client;ImageFallbackProperties settings;ObjectMapper json=new ObjectMapper();
    AtomicReference<String> body=new AtomicReference<>(),created=new AtomicReference<>("{\"code\":200,\"data\":{\"task_id\":12345}}");
    AtomicReference<String> polled=new AtomicReference<>("{\"state\":\"running\",\"is_final\":false,\"status\":\"处理中\"}");
    AtomicInteger createStatus=new AtomicInteger(200),pollStatus=new AtomicInteger(200),posts=new AtomicInteger(),queries=new AtomicInteger();
    @BeforeEach void setup()throws Exception{
        server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/v1/media/generate",x->{posts.incrementAndGet();body.set(new String(x.getRequestBody().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));reply(x,createStatus.get(),created.get());});
        server.createContext("/v1/media/status",x->{queries.incrementAndGet();reply(x,pollStatus.get(),polled.get());});server.start();
        settings=new ImageFallbackProperties();settings.setEnabled(true);settings.setApiKey("fixture-only");settings.setBaseUrl("http://127.0.0.1:"+server.getAddress().getPort()+"/v1");
        client=new TtMediaImageClient(settings,json,HttpClient.newHttpClient(),SafeRemoteMediaClient.testCompatible(HttpClient.newHttpClient()));
    }
    @AfterEach void close(){server.stop(0);}
    ImageChannelJournal.Job job(){var j=new ImageChannelJournal.Job();j.prompt="Put only referenced garments on the original person";j.tt.model="tt-image-2";j.size="1024x1536";j.inputHash="a".repeat(64);return j;}
    @Test void nativeSubmissionPreservesAllOrderedInlineReferencesAndPixelFrame()throws Exception{
        var refs=List.of("data:image/webp;base64,cGVyc29u","data:image/png;base64,Y2xvdGhlcw==");
        var r=client.submit(job(),refs,Duration.ofSeconds(2));var request=json.readTree(body.get());
        assertThat(r.state()).isEqualTo("RUNNING");assertThat(r.taskId()).isEqualTo("12345");assertThat(posts).hasValue(1);
        assertThat(request.path("params").path("images").get(0).asText()).isEqualTo(refs.get(0));assertThat(request.path("params").path("images").get(1).asText()).isEqualTo(refs.get(1));
        assertThat(request.path("params").path("size").asText()).isEqualTo("1024x1536");assertThat(request.path("params").path("quality").asText()).isEqualTo("auto");
        assertThat(request.path("model").asText()).isEqualTo("tt-image-2");assertThat(request.has("api_key")).isFalse();assertThat(body.get()).doesNotContain("fixture-only");
    }
    @Test void nativeTextGenerationDoesNotSendAnEmptyUploadField()throws Exception{var j=job();j.kind="GENERATE";client.submit(j,List.of(),Duration.ofSeconds(2));assertThat(json.readTree(body.get()).path("params").has("images")).isFalse();}
    @ParameterizedTest @ValueSource(ints={400,401,402,403,404,422,429}) void definiteSubmissionRejectionIsRecordedWithoutRetry(int status){createStatus.set(status);created.set("{\"error\":{\"code\":\"invalid_request_error\"}}");assertThat(client.submit(job(),List.of("ref"),Duration.ofSeconds(2)).state()).isEqualTo("FAILED");assertThat(posts).hasValue(1);}
    @ParameterizedTest @ValueSource(ints={202,408,409,500,502,503,504}) void missingReceiptIsUnknownAndNeverResubmitted(int status){createStatus.set(status);created.set("{\"message\":\"waiting for upstream\"}");assertThat(client.submit(job(),List.of("ref"),Duration.ofSeconds(2)).state()).isEqualTo("UNKNOWN");assertThat(posts).hasValue(1);}
    @ParameterizedTest @ValueSource(strings={"{}","null","[]","not-json","{\"code\":200,\"data\":{}}","{\"task_id\":\"bad?id=1\"}"}) void invalidOrMissingTaskReceiptIsNotPretendedToHaveFailed(String response){created.set(response);assertThat(client.submit(job(),List.of("ref"),Duration.ofSeconds(2)).state()).isEqualTo("UNKNOWN");assertThat(posts).hasValue(1);}
    @Test void bodyBusinessErrorWithoutTaskIsDefiniteRejection(){created.set("{\"code\":403,\"msg\":\"not allowed\"}");assertThat(client.submit(job(),List.of("ref"),Duration.ofSeconds(2)).state()).isEqualTo("FAILED");}
    @ParameterizedTest @ValueSource(strings={"{\"state\":\"success\",\"is_final\":false}","{\"state\":\"failed\",\"is_final\":false}","{\"state\":\"running\",\"status\":\"已完成\",\"is_final\":false}","{\"state\":\"success\",\"is_final\":\"true\"}","{\"state\":\"success\"}"}) void onlyBooleanFinalWithMachineStateCanFinish(String response){polled.set(response);assertThat(client.poll("12345",Duration.ofSeconds(2)).state()).isEqualTo("RUNNING");assertThat(posts).hasValue(0);}
    @Test void finalFailureIgnoresAnyStaleResultUrl(){polled.set("{\"state\":\"failed\",\"is_final\":true,\"result_url\":\"https://example.com/stale.png\"}");assertThat(client.poll("12345",Duration.ofSeconds(2)).state()).isEqualTo("FAILED");}
    @Test void finalSuccessReadsNestedResultUrl(){polled.set("{\"data\":{\"state\":\"success\",\"is_final\":true,\"result_type\":\"image\",\"result_url\":\"https://example.com/result.png\"}}");var r=client.poll("12345",Duration.ofSeconds(2));assertThat(r.state()).isEqualTo("SUCCEEDED");assertThat(r.url()).endsWith("result.png");}
    @ParameterizedTest @ValueSource(strings={"{\"state\":\"success\",\"is_final\":true}","{\"state\":\"success\",\"is_final\":true,\"result_type\":\"video\",\"result_url\":\"https://example.com/a.mp4\"}"}) void emptyImageAndWrongMediaAreNotSuccess(String response){polled.set(response);assertThat(client.poll("12345",Duration.ofSeconds(2)).state()).isEqualTo("FAILED");}
    @ParameterizedTest @ValueSource(ints={401,403,404,408,429,500,502,503,504}) void transientStatusReadNeverCreatesAnotherPaidTask(int status){pollStatus.set(status);client.poll("12345",Duration.ofSeconds(2));client.poll("12345",Duration.ofSeconds(2));assertThat(posts).hasValue(0);assertThat(queries).hasValue(2);}
    @Test void invalidTaskIdIsNeverSentToStatusEndpoint(){assertThat(client.poll("../../different?secret=1",Duration.ofSeconds(2)).state()).isEqualTo("UNKNOWN");assertThat(queries).hasValue(0);}
    @Test void tooManyReferencesFailBeforeAnySubmission(){assertThat(client.submit(job(),Collections.nCopies(15,"ref"),Duration.ofSeconds(2)).state()).isEqualTo("FAILED");assertThat(posts).hasValue(0);}
    @Test void noBudgetNeverSubmits(){client.submit(job(),List.of("ref"),Duration.ZERO);assertThat(posts).hasValue(0);}
    @Test void seedreamPreservesTenOrderedReferencesAndUsesDocumentedParameters()throws Exception{
        var j=job();j.tt.model="doubao-seedream-5-5-261028";j.size="1080x1920";
        var refs=java.util.stream.IntStream.range(0,10).mapToObj(i->"https://example.com/ref-"+i+".png").toList();
        assertThat(client.submit(j,refs,Duration.ofSeconds(2)).state()).isEqualTo("RUNNING");
        var request=json.readTree(body.get());var params=request.path("params");
        assertThat(request.path("model").asText()).isEqualTo(j.tt.model);
        assertThat(params.path("size").asText()).isEqualTo("2K");
        assertThat(params.path("aspect_ratio").asText()).isEqualTo("9:16");
        assertThat(params.path("output_format").asText()).isEqualTo("jpeg");
        assertThat(params.has("n")).isFalse();assertThat(params.has("quality")).isFalse();
        assertThat(params.path("images").size()).isEqualTo(10);
        for(int i=0;i<10;i++)assertThat(params.path("images").get(i).asText()).isEqualTo(refs.get(i));
        assertThat(posts).hasValue(1);
    }
    @Test void seedreamTextGenerationOmitsImages()throws Exception{
        var j=job();j.tt.model="doubao-seedream-5-5-261028";j.kind="GENERATE";
        settings.setMediaSize("1.5K");settings.setOutputFormat("png");
        client.submit(j,List.of(),Duration.ofSeconds(2));var params=json.readTree(body.get()).path("params");
        assertThat(params.path("size").asText()).isEqualTo("1.5K");assertThat(params.path("output_format").asText()).isEqualTo("png");
        assertThat(params.has("images")).isFalse();
    }
    @Test void seedreamRejectsElevenReferencesWithoutCharging(){
        var j=job();j.tt.model="doubao-seedream-5-5-261028";
        assertThat(client.submit(j,Collections.nCopies(11,"ref"),Duration.ofSeconds(2)).code()).isEqualTo("INVALID_REFERENCES");
        assertThat(posts).hasValue(0);
    }
    @Test void seedreamRejectsInvalidResolutionBeforeSubmission(){
        var j=job();j.tt.model="doubao-seedream-5-5-261028";settings.setMediaSize("auto");
        assertThat(client.submit(j,List.of("ref"),Duration.ofSeconds(2)).code()).isEqualTo("INVALID_PARAMETERS");
        assertThat(posts).hasValue(0);
    }
    @ParameterizedTest @CsvSource({"1024x1024,1:1","1024x1536,2:3","1536x1024,3:2","800x1067,3:4","1920x1080,16:9","2560x1080,21:9"})
    void seedreamMapsGeometryToSupportedRatios(String geometry,String ratio){assertThat(SeedreamImageParameters.aspectRatio(geometry)).isEqualTo(ratio);}
    static void reply(HttpExchange x,int status,String body)throws java.io.IOException{byte[] bytes=body.getBytes(java.nio.charset.StandardCharsets.UTF_8);x.getResponseHeaders().set("Content-Type","application/json");x.sendResponseHeaders(status,bytes.length);x.getResponseBody().write(bytes);x.close();}
}
