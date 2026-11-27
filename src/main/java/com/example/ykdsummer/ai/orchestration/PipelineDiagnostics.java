package com.example.ykdsummer.ai.orchestration;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiConsumer;
import org.slf4j.LoggerFactory;

/** Bounded diagnostic evidence. This never grants authority or changes business state. */
public final class PipelineDiagnostics {
    private static final ObjectMapper JSON=new ObjectMapper().findAndRegisterModules();
    private static final ThreadLocal<State> CURRENT=new ThreadLocal<>();
    private static final org.slf4j.Logger LOG=LoggerFactory.getLogger("PIPELINE_TRACE");
    private record State(String request,String journey,AtomicLong sequence,BiConsumer<String,Object> sink,
                         java.util.concurrent.atomic.AtomicReference<String> outcome){}
    private PipelineDiagnostics(){}
    public static AutoCloseableScope open(String request,String journey,BiConsumer<String,Object> sink){
        var previous=CURRENT.get();CURRENT.set(new State(request,journey,new AtomicLong(),sink,new java.util.concurrent.atomic.AtomicReference<>("UNCLASSIFIED")));
        return new AutoCloseableScope(previous);
    }
    public static <T> java.util.function.Supplier<T> captureSupplier(java.util.function.Supplier<T> work){
        var state=CURRENT.get();return ()->{var old=CURRENT.get();if(state!=null)CURRENT.set(state);try{return work.get();}finally{if(old==null)CURRENT.remove();else CURRENT.set(old);}};
    }
    public static Runnable capture(Runnable work){var state=CURRENT.get();return ()->{var old=CURRENT.get();if(state!=null)CURRENT.set(state);try{work.run();}finally{if(old==null)CURRENT.remove();else CURRENT.set(old);}};}
    public static void outcome(String code){var s=CURRENT.get();if(s!=null)s.outcome().set(code);}
    public static String outcome(){var s=CURRENT.get();return s==null?"UNCLASSIFIED":s.outcome().get();}
    public static Object json(String text){if(text!=null&&text.length()>200_000)return Map.of("preview",text.substring(0,16_000),"sha256",hash(text),"truncated",true);try{return JSON.readTree(text==null?"":text);}catch(Exception ignored){return Objects.toString(text,"");}}
    public static String id(){return UUID.randomUUID().toString();}
    public static String hash(String text){return AgentContextEnvelope.sha(text==null?"":text);}
    public static void record(String kind,Object details){
        var state=CURRENT.get();if(state==null)return;
        try{
            JsonNode sanitized=sanitize(JSON.valueToTree(details),0,new int[]{60_000});
            var data=JSON.createObjectNode();data.put("diagnosticVersion","pipeline-v1");data.put("requestId",state.request());
            data.put("journeyId",state.journey());data.put("sequence",state.sequence().incrementAndGet());data.set("details",sanitized);
            state.sink().accept(kind,data);
            LOG.info("event={} request={} journey={} seq={} state={} reason={}",kind,state.request(),state.journey(),data.path("sequence"),
                sanitized.path("state").asText(sanitized.path("role").asText("")),sanitized.path("code").asText(sanitized.path("reason").asText("")).replaceAll("[\\r\\n]"," "));
        }catch(RuntimeException failure){LOG.warn("Diagnostic evidence unavailable event={} request={} type={}",kind,state.request(),failure.getClass().getSimpleName());}
    }
    public static void input(String id,String role,org.springframework.ai.chat.prompt.Prompt prompt,Object manifest){
        record("MODEL_INPUT",Map.of("callId",id,"role",role,"manifest",manifest,
            "messages",prompt.getInstructions().stream().map(m->Map.of("role",m.getMessageType().name(),"text",Objects.toString(m.getText(),""))).toList()));
    }
    public static void output(String id,String role,org.springframework.ai.chat.model.ChatResponse response,long elapsed){
        var metadata=response==null?null:response.getMetadata();var result=response==null?null:response.getResult();
        record("MODEL_OUTPUT",Map.of("callId",id,"role",role,"elapsedMs",elapsed,
            "model",metadata==null?"":Objects.toString(metadata.getModel(),""),"providerRequestId",metadata==null?"":Objects.toString(metadata.getId(),""),
            "usage",metadata==null||metadata.getUsage()==null?Map.of():metadata.getUsage(),
            "finishReason",result==null||result.getMetadata()==null?"":Objects.toString(result.getMetadata().getFinishReason(),""),
            "output",result==null||result.getOutput()==null?"":Objects.toString(result.getOutput().getText(),"")));
    }
    public static Map<String,Object> failure(Throwable invalid){
        Throwable root=invalid;for(int i=0;i<12&&root.getCause()!=null&&root.getCause()!=root;i++)root=root.getCause();
        String message=Objects.toString(root.getMessage(),root.getClass().getSimpleName()).replaceAll("[\\r\\n]"," ");
        if(message.length()>1200)message=message.substring(0,1200);
        return Map.of("code",invalid instanceof PlanFieldException p?p.code:"INVALID_PLAN_FIELD",
            "path",invalid instanceof PlanFieldException p?p.path:"",
            "reason",message,"type",root.getClass().getSimpleName());
    }
    public static final class PlanFieldException extends IllegalArgumentException{
        public final String path,code;
        public PlanFieldException(String path,String code,String message){super(message);this.path=path;this.code=code;}
        public PlanFieldException(String path,Throwable cause){super(path+": "+cause.getMessage(),cause);this.path=cause instanceof PlanFieldException nested?path+"."+nested.path:path;this.code=cause instanceof PlanFieldException nested?nested.code:"INVALID_PLAN_FIELD";}
    }
    private static JsonNode sanitize(JsonNode value,int depth,int[] remaining){
        if(value==null)return NullNode.instance;if(depth>16||remaining[0]<=0)return TextNode.valueOf("[snapshot limit]");
        if(value.isTextual()){
            String text=value.asText();int limit=Math.min(16_000,remaining[0]);remaining[0]-=Math.min(text.length(),limit);
            if(text.startsWith("data:")||text.length()>2000&&text.matches("[A-Za-z0-9+/=\\r\\n]+"))return TextNode.valueOf("[binary omitted]");
            text=text.replaceAll("(?i)(Bearer\\s+)[A-Za-z0-9._~+/-]+","$1[redacted]")
                .replaceAll("(?i)(sk-[A-Za-z0-9_-]{12,})","[redacted]");
            return TextNode.valueOf(text.length()>limit?text.substring(0,limit)+" [truncated;sha256="+hash(text)+"]":text);
        }
        if(value.isObject()){
            var out=JSON.createObjectNode();var fields=value.fields();int count=0;
            while(fields.hasNext()&&count++<100&&remaining[0]>0){var field=fields.next();String key=field.getKey();
                out.set(key,key.matches("(?i).*(api[-_]?key|authorization|cookie|password|secret|base64|imageData|audioData).*")?TextNode.valueOf("[redacted]"):sanitize(field.getValue(),depth+1,remaining));}
            return out;
        }
        if(value.isArray()){var out=JSON.createArrayNode();int count=0;for(var item:value){if(count++>=200||remaining[0]<=0){out.add("[snapshot limit]");break;}out.add(sanitize(item,depth+1,remaining));}return out;}
        return value;
    }
    public static final class AutoCloseableScope implements AutoCloseable{private final State previous;private AutoCloseableScope(State previous){this.previous=previous;}public void close(){if(previous==null)CURRENT.remove();else CURRENT.set(previous);}}
}
