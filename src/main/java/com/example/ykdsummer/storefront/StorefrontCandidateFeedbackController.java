package com.example.ykdsummer.storefront;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

@Controller
@ConditionalOnProperty(prefix="app.storefront",name="enabled",havingValue="true")
public class StorefrontCandidateFeedbackController {
    private StorefrontVisualGuideService visualGuide;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void setVisualGuide(StorefrontVisualGuideService value){visualGuide=value;}
    @GetMapping("/api/storefront/current-conditions") @ResponseBody
    public ResponseEntity<?> conditions(HttpServletRequest request){
        var s=session(request);return s==null?forbidden():ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(visualGuide==null?java.util.Map.of("active",false):visualGuide.conditionView(s.journeyId(),s.scopedUserId()));
    }
    private StorefrontOutfitHistoryService outfitHistory;
    private StorefrontGuestFeedbackClaimService guestClaims;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void setGuestClaims(StorefrontGuestFeedbackClaimService service){guestClaims=service;}
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void setOutfitHistory(StorefrontOutfitHistoryService value){outfitHistory=value;}
    private final StorefrontIdentityService identities;
    private final StorefrontTurnStore turns;
    private final StorefrontCandidateFeedbackService feedback;
    public StorefrontCandidateFeedbackController(StorefrontIdentityService identities,StorefrontTurnStore turns,
            StorefrontCandidateFeedbackService feedback){this.identities=identities;this.turns=turns;this.feedback=feedback;}
    @GetMapping("/api/storefront/candidate-details") @ResponseBody
    public ResponseEntity<?> details(HttpServletRequest request){
        var session=session(request);
        if(session==null)return forbidden();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(feedback.details(session.journeyId(),session.scopedUserId()));
    }
    @GetMapping("/api/storefront/guest-feedback/offer") @ResponseBody
    public ResponseEntity<?> offers(HttpServletRequest request){var s=session(request);return s==null?forbidden():ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(guestClaims.offers(s));}
    @PostMapping("/api/storefront/guest-feedback/claim") @ResponseBody
    public ResponseEntity<?> claim(@RequestHeader(name=StorefrontController.CSRF_HEADER,required=false)String csrf,
            @RequestBody java.util.Map<String,String> body,HttpServletRequest request){
        var s=session(request);if(s==null||!identities.validCsrf(StorefrontController.cookie(request,StorefrontController.SESSION_COOKIE),csrf))return forbidden();
        try{return ResponseEntity.ok(java.util.Map.of("claimed",guestClaims.claim(s,body.get("ticket"))));}
        catch(IllegalArgumentException invalid){return ResponseEntity.status(409).body(new StorefrontAgentController.ErrorView("CLAIM_NOT_AVAILABLE",invalid.getMessage()));}
    }
    @GetMapping("/api/storefront/recommendation-context") @ResponseBody
    public ResponseEntity<?> context(HttpServletRequest request){
        var session=session(request);if(session==null)return forbidden();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(feedback.summary(session.journeyId(),session.scopedUserId()));
    }
    @GetMapping("/api/storefront/outfit-history") @ResponseBody
    public ResponseEntity<?> history(HttpServletRequest request){
        var session=session(request);if(session==null)return forbidden();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(outfitHistory==null?java.util.List.of():outfitHistory.list(session.journeyId(),session.scopedUserId()));
    }
    @PostMapping("/api/storefront/candidate-feedback") @ResponseBody
    public ResponseEntity<?> submit(@RequestHeader(name=StorefrontController.CSRF_HEADER,required=false)String csrf,
            @RequestHeader(name="X-Storefront-Request-ID",required=false)String requestId,
            @RequestBody(required=false)StorefrontCandidateFeedbackService.Request body,HttpServletRequest request){
        var session=session(request);
        if(session==null||!identities.validCsrf(StorefrontController.cookie(request,StorefrontController.SESSION_COOKIE),csrf))return forbidden();
        if(body==null)return ResponseEntity.badRequest().body(new StorefrontAgentController.ErrorView("INVALID_FEEDBACK","请选择反馈原因"));
        String text="SAVE".equals(body.mode())?"把这条偏好保存到我的账号"
            :"WITHDRAW".equals(body.mode())?"撤回这条偏好反馈"
            :"UNDO".equals(body.mode())?"撤销刚才的反馈":"这件不太合适，按我的反馈换一件";
        var op=turns.enqueue(session.journeyId(),requestId,"FEEDBACK",StorefrontTurnStore.fingerprint(body.toString()),body,
            new StorefrontAgentController.TimelineMessage("user",text,java.util.List.of(),java.util.List.of(),""));
        if(op==null||"INVALID".equals(op.state()))return ResponseEntity.badRequest().body(new StorefrontAgentController.ErrorView("INVALID_REQUEST_ID","请求编号无效"));
        if("CONFLICT".equals(op.state()))return ResponseEntity.status(409).body(new StorefrontAgentController.ErrorView("REQUEST_CONFLICT","请求编号已用于其他操作"));
        return ResponseEntity.status("FULL".equals(op.state())?429:202).body(StorefrontAgentController.OperationView.from(op));
    }
    private StorefrontIdentityRepository.Session session(HttpServletRequest request){
        return identities.current(StorefrontController.cookie(request,StorefrontController.SESSION_COOKIE),
            StorefrontController.cookie(request,StorefrontController.DEVICE_COOKIE)).filter(s->s.journey().active(java.time.Instant.now())).orElse(null);
    }
    private static ResponseEntity<?> forbidden(){return ResponseEntity.status(403).body(new StorefrontAgentController.ErrorView("SESSION_REQUIRED","会话校验失败，请刷新页面"));}
}
