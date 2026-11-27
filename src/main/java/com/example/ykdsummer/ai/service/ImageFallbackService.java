package com.example.ykdsummer.ai.service;

import com.example.ykdsummer.ai.config.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.openai.client.OpenAIClient;
import com.openai.client.okhttp.OpenAIOkHttpClient;
import com.openai.models.images.ImageGenerateParams;
import com.example.ykdsummer.common.security.SafeRemoteMediaClient;
import com.example.ykdsummer.ai.port.RemoteMediaPort;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Autowired;

/** Owns the separate image connection; routing can explicitly prefer it and opt into uncertain-outcome failover. */
@Service
public class ImageFallbackService {
    private final ImageFallbackProperties settings;
    private final AiProperties primary;
    private final ObjectMapper json;
    private final RemoteMediaPort media;
    private final OpenAIClient injectedClient;
    private final AsyncImageEditGateway injectedEdit;
    private ProviderCostAccounting cost;
    @Autowired(required=false) void setCost(ProviderCostAccounting value){cost=value;}
    @Autowired public ImageFallbackService(ImageFallbackProperties settings,AiProperties primary,ObjectMapper json){
        this(settings,primary,json,null,null,SafeRemoteMediaClient.production(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build()));
    }
    ImageFallbackService(ImageFallbackProperties settings,AiProperties primary,ObjectMapper json,OpenAIClient client,AsyncImageEditGateway edit,RemoteMediaPort media){this.settings=settings;this.primary=primary;this.json=json;this.injectedClient=client;this.injectedEdit=edit;this.media=media;}
    public boolean availableFor(ImageOpenAiClientProperties connection){
        if(!settings.configured()||connection==null||Thread.currentThread().isInterrupted())return false;
        try{String host=URI.create(connection.getBaseUrl()).getHost();return "kittyapi.xyz".equalsIgnoreCase(host)||"cdn.kittyapi.xyz".equalsIgnoreCase(host);}catch(RuntimeException invalid){return false;}
    }
    public boolean preferred(){return settings.isPreferred();}
    public boolean continueAfter(boolean confirmedFailure){return confirmedFailure||settings.isFailoverOnUncertain();}
    public static boolean explicitRejection(int status){return Set.of(400,401,402,403,404,422,429).contains(status);}
    public static boolean explicitRejection(int status,String body){
        var mapper=new ObjectMapper();
        try{return explicitRejection(status,mapper.readTree(body));}catch(Exception invalid){return explicitRejection(status,body==null?null:mapper.getNodeFactory().textNode(body));}
    }
    public static boolean explicitRejection(int status,com.fasterxml.jackson.databind.JsonNode body){
        return ImageProviderOutcome.confirmedFailure(status,body);
    }
    private Duration timeout(Duration remaining){Duration configured=settings.getTimeout();if(configured==null||configured.isNegative()||configured.isZero())configured=Duration.ofSeconds(120);configured=configured.compareTo(Duration.ofSeconds(180))>0?Duration.ofSeconds(180):configured;return remaining==null?configured:remaining.compareTo(configured)<0?remaining:configured;}
    private AiProperties options(Duration remaining){var p=new AiProperties();p.setImageModel(settings.getModel());p.setImageSize(primary.getImageSize());p.setImageQuality("auto");p.setImageTimeout(timeout(remaining));return p;}
    private ImageOpenAiClientProperties connection(){var p=new ImageOpenAiClientProperties();p.setBaseUrl(settings.getBaseUrl());p.setApiKey(settings.getApiKey());return p;}
    private String base(){return settings.getBaseUrl().replaceFirst("/+$","").replaceFirst("/v1$","")+"/v1";}
    public AsyncImageEditGateway.EditResult edit(String prompt,List<String> refs,Duration remaining,boolean preserveFrame){
        if(!settings.configured()||remaining!=null&&(remaining.isNegative()||remaining.isZero()))return AsyncImageEditGateway.EditResult.error("备用图片渠道未启用或任务预算已耗尽");
        var gateway=injectedEdit;
        if(gateway==null){var adapter=new OpenAiImageEditGateway(connection(),options(remaining),json);if(cost!=null)adapter.setCost(cost);gateway=adapter;}
        org.slf4j.LoggerFactory.getLogger(getClass()).info("Image connection submission, model={}, preferred={}, references={}, preserveFrame={}",settings.getModel(),settings.isPreferred(),refs.size(),preserveFrame);
        return preserveFrame?gateway.editPreservingFrame(prompt,refs,timeout(remaining)):gateway.edit(prompt,refs,timeout(remaining));
    }
    public AiImageGenerationService.Result generate(String prompt,Duration remaining){
        if(!settings.configured()||remaining!=null&&(remaining.isNegative()||remaining.isZero()))return AiImageGenerationService.Result.error("备用图片渠道未启用或任务预算已耗尽");
        Duration budget=timeout(remaining);long started=System.nanoTime();
        var client=injectedClient;boolean owned=client==null;
        try{
            if(owned)client=OpenAIOkHttpClient.builder().baseUrl(base()).apiKey(settings.getApiKey()).timeout(timeout(remaining)).maxRetries(0).build();
            String identity=ProviderCostAccounting.fingerprint(settings.getModel()+"|"+prompt+"|"+primary.getImageSize()+"|auto");
            try(var attempt=cost==null?null:cost.begin(ProviderCostAccounting.Capability.IMAGE_GENERATION,settings.getModel(),URI.create(base()),identity)){
                if(attempt!=null)attempt.submitted();
                org.slf4j.LoggerFactory.getLogger(getClass()).info("Image connection submission, model={}, preferred={}, capability=GENERATION",settings.getModel(),settings.isPreferred());
                try(var raw=client.images().withOptions(o->{o.timeout(timeout(remaining)).maxRetries(0);ImageSubmissionFailure.preserveOutcome(o);}).withRawResponse().generate(ImageGenerateParams.builder().model(settings.getModel()).prompt(prompt).n(1).size(primary.getImageSize()).quality(ImageGenerateParams.Quality.AUTO).responseFormat(ImageGenerateParams.ResponseFormat.B64_JSON).build())){
                var response=raw.parse();
                var outcome=AiImageGenerationService.generationOutcome(response);
                if(ImageProviderOutcome.uncertain(raw.statusCode(),outcome))return AiImageGenerationService.Result.error(AiImageGenerationService.UNCONFIRMED_REPLY);
                boolean finished=ImageProviderOutcome.completedSynchronously(raw.statusCode(),outcome)||ImageProviderOutcome.confirmedFailure(raw.statusCode(),outcome);
                if(attempt!=null){var id=response._additionalProperties().get("id");if(id!=null)id.asString().ifPresent(value->{if(value instanceof String receipt)attempt.flatReceipt(receipt);});}
                var image=response.data().orElse(List.of()).stream().findFirst().orElse(null);
                if(image==null)return finished?AiImageGenerationService.Result.confirmedFailure("图片服务已结束但未返回有效图片"):AiImageGenerationService.Result.error(AiImageGenerationService.UNCONFIRMED_REPLY);
                byte[] bytes=null;
                if(image.b64Json().isPresent())try{bytes=Base64.getDecoder().decode(image.b64Json().orElseThrow());}catch(IllegalArgumentException invalid){/* Try a result URL when supplied. */}
                if(bytes==null&&image.url().isPresent()){
                    Duration left=budget.minusNanos(Math.max(0,System.nanoTime()-started));
                    if(!left.isPositive())return AiImageGenerationService.Result.error("首个图片渠道等待超时");
                    bytes=media.downloadImage(image.url().orElseThrow(),left,15*1024*1024,Set.of()).bytes();
                }
                if(bytes==null||bytes.length>15*1024*1024||!Boolean.TRUE.equals(PhotoImageQuality.inspect(bytes).get("usable")))return finished?AiImageGenerationService.Result.confirmedFailure("图片服务已结束但未返回可用图片"):AiImageGenerationService.Result.error(AiImageGenerationService.UNCONFIRMED_REPLY);
                return AiImageGenerationService.Result.image(bytes);
                }
            }
        }catch(InterruptedException stopped){Thread.currentThread().interrupt();return AiImageGenerationService.Result.error("备用图片任务已取消");}
        catch(Exception failed){
            org.slf4j.LoggerFactory.getLogger(getClass()).warn("Image connection failed, model={}, type={}",settings.getModel(),failed.getClass().getSimpleName());
            if(failed instanceof ImageSubmissionFailure f&&f.responseBody()!=null&&ImageProviderOutcome.confirmedFailure(f.status(),f.responseBody()))return AiImageGenerationService.Result.confirmedFailure("图片渠道已确认未能生成图片");
            return AiImageGenerationService.Result.error("图片渠道暂未完成，请稍后重试");
        }
        finally{if(owned&&client!=null)client.close();}
    }
    public String model(){return settings.getModel();}
}
