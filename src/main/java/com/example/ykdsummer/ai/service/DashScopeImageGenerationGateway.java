package com.example.ykdsummer.ai.service;

import com.example.ykdsummer.ai.config.AiProperties;
import com.example.ykdsummer.ai.port.RemoteMediaPort;
import com.example.ykdsummer.common.security.SafeRemoteMediaClient;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * 百炼 wanx 文生图网关。
 *
 * <p>它只负责 text-to-image。Kitty 的 OpenAI Images 配置仍由
 * {@link AiImageGenerationService} 的原有客户端负责，便于本地临时切换和回退。</p>
 */
@Component
public class DashScopeImageGenerationGateway {
    private static final Logger log = LoggerFactory.getLogger(DashScopeImageGenerationGateway.class);
    private static final int MAX_IMAGE_BYTES = 15 * 1024 * 1024;
    private static final URI DEFAULT_SUBMIT_URI = URI.create(
            "https://dashscope.aliyuncs.com/api/v1/services/aigc/text2image/image-synthesis");
    private static final URI DEFAULT_TASK_URI = URI.create(
            "https://dashscope.aliyuncs.com/api/v1/tasks/");

    private final AiProperties properties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;
    private final URI submitUri;
    private final URI taskUri;
    private final RemoteMediaPort remoteMedia;
    private ProviderCostAccounting cost;
    @Autowired(required=false) void setCost(ProviderCostAccounting value){cost=value;}

    @Autowired
    public DashScopeImageGenerationGateway(AiProperties properties) {
        this(properties, new ObjectMapper(), HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(30))
                .build(), DEFAULT_SUBMIT_URI, DEFAULT_TASK_URI, null);
    }

    DashScopeImageGenerationGateway(
            AiProperties properties,
            ObjectMapper objectMapper,
            HttpClient httpClient,
            URI submitUri,
            URI taskUri
    ) {
        this(properties, objectMapper, httpClient, submitUri, taskUri,
                SafeRemoteMediaClient.testCompatible(httpClient));
    }

    DashScopeImageGenerationGateway(
            AiProperties properties,
            ObjectMapper objectMapper,
            HttpClient httpClient,
            URI submitUri,
            URI taskUri,
            RemoteMediaPort remoteMedia
    ) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.httpClient = httpClient;
        this.submitUri = submitUri;
        this.taskUri = taskUri;
        this.remoteMedia = remoteMedia == null ? SafeRemoteMediaClient.production(httpClient) : remoteMedia;
    }

    public Result generate(String prompt) {
        String apiKey = properties.getDashscopeImageApiKey();
        if (apiKey == null || apiKey.isBlank() || "not-configured".equalsIgnoreCase(apiKey)) {
            return Result.error(AiImageGenerationService.AUTH_ERROR_REPLY);
        }
        if (prompt == null || prompt.isBlank()) {
            return Result.error("图片描述不能为空");
        }

        String model = properties.getDashscopeImageModel();
        try {
            ObjectNode body = objectMapper.createObjectNode();
            body.put("model", model);
            ObjectNode input = body.putObject("input");
            input.put("prompt", prompt);
            ObjectNode parameters = body.putObject("parameters");
            parameters.put("size", normalizeSize(properties.getImageSize()));
            parameters.put("n", 1);

            HttpRequest request = HttpRequest.newBuilder(submitUri)
                    .timeout(Duration.ofSeconds(60))
                    .header("Authorization", "Bearer " + apiKey)
                    .header("Content-Type", "application/json")
                    .header("X-DashScope-Async", "enable")
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                    .build();
            try(var attempt=cost==null?null:cost.begin(ProviderCostAccounting.Capability.IMAGE_GENERATION,model,submitUri,ProviderCostAccounting.fingerprint(objectMapper.writeValueAsString(body)))){
            if(attempt!=null)attempt.submitted();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if(attempt!=null)attempt.jsonReceipt(response.statusCode(),response.body());
            if (response.statusCode() == 401 || response.statusCode() == 403) {
                return Result.error(AiImageGenerationService.AUTH_ERROR_REPLY);
            }
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                log.warn("DashScope image submit failed, status={}, body={}", response.statusCode(), abbreviate(response.body()));
                return Result.error(AiImageGenerationService.UNAVAILABLE_REPLY);
            }

            String taskId = objectMapper.readTree(response.body()).path("output").path("task_id").asText("");
            if (taskId.isBlank()) {
                log.warn("DashScope image submit returned no task id, body={}", abbreviate(response.body()));
                return Result.error(AiImageGenerationService.EMPTY_REPLY);
            }
            return poll(taskId, apiKey, model);
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return Result.error("图片生成请求被中断");
        } catch (IOException | RuntimeException exception) {
            log.warn("DashScope image request failed, model={}, type={}", model,
                    exception.getClass().getSimpleName());
            return Result.error(AiImageGenerationService.UNAVAILABLE_REPLY);
        }
    }

    private Result poll(String taskId, String apiKey, String model) throws IOException, InterruptedException {
        Duration timeout = safeTimeout(properties.getImageTimeout());
        long deadline = System.nanoTime() + timeout.toNanos();
        Duration interval = properties.getImagePollInterval() == null
                ? Duration.ofSeconds(3) : properties.getImagePollInterval();

        while (System.nanoTime() < deadline) {
            Thread.sleep(interval.toMillis());
            HttpRequest request = HttpRequest.newBuilder(taskUri.resolve(taskId))
                    .timeout(Duration.ofSeconds(60))
                    .header("Authorization", "Bearer " + apiKey)
                    .GET()
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                log.warn("DashScope image task poll failed, model={}, taskId={}, status={}",
                        model, taskId, response.statusCode());
                continue;
            }

            JsonNode root = objectMapper.readTree(response.body());
            String status = root.path("output").path("task_status").asText("");
            if ("SUCCEEDED".equals(status)) {
                String imageUrl = root.path("output").path("results").path(0).path("url").asText("");
                return imageUrl.isBlank() ? Result.error(AiImageGenerationService.EMPTY_REPLY) : download(imageUrl);
            }
            if ("FAILED".equals(status) || "CANCELED".equals(status)) {
                log.warn("DashScope image task failed, model={}, taskId={}, message={}",
                        model, taskId, root.path("output").path("message").asText("unknown"));
                return Result.error(AiImageGenerationService.UNAVAILABLE_REPLY);
            }
        }
        return Result.error("图片生成超时，请稍后重试");
    }

    private Result download(String imageUrl) throws IOException, InterruptedException {
        Set<String> trustedHosts = java.util.stream.Stream.of(submitUri.getHost(), taskUri.getHost())
                .filter(java.util.Objects::nonNull)
                .collect(java.util.stream.Collectors.toSet());
        byte[] bytes = remoteMedia.downloadImage(imageUrl, Duration.ofSeconds(60), MAX_IMAGE_BYTES,
                trustedHosts).bytes();
        log.info("DashScope image downloaded, bytes={}", bytes.length);
        return Result.image(bytes);
    }

    private static String normalizeSize(String size) {
        if (size == null || size.isBlank()) return "1024*1024";
        return size.replace('x', '*').replace('X', '*');
    }

    private static Duration safeTimeout(Duration timeout) {
        return timeout == null || timeout.isNegative() || timeout.isZero()
                ? Duration.ofMinutes(6) : timeout;
    }

    private static String abbreviate(String value) {
        if (value == null) return "";
        return value.length() <= 300 ? value : value.substring(0, 300) + "...";
    }

    public record Result(byte[] imageBytes, String errorMessage) {
        public static Result image(byte[] bytes) { return new Result(bytes.clone(), null); }
        public static Result error(String message) { return new Result(null, message); }
        public boolean hasImage() { return imageBytes != null && imageBytes.length > 0; }
        @Override public byte[] imageBytes() { return imageBytes == null ? null : imageBytes.clone(); }
    }
}
