package com.example.ykdsummer.ai.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.ykdsummer.ai.config.AiProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class DashScopeImageGenerationGatewayTest {

    @Test
    void submitsPollsAndDownloadsGeneratedImage() throws Exception {
        AtomicReference<String> authorization = new AtomicReference<>();
        AtomicReference<String> submitBody = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/submit", exchange -> {
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            submitBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            respond(exchange, 200, "{\"output\":{\"task_id\":\"task-123\"}}");
        });
        server.createContext("/tasks/task-123", exchange -> {
            String imageUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/result.png";
            respond(exchange, 200, "{\"output\":{\"task_status\":\"SUCCEEDED\",\"results\":[{\"url\":\""
                    + imageUrl + "\"}]}}");
        });
        server.createContext("/result.png", exchange -> {
            byte[] image = {1, 2, 3, 4};
            exchange.getResponseHeaders().set("Content-Type", "image/png");
            exchange.sendResponseHeaders(200, image.length);
            exchange.getResponseBody().write(image);
            exchange.close();
        });
        server.start();

        try {
            AiProperties properties = configuredProperties();
            DashScopeImageGenerationGateway gateway = gateway(server, properties);

            DashScopeImageGenerationGateway.Result result = gateway.generate("杭州夏日通勤穿搭概念图");

            assertThat(result.hasImage()).isTrue();
            assertThat(result.imageBytes()).containsExactly(1, 2, 3, 4);
            assertThat(authorization.get()).isEqualTo("Bearer dashscope-test-key");
            assertThat(submitBody.get()).contains("wanx2.1-t2i-turbo", "杭州夏日通勤穿搭概念图", "1024*1024");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void rejectsMissingApiKeyWithoutCallingProvider() {
        AiProperties properties = new AiProperties();
        properties.setDashscopeImageApiKey("");
        DashScopeImageGenerationGateway gateway = new DashScopeImageGenerationGateway(properties);

        DashScopeImageGenerationGateway.Result result = gateway.generate("测试图片");

        assertThat(result.hasImage()).isFalse();
        assertThat(result.errorMessage()).isEqualTo(AiImageGenerationService.AUTH_ERROR_REPLY);
    }

    @Test
    void mapsFailedTaskToUnavailableReply() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/submit", exchange ->
                respond(exchange, 200, "{\"output\":{\"task_id\":\"failed-task\"}}"));
        server.createContext("/tasks/failed-task", exchange ->
                respond(exchange, 200, "{\"output\":{\"task_status\":\"FAILED\",\"message\":\"provider failure\"}}"));
        server.start();

        try {
            DashScopeImageGenerationGateway.Result result = gateway(server, configuredProperties()).generate("测试图片");

            assertThat(result.hasImage()).isFalse();
            assertThat(result.errorMessage()).isEqualTo(AiImageGenerationService.UNAVAILABLE_REPLY);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void rejectsSuccessfulSubmitWithoutTaskId() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/submit", exchange -> respond(exchange, 200, "{\"output\":{}}"));
        server.start();

        try {
            DashScopeImageGenerationGateway.Result result = gateway(server, configuredProperties()).generate("测试图片");

            assertThat(result.hasImage()).isFalse();
            assertThat(result.errorMessage()).isEqualTo(AiImageGenerationService.EMPTY_REPLY);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void stopsPollingAtConfiguredTimeout() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/submit", exchange ->
                respond(exchange, 200, "{\"output\":{\"task_id\":\"slow-task\"}}"));
        server.createContext("/tasks/slow-task", exchange ->
                respond(exchange, 200, "{\"output\":{\"task_status\":\"RUNNING\"}}"));
        server.start();

        try {
            AiProperties properties = configuredProperties();
            properties.setImageTimeout(Duration.ofMillis(10));
            properties.setImagePollInterval(Duration.ofMillis(20));

            DashScopeImageGenerationGateway.Result result = gateway(server, properties).generate("测试图片");

            assertThat(result.hasImage()).isFalse();
            assertThat(result.errorMessage()).contains("超时");
        } finally {
            server.stop(0);
        }
    }

    private static AiProperties configuredProperties() {
        AiProperties properties = new AiProperties();
        properties.setDashscopeImageApiKey("dashscope-test-key");
        properties.setDashscopeImageModel("wanx2.1-t2i-turbo");
        properties.setImageSize("1024x1024");
        properties.setImageTimeout(Duration.ofSeconds(2));
        properties.setImagePollInterval(Duration.ofMillis(1));
        return properties;
    }

    private static DashScopeImageGenerationGateway gateway(HttpServer server, AiProperties properties) {
        String origin = "http://127.0.0.1:" + server.getAddress().getPort();
        return new DashScopeImageGenerationGateway(properties, new ObjectMapper(), HttpClient.newHttpClient(),
                URI.create(origin + "/submit"), URI.create(origin + "/tasks/"));
    }

    private static void respond(com.sun.net.httpserver.HttpExchange exchange, int status, String body)
            throws java.io.IOException {
        byte[] response = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, response.length);
        exchange.getResponseBody().write(response);
        exchange.close();
    }
}
