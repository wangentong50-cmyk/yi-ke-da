package com.example.ykdsummer.storefront;

import com.example.ykdsummer.fashion.application.FashionDecisionEvidenceStore;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/** Read only evidence for the requesting session's current journey. */
@RestController
@ConditionalOnProperty(name={"app.storefront.enabled","app.persistence.enabled"},havingValue="true")
public class StorefrontDecisionController {
    private final StorefrontIdentityService identities;
    private final FashionDecisionEvidenceStore decisions;
    public StorefrontDecisionController(StorefrontIdentityService identities,FashionDecisionEvidenceStore decisions){
        this.identities=identities;this.decisions=decisions;
    }
    public record Presentation(String state,int cardCount,String clientVersion){}
    @PostMapping("/api/storefront/decisions/{requestId}/presentation")
    public ResponseEntity<?> presentation(@PathVariable String requestId,@RequestBody Presentation body,HttpServletRequest request){
        var session=identities.current(StorefrontController.cookie(request,StorefrontController.SESSION_COOKIE),StorefrontController.cookie(request,StorefrontController.DEVICE_COOKIE)).orElse(null);
        if(session==null)return ResponseEntity.status(401).build();
        try{boolean saved=decisions.presentation(session.journeyId(),session.scopedUserId(),requestId,body.state(),body.cardCount(),body.clientVersion());return ResponseEntity.ok(java.util.Map.of("accepted",saved));}
        catch(IllegalArgumentException invalid){return ResponseEntity.badRequest().build();}
    }
    @GetMapping("/api/storefront/decisions/{requestId}")
    public ResponseEntity<?> read(@PathVariable String requestId,HttpServletRequest request){
        var session=identities.current(StorefrontController.cookie(request,StorefrontController.SESSION_COOKIE),
            StorefrontController.cookie(request,StorefrontController.DEVICE_COOKIE)).orElse(null);
        if(session==null)return ResponseEntity.status(401).build();
        try{return ResponseEntity.ok(decisions.forRequest(session.journeyId(),session.scopedUserId(),requestId));}
        catch(IllegalArgumentException invalid){return ResponseEntity.badRequest().build();}
    }
}
