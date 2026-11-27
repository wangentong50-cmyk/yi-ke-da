package com.example.ykdsummer.ai.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.ykdsummer.ai.config.AiProperties;
import com.example.ykdsummer.ai.config.ImageOpenAiClientProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/** Verifies that the OpenAI-compatible edit adapter retains every reference image in multipart form data. */
class OpenAiImageEditGatewayContractTest {

    @Test
    void fittingUsesPersonFrameWhileOrdinaryEditingKeepsConfiguredSize() throws Exception {
        var body=new AtomicReference<String>("");
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/v1/images/edits",e->{body.set(new String(e.getRequestBody().readAllBytes(),StandardCharsets.ISO_8859_1));
            byte[] response="{\"data\":[{\"b64_json\":\"AQID\"}]}".getBytes(StandardCharsets.UTF_8);
            e.sendResponseHeaders(200,response.length);e.getResponseBody().write(response);e.close();});
        server.start();
        try {
            var output=new java.io.ByteArrayOutputStream();
            javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(60,90,java.awt.image.BufferedImage.TYPE_INT_RGB),"png",output);
            String person="data:image/png;base64,"+java.util.Base64.getEncoder().encodeToString(output.toByteArray());
            var image=new ImageOpenAiClientProperties();image.setBaseUrl("http://127.0.0.1:"+server.getAddress().getPort());image.setApiKey("test");
            var ai=new AiProperties();ai.setImageSize("1024x1024");
            var gateway=new OpenAiImageEditGateway(image,ai,new ObjectMapper());
            assertThat(gateway.editPreservingFrame("fit",List.of(person,person),java.time.Duration.ofSeconds(10)).hasImage()).isTrue();
            assertThat(body.get()).contains("name=\"size\"\r\n\r\n1024x1536");
            assertThat(occurrences(body.get(),"name=\"image[]\"")).isEqualTo(2);
            assertThat(gateway.edit("ordinary",List.of(person,person)).hasImage()).isTrue();
            assertThat(body.get()).contains("name=\"size\"\r\n\r\n1024x1024");
            output.reset();javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(90,60,java.awt.image.BufferedImage.TYPE_INT_RGB),"png",output);
            assertThat(OpenAiImageEditGateway.frameSize(output.toByteArray())).isEqualTo("1536x1024");
        }finally{server.stop(0);}
    }

    @Test
    void sendsEveryReferenceImageAsASeparateMultipartImagePart() throws Exception {
        AtomicReference<String> body = new AtomicReference<>("");
        AtomicReference<String> authorization = new AtomicReference<>("");
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/person.jpg", exchange -> image(exchange, new byte[]{1, 2, 3}, "image/jpeg"));
        server.createContext("/garment.png", exchange -> image(exchange, new byte[]{4, 5, 6}, "image/png"));
        server.createContext("/v1/images/edits", exchange -> {
            body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.ISO_8859_1));
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            byte[] response = "{\"data\":[{\"b64_json\":\"AQID\"}]}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.start();
        try {
            ImageOpenAiClientProperties image = new ImageOpenAiClientProperties();
            // The production configuration may use the provider root; the gateway adds /v1.
            image.setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
            image.setApiKey("test-key");
            AiProperties ai = new AiProperties();
            ai.setImageModel("gpt-image-2");

            AsyncImageEditGateway.EditResult result = new OpenAiImageEditGateway(image, ai, new ObjectMapper())
                    .edit("Put the garment on the person", List.of(
                            "http://127.0.0.1:" + server.getAddress().getPort() + "/person.jpg",
                            "http://127.0.0.1:" + server.getAddress().getPort() + "/garment.png"));

            assertThat(result.hasImage()).isTrue();
            assertThat(result.imageBytes()).containsExactly(1, 2, 3);
            assertThat(authorization.get()).isEqualTo("Bearer test-key");
            assertThat(occurrences(body.get(), "name=\"image[]\"")).isEqualTo(2);
            assertThat(occurrences(body.get(), "name=\"image\"")).isZero();
            assertThat(body.get()).contains("reference-1.jpg", "reference-2.png", "gpt-image-2");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void acceptsLocalDataUrlReferencesForTheSameMultipartEditContract() throws Exception {
        AtomicReference<String> body = new AtomicReference<>("");
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/images/edits", exchange -> {
            body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.ISO_8859_1));
            byte[] response = "{\"data\":[{\"b64_json\":\"AQID\"}]}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.start();
        try {
            ImageOpenAiClientProperties image = new ImageOpenAiClientProperties();
            image.setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/v1");
            image.setApiKey("test-key");
            var remote = org.mockito.Mockito.mock(com.example.ykdsummer.ai.port.RemoteMediaPort.class);
            AsyncImageEditGateway.EditResult result = new OpenAiImageEditGateway(image, new AiProperties(), new ObjectMapper(),
                    java.net.http.HttpClient.newHttpClient(), remote)
                    .edit("edit local images", List.of("data:image/png;base64,AQID", "data:image/jpeg;base64,BAUG"));

            assertThat(result.hasImage()).isTrue();
            assertThat(occurrences(body.get(), "name=\"image[]\"")).isEqualTo(2);
            assertThat(body.get()).contains("reference-1.png", "reference-2.jpg");
            org.mockito.Mockito.verifyNoInteractions(remote);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void mapsProviderUnavailableToSafeUserMessage() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/images/edits", exchange -> {
            byte[] response = "{\"error\":{\"type\":\"upstream_error\",\"message\":\"Upstream service temporarily unavailable\"}}"
                    .getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(503, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.start();
        try {
            ImageOpenAiClientProperties image = new ImageOpenAiClientProperties();
            image.setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/v1");
            image.setApiKey("test-key");

            AsyncImageEditGateway.EditResult result = new OpenAiImageEditGateway(image, new AiProperties(), new ObjectMapper())
                    .edit("try on", List.of("data:image/png;base64,AQID"));

            assertThat(result.hasImage()).isFalse();
            assertThat(result.errorMessage()).isEqualTo("图片服务暂时不可用，请稍后重试");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void mapsGatewayTimeout524ToSafeUserMessage() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/images/edits", exchange -> {
            byte[] response = "{\"error\":{\"message\":\"error code: 524\"}}"
                    .getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(524, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.start();
        try {
            ImageOpenAiClientProperties image = new ImageOpenAiClientProperties();
            image.setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/v1");
            image.setApiKey("test-key");

            AsyncImageEditGateway.EditResult result = new OpenAiImageEditGateway(image, new AiProperties(), new ObjectMapper())
                    .edit("try on", List.of("data:image/png;base64,AQID"));

            assertThat(result.hasImage()).isFalse();
            assertThat(result.errorMessage()).isEqualTo("图片服务暂时不可用，请稍后重试");
        } finally {
            server.stop(0);
        }
    }

    private static int occurrences(String value, String fragment) {
        int count = 0;
        for (int index = value.indexOf(fragment); index >= 0; index = value.indexOf(fragment, index + fragment.length())) {
            count++;
        }
        return count;
    }

    @Test void accountPool503IsADefiniteRejectionWhileAnAcceptedTaskRemainsUnknown()throws Exception{
        var count=new java.util.concurrent.atomic.AtomicInteger();var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/v1/images/edits",x->{String body=count.getAndIncrement()==0?"{\"error\":{\"message\":\"No available compatible accounts\"}}":"{\"task_id\":\"already-accepted\",\"error\":{\"message\":\"No available compatible accounts\"}}";byte[] response=body.getBytes(StandardCharsets.UTF_8);x.sendResponseHeaders(503,response.length);x.getResponseBody().write(response);x.close();});server.start();
        try{var connection=new ImageOpenAiClientProperties();connection.setBaseUrl("http://127.0.0.1:"+server.getAddress().getPort()+"/v1");connection.setApiKey("fixture-only");var gateway=new OpenAiImageEditGateway(connection,new AiProperties(),new ObjectMapper());var refs=List.of("data:image/png;base64,AQID");assertThat(gateway.edit("fixture",refs).explicitlyRejected()).isTrue();assertThat(gateway.edit("fixture",refs).explicitlyRejected()).isFalse();}
        finally{server.stop(0);}
    }

    private static void image(com.sun.net.httpserver.HttpExchange exchange, byte[] bytes, String contentType) throws java.io.IOException {
        exchange.getResponseHeaders().set("Content-Type", contentType);
        exchange.sendResponseHeaders(200, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }
}
