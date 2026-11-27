package com.example.ykdsummer.ai.service;

import com.example.ykdsummer.ai.config.ImageFallbackProperties;
import com.example.ykdsummer.ai.port.RemoteMediaPort;
import com.example.ykdsummer.common.security.SafeRemoteMediaClient;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/** TT native task API. Submission is never retried; status reads cannot create another paid task. */
@Service
public class TtMediaImageClient {
    private final ImageFallbackProperties settings;
    private final ObjectMapper json;
    private final HttpClient http;
    private final RemoteMediaPort media;
    private ProviderCostAccounting cost;
    @Autowired(required=false) void setCost(ProviderCostAccounting value){cost=value;}
    @Autowired public TtMediaImageClient(ImageFallbackProperties settings,ObjectMapper json){this(settings,json,HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build(),null);}
    TtMediaImageClient(ImageFallbackProperties settings,ObjectMapper json,HttpClient http,RemoteMediaPort media){this.settings=settings;this.json=json;this.http=http;this.media=media==null?SafeRemoteMediaClient.production(http):media;}
    public Receipt submit(ImageChannelJournal.Job job,List<String> references,Duration remaining) {
        if(!settings.configured())return Receipt.failed(0,"NOT_CONFIGURED","图片渠道未配置");
        try {
            boolean seedream=SeedreamImageParameters.supports(job.tt.model);
            if(references==null||references.size()>(seedream?10:14)||references.stream().anyMatch(s->s==null||s.isBlank()))return Receipt.failed(0,"INVALID_REFERENCES","参考图片不可用或超过模型数量限制");
            Map<String,Object> params;
            try{
                if(seedream)params=SeedreamImageParameters.create(settings,job.size,references);
                else{params=new LinkedHashMap<>();if(!references.isEmpty())params.put("images",List.copyOf(references));params.put("n",1);params.put("quality","auto");params.put("size",job.size);}
            }catch(IllegalArgumentException invalid){return Receipt.failed(0,"INVALID_PARAMETERS","图片分辨率、比例或格式配置不受模型支持");}
            var payload=Map.of("model",job.tt.model,"prompt",job.prompt,"params",params);
            byte[] body=json.writeValueAsBytes(payload);
            if(body.length>42*1024*1024)return Receipt.failed(0,"REFERENCE_TOO_LARGE","参考图片超过上传限制");
            URI endpoint=URI.create(base()+"/media/generate");
            try(var attempt=cost==null?null:cost.begin(job.kind.equals("GENERATE")?ProviderCostAccounting.Capability.IMAGE_GENERATION:ProviderCostAccounting.Capability.IMAGE_EDIT,job.tt.model,endpoint,job.inputHash)){
                var request=request(endpoint,min(settings.getSubmitTimeout(),remaining)).header("Content-Type","application/json").POST(HttpRequest.BodyPublishers.ofByteArray(body)).build();
                if(attempt!=null)attempt.submitted();
                Response response=send(request);if(attempt!=null)attempt.jsonReceipt(response.status,response.body);
                JsonNode root=tree(response.body);String id=taskId(root);
                if(id.isBlank())id=validId(response.taskHeader);
                if(!id.isBlank())return new Receipt("RUNNING",id,id,response.status,"","");
                if(ImageProviderOutcome.confirmedFailure(response.status,root)||root.path("code").isNumber()&&root.path("code").asInt()!=200&&root.path("code").asInt()!=0)
                    return Receipt.failed(response.status,code(root),"TT已确认任务未创建");
                return new Receipt("UNKNOWN","","",response.status,"NO_TASK_RECEIPT","TT提交结果待核实，未重复提交");
            }
        }catch(InterruptedException interrupted){Thread.currentThread().interrupt();return Receipt.unknown("CANCELLED","图片任务已暂停查询");}
        catch(IOException|RuntimeException failure){return Receipt.unknown(failure instanceof HttpTimeoutException?"SUBMIT_TIMEOUT":"SUBMIT_UNCERTAIN","TT提交结果待核实，照片与选款已保留");}
    }
    public Poll poll(String taskId,Duration remaining) {
        if(validId(taskId).isBlank())return new Poll("UNKNOWN","",0,"INVALID_TASK_ID");
        try {
            URI endpoint=URI.create(base()+"/media/status?task_id="+URLEncoder.encode(taskId,StandardCharsets.UTF_8));
            Response response=send(request(endpoint,min(settings.getQueryTimeout(),remaining)).GET().build());
            if(response.status<200||response.status>=300)return new Poll("RUNNING","",response.status,"QUERY_UNAVAILABLE");
            JsonNode root=tree(response.body);JsonNode value=root.path("data").isObject()?root.path("data"):root;
            // TT status/status_group are translated display labels, never execution state.
            if(!value.path("is_final").isBoolean()||!value.path("is_final").booleanValue())return new Poll("RUNNING","",response.status,"");
            String state=value.path("state").asText("");
            if("failed".equals(state))return new Poll("FAILED","",response.status,code(value));
            if(!"success".equals(state))return new Poll("UNKNOWN","",response.status,"INVALID_TERMINAL_STATE");
            String url=value.path("result_url").asText("");
            if(!"image".equals(value.path("result_type").asText("image")))return new Poll("FAILED","",response.status,"NON_IMAGE_RESULT");
            return url.isBlank()?new Poll("FAILED","",response.status,"EMPTY_FINAL_IMAGE"):new Poll("SUCCEEDED",url,response.status,"");
        }catch(InterruptedException interrupted){Thread.currentThread().interrupt();return new Poll("RUNNING","",0,"QUERY_INTERRUPTED");}
        catch(IOException|RuntimeException failure){return new Poll("RUNNING","",0,"QUERY_UNAVAILABLE");}
    }
    public byte[] download(String url,Duration remaining)throws IOException,InterruptedException {
        byte[] bytes=media.downloadImage(url,remaining,15*1024*1024,Set.of()).bytes();
        if(!Boolean.TRUE.equals(PhotoImageQuality.inspect(bytes).get("usable")))throw new InvalidImage();
        return bytes;
    }
    public String frameSize(String reference,Duration remaining)throws IOException,InterruptedException {
        byte[] bytes;
        if(reference.startsWith("data:image/")){int comma=reference.indexOf(',');if(comma<0||!reference.substring(0,comma).endsWith(";base64"))throw new IOException("Invalid image reference");bytes=Base64.getDecoder().decode(reference.substring(comma+1));}
        else bytes=media.downloadImage(reference,remaining,15*1024*1024,Set.of()).bytes();
        if(bytes.length>15*1024*1024)throw new IOException("Image reference exceeds maximum size");
        if(SeedreamImageParameters.supports(settings.getModel())){
            var geometry=PhotoImageQuality.inspect(bytes);
            if(Boolean.TRUE.equals(geometry.get("usable")))return geometry.get("width")+"x"+geometry.get("height");
        }
        return OpenAiImageEditGateway.frameSize(bytes);
    }
    private HttpRequest.Builder request(URI uri,Duration timeout){if(timeout==null||!timeout.isPositive())throw new IllegalArgumentException("Image request deadline exhausted");return HttpRequest.newBuilder(uri).timeout(timeout).header("Authorization","Bearer "+settings.getApiKey()).header("Accept","application/json");}
    private Response send(HttpRequest request)throws IOException,InterruptedException {
        var response=com.example.ykdsummer.common.security.BoundedHttpBody.send(http,request,1024*1024);
        return new Response(response.statusCode(),new String(response.body(),StandardCharsets.UTF_8),response.headers().firstValue("X-Task-Id").orElse(""));
    }
    private JsonNode tree(String body)throws IOException{JsonNode root=json.readTree(body);if(root==null||!root.isObject())throw new IOException("Invalid image task receipt");return root;}
    private String base(){return settings.getBaseUrl().replaceFirst("/+$","").replaceFirst("/v1$","")+"/v1";}
    static String taskId(JsonNode root){String id=validId(root.path("data").path("task_id").asText(""));return id.isBlank()?validId(root.path("task_id").asText("")):id;}
    static String validId(String value){return value!=null&&value.matches("[A-Za-z0-9_-]{1,128}")?value:"";}
    static String code(JsonNode value){String code=value.path("error").path("code").asText(value.path("code").asText("PROVIDER_FAILED"));return code.matches("[A-Za-z0-9_-]{1,96}")?code:"PROVIDER_FAILED";}
    private static Duration min(Duration a,Duration b){return b==null||a.compareTo(b)<0?a:b;}
    private record Response(int status,String body,String taskHeader) { }
    public record Receipt(String state,String taskId,String receipt,int httpStatus,String code,String summary){
        static Receipt failed(int status,String code,String summary){return new Receipt("FAILED","","",status,code,summary);}
        static Receipt unknown(String code,String summary){return new Receipt("UNKNOWN","","",0,code,summary);}
    }
    public record Poll(String state,String url,int httpStatus,String code) { }
    static final class InvalidImage extends IOException { InvalidImage(){super("Provider returned unusable image");} }
}
