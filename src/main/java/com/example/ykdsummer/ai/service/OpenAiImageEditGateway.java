package com.example.ykdsummer.ai.service;

import com.example.ykdsummer.ai.config.AiProperties;
import com.example.ykdsummer.ai.config.ImageOpenAiClientProperties;
import com.example.ykdsummer.ai.port.RemoteMediaPort;
import com.example.ykdsummer.common.security.SafeRemoteMediaClient;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Standard OpenAI-compatible image editing gateway.
 *
 * <p>The original image is read from the short-lived OSS URL, then uploaded to
 * {@code /v1/images/edits} as multipart form data. This keeps the OSS bucket
 * private while allowing an image provider to receive the source bytes.</p>
 */
@Service
public class OpenAiImageEditGateway implements AsyncImageEditGateway {

    private static final int MAX_IMAGE_BYTES = 15 * 1024 * 1024;
    private static final Logger log = LoggerFactory.getLogger(OpenAiImageEditGateway.class);

    private final ImageOpenAiClientProperties imageProperties;
    private final AiProperties aiProperties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;
    private final RemoteMediaPort remoteMedia;
    private ProviderCostAccounting cost;
    @org.springframework.beans.factory.annotation.Autowired(required=false) void setCost(ProviderCostAccounting value){cost=value;}

    @org.springframework.beans.factory.annotation.Autowired
    public OpenAiImageEditGateway(
            ImageOpenAiClientProperties imageProperties,
            AiProperties aiProperties,
            ObjectMapper objectMapper
    ) {
        HttpClient client = HttpClient.newBuilder().build();
        this.imageProperties = imageProperties;
        this.aiProperties = aiProperties;
        this.objectMapper = objectMapper;
        this.httpClient = client;
        this.remoteMedia = SafeRemoteMediaClient.production(client);
    }

    OpenAiImageEditGateway(
            ImageOpenAiClientProperties imageProperties,
            AiProperties aiProperties,
            ObjectMapper objectMapper,
            HttpClient httpClient
    ) {
        this(imageProperties, aiProperties, objectMapper, httpClient,
                SafeRemoteMediaClient.testCompatible(httpClient));
    }

    OpenAiImageEditGateway(
            ImageOpenAiClientProperties imageProperties,
            AiProperties aiProperties,
            ObjectMapper objectMapper,
            HttpClient httpClient,
            RemoteMediaPort remoteMedia
    ) {
        this.imageProperties = imageProperties;
        this.aiProperties = aiProperties;
        this.objectMapper = objectMapper;
        this.httpClient = httpClient;
        this.remoteMedia = remoteMedia;
    }

    @Override
    public EditResult edit(String prompt, String referenceImageUrl) {
        return edit(prompt, referenceImageUrl == null ? List.of() : List.of(referenceImageUrl));
    }

    @Override
    public EditResult edit(String prompt, List<String> referenceImageUrls) {
        return edit(prompt, referenceImageUrls, timeout());
    }

    @Override
    public EditResult edit(String prompt, List<String> referenceImageUrls, Duration timeout) {
        return editInternal(prompt,referenceImageUrls,timeout,false);
    }

    @Override
    public EditResult editPreservingFrame(String prompt,List<String> referenceImageUrls,Duration timeout) {
        return editInternal(prompt,referenceImageUrls,timeout,true);
    }

    private EditResult editInternal(String prompt,List<String> referenceImageUrls,Duration timeout,boolean preserveFrame) {
        if (!configured()) {
            return EditResult.error("图片编辑服务未配置");
        }
        if (referenceImageUrls == null || referenceImageUrls.isEmpty()
                || referenceImageUrls.stream().anyMatch(url -> url == null || url.isBlank())) {
            return EditResult.error("原图读取地址无效，无法修改图片");
        }
        long startedAt = System.nanoTime();
        String stage = "source-download";
        try {
            Duration effectiveTimeout = effectiveTimeout(timeout);
            List<SourceImage> sources = new ArrayList<>(referenceImageUrls.size());
            for (int index = 0; index < referenceImageUrls.size(); index++) {
                stage = "source-download-" + (index + 1);
                sources.add(downloadSource(referenceImageUrls.get(index), remainingTimeout(effectiveTimeout,startedAt)));
            }
            stage = "source-geometry";
            String outputSize=preserveFrame?frameSize(sources.getFirst().bytes()):aiProperties.getImageSize();
            stage = "provider-request";
            var providerRequest=buildEditRequest(prompt, sources, remainingTimeout(effectiveTimeout,startedAt),outputSize);
            String operationKey=ProviderCostAccounting.fingerprint(aiProperties.getImageModel()+"|"+prompt+"|"+outputSize+"|"+aiProperties.getImageQuality()+"|"+
                sources.stream().map(s->ProviderCostAccounting.fingerprint(s.bytes())).collect(java.util.stream.Collectors.joining("|")));
            try(var attempt=cost==null?null:cost.begin(ProviderCostAccounting.Capability.IMAGE_EDIT,aiProperties.getImageModel(),providerRequest.uri(),operationKey)){
            if(attempt!=null)attempt.submitted();
            HttpResponse<String> response = httpClient.send(
                    providerRequest, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            ImageReceiptObserver.observe(response.statusCode(),response.headers().firstValue("X-Task-Id").orElse(response.headers().firstValue("X-Request-Id").orElse("")),response.body());
            if(attempt!=null)attempt.jsonReceipt(response.statusCode(),response.body());
            stage = "provider-response";
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                log.warn("OpenAI-compatible image edit provider rejected request, providerHost={}, stage={}, status={}, category={}, referenceCount={}, durationMs={}, detail={}",
                        providerHost(), stage, response.statusCode(), providerFailureCategory(response.statusCode()),
                        referenceImageUrls.size(), elapsedMillis(startedAt), diagnosticProviderBody(response.body()));
                return ImageFallbackService.explicitRejection(response.statusCode(),response.body())
                        ? EditResult.rejected(errorMessage(response.statusCode(),response.body()))
                        : EditResult.error(errorMessage(response.statusCode(), response.body()));
            }
            return parseResult(response.statusCode(), response.body(), remainingTimeout(effectiveTimeout,startedAt));
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return EditResult.error("图片编辑已取消");
        } catch (IOException exception) {
            if("source-geometry".equals(stage))return EditResult.error("人物照片画幅无法读取，请重新上传完整的JPEG、PNG或WebP图片");
            log.warn("OpenAI-compatible image edit transport failed, providerHost={}, stage={}, referenceCount={}, durationMs={}, type={}, detail={}",
                    providerHost(), stage, referenceImageUrls.size(), elapsedMillis(startedAt),
                    exception.getClass().getSimpleName(), diagnosticMessage(exception));
            return exception instanceof HttpTimeoutException
                    ? EditResult.error("图片编辑请求超时，请稍后重试")
                    : EditResult.error("图片编辑暂时没有响应，请稍后重试");
        } catch (IllegalArgumentException exception) {
            log.warn("OpenAI-compatible image edit request was invalid, providerHost={}, stage={}, referenceCount={}, durationMs={}, detail={}",
                    providerHost(), stage, referenceImageUrls.size(), elapsedMillis(startedAt), diagnosticMessage(exception));
            return EditResult.error("图片编辑暂时没有响应，请稍后重试");
        }
    }

    private SourceImage downloadSource(String referenceImageUrl, Duration timeout) throws IOException, InterruptedException {
        URI sourceUri = URI.create(referenceImageUrl);
        if ("data".equalsIgnoreCase(sourceUri.getScheme())) {
            return dataSource(referenceImageUrl);
        }
        RemoteMediaPort.RemoteImage image = remoteMedia.downloadImage(
                sourceUri.toString(), timeout, MAX_IMAGE_BYTES, trustedPrivateHosts());
        return new SourceImage(image.bytes(), mediaType(image.mediaType()));
    }

    /** Local fallback storage exposes short image data URLs; convert them to the same multipart bytes as OSS sources. */
    private SourceImage dataSource(String value) throws IOException {
        int comma = value.indexOf(',');
        if (comma < 6) throw new IOException("invalid data image URL");
        String header = value.substring(5, comma);
        String payload = value.substring(comma + 1);
        boolean base64 = header.toLowerCase(Locale.ROOT).contains(";base64");
        String declaredMediaType = header.split(";", 2)[0];
        try {
            byte[] bytes = base64 ? Base64.getDecoder().decode(payload)
                    : URLDecoder.decode(payload, StandardCharsets.UTF_8).getBytes(StandardCharsets.ISO_8859_1);
            return valid(bytes) ? new SourceImage(bytes, mediaType(declaredMediaType))
                    : throwInvalidDataUrl();
        } catch (IllegalArgumentException exception) {
            throw new IOException("invalid data image URL", exception);
        }
    }

    private static SourceImage throwInvalidDataUrl() throws IOException {
        throw new IOException("invalid data image URL");
    }

    private HttpRequest buildEditRequest(String prompt, List<SourceImage> sources, Duration timeout,String outputSize) throws IOException {
        String boundary = "----YkdImageEdit" + UUID.randomUUID().toString().replace("-", "");
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        writeField(body, boundary, "model", aiProperties.getImageModel());
        writeField(body, boundary, "prompt", safe(prompt));
        writeField(body, boundary, "size", outputSize);
        writeField(body, boundary, "quality", aiProperties.getImageQuality());
        writeField(body, boundary, "response_format", "b64_json");
        for (int index = 0; index < sources.size(); index++) {
            SourceImage source = sources.get(index);
            // Array parts retain every ordered reference; repeated scalar parts can be collapsed by compatible servers.
            writeFile(body, boundary, sources.size() > 1 ? "image[]" : "image", "reference-" + (index + 1) + "." + source.extension(),
                    source.mediaType(), source.bytes());
        }
        body.write(("--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));

        return HttpRequest.newBuilder(URI.create(baseUrl() + "/images/edits"))
                .timeout(timeout)
                .header("Authorization", "Bearer " + imageProperties.getApiKey())
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray()))
                .build();
    }

    private EditResult parseResult(int status, String body, Duration timeout) {
        try {
            JsonNode root = objectMapper.readTree(body == null ? "{}" : body);
            if(root==null)return EditResult.error(AiImageGenerationService.UNCONFIRMED_REPLY);
            if (ImageProviderOutcome.uncertain(status,root)) return EditResult.error(AiImageGenerationService.UNCONFIRMED_REPLY);
            if (ImageProviderOutcome.confirmedFailure(status,root)) return EditResult.rejected("图片服务已确认生成失败");
            boolean completed = ImageProviderOutcome.completedSynchronously(status,root);
            JsonNode first = root.path("data").path(0);
            String encoded = first.path("b64_json").asText("");
            if (!encoded.isBlank()) {
                try {
                    byte[] bytes = Base64.getDecoder().decode(encoded);
                    if (valid(bytes)) return EditResult.success(bytes, null);
                } catch (IllegalArgumentException invalidImage) { /* Try a supplied URL before declaring the output unusable. */ }
            }
            String url = first.path("url").asText("");
            if (!url.isBlank()) return downloadResult(url, timeout);
            return completed ? EditResult.completedWithoutImage("图片编辑服务已结束，但没有返回有效图片")
                    : EditResult.error("图片编辑服务没有返回结果图片，提交结果待核实，暂未切换备用渠道");
        } catch (IOException | IllegalArgumentException exception) {
            return EditResult.error("图片编辑返回了无法识别的数据");
        }
    }

    private EditResult downloadResult(String url, Duration timeout) {
        try {
            RemoteMediaPort.RemoteImage image = remoteMedia.downloadImage(
                    url, timeout, MAX_IMAGE_BYTES, trustedPrivateHosts());
            return EditResult.success(image.bytes(), image.finalUrl());
        } catch (IOException | InterruptedException | IllegalArgumentException exception) {
            if (exception instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return EditResult.error("图片编辑结果下载失败");
        }
    }

    private Set<String> trustedPrivateHosts() {
        try {
            String host = URI.create(baseUrl()).getHost();
            return host == null ? Set.of() : Set.of(host);
        } catch (IllegalArgumentException invalid) {
            return Set.of();
        }
    }

    private String errorMessage(int status, String body) {
        String message = "";
        try {
            message = objectMapper.readTree(body == null ? "{}" : body).path("error").path("message").asText("");
        } catch (IOException ignored) {
            // Keep the provider response out of the user-facing message.
        }
        message = diagnosticText(message);
        if (status == 409) return AiImageGenerationService.UNCONFIRMED_REPLY;
        if (status == 401 || status == 403) return "图片服务认证失败，请联系管理员";
        if (status == 429) return "图片服务请求过快或额度不足，请稍后重试";
        if (status >= 500) return "图片服务暂时不可用，请稍后重试";
        return message.isBlank() ? "图片编辑暂时没有响应，请稍后重试" : "图片编辑失败：" + message;
    }

    private String diagnosticProviderBody(String body) {
        try {
            JsonNode root = objectMapper.readTree(body == null ? "{}" : body);
            String message = root.path("error").path("message").asText("");
            if (message.isBlank()) message = root.path("message").asText("");
            return diagnosticText(message);
        } catch (IOException ignored) {
            return diagnosticText(body);
        }
    }

    private static String providerFailureCategory(int status) {
        return switch (status) {
            case 400, 422 -> "INVALID_REQUEST";
            case 401, 403 -> "AUTHORIZATION";
            case 429 -> "RATE_LIMIT_OR_QUOTA";
            case 502, 503, 504 -> "UPSTREAM_UNAVAILABLE";
            default -> status >= 500 ? "PROVIDER_SERVER_ERROR" : "PROVIDER_REJECTED";
        };
    }

    private boolean configured() {
        String key = imageProperties.getApiKey();
        return key != null && !key.isBlank() && !"not-configured".equalsIgnoreCase(key);
    }

    private String baseUrl() {
        String value = imageProperties.getBaseUrl();
        if (value == null || value.isBlank()) return "";
        String normalized = value.replaceFirst("/+$", "");
        return normalized.endsWith("/v1") ? normalized : normalized + "/v1";
    }

    private String providerHost() {
        try {
            return URI.create(baseUrl()).getHost();
        } catch (IllegalArgumentException exception) {
            return "invalid";
        }
    }

    private Duration timeout() {
        return aiProperties.getImageTimeout() == null ? Duration.ofSeconds(360) : aiProperties.getImageTimeout();
    }

    private Duration effectiveTimeout(Duration requested) {
        return requested == null || requested.isNegative() || requested.isZero() ? timeout() : requested;
    }

    private Duration remainingTimeout(Duration budget,long startedAt) throws HttpTimeoutException {
        Duration remaining=budget.minusNanos(Math.max(0,System.nanoTime()-startedAt));
        if(!remaining.isPositive())throw new HttpTimeoutException("image channel deadline exhausted");
        return remaining;
    }

    static String frameSize(byte[] bytes) throws IOException {
        // Read only image-header geometry; do not allocate an unbounded decoded raster.
        if (bytes != null && bytes.length >= 12 && fourCC(bytes,0,"RIFF") && fourCC(bytes,8,"WEBP")) {
            int[] size=webpGeometry(bytes);
            return outputFrameSize(size[0],size[1]);
        }
        try(var input=new javax.imageio.stream.MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            var readers=javax.imageio.ImageIO.getImageReaders(input);
            if(!readers.hasNext())throw new IOException("person reference geometry unavailable");
            var reader=readers.next();
            try {
                reader.setInput(input,true,true);int width=reader.getWidth(0),height=reader.getHeight(0);
                return outputFrameSize(width,height);
            }finally{reader.dispose();}
        }
    }

    private static String outputFrameSize(int width,int height) throws IOException {
        if(width<1||height<1)throw new IOException("person reference geometry invalid");
        double ratio=(double)width/height;
        return ratio<Math.sqrt(2.0/3)?"1024x1536":ratio>Math.sqrt(1.5)?"1536x1024":"1024x1024";
    }

    /** RIFF dimensions only; preserve the exact original bytes sent to the provider. */
    private static int[] webpGeometry(byte[] bytes) throws IOException {
        long end=littleEndian(bytes,4,4)+8;
        if(end>bytes.length||end<20)throw new IOException("truncated WebP container");
        for(long offset=12;offset+8<=end;) {
            int start=(int)offset,data=start+8;
            long length=littleEndian(bytes,start+4,4);
            long next=offset+8+length+(length&1);
            if(next>end)throw new IOException("truncated WebP chunk");
            if(fourCC(bytes,start,"VP8X")) {
                if(length!=10)throw new IOException("invalid WebP extended header");
                return new int[]{(int)littleEndian(bytes,data+4,3)+1,(int)littleEndian(bytes,data+7,3)+1};
            }
            if(fourCC(bytes,start,"VP8L")) {
                if(length<5||(bytes[data]&255)!=0x2f)throw new IOException("invalid WebP lossless header");
                long packed=littleEndian(bytes,data+1,4);
                if((packed>>>29)!=0)throw new IOException("unsupported WebP lossless version");
                return new int[]{(int)(packed&0x3fff)+1,(int)((packed>>>14)&0x3fff)+1};
            }
            if(fourCC(bytes,start,"VP8 ")) {
                if(length<10||(bytes[data]&1)!=0||(bytes[data+3]&255)!=0x9d
                        ||(bytes[data+4]&255)!=1||(bytes[data+5]&255)!=0x2a)
                    throw new IOException("invalid WebP key frame");
                return new int[]{(int)littleEndian(bytes,data+6,2)&0x3fff,(int)littleEndian(bytes,data+8,2)&0x3fff};
            }
            offset=next;
        }
        throw new IOException("WebP geometry unavailable");
    }

    private static boolean fourCC(byte[] bytes,int offset,String value) {
        for(int i=0;i<4;i++)if(bytes[offset+i]!=(byte)value.charAt(i))return false;
        return true;
    }

    private static long littleEndian(byte[] bytes,int offset,int count) {
        long value=0;for(int i=0;i<count;i++)value|=(long)(bytes[offset+i]&255)<<(8*i);
        return value;
    }

    private static void writeField(ByteArrayOutputStream output, String boundary, String name, String value) throws IOException {
        output.write(("--" + boundary + "\r\n").getBytes(StandardCharsets.UTF_8));
        output.write(("Content-Disposition: form-data; name=\"" + name + "\"\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        output.write(safe(value).getBytes(StandardCharsets.UTF_8));
        output.write("\r\n".getBytes(StandardCharsets.UTF_8));
    }

    private static void writeFile(ByteArrayOutputStream output, String boundary, String name, String fileName,
                                  String contentType, byte[] bytes) throws IOException {
        output.write(("--" + boundary + "\r\n").getBytes(StandardCharsets.UTF_8));
        output.write(("Content-Disposition: form-data; name=\"" + name + "\"; filename=\"" + fileName + "\"\r\n").getBytes(StandardCharsets.UTF_8));
        output.write(("Content-Type: " + contentType + "\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        output.write(bytes);
        output.write("\r\n".getBytes(StandardCharsets.UTF_8));
    }

    private static String mediaType(String value) {
        String normalized = value == null ? "" : value.split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "image/jpeg", "image/jpg" -> "image/jpeg";
            case "image/webp" -> "image/webp";
            default -> "image/png";
        };
    }

    private static boolean valid(byte[] bytes) {
        return bytes != null && bytes.length > 0 && bytes.length <= MAX_IMAGE_BYTES;
    }

    private static String safe(String value) {
        return value == null ? "" : value.replace('\u0000', ' ').strip();
    }

    private static long elapsedMillis(long startedAt) {
        return Math.max(0L, (System.nanoTime() - startedAt) / 1_000_000L);
    }

    private static String diagnosticMessage(Throwable failure) {
        return diagnosticText(failure == null ? "" : failure.getMessage());
    }

    private static String diagnosticText(String message) {
        String value = safe(message)
                .replaceAll("(?i)https?://\\S+", "[url]")
                .replaceAll("(?i)Bearer\\s+\\S+", "Bearer [redacted]");
        if (value.isBlank()) return "none";
        return value.length() <= 240 ? value : value.substring(0, 240);
    }

    private record SourceImage(byte[] bytes, String mediaType) {
        private String extension() {
            return switch (mediaType) {
                case "image/jpeg" -> "jpg";
                case "image/webp" -> "webp";
                default -> "png";
            };
        }
    }
}
