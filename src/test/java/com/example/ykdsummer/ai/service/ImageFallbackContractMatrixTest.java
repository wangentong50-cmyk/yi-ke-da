package com.example.ykdsummer.ai.service;

import com.example.ykdsummer.ai.config.AiProperties;
import com.example.ykdsummer.ai.config.ImageFallbackProperties;
import com.example.ykdsummer.ai.config.ImageOpenAiClientProperties;
import com.example.ykdsummer.common.security.SafeRemoteMediaClient;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.openai.client.OpenAIClient;
import com.openai.client.okhttp.OpenAIOkHttpClient;
import com.sun.net.httpserver.HttpServer;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.params.provider.CsvSource;
import static org.assertj.core.api.Assertions.assertThat;

/** Both real HTTP adapters run against loopback; no supplier or personal photo is contacted. */
class ImageFallbackContractMatrixTest {
    static Stream<Arguments> confirmedFailures() {
        return Stream.of(
                Arguments.of(400,"{\"error\":{\"message\":\"unsupported model\"}}"),
                Arguments.of(401,"{\"error\":{\"message\":\"invalid key\"}}"),
                Arguments.of(401,""),
                Arguments.of(429,""),
                Arguments.of(402,"{\"error\":{\"message\":\"insufficient balance\"}}"),
                Arguments.of(403,"{\"error\":{\"message\":\"forbidden\"}}"),
                Arguments.of(404,"{\"error\":{\"message\":\"model not found\"}}"),
                Arguments.of(422,"{\"error\":{\"message\":\"invalid input\"}}"),
                Arguments.of(429,"{\"error\":{\"message\":\"rate limited\"}}"),
                Arguments.of(503,"{\"error\":{\"code\":\"no_available_accounts\"}}"),
                Arguments.of(500,"{\"status\":\"failed\",\"task_id\":\"completed-job\"}"),
                Arguments.of(200,"{\"created\":1,\"status\":\"failed\",\"task_id\":\"completed-job\",\"data\":[]}"),
                Arguments.of(200,"{\"created\":1,\"status\":\"failed\",\"task_id\":\"completed-job\"}"),
                Arguments.of(200,"{\"created\":1,\"error\":{\"code\":\"insufficient_quota\"}}"),
                Arguments.of(200,"{\"created\":1,\"error\":{\"code\":\"invalid_api_key\"}}"),
                Arguments.of(200,"{\"created\":1,\"data\":[]}"),
                Arguments.of(200,"{\"created\":1,\"data\":[{}]}"),
                Arguments.of(200,"{\"created\":1,\"data\":[{\"b64_json\":\"!invalid!\"}]}"),
                Arguments.of(200,"{\"created\":1,\"data\":[{\"b64_json\":\"\"}]}"),
                Arguments.of(200,"{\"created\":1,\"status\":\"completed\",\"task_id\":\"completed-job\",\"data\":[]}")
        );
    }

    static Stream<Arguments> unknownOutcomes() {
        return Stream.of(
                Arguments.of(409,"{\"error\":{\"message\":\"上游提交结果待核实，请勿重复提交\"}}"),
                Arguments.of(408,"{\"error\":{\"message\":\"timeout\"}}"),
                Arguments.of(504,"{\"error\":{\"message\":\"timeout\"}}"),
                Arguments.of(524,"{\"error\":{\"message\":\"timeout\"}}"),
                Arguments.of(500,"{\"error\":{\"message\":\"upstream error\"}}"),
                Arguments.of(502,"{\"error\":{\"message\":\"bad gateway\"}}"),
                Arguments.of(503,"{\"error\":{\"message\":\"upstream unavailable\"}}"),
                Arguments.of(200,"{\"created\":1,\"task_id\":\"accepted-job\",\"data\":[]}"),
                Arguments.of(202,"{\"created\":1,\"data\":[]}"),
                Arguments.of(200,"{\"created\":1,\"status\":\"processing\",\"data\":[]}"),
                Arguments.of(200,"{\"created\":1,\"output\":{\"state\":\"running\"},\"data\":[]}"),
                Arguments.of(400,"{\"task_id\":\"accepted-job\",\"error\":{\"message\":\"bad request\"}}"),
                Arguments.of(429,"{\"state\":\"pending\",\"error\":{\"message\":\"too many requests\"}}"),
                Arguments.of(401,"{\"state\":\"running\",\"error\":{\"message\":\"auth failed\"}}"),
                Arguments.of(400,"{\"error\":{\"message\":\"上游提交结果待核实，请勿重复提交\"}}"),
                Arguments.of(400,"上游提交结果待核实，请勿重复提交"),
                Arguments.of(200,"{\"created\":1,\"error\":{\"message\":\"upstream timeout\"},\"data\":[]}"),
                Arguments.of(503,"{\"data\":{\"task_id\":\"accepted-job\"},\"error\":{\"code\":\"no_available_accounts\"}}"),
                Arguments.of(200,"{\"created\":1}"),
                Arguments.of(200,""),
                Arguments.of(200,"malformed response")
        );
    }

    @ParameterizedTest @MethodSource("confirmedFailures")
    void editSwitchesOnceAfterConfirmedFailureOrCompletedEmptyOutput(int status,String body) throws Exception {
        try (Fixture f=new Fixture(status,body,false)) {
            var result=f.service.revise("fixture","white background",List.of(f.reference),Duration.ofSeconds(10));
            assertThat(result.hasImage()).isTrue();
            f.assertOneSwitch();
            assertThat(f.backupBody.get()).contains("tt-image-2","image/png");
        }
    }

    @ParameterizedTest @MethodSource("confirmedFailures")
    void generationSwitchesOnceAfterConfirmedFailureOrCompletedEmptyOutput(int status,String body) throws Exception {
        try (Fixture f=new Fixture(status,body,false)) {
            assertThat(f.service.generate("fixture","public fixture").hasImage()).isTrue();
            f.assertOneSwitch();
            assertThat(f.backupBody.get()).contains("tt-image-2");
        }
    }

    @ParameterizedTest @MethodSource("unknownOutcomes")
    void editNeverResubmitsWhenTheOriginalOutcomeIsUnknown(int status,String body) throws Exception {
        try (Fixture f=new Fixture(status,body,false)) {
            var result=f.service.revise("fixture","fit",List.of(f.reference),Duration.ofSeconds(10));
            assertThat(result.hasImage()).isFalse();
            assertThat(f.primaryCalls).hasValue(1);
            assertThat(f.backupCalls).hasValue(0);
            if(status==409)assertThat(result.errorMessage()).contains("待核实","暂未切换","请勿重复提交");
        }
    }

    @ParameterizedTest @MethodSource("unknownOutcomes")
    void generationNeverResubmitsWhenTheOriginalOutcomeIsUnknown(int status,String body) throws Exception {
        try (Fixture f=new Fixture(status,body,false)) {
            var result=f.service.generate("fixture","public fixture");
            assertThat(result.hasImage()).isFalse();
            assertThat(f.primaryCalls).hasValue(1);
            assertThat(f.backupCalls).hasValue(0);
            if(status==409)assertThat(result.errorMessage()).contains("待核实","暂未切换");
        }
    }

    @Test void backupFailureDoesNotStartAnotherProviderCycle() throws Exception {
        try (Fixture f=new Fixture(402,"{\"error\":{\"message\":\"balance\"}}",true)) {
            assertThat(f.service.revise("fixture","fit",List.of(f.reference),Duration.ofSeconds(10)).hasImage()).isFalse();
            f.assertOneSwitch();
        }
        try (Fixture f=new Fixture(402,"{\"error\":{\"message\":\"balance\"}}",true)) {
            assertThat(f.service.generate("fixture","public fixture").hasImage()).isFalse();
            f.assertOneSwitch();
        }
    }

    @Test void fallbackKeepsAllReferencesAndOriginalPersonFrame() throws Exception {
        try (Fixture f=new Fixture(200,"{\"data\":[]}",false)) {
            assertThat(f.service.revise("fixture","fit",List.of(f.reference,f.reference),Duration.ofSeconds(10),true).hasImage()).isTrue();
            f.assertOneSwitch();
            assertThat(f.backupBody.get()).contains("reference-1.png","reference-2.png","image[]","1024x1024");
        }
    }

    @Test void anExistingImageWhoseDownloadFailsDoesNotCreateAnotherBillableImage() throws Exception {
        try (Fixture f=new Fixture(200,"{\"created\":1,\"data\":[{\"url\":\"http://127.0.0.1:1/missing.png\"}]}",false)) {
            assertThat(f.service.revise("fixture","fit",List.of(f.reference),Duration.ofSeconds(2)).hasImage()).isFalse();
            assertThat(f.primaryCalls).hasValue(1);
            assertThat(f.backupCalls).hasValue(0);
        }
    }

    @Test void outcomeCaptureDoesNotCloseOrPoisonTheSharedSdkTransport() throws Exception {
        try(Fixture f=new Fixture(402,"{\"error\":{\"message\":\"balance\"}}",false)){
            assertThat(f.service.generate("fixture","first").hasImage()).isTrue();
            assertThat(f.service.generate("fixture","second").hasImage()).isTrue();
            assertThat(f.primaryCalls).hasValue(2);assertThat(f.backupCalls).hasValue(2);
        }
    }

    @ParameterizedTest @ValueSource(booleans={false,true})
    void preferredTtSuccessNeverSubmitsToKitty(boolean generation) throws Exception {
        try(Fixture f=new Fixture(402,"{\"error\":{\"message\":\"must not be called\"}}",false)){
            f.settings.setPreferred(true);f.settings.setFailoverOnUncertain(true);
            var usage=org.mockito.Mockito.mock(UsageEventRecorder.class);f.service.setUsageEvents(usage);
            var result=generation?f.service.generate("fixture","public fixture"):f.service.revise("fixture","fit",List.of(f.reference),Duration.ofSeconds(10),true);
            assertThat(result.hasImage()).isTrue();assertThat(f.callOrder).containsExactly("TT");
            assertThat(f.primaryCalls).hasValue(0);assertThat(f.backupCalls).hasValue(1);
            org.mockito.Mockito.verify(usage,org.mockito.Mockito.times(1)).recordOperation("fixture",generation?"IMAGE_GENERATION":"IMAGE_EDIT","tt-image-2",generation?"generate_image":"create_image_revision",1,0);
            org.mockito.Mockito.verifyNoMoreInteractions(usage);
        }
    }

    @ParameterizedTest @CsvSource({"false,402","true,402","false,409","true,409","false,408","true,408","false,504","true,504","false,503","true,503","false,200","true,200"})
    void preferredTtWithoutImageTriesKittyOnceIncludingUncertainOutcomes(boolean generation,int status) throws Exception {
        try(Fixture f=new Fixture(200,"VALID_IMAGE",true)){
            f.settings.setPreferred(true);f.settings.setFailoverOnUncertain(true);
            f.backupStatus.set(status);f.backupPayload.set(status==200?"{\"created\":1,\"data\":[]}":status==402?"{\"error\":{\"message\":\"balance\"}}":"{\"error\":{\"message\":\"submission outcome uncertain\"}}");
            var result=generation?f.service.generate("fixture","public fixture"):f.service.revise("fixture","fit",List.of(f.reference,f.reference),Duration.ofSeconds(10),true);
            assertThat(result.hasImage()).isTrue();assertThat(f.callOrder).containsExactly("TT","KITTY");f.assertOneSwitch();
            if(!generation)assertThat(f.primaryBody.get()).contains("reference-1.png","reference-2.png","1024x1024");
        }
    }

    @ParameterizedTest @ValueSource(booleans={false,true})
    void twoFailuresDoNotCycleAndDoNotClaimNoChannelWasSwitched(boolean generation) throws Exception {
        try(Fixture f=new Fixture(409,"{\"error\":{\"message\":\"上游提交结果待核实\"}}",true)){
            f.settings.setPreferred(true);f.settings.setFailoverOnUncertain(true);
            var result=generation?f.service.generate("fixture","public fixture"):f.service.revise("fixture","fit",List.of(f.reference),Duration.ofSeconds(10));
            assertThat(result.hasImage()).isFalse();assertThat(f.callOrder).containsExactly("TT","KITTY");f.assertOneSwitch();
            assertThat(result.errorMessage()).contains("两个图片渠道").doesNotContain("暂未切换备用渠道");
        }
    }

    @ParameterizedTest @ValueSource(booleans={false,true})
    void conservativePolicyCanStillStopAfterUncertainTtSubmission(boolean generation) throws Exception {
        try(Fixture f=new Fixture(200,"VALID_IMAGE",true)){
            f.settings.setPreferred(true);f.backupStatus.set(409);
            var result=generation?f.service.generate("fixture","public fixture"):f.service.revise("fixture","fit",List.of(f.reference),Duration.ofSeconds(10));
            assertThat(result.hasImage()).isFalse();assertThat(f.callOrder).containsExactly("TT");assertThat(f.primaryCalls).hasValue(0);
        }
    }

    @ParameterizedTest @CsvSource({"false,402","true,402","false,200","true,200"})
    void strictPreferredPolicyStillContinuesAfterConfirmedFailure(boolean generation,int status) throws Exception {
        try(Fixture f=new Fixture(200,"VALID_IMAGE",true)){
            f.settings.setPreferred(true);f.backupStatus.set(status);
            f.backupPayload.set(status==200?"{\"created\":1,\"data\":[]}":"{\"error\":{\"message\":\"balance\"}}");
            assertThat(generation?f.service.generate("fixture","public fixture").hasImage():f.service.revise("fixture","fit",List.of(f.reference),Duration.ofSeconds(10)).hasImage()).isTrue();
            assertThat(f.callOrder).containsExactly("TT","KITTY");f.assertOneSwitch();
        }
    }

    @ParameterizedTest @ValueSource(booleans={false,true})
    void preferredChannelConfigurationFailureDoesNotSilentlyUseTheOtherAccount(boolean generation) throws Exception {
        try(Fixture f=new Fixture(200,"VALID_IMAGE",false)){
            f.settings.setPreferred(true);f.settings.setEnabled(false);
            var result=generation?f.service.generate("fixture","public fixture"):f.service.revise("fixture","fit",List.of(f.reference),Duration.ofSeconds(10));
            assertThat(result.hasImage()).isFalse();assertThat(f.callOrder).isEmpty();
        }
    }

    @ParameterizedTest @ValueSource(booleans={false,true})
    void cancellationNeverStartsEitherChannel(boolean generation) throws Exception {
        try(Fixture f=new Fixture(200,"VALID_IMAGE",false)){
            f.settings.setPreferred(true);f.settings.setFailoverOnUncertain(true);Thread.currentThread().interrupt();
            try{assertThat(generation?f.service.generate("fixture","public fixture").hasImage():f.service.revise("fixture","fit",List.of(f.reference),Duration.ofSeconds(10)).hasImage()).isFalse();}
            finally{Thread.interrupted();}
            assertThat(f.callOrder).isEmpty();
        }
    }

    @Test void exhaustedTotalBudgetCannotRestartTheKittyGatewayWithItsDefaultTimeout() throws Exception {
        try(Fixture f=new Fixture(200,"VALID_IMAGE",true)){
            f.settings.setPreferred(true);f.settings.setFailoverOnUncertain(true);
            assertThat(f.service.revise("fixture","fit",List.of(f.reference),Duration.ZERO).hasImage()).isFalse();
            assertThat(f.callOrder).isEmpty();
        }
    }

    @Test void explicitlyPreferredTtOrderOverridesALegacyGenerationProviderLabel() throws Exception {
        try(Fixture f=new Fixture(200,"VALID_IMAGE",false)){
            f.ai.setImageProvider("dashscope");f.settings.setPreferred(true);f.settings.setFailoverOnUncertain(true);
            assertThat(f.service.generate("fixture","public fixture").hasImage()).isTrue();
            assertThat(f.callOrder).containsExactly("TT");
        }
    }

    private static final class Fixture implements AutoCloseable {
        final AtomicInteger primaryCalls=new AtomicInteger(),backupCalls=new AtomicInteger();
        final AtomicReference<String> backupAuth=new AtomicReference<>(),backupBody=new AtomicReference<>();
        final AtomicReference<String> primaryBody=new AtomicReference<>(),backupPayload=new AtomicReference<>();
        final AtomicInteger backupStatus=new AtomicInteger();
        final java.util.concurrent.ConcurrentLinkedQueue<String> callOrder=new java.util.concurrent.ConcurrentLinkedQueue<>();
        final ImageFallbackProperties settings=new ImageFallbackProperties();
        final AiProperties ai=new AiProperties();
        final HttpServer server;
        final OpenAIClient primaryClient,backupClient;
        final AiImageGenerationService service;
        final String reference;

        Fixture(int status,String primaryBody,boolean backupFails) throws Exception {
            var png=new ByteArrayOutputStream();ImageIO.write(new BufferedImage(64,64,BufferedImage.TYPE_INT_RGB),"png",png);
            String encoded=Base64.getEncoder().encodeToString(png.toByteArray());
            reference="data:image/png;base64,"+encoded;
            String validBody="{\"created\":1,\"data\":[{\"b64_json\":\""+encoded+"\"}]}";
            String actualPrimaryBody="VALID_IMAGE".equals(primaryBody)?validBody:primaryBody;
            backupStatus.set(backupFails?503:200);backupPayload.set(backupFails?"{\"error\":{\"message\":\"backup unavailable\"}}":validBody);
            server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
            for(String operation:List.of("edits","generations")) {
                server.createContext("/primary/v1/images/"+operation,x->{
                    primaryCalls.incrementAndGet();callOrder.add("KITTY");this.primaryBody.set(new String(x.getRequestBody().readAllBytes(),StandardCharsets.UTF_8));
                    byte[] bytes=actualPrimaryBody.getBytes(StandardCharsets.UTF_8);
                    x.getResponseHeaders().set("Content-Type","application/json");
                    x.sendResponseHeaders(status,bytes.length);x.getResponseBody().write(bytes);x.close();
                });
                server.createContext("/backup/v1/images/"+operation,x->{
                    backupCalls.incrementAndGet();callOrder.add("TT");backupAuth.set(x.getRequestHeaders().getFirst("Authorization"));
                    backupBody.set(new String(x.getRequestBody().readAllBytes(),StandardCharsets.UTF_8));
                    String body=backupPayload.get();
                    byte[] bytes=body.getBytes(StandardCharsets.UTF_8);x.getResponseHeaders().set("Content-Type","application/json");
                    x.sendResponseHeaders(backupStatus.get(),bytes.length);x.getResponseBody().write(bytes);x.close();
                });
            }
            server.start();
            String base="http://127.0.0.1:"+server.getAddress().getPort();
            primaryClient=OpenAIOkHttpClient.builder().baseUrl(base+"/primary/v1").apiKey("primary-fixture").maxRetries(0).build();
            backupClient=OpenAIOkHttpClient.builder().baseUrl(base+"/backup/v1").apiKey("backup-fixture").maxRetries(0).build();
            ai.setImageTimeout(Duration.ofSeconds(10));
            var backupAi=new AiProperties();backupAi.setImageModel("tt-image-2");
            var http=HttpClient.newHttpClient();var media=SafeRemoteMediaClient.testCompatible(http);
            var primaryEdit=new OpenAiImageEditGateway(connection(base+"/primary/v1","primary-fixture"),ai,new ObjectMapper(),http,media);
            var backupEdit=new OpenAiImageEditGateway(connection(base+"/backup/v1","backup-fixture"),backupAi,new ObjectMapper(),http,media);
            settings.setEnabled(true);settings.setApiKey("backup-fixture");
            service=new AiImageGenerationService(primaryClient,ai,primaryEdit,null,media);
            service.setFallback(new ImageFallbackService(settings,ai,new ObjectMapper(),backupClient,backupEdit,media),connection("https://kittyapi.xyz/v1","primary-fixture"));
        }
        void assertOneSwitch(){assertThat(primaryCalls).hasValue(1);assertThat(backupCalls).hasValue(1);assertThat(backupAuth.get()).isEqualTo("Bearer backup-fixture");}
        public void close(){primaryClient.close();backupClient.close();server.stop(0);}
        private static ImageOpenAiClientProperties connection(String url,String key){var p=new ImageOpenAiClientProperties();p.setBaseUrl(url);p.setApiKey(key);return p;}
    }
}
