package com.example.ykdsummer.ai.service;

import com.example.ykdsummer.ai.config.AiProperties;
import com.example.ykdsummer.ai.port.RemoteMediaPort;
import com.example.ykdsummer.common.security.SafeRemoteMediaClient;
import com.openai.client.OpenAIClient;
import com.openai.errors.PermissionDeniedException;
import com.openai.errors.UnauthorizedException;
import com.openai.models.images.Image;
import com.openai.models.images.ImageGenerateParams;
import com.openai.models.images.ImagesResponse;
import java.io.IOException;
import java.net.http.HttpClient;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

/**
 * 调用 OpenAI Images 兼容接口，把图片描述变成图片字节。
 *
 * <p>这个接口与文字的 Responses/Chat Completions 完全独立：它调用
 * {@code /v1/images/generations}，收到 Base64 图片后再交给 iLink SDK 上传到腾讯 CDN。</p>
 */
@Service
public class AiImageGenerationService {
    public static final String DISABLED_REPLY = "图片生成功能暂未启用";
    public static final String AUTH_ERROR_REPLY = "图片服务认证失败，请联系管理员";
    public static final String UNAVAILABLE_REPLY = "图片生成暂时没有响应，请稍后重试";
    public static final String EMPTY_REPLY = "图片服务没有返回有效图片";
    public static final String BALANCE_REPLY = "图片服务余额不足，请联系管理员充值";
    public static final String UNCONFIRMED_REPLY = "图片提交结果待核实，暂未切换备用渠道，请勿重复提交。";

    private static final Logger log = LoggerFactory.getLogger(AiImageGenerationService.class);
    private static final int MAX_IMAGE_BYTES = 15 * 1024 * 1024;

    private final OpenAIClient client;
    private final AiProperties properties;
    private final AsyncImageEditGateway imageEditGateway;
    private final DashScopeImageGenerationGateway dashScopeImageGateway;
    private final RemoteMediaPort remoteMedia;
    private volatile UsageEventRecorder usageEvents = UsageEventRecorder.disabled();
    private ProviderCostAccounting cost;
    private ImageFallbackService fallback;
    private RecoverableImageChannelService channels;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void setChannels(RecoverableImageChannelService value){channels=value;}
    public boolean recoverableChannelsEnabled(){return channels!=null&&channels.enabled();}
    private com.example.ykdsummer.ai.config.ImageOpenAiClientProperties costConnection;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void setCost(ProviderCostAccounting value,com.example.ykdsummer.ai.config.ImageOpenAiClientProperties connection){cost=value;costConnection=connection;}
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void setFallback(ImageFallbackService value,com.example.ykdsummer.ai.config.ImageOpenAiClientProperties connection){
        fallback=value;costConnection=connection;
        log.info("Image channel order configured, firstModel={}, nextModel={}, failoverOnUncertain={}, available={}",
                value.preferred()?value.model():properties.getImageModel(),value.preferred()?properties.getImageModel():value.model(),
                value.continueAfter(false),value.availableFor(connection));
    }

    public AiImageGenerationService(
            @Qualifier("imageOpenAIClient") OpenAIClient client,
            AiProperties properties
    ) {
        this(client, properties,
                (prompt, referenceImageUrl) -> AsyncImageEditGateway.EditResult.error("图片编辑服务未配置"),
                null, SafeRemoteMediaClient.testCompatible(HttpClient.newHttpClient()));
    }

    public AiImageGenerationService(
            @Qualifier("imageOpenAIClient") OpenAIClient client,
            AiProperties properties,
            AsyncImageEditGateway imageEditGateway
    ) {
        this(client, properties, imageEditGateway, null,
                SafeRemoteMediaClient.testCompatible(HttpClient.newHttpClient()));
    }

    @org.springframework.beans.factory.annotation.Autowired
    public AiImageGenerationService(
            @Qualifier("imageOpenAIClient") OpenAIClient client,
            AiProperties properties,
            AsyncImageEditGateway imageEditGateway,
            DashScopeImageGenerationGateway dashScopeImageGateway
    ) {
        this(client, properties, imageEditGateway, dashScopeImageGateway,
                SafeRemoteMediaClient.production(HttpClient.newBuilder()
                        .connectTimeout(Duration.ofSeconds(15)).build()));
    }

    AiImageGenerationService(
            OpenAIClient client,
            AiProperties properties,
            AsyncImageEditGateway imageEditGateway,
            DashScopeImageGenerationGateway dashScopeImageGateway,
            RemoteMediaPort remoteMedia
    ) {
        this.client = client;
        this.properties = properties;
        this.imageEditGateway = imageEditGateway;
        this.dashScopeImageGateway = dashScopeImageGateway;
        this.remoteMedia = remoteMedia;
    }

    /** 基于已保存原图创建新版本；参考图通过短时 OSS URL 进入异步媒体协议。 */
    public Result revise(String userId, String prompt, String referenceImageUrl) {
        return revise(userId, prompt, referenceImageUrl == null ? List.of() : List.of(referenceImageUrl));
    }

    /**
     * 基于多个已保存参考图创建新版本。人物模板与衣橱单品等双图任务通过此入口发送，
     * 不允许底层网关静默忽略任意一张参考图。
     */
    public Result revise(String userId, String prompt, List<String> referenceImageUrls) {
        return revise(userId, prompt, referenceImageUrls, null);
    }

    /** A background image workflow may have a provider-specific deadline without changing ordinary edit limits. */
    public Result revise(String userId, String prompt, List<String> referenceImageUrls, Duration timeout) {
        return revise(userId,prompt,referenceImageUrls,timeout,false);
    }

    public Result revise(String userId,String prompt,List<String> referenceImageUrls,Duration timeout,boolean preserveFrame) {
        if (!properties.isEnabled() || !properties.isImageEnabled()) {
            return Result.error(DISABLED_REPLY);
        }
        if(channels!=null&&channels.enabled()){
            var outcome=channels.edit(userId,prompt,referenceImageUrls,timeout,preserveFrame);
            if(outcome.result().hasImage())usageEvents.recordOperation(userId,"IMAGE_EDIT",outcome.model(),"create_image_revision",1,0);
            return outcome.result();
        }
        long started=System.nanoTime();
        boolean preferred=fallback!=null&&fallback.preferred();
        if(preferred){
            if(Thread.currentThread().isInterrupted())return Result.error("图片任务已取消");
            if(!fallback.availableFor(costConnection))return Result.error("首选图片渠道尚未配置完整，任务未提交");
            AsyncImageEditGateway.EditResult first;
            try{first=fallback.edit(prompt,referenceImageUrls,remaining(timeout,started),preserveFrame);}
            catch(RuntimeException failed){log.warn("Preferred image edit failed, model={}, type={}",fallback.model(),failed.getClass().getSimpleName());first=AsyncImageEditGateway.EditResult.error("首选图片渠道暂未返回结果");}
            if(first.hasImage()){
                log.info("AI image revision completed, user={}, model={}, bytes={}",anonymize(userId),fallback.model(),first.imageBytes().length);
                usageEvents.recordOperation(userId,"IMAGE_EDIT",fallback.model(),"create_image_revision",1,0);
                return Result.image(first.imageBytes(),first.remoteUrl());
            }
            if(!fallback.continueAfter(first.explicitlyRejected())||!canContinue(timeout,started))return Result.error(first.errorMessage());
            log.info("Preferred image channel returned no image; trying next channel once, user={}, firstModel={}, nextModel={}, uncertain={}",
                    anonymize(userId),fallback.model(),properties.getImageModel(),!first.explicitlyRejected());
        }
        Duration primaryTimeout=preferred?remaining(timeout,started):timeout;
        AsyncImageEditGateway.EditResult result = preserveFrame
                ? imageEditGateway.editPreservingFrame(prompt,referenceImageUrls,primaryTimeout)
                : imageEditGateway.edit(prompt, referenceImageUrls, primaryTimeout);
        String actualModel=properties.getImageModel();
        if(!preferred&&!result.hasImage()&&result.explicitlyRejected()&&fallback!=null&&fallback.availableFor(costConnection)){
            log.info("Image edit switching to fallback after confirmed failure, user={}, primaryModel={}, fallbackModel={}",anonymize(userId),actualModel,fallback.model());
            result=fallback.edit(prompt,referenceImageUrls,remaining(timeout,started),preserveFrame);actualModel=fallback.model();
        }
        if (!result.hasImage()) {
            log.warn("AI image revision failed, user={}", anonymize(userId));
            return Result.error(preferred?bothChannelsFailed(result.errorMessage()):result.errorMessage());
        }
        log.info("AI image revision completed, user={}, model={}, bytes={}", anonymize(userId),
                actualModel, result.imageBytes().length);
        usageEvents.recordOperation(userId, "IMAGE_EDIT", actualModel, "create_image_revision", 1, 0);
        return Result.image(result.imageBytes(), result.remoteUrl());
    }

    /**
     * @param userId 仅用于脱敏日志，不会放进生图提示词
     * @param prompt 由用户或 Agent 组织好的画面描述
     */
    public Result generate(String userId, String prompt) {
        if (!properties.isEnabled() || !properties.isImageEnabled()) {
            return Result.error(DISABLED_REPLY);
        }
        if(channels!=null&&channels.enabled()){
            var outcome=channels.generate(userId,prompt,properties.getImageTimeout());
            if(outcome.result().hasImage())usageEvents.recordOperation(userId,"IMAGE_GENERATION",outcome.model(),"generate_image",1,0);
            return outcome.result();
        }
        if ("dashscope".equalsIgnoreCase(properties.getImageProvider()) && !(fallback!=null&&fallback.preferred())) {
            return generateWithDashScope(userId, prompt);
        }
        long started=System.nanoTime();
        if(fallback!=null&&fallback.preferred()){
            if(Thread.currentThread().isInterrupted())return Result.error("图片任务已取消");
            if(!fallback.availableFor(costConnection))return Result.error("首选图片渠道尚未配置完整，任务未提交");
            var first=fallback.generate(prompt,remaining(null,started));
            if(first.hasImage()){
                log.info("AI image completed, user={}, model={}, bytes={}",anonymize(userId),fallback.model(),first.imageBytes().length);
                usageEvents.recordOperation(userId,"IMAGE_GENERATION",fallback.model(),"generate_image",1,0);
                return first;
            }
            if(!fallback.continueAfter(first.confirmedFailure())||!canContinue(null,started))return first;
            log.info("Preferred image channel returned no image; trying next channel once, user={}, firstModel={}, nextModel={}, uncertain={}",
                    anonymize(userId),fallback.model(),properties.getImageModel(),!first.confirmedFailure());
            var second=generatePrimary(userId,prompt,started,false);
            return second.hasImage()?second:Result.error(bothChannelsFailed(second.errorMessage()));
        }
        return generatePrimary(userId,prompt,started,true);
    }

    private Result generatePrimary(String userId,String prompt,long started,boolean allowAlternative){
        Duration providerTimeout=remaining(null,started);
        if(!canContinue(null,started))return Result.error("图片任务已取消或总时间预算已耗尽");
        try {
            ImageGenerateParams params = ImageGenerateParams.builder()
                    .model(properties.getImageModel())
                    .prompt(prompt)
                    .n(1)
                    .size(properties.getImageSize())
                    .quality(ImageGenerateParams.Quality.of(properties.getImageQuality()))
                    .outputFormat(ImageGenerateParams.OutputFormat.PNG)
                    .responseFormat(ImageGenerateParams.ResponseFormat.B64_JSON)
                    .build();
            String operationKey=ProviderCostAccounting.fingerprint(properties.getImageModel()+"|"+prompt+"|"+properties.getImageSize()+"|"+properties.getImageQuality());
            try(var attempt=cost==null?null:cost.begin(ProviderCostAccounting.Capability.IMAGE_GENERATION,properties.getImageModel(),java.net.URI.create(costConnection.getBaseUrl()),operationKey)){
            if(attempt!=null)attempt.submitted();
            try (var raw = client.images()
                    .withOptions(options -> {
                        options.timeout(providerTimeout).maxRetries(0);
                        ImageSubmissionFailure.preserveOutcome(options);
                    })
                    .withRawResponse().generate(params)) {
            ImagesResponse response = raw.parse();
            var outcome = generationOutcome(response);
            if (ImageProviderOutcome.uncertain(raw.statusCode(),outcome)) return Result.error(UNCONFIRMED_REPLY);
            // SDK image responses without a supplier request receipt remain UNKNOWN even if pixels are valid.
            if(attempt!=null){var receipt=response._additionalProperties().get("id");
                if(receipt==null)receipt=response._additionalProperties().get("request_id");
                if(receipt!=null){Object id=receipt.asString().orElse(null);if(id instanceof String value)attempt.flatReceipt(value);}}
            List<Image> images = response.data().orElse(List.of());
            if (images.isEmpty()) {
                return emptyGeneration(userId,prompt,started,raw.statusCode(),outcome,allowAlternative);
            }
            byte[] bytes = imageBytes(images.getFirst());
            if (bytes == null || bytes.length == 0 || bytes.length > MAX_IMAGE_BYTES) {
                return emptyGeneration(userId,prompt,started,raw.statusCode(),outcome,allowAlternative);
            }
            log.info("AI image completed, user={}, provider={}, model={}, bytes={}", anonymize(userId),
                    properties.getImageProvider(), properties.getImageModel(), bytes.length);
            usageEvents.recordOperation(userId, "IMAGE_GENERATION", properties.getImageModel(), "generate_image", 1, 0);
            return Result.image(bytes);
            }
            }
        } catch (RuntimeException exception) {
            log.warn("AI image request failed, user={}, category={}, type={}",
                    anonymize(userId), failureCategory(exception), exception.getClass().getSimpleName());
            if(exception instanceof ImageSubmissionFailure failure){
                if(failure.responseBody()!=null&&ImageProviderOutcome.confirmedFailure(failure.status(),failure.responseBody())
                        &&allowAlternative&&fallback!=null&&fallback.availableFor(costConnection))return generateFallback(userId,prompt,started);
                if(ImageProviderOutcome.uncertain(failure.status(),failure.responseBody()))return Result.error(UNCONFIRMED_REPLY);
                if(failure.status()==401||failure.status()==403)return Result.error(AUTH_ERROR_REPLY);
                return Result.error(UNAVAILABLE_REPLY);
            }
            if(exception instanceof com.openai.errors.OpenAIServiceException rejected){
                if(definiteRejection(rejected)&&allowAlternative&&fallback!=null&&fallback.availableFor(costConnection))return generateFallback(userId,prompt,started);
                if(rejected.statusCode()==409)return Result.error(UNCONFIRMED_REPLY);
            }
            if(exception instanceof UnauthorizedException||exception instanceof PermissionDeniedException)return Result.error(AUTH_ERROR_REPLY);
            return Result.error(UNAVAILABLE_REPLY);
        }
    }

    private Duration remaining(Duration requested,long started){var total=requested==null?properties.getImageTimeout():requested;return total.minusNanos(Math.max(0,System.nanoTime()-started));}
    private boolean canContinue(Duration requested,long started){return !Thread.currentThread().isInterrupted()&&remaining(requested,started).isPositive();}
    private static String bothChannelsFailed(String message){return "两个图片渠道本次均未返回图片。"+(message==null?"":message.replace("暂未切换备用渠道，",""));}
    private boolean definiteRejection(com.openai.errors.OpenAIServiceException e){try{return ImageFallbackService.explicitRejection(e.statusCode(),e.body().convert(com.fasterxml.jackson.databind.JsonNode.class));}catch(RuntimeException invalid){return ImageFallbackService.explicitRejection(e.statusCode(),(com.fasterxml.jackson.databind.JsonNode)null);}}
    static com.fasterxml.jackson.databind.JsonNode generationOutcome(ImagesResponse response){
        var node=new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode();
        response._additionalProperties().forEach((key,value)->node.set(key,value.convert(com.fasterxml.jackson.databind.JsonNode.class)));
        if(response.data().isPresent())node.putArray("data");
        return node;
    }
    private Result emptyGeneration(String user,String prompt,long started,int status,com.fasterxml.jackson.databind.JsonNode outcome,boolean allowAlternative){
        boolean completed=ImageProviderOutcome.completedSynchronously(status,outcome)||ImageProviderOutcome.confirmedFailure(status,outcome);
        if(completed&&allowAlternative&&fallback!=null&&fallback.availableFor(costConnection))return generateFallback(user,prompt,started);
        return completed?Result.confirmedFailure(EMPTY_REPLY):Result.error(UNCONFIRMED_REPLY);
    }
    private Result generateFallback(String userId,String prompt,long started){
        log.info("Image generation switching to fallback after confirmed failure, user={}, primaryModel={}, fallbackModel={}",anonymize(userId),properties.getImageModel(),fallback.model());
        var result=fallback.generate(prompt,remaining(null,started));
        if(result.hasImage())usageEvents.recordOperation(userId,"IMAGE_GENERATION",fallback.model(),"generate_image",1,0);return result;
    }

    private Result generateWithDashScope(String userId, String prompt) {
        if (dashScopeImageGateway == null) {
            log.warn("DashScope image gateway is unavailable, user={}", anonymize(userId));
            return Result.error(UNAVAILABLE_REPLY);
        }
        DashScopeImageGenerationGateway.Result generated = dashScopeImageGateway.generate(prompt);
        if (!generated.hasImage()) {
            log.warn("DashScope image generation failed, user={}", anonymize(userId));
            return Result.error(generated.errorMessage());
        }
        String model = properties.getDashscopeImageModel();
        byte[] bytes = generated.imageBytes();
        log.info("AI image completed, user={}, provider=dashscope, model={}, bytes={}",
                anonymize(userId), model, bytes.length);
        usageEvents.recordOperation(userId, "IMAGE_GENERATION", model, "generate_image", 1, 0);
        return Result.image(bytes);
    }

    /**
     * OpenAI Images 支持 Base64 与临时 URL 两种返回形式。部分兼容平台即使收到
     * {@code response_format=b64_json} 也只返回 URL，因此两种形式都要转成可发送给 iLink 的字节。
     */
    private byte[] imageBytes(Image image) {
        if (image == null) {
            return null;
        }
        if (image.b64Json().isPresent()) {
            try {
                return Base64.getDecoder().decode(image.b64Json().orElseThrow());
            } catch (IllegalArgumentException exception) {
                log.warn("Image provider returned invalid Base64 data");
            }
        }
        return image.url().map(this::downloadImage).orElse(null);
    }

    private byte[] downloadImage(String value) {
        try {
            return remoteMedia.downloadImage(value, properties.getImageTimeout(), MAX_IMAGE_BYTES, Set.of()).bytes();
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while downloading generated image", exception);
        } catch (IOException | IllegalArgumentException exception) {
            throw new IllegalStateException("could not download generated image", exception);
        }
    }

    private static String failureCategory(Throwable failure) {
        for (Throwable current = failure; current != null; current = current.getCause()) {
            String name = current.getClass().getSimpleName().toLowerCase();
            if (name.contains("timeout")) return "TIMEOUT";
            if (name.contains("ratelimit") || name.contains("too many")) return "RATE_LIMIT";
        }
        return "UPSTREAM_OR_NETWORK";
    }

    private static String anonymize(String userId) {
        return userId == null ? "unknown" : Integer.toHexString(userId.hashCode());
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setUsageEvents(UsageEventRecorder usageEvents) {
        this.usageEvents = usageEvents == null ? UsageEventRecorder.disabled() : usageEvents;
    }

    /**
     * 成功时 imageBytes 有值，失败时 errorMessage 有值。
     */
    public record Result(byte[] imageBytes, String errorMessage, String remoteUrl,boolean confirmedFailure,boolean pendingOutcome,String reviewEvidence) {
        public Result(byte[] imageBytes,String errorMessage,String remoteUrl,boolean confirmedFailure){this(imageBytes,errorMessage,remoteUrl,confirmedFailure,false,"");}
        public Result(byte[] imageBytes,String errorMessage,String remoteUrl){this(imageBytes,errorMessage,remoteUrl,false);}
        public static Result image(byte[] bytes) { return image(bytes, null); }
        public static Result image(byte[] bytes, String remoteUrl) { return new Result(bytes.clone(), null, remoteUrl); }
        public static Result error(String message) { return new Result(null, message, null); }
        public static Result confirmedFailure(String message){return new Result(null,message,null,true);}
        public static Result pending(String message){return new Result(null,message,null,false,true,"");}
        public static Result reviewed(byte[] bytes,String evidence){return new Result(bytes.clone(),null,null,false,false,evidence);}
        public boolean hasImage() { return imageBytes != null&&imageBytes.length>0; }
        @Override public byte[] imageBytes() { return imageBytes == null ? null : imageBytes.clone(); }
    }
}
