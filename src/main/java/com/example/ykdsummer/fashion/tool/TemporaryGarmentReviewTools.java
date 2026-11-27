package com.example.ykdsummer.fashion.tool;

import com.example.ykdsummer.ai.orchestration.*;
import com.example.ykdsummer.ai.service.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.springframework.ai.tool.annotation.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.stereotype.Component;

/** Explicit same-garment review; it never starts extraction, try-on or preference writes. */
@Component
@ConditionalOnExpression("${app.persistence.enabled:false} && ${app.fashion.photo-recognition.enabled:true}")
public class TemporaryGarmentReviewTools {
    private final TemporaryGarmentReferenceStore references;private final LocalImageAssetStore images;
    private final PhotoRecognitionWorkflow workflow;private final PhotoColorReviewService reviews;private final ObjectMapper json;
    public TemporaryGarmentReviewTools(TemporaryGarmentReferenceStore references,LocalImageAssetStore images,PhotoRecognitionWorkflow workflow,PhotoColorReviewService reviews,ObjectMapper json){this.references=references;this.images=images;this.workflow=workflow;this.reviews=reviews;this.json=json;}
    @Tool(name="review_temporary_garment_photo",description="复查本轮计划中同一张原照片、同一件已选衣物的主色和区域证据；最多三轮，人工确认不可覆盖。返回复核事实及更新后的referenceId；若仍不确定只询问未确认属性。不能用它寻找另一件衣物、抠图或试穿。")
    public String review(@ToolParam(description="完整复制本轮已验证计划中的TEMPORARY_GARMENT引用")String referenceId){
        String user=AgentSessionContext.currentUserId();var plan=AgentSessionContext.currentRoutePlan();
        try{
            if(AgentExecutionModeContext.shadowReadOnly())return AgentRecovery.error("REVIEW_BLOCKED","referenceId","影子回放不提交视觉调用","STOP");
            if(plan==null||plan.references().stream().noneMatch(r->"TEMPORARY_GARMENT".equals(r.type())&&r.id().equals(referenceId)))return AgentRecovery.error("UNPLANNED_REFERENCE","referenceId","只能复查本轮已确认的衣物","REPAIR_ARGUMENTS");
            var ref=references.find(user,referenceId,images).orElseThrow(()->new IllegalArgumentException("衣物引用已过期"));
            var snapshot=workflow.automaticReviewSnapshot(user,ref.assetId(),ref.version());var before=snapshot.result();
            var garment=before.garments().stream().filter(g->g.anchorId().equals(ref.anchorId())).findFirst().orElseThrow();
            if(garment.evidence()!=null&&("USER_CONFIRMED".equals(garment.evidence().effectiveSource())||"USER_PARTIAL".equals(garment.evidence().effectiveSource())))
                return json.writeValueAsString(Map.of("status","USER_CONFIRMED_PRESERVED","referenceId",referenceId,"garment",garment,"instruction","保留用户已确认属性，不重复要求确认；按原目标搭配"));
            var image=images.find(user,ref.assetId(),ref.version()).orElseThrow();var bytes=images.readBytes(image);
            if(bytes==null||!LocalImageAssetStore.sha256(bytes).equals(ref.contentHash()))throw new IllegalArgumentException("原照片已变化，不能使用旧复核");
            var reviewed=reviews.review(user,image,ref.contentHash(),bytes,List.of(garment),true).getFirst();
            if(reviewed.equals(garment))return json.writeValueAsString(Map.of("status","UNCHANGED","referenceId",referenceId,"garment",garment));
            var garments=before.garments().stream().map(g->g.anchorId().equals(ref.anchorId())?reviewed:g).toList();
            boolean pending=garments.stream().anyMatch(g->g.evidence()!=null&&g.evidence().pending());
            var result=new TemporaryGarmentImageAnalyzer.Result(pending?TemporaryGarmentImageAnalyzer.Status.NEEDS_CONFIRMATION:TemporaryGarmentImageAnalyzer.Status.GARMENTS_FOUND,before.schemaVersion(),before.userScope(),before.turnBinding(),before.assetId(),before.version(),before.contentHash(),before.summary(),garments);
            var published=workflow.publishAutomaticReview(user,snapshot,result);
            if(pending)return json.writeValueAsString(Map.of("status","NEEDS_CONFIRMATION","recognitionId",published.id(),"revision",published.revision(),"garment",reviewed,"instruction","已保留原衣物，自动复核未能确定；只询问confirmationFields中的属性，不得再用旧引用检索"));
            var updated=references.active(user,images).stream().filter(r->r.assetId().equals(ref.assetId())&&r.version()==ref.version()&&r.anchorId().equals(ref.anchorId())&&r.contentHash().equals(ref.contentHash())).findFirst().orElseThrow();
            ConfirmedPhotoMatchContext.refreshReference(user,ref,updated);
            AgentReplanControl.refreshReference(ref,updated);
            if(references.rememberGuideChoice(user,List.of(updated.id())))references.selectPendingById(user,updated.id(),images,references.currentSessionId(user).orElse(""));
            PipelineDiagnostics.record("VISUAL_REFERENCE_REFRESHED",Map.of("oldReference",referenceId,"referenceId",updated.id(),"asset",ref.assetId(),"version",ref.version(),"anchorId",ref.anchorId()));
            return json.writeValueAsString(Map.of("status","REVIEWED","referenceId",updated.id(),"garment",reviewed,"instruction","按同一件衣物的新referenceId继续原目标检索，不能更改已确认筛选条件"));
        }catch(Exception failure){return AgentRecovery.error("VISUAL_REVIEW_UNAVAILABLE","referenceId",Objects.toString(failure.getMessage(),"复核暂不可用，保留当前衣物"),"STOP");}
    }
}
