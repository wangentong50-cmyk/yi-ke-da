package com.example.ykdsummer.storefront;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@Controller
@ConditionalOnProperty(prefix="app.storefront",name="enabled",havingValue="true")
public class StorefrontSpeechController {
    private final StorefrontIdentityService identities;
    private final StorefrontSpeechService speech;
    public StorefrontSpeechController(StorefrontIdentityService identities,StorefrontSpeechService speech){this.identities=identities;this.speech=speech;}
    private StorefrontIdentityRepository.Session session(HttpServletRequest request,String csrf){
        String raw=StorefrontController.cookie(request,StorefrontController.SESSION_COOKIE);
        if(!identities.validCsrf(raw,csrf))return null;
        var value=identities.current(raw,StorefrontController.cookie(request,StorefrontController.DEVICE_COOKIE)).orElse(null);
        return value!=null&&value.journey().active(java.time.Instant.now())?value:null;
    }
    @GetMapping("/api/storefront/speech/status") @ResponseBody
    public ResponseEntity<?> status(@RequestHeader(name=StorefrontController.CSRF_HEADER,required=false)String csrf,HttpServletRequest request){
        if(session(request,csrf)==null)return error(403,"JOURNEY_NOT_ACTIVE","当前穿搭任务已失效，请重新开始");
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(speech.status());
    }
    @PostMapping(path="/api/storefront/speech/transcribe",consumes="multipart/form-data") @ResponseBody
    public ResponseEntity<?> transcribe(@RequestHeader(name=StorefrontController.CSRF_HEADER,required=false)String csrf,
                                       @RequestParam(name="audio",required=false)MultipartFile audio,HttpServletRequest request){
        var owner=session(request,csrf);
        if(owner==null)return error(403,"JOURNEY_NOT_ACTIVE","当前穿搭任务已失效，请重新开始");
        if(audio==null||audio.isEmpty())return error(400,"AUDIO_EMPTY","没有录到声音，请重试");
        if(audio.getSize()>StorefrontSpeechService.MAX_AUDIO_BYTES)return error(413,"AUDIO_SIZE","这段录音太长，请分两次说");
        try{
            var result=speech.transcribe(audio.getBytes());
            var current=session(request,csrf);
            if(current==null||!owner.journeyId().equals(current.journeyId()))return error(410,"JOURNEY_NOT_ACTIVE","本次录音所属任务已结束");
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(result);
        }catch(StorefrontSpeechService.Failure failure){
            String code=failure.code();
            return switch(code){
                case "AUDIO_SIZE","AUDIO_DURATION"->error(400,code,"录音需在两分钟以内，请分两次说");
                case "AUDIO_EMPTY","INVALID_AUDIO"->error(400,code,"录音没有读完整，请重新录一次");
                case "BUSY"->error(429,code,"上一段语音正在识别，稍后点麦克风重试");
                default->error(503,code,"本地语音暂未识别完成，录音已保留，可点麦克风重试");
            };
        }catch(IOException unreadable){return error(400,"INVALID_AUDIO","录音没有读完整，请重新录一次");}
    }
    private static ResponseEntity<?> error(int status,String code,String message){return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(new StorefrontAgentController.ErrorView(code,message));}
}
