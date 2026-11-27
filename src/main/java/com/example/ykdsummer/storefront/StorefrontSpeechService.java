package com.example.ykdsummer.storefront;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.locks.ReentrantLock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

/** One JVM-owned local ASR worker. Audio is transient memory, never a chat upload or cloud request. */
@Service
@ConditionalOnProperty(prefix="app.storefront",name="enabled",havingValue="true")
public class StorefrontSpeechService {
    public static final int MAX_AUDIO_BYTES=4*1024*1024;
    private final StorefrontSpeechProperties properties;
    private final ObjectMapper json;
    private final ReentrantLock lock=new ReentrantLock();
    private final ExecutorService io=Executors.newVirtualThreadPerTaskExecutor();
    private volatile Worker worker;
    public StorefrontSpeechService(StorefrontSpeechProperties properties,ObjectMapper json){this.properties=properties;this.json=json;}
    public boolean configured(){
        return properties.isEnabled()&&Files.isRegularFile(Path.of(properties.getPython()))
                &&Files.isRegularFile(Path.of(properties.getWorker()))
                &&Files.isRegularFile(Path.of(properties.getModelDirectory(),"model.int8.onnx"))
                &&Files.isRegularFile(Path.of(properties.getModelDirectory(),"tokens.txt"))
                &&Files.isRegularFile(Path.of(properties.getModelDirectory()).resolveSibling("silero_vad.onnx"));
    }
    public Status status(){var value=worker;return new Status(configured(),value!=null&&value.ready&&value.process.isAlive(),true,120);}
    @EventListener(ApplicationReadyEvent.class)
    public void warmUp(){if(configured())io.submit(()->{try{exchange(null);}catch(RuntimeException unavailable){org.slf4j.LoggerFactory.getLogger(getClass()).warn("Local speech warmup unavailable, type={}",unavailable.getClass().getSimpleName());}});}
    public Transcript transcribe(byte[] audio){
        if(audio==null||audio.length==0)throw new Failure("AUDIO_EMPTY");
        if(audio.length>MAX_AUDIO_BYTES)throw new Failure("AUDIO_SIZE");
        JsonNode result=exchange(audio);
        String code=result.path("error").asText();
        if(!code.isEmpty())throw new Failure(code.startsWith("AUDIO_")||code.equals("INVALID_AUDIO")?code:"RECOGNITION_FAILED");
        String text=result.path("text").asText("").strip();
        if(text.length()>4000)throw new Failure("RECOGNITION_FAILED");
        double seconds=result.path("audioSeconds").asDouble();
        // Browser stop/data delivery can lag the visible 120s timer slightly; preserve that final syllable.
        if(seconds<=0||seconds>122)throw new Failure("AUDIO_DURATION");
        org.slf4j.LoggerFactory.getLogger(getClass()).info("Local speech completed, audioSeconds={}, elapsedMs={}, textCharacters={}, detectedRegions={}, decodedRegions={}, punctuation={}",seconds,result.path("elapsedMs").asLong(),text.length(),result.path("diagnostics").path("detectedRegions").asInt(-1),result.path("diagnostics").path("decodedRegions").asInt(-1),result.path("diagnostics").path("punctuation").asText("LEGACY"));
        return new Transcript(text,"sensevoice-int8",true,seconds,result.path("elapsedMs").asLong());
    }
    private JsonNode exchange(byte[] audio){
        if(!configured())throw new Failure("UNAVAILABLE");
        if(!lock.tryLock())throw new Failure("BUSY");
        Future<JsonNode> pending=null;
        try{
            pending=io.submit(()->{
                Worker active=ensureWorker();
                if(audio==null)return json.valueToTree(Map.of("ready",true));
                String id=UUID.randomUUID().toString();
                active.input.write(json.writeValueAsString(Map.of("id",id,"audio",Base64.getEncoder().encodeToString(audio))));
                active.input.newLine();active.input.flush();
                String line=active.output.readLine();
                if(line==null)throw new IOException("Worker ended");
                JsonNode result=json.readTree(line);
                if(!id.equals(result.path("id").asText()))throw new IOException("Worker response mismatch");
                return result;
            });
            return pending.get(45,TimeUnit.SECONDS);
        }catch(TimeoutException timeout){stopWorker();throw new Failure("TIMEOUT");}
        catch(InterruptedException interrupted){Thread.currentThread().interrupt();stopWorker();throw new Failure("UNAVAILABLE");}
        catch(ExecutionException failed){stopWorker();throw new Failure("RECOGNITION_FAILED");}
        finally{if(pending!=null&&!pending.isDone())pending.cancel(true);lock.unlock();}
    }
    private Worker ensureWorker()throws IOException{
        Worker active=worker;
        if(active!=null&&active.ready&&active.process.isAlive())return active;
        stopWorker();
        Process process=new ProcessBuilder(properties.getPython(),"-u",properties.getWorker(),"--model-directory",properties.getModelDirectory(),"--ffmpeg",properties.getFfmpeg())
                .redirectError(ProcessBuilder.Redirect.DISCARD).start();
        active=new Worker(process);worker=active;
        String line=active.output.readLine();
        if(line==null||!json.readTree(line).path("ready").asBoolean(false))throw new IOException("Worker startup failed");
        active.ready=true;return active;
    }
    private void stopWorker(){Worker active=worker;worker=null;if(active!=null)active.process.destroyForcibly();}
    @PreDestroy public void close(){stopWorker();io.shutdownNow();}
    private static final class Worker{
        final Process process;final BufferedWriter input;final BufferedReader output;volatile boolean ready;
        Worker(Process process){this.process=process;input=new BufferedWriter(new OutputStreamWriter(process.getOutputStream(),StandardCharsets.UTF_8));output=new BufferedReader(new InputStreamReader(process.getInputStream(),StandardCharsets.UTF_8));}
    }
    public record Status(boolean available,boolean ready,boolean offline,int maxDurationSeconds){}
    public record Transcript(String text,String engine,boolean offline,double audioSeconds,long elapsedMs){}
    public static class Failure extends RuntimeException{
        private final String code;
        public Failure(String code){super(code);this.code=code;}
        public String code(){return code;}
    }
}
