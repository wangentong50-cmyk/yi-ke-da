package com.example.ykdsummer.storefront;

import com.example.ykdsummer.fashion.application.FashionCoreService;
import com.example.ykdsummer.fashion.domain.FashionUserPreference;
import com.example.ykdsummer.storefront.StorefrontIdentityRepository.Session;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.ResponseBody;

/** Member preference management; ownership is derived exclusively from the verified session. */
@Controller
@ConditionalOnProperty(prefix = "app.storefront", name = "enabled", havingValue = "true")
@ConditionalOnProperty(prefix = "app.persistence", name = "enabled", havingValue = "true")
public class StorefrontPreferenceController {
    private final StorefrontIdentityService identities;
    private final FashionCoreService fashion;
    private com.example.ykdsummer.fashion.application.VisualMemoryPolicyStore policies;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void setPolicies(com.example.ykdsummer.fashion.application.VisualMemoryPolicyStore value){policies=value;}

    public StorefrontPreferenceController(StorefrontIdentityService identities, FashionCoreService fashion) {
        this.identities = identities;
        this.fashion = fashion;
    }

    @GetMapping("/api/storefront/preferences")
    @ResponseBody
    public ResponseEntity<?> preferences(HttpServletRequest request) {
        Session member = member(request);
        if (member == null) return memberRequired();
        var profile = fashion.profile(member.scopedUserId());
        return ResponseEntity.ok(new ProfileView(profile.styleSummary(), profile.budgetMin(),
                profile.budgetMax(), profile.commonOccasions(),
                fashion.preferences(member.scopedUserId()).stream().map(p->policyView(member.scopedUserId(),p)).toList()));
    }
    private PreferenceView policyView(String user,FashionUserPreference p) {
        var result=view(p);if(policies==null)return result;
        var policy=policies.policy(user,com.example.ykdsummer.fashion.application.VisualRecommendationContext.key(p));
        String prefix=!com.example.ykdsummer.fashion.domain.FashionVisualFeatures.DIMENSIONS.contains(p.dimensionCode())?"历史属性（不参与四维推荐） · ":
            "SUPERSEDED".equals(policy.status())?"旧偏好已被新声明替代 · ":
            ("SOFT".equals(policy.status())||com.example.ykdsummer.fashion.application.FashionRecommendationPreferences.isSoftNegative(p))?"一般不喜欢（仅降权） · ":"NEGATIVE".equals(p.polarity())?"默认排除 · ":"偏好 · ";
        return new PreferenceView(result.dimensionCode(),result.valueCode(),result.polarity(),result.source(),prefix+result.label()+
            (policy.exceptions().isEmpty()?"":"；场景例外："+String.join("、",policy.exceptions())),result.preferenceId(),result.scopeType(),result.scopeCode(),result.scopeLabel());
    }
    @GetMapping("/api/storefront/preference-changes") @ResponseBody
    public ResponseEntity<?> changes(HttpServletRequest request){var s=member(request);return s==null?memberRequired():ResponseEntity.ok(policies.events(s.scopedUserId()));}
    @org.springframework.web.bind.annotation.PostMapping("/api/storefront/preference-changes/revert") @ResponseBody
    public ResponseEntity<?> revert(@RequestHeader(name=StorefrontController.CSRF_HEADER,required=false)String csrf,@RequestBody java.util.Map<String,String> body,HttpServletRequest request){
        var s=member(request);if(s==null||!identities.validCsrf(StorefrontController.cookie(request,StorefrontController.SESSION_COOKIE),csrf))return memberRequired();
        try{String requestId=java.util.UUID.fromString(body.getOrDefault("requestId","")).toString();policies.revert(s.scopedUserId(),Long.parseLong(body.get("id")),s.journeyId(),requestId);return ResponseEntity.ok(new MessageView("REVERTED","已撤回这次偏好变更"));}
        catch(IllegalArgumentException invalid){return ResponseEntity.status(409).body(new ErrorView("MEMORY_CHANGE_NOT_AVAILABLE",invalid.getMessage()));}
    }

    @DeleteMapping("/api/storefront/preferences")
    @ResponseBody
    public ResponseEntity<?> delete(@RequestHeader(name = StorefrontController.CSRF_HEADER, required = false) String csrf,
                                    @RequestBody(required = false) DeletePreferenceRequest body,
                                    HttpServletRequest request) {
        String raw = StorefrontController.cookie(request, StorefrontController.SESSION_COOKIE);
        if (!identities.validCsrf(raw, csrf)) return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(new ErrorView("CSRF_REJECTED", "会话校验失败，请刷新页面"));
        Session member = member(request);
        if (member == null) return memberRequired();
        if (body == null) return ResponseEntity.badRequest().body(new ErrorView("INVALID_REQUEST", "请选择要删除的偏好"));
        try {
            boolean removed = body.preferenceId()>0 ? fashion.deletePreferenceById(member.scopedUserId(),body.preferenceId())
                    : body.scopeType()!=null ? fashion.deletePreference(member.scopedUserId(),body.scopeType(),
                        body.scopeCode()==null?"":body.scopeCode(),body.dimensionCode(),body.valueCode(),body.polarity())
                    : fashion.deletePreference(member.scopedUserId(), body.dimensionCode(), body.valueCode(), body.polarity());
            if (!removed) return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(new ErrorView("PREFERENCE_NOT_FOUND", "这条偏好已不存在"));
            return ResponseEntity.ok(new MessageView("PREFERENCE_DELETED", "已删除这条偏好"));
        } catch (IllegalArgumentException invalid) {
            return ResponseEntity.badRequest().body(new ErrorView("INVALID_REQUEST", "偏好信息无效"));
        }
    }

    private Session member(HttpServletRequest request) {
        Session session = identities.current(
                StorefrontController.cookie(request, StorefrontController.SESSION_COOKIE),
                StorefrontController.cookie(request, StorefrontController.DEVICE_COOKIE)).orElse(null);
        return session != null && "MEMBER".equals(session.principalType()) ? session : null;
    }

    private static ResponseEntity<ErrorView> memberRequired() {
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(new ErrorView("MEMBER_REQUIRED", "请先登录会员账号"));
    }

    private static PreferenceView view(FashionUserPreference value) {
        return new PreferenceView(value.dimensionCode(), value.valueCode(), value.polarity(), value.source(),
                ("COLOR".equals(value.dimensionCode())&&"NEGATIVE".equals(value.polarity())?"主色":"")
                  +StorefrontCandidateFeedbackService.label(value.dimensionCode(),value.valueCode()),value.preferenceId(),
                value.scopeType(),value.scopeCode(),"CATEGORY".equals(value.scopeType())
                  ? StorefrontCandidateFeedbackService.label("CATEGORY",value.scopeCode())
                  : "UNSCOPED_LEGACY".equals(value.scopeType())?"旧偏好，范围待确认（暂不应用）":"所有类别");
    }

    public record DeletePreferenceRequest(String dimensionCode, String valueCode, String polarity,long preferenceId,String scopeType,String scopeCode) {
        public DeletePreferenceRequest(String dimensionCode,String valueCode,String polarity){this(dimensionCode,valueCode,polarity,0,null,null);}
    }
    public record PreferenceView(String dimensionCode, String valueCode, String polarity, String source, String label,
            long preferenceId,String scopeType,String scopeCode,String scopeLabel) { }
    public record ProfileView(String styleSummary, java.math.BigDecimal budgetMin,
                              java.math.BigDecimal budgetMax, List<String> commonOccasions,
                              List<PreferenceView> preferences) { }
    public record MessageView(String code, String message) { }
    public record ErrorView(String code, String message) { }
}
