package com.example.ykdsummer.storefront;

import com.example.ykdsummer.ai.service.*;
import com.example.ykdsummer.localchat.LocalChatController;
import jakarta.servlet.http.HttpServletRequest;
import java.util.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/storefront/photo-recognition")
@ConditionalOnExpression("${app.storefront.enabled:false} && ${app.persistence.enabled:false} && ${app.fashion.photo-recognition.enabled:true}")
public class StorefrontPhotoRecognitionController {
    private final StorefrontIdentityService identities;private final PhotoRecognitionWorkflow workflow;private final LocalImageAssetStore images;private final StorefrontTurnStore turns;
    private StorefrontMessageProcessor messages;
    @org.springframework.beans.factory.annotation.Autowired public void setMessages(StorefrontMessageProcessor value){messages=value;}
    public StorefrontPhotoRecognitionController(StorefrontIdentityService identities,PhotoRecognitionWorkflow workflow,LocalImageAssetStore images,StorefrontTurnStore turns){this.identities=identities;this.workflow=workflow;this.images=images;this.turns=turns;}
    @GetMapping("/current") public ResponseEntity<?> current(HttpServletRequest request){var s=session(request);return s==null?forbidden():ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(workflow.current(s.journeyId(),s.scopedUserId()));}
    @GetMapping("/colors") public ResponseEntity<?> colors(HttpServletRequest request){return session(request)==null?forbidden():ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(com.example.ykdsummer.fashion.domain.FashionColorTaxonomy.shades());}
    @GetMapping("/{id}/image") public ResponseEntity<?> image(@PathVariable String id,HttpServletRequest request){var s=session(request);if(s==null)return forbidden();var image=workflow.image(s.journeyId(),s.scopedUserId(),id);return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.parseMediaType(image.mediaType())).body(images.readBytes(image));}
    @PostMapping({"/confirm","/region"}) public ResponseEntity<?> confirm(@RequestHeader(name=StorefrontController.CSRF_HEADER,required=false)String csrf,@RequestBody PhotoRecognitionWorkflow.Decision decision,HttpServletRequest request){var s=session(request);if(s==null||!csrf(request,csrf))return forbidden();return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(workflow.decide(s.journeyId(),s.scopedUserId(),decision));}
    @PostMapping("/continue") public ResponseEntity<?> continueFlow(@RequestHeader(name=StorefrontController.CSRF_HEADER,required=false)String csrf,@RequestHeader(name="X-Storefront-Request-ID",required=false)String requestId,@RequestBody Map<String,String> body,HttpServletRequest request){
        var s=session(request);if(s==null||!csrf(request,csrf))return forbidden();var v=workflow.get(s.journeyId(),s.scopedUserId(),body.get("id"));
        if(!String.valueOf(v.revision()).equals(body.get("revision"))||!Set.of("READY","TEXT_ONLY").contains(v.status())||workflow.pending(s.journeyId(),s.scopedUserId()))throw new IllegalArgumentException("请先确认当前照片的全部关键属性，再继续推荐");
        String prompt="TEXT_ONLY".equals(v.status())?"用户明确不使用这张照片作为参考，请按文字需求继续或询问缺少的文字条件："+v.resumePrompt():v.resumePrompt().isBlank()?"用户已确认照片衣物属性。请询问想找类似款还是保留哪件衣服找搭配。":"照片衣物属性已确认。继续处理用户原需求："+v.resumePrompt();
        var payload=new StorefrontMessageProcessor.MessagePayload(prompt,"",List.of(),"PHOTO_RECOGNITION_CONTINUE",v.id()+":"+v.revision(),"");
        var op=turns.enqueue(s.journeyId(),requestId,"MESSAGE",StorefrontTurnStore.fingerprint(payload.toString()),payload,new StorefrontAgentController.TimelineMessage("user","按确认后的照片属性继续",List.of(),List.of(),""));
        if(op==null||"INVALID".equals(op.state()))return ResponseEntity.badRequest().body(new StorefrontAgentController.ErrorView("INVALID_REQUEST_ID","请求编号无效"));
        if("CONFLICT".equals(op.state()))return ResponseEntity.status(409).body(new StorefrontAgentController.ErrorView("REQUEST_CONFLICT","请求编号已用于不同操作"));
        return ResponseEntity.status("FULL".equals(op.state())?429:202).body(StorefrontAgentController.OperationView.from(op));
    }
    @PostMapping("/retry") public ResponseEntity<?> retry(@RequestHeader(name=StorefrontController.CSRF_HEADER,required=false)String csrf,@RequestHeader(name="X-Storefront-Request-ID",required=false)String requestId,@RequestBody Map<String,String> body,HttpServletRequest request){
        var s=session(request);if(s==null||!csrf(request,csrf))return forbidden();var v=workflow.get(s.journeyId(),s.scopedUserId(),body.get("id"));
        if(!String.valueOf(v.revision()).equals(body.get("revision")))throw new IllegalArgumentException("识别已更新，请使用最新按钮");
        if("NEEDS_DIRECTION".equals(v.status())){
            String prompt=PhotoMatchingIntent.directionPrompt(v.resumePrompt(),body.getOrDefault("sourceCategory",""));
            var payload=new StorefrontMessageProcessor.MessagePayload(prompt,"",List.of(),"PHOTO_DIRECTION_CHOICE",v.id()+":"+v.revision(),"");
            var op=turns.enqueue(s.journeyId(),requestId,"MESSAGE",StorefrontTurnStore.fingerprint(payload.toString()),payload,new StorefrontAgentController.TimelineMessage("user",PhotoMatchingIntent.customerText(prompt),List.of(),List.of(),""));
            if(op==null||"INVALID".equals(op.state()))return ResponseEntity.badRequest().body(new StorefrontAgentController.ErrorView("INVALID_REQUEST_ID","请求编号无效"));
            if("CONFLICT".equals(op.state()))return ResponseEntity.status(409).body(new StorefrontAgentController.ErrorView("REQUEST_CONFLICT","请求编号已用于不同操作"));
            return ResponseEntity.status("FULL".equals(op.state())?429:202).body(StorefrontAgentController.OperationView.from(op));
        }
        var original=workflow.image(s.journeyId(),s.scopedUserId(),v.id());
        String prompt=v.resumePrompt();var photos=new ArrayList<com.example.ykdsummer.ai.model.AiImage>();

        if(photos.isEmpty())photos.add(new com.example.ykdsummer.ai.model.AiImage(original.mediaType(),images.readBytes(original)));
        var op=messages.enqueue(s.journeyId(),s.scopedUserId(),requestId,prompt,StorefrontScenario.MY_CLOTHES,photos,"PHOTO_RECOGNITION_RETRY",v.id()+":"+v.revision(),"");
        if(op==null||"INVALID".equals(op.state()))return ResponseEntity.badRequest().body(new StorefrontAgentController.ErrorView("INVALID_REQUEST_ID","请求编号无效"));
        if("CONFLICT".equals(op.state()))return ResponseEntity.status(409).body(new StorefrontAgentController.ErrorView("REQUEST_CONFLICT","请求编号已用于不同操作"));
        return ResponseEntity.status("FULL".equals(op.state())?429:202).body(StorefrontAgentController.OperationView.from(op));
    }
    private boolean csrf(HttpServletRequest r,String token){return identities.validCsrf(StorefrontController.cookie(r,StorefrontController.SESSION_COOKIE),token);}
    private StorefrontIdentityRepository.Session session(HttpServletRequest r){return identities.current(StorefrontController.cookie(r,StorefrontController.SESSION_COOKIE),StorefrontController.cookie(r,StorefrontController.DEVICE_COOKIE)).filter(s->s.journey().active(java.time.Instant.now())).orElse(null);}
    private static ResponseEntity<?> forbidden(){return ResponseEntity.status(403).body(new StorefrontAgentController.ErrorView("SESSION_REQUIRED","会话校验失败，请刷新页面"));}
    @ExceptionHandler(IllegalArgumentException.class) public ResponseEntity<?> invalid(IllegalArgumentException e){return ResponseEntity.status(409).body(new StorefrontAgentController.ErrorView("PHOTO_CONFIRMATION_REQUIRED",e.getMessage()));}
}
