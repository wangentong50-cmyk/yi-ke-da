package com.example.ykdsummer.storefront;

import com.example.ykdsummer.ai.model.AiArtifact;
import com.example.ykdsummer.ai.model.ToolExecutionEvidence;
import com.example.ykdsummer.ai.orchestration.*;
import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import com.example.ykdsummer.ai.service.TemporaryGarmentReferenceStore;
import com.example.ykdsummer.ai.tool.ToolArtifactCollector;
import com.example.ykdsummer.fashion.application.*;
import com.example.ykdsummer.fashion.domain.FashionExternalCandidate;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** Builds an explicitly requested existing pair from journey-verified selections, never candidate ranks. */
@Service
@ConditionalOnProperty(prefix="app.storefront",name="enabled",havingValue="true")
public class StorefrontRetainedOutfitService {
    public record Item(String candidateId,String imageAssetId,int imageAssetVersion) { }
    private final StorefrontGarmentHistoryService history;
    private final FashionDatasetCandidateService candidates;
    private final LocalImageAssetStore images;
    private final FashionSelectedOutfitStore outfits;
    private final FashionSelectedOutfitService boards;
    private final ToolArtifactCollector artifacts;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    @Autowired(required=false) private FashionExternalSelectionStore external;
    @Autowired(required=false) private TemporaryGarmentReferenceStore temporary;
    public StorefrontRetainedOutfitService(StorefrontGarmentHistoryService history,FashionDatasetCandidateService candidates,
            LocalImageAssetStore images,FashionSelectedOutfitStore outfits,FashionSelectedOutfitService boards,
            ToolArtifactCollector artifacts,JdbcTemplate jdbc,ObjectMapper json){
        this.history=history;this.candidates=candidates;this.images=images;this.outfits=outfits;this.boards=boards;
        this.artifacts=artifacts;this.jdbc=jdbc;this.json=json;
    }
    public List<FashionExternalCandidate> snapshot(String journey,String user){return history.selected(journey,user).stream()
        .filter(g->!FashionCrossSourceCompanionService.externalGarment(g).role().isBlank()).toList();}
    public String context(){
        if(!RetainedGarmentContext.available())return "";
        var s=RetainedGarmentContext.current();
        PipelineDiagnostics.record("RETAINED_GARMENTS_HANDOFF",Map.of("count",s.garments().size(),"candidateIds",s.garments().stream().map(FashionExternalCandidate::candidateCode).toList()));
        return "\n[内部已选衣物：与当前候选页、当前人物照片指针独立]\n"+encode(items(s.garments().stream().limit(30).toList()))
                +"\n以上均是同一顾客本次体验已选且版本有效的目录单品。旧上衣仍可保留，新选裤子不替代上衣的身份。"
                +"用户明确要求把其中两件搭起来，使用compose_retained_outfit，按candidateId、imageAssetId、imageAssetVersion传2到3件，不重新检索、不使用当前第N套；本地拼图generateImage=false。"
                +"只新找另一部位时，保留点名衣物的确切ID，使用recommend_external_companion_garments，不能仅把原衣物名称写进intent后改成独立搜索。"
                +"有歧义时问具体哪件，不重复问已明确的上衣或裤子。需查看更多已选衣物或重新核对可调用list_retained_garments。该信息不授权试穿、付费生图或修改偏好。[/内部已选衣物]\n";
    }
    public String describe(){var s=scope();return encode(Map.of("items",items(s.garments()),"rule","已选两件可直接按这两个精确ID和版本compose_retained_outfit；不按最新候选序号猜原上衣。"));}
    public String compose(List<Item> requested){
        var s=scope();var wanted=requested==null?List.<Item>of():new ArrayList<>(requested);
        if(wanted.size()<2||wanted.size()>3)throw new IllegalArgumentException("请指定上衣和下装的确切单品，最多再加一件外套");
        var fresh=new HashMap<String,FashionExternalCandidate>();snapshot(s.journey(),s.user()).forEach(g->fresh.put(g.candidateCode(),g));
        var selected=new ArrayList<FashionSelectedOutfitStore.Garment>();var roles=new HashSet<String>();
        for(var item:wanted){
            var frozen=s.garments().stream().filter(g->item!=null&&g.candidateCode().equals(item.candidateId())).findFirst()
                    .orElseThrow(()->new IllegalArgumentException("这件衣服不是本次体验已核实的选款，请从已选单品中明确选择"));
            var current=fresh.get(frozen.candidateCode());
            var actual=candidates.findByCandidateCode(frozen.candidateCode()).orElse(null);
            if(current==null||actual==null||!same(frozen,current)||!same(frozen,actual)||!frozen.imageAssetId().equals(item.imageAssetId())
                    ||frozen.imageAssetVersion()!=item.imageAssetVersion())throw new IllegalArgumentException("单品图片版本已变化，请重新选择；不能用旧版本拼图");
            var garment=FashionCrossSourceCompanionService.externalGarment(actual);
            if(!roles.add(garment.role()))throw new IllegalArgumentException("同一部位只能选一件，上衣和裤子不能相互替代");
            var image=images.find(FashionReferenceImportService.PUBLIC_ASSET_OWNER,actual.imageAssetId(),actual.imageAssetVersion())
                    .orElseThrow(()->new IllegalArgumentException("选款原图暂不可用，未用其他衣服替代"));
            if(!actual.imageSha256().isBlank()&&!actual.imageSha256().equalsIgnoreCase(LocalImageAssetStore.sha256(images.readBytes(image))))
                throw new IllegalArgumentException("单品图片内容已变化，请重新选款");
            selected.add(garment);
        }
        if(!roles.contains("BOTTOM")||Collections.disjoint(roles,Set.of("TOP","OUTERWEAR")))throw new IllegalArgumentException("需要上衣或外套和下装这两个不同部位");
        String summary=String.join(" + ",selected.stream().map(FashionSelectedOutfitStore.Garment::displayName).toList());
        var option=new FashionSelectedOutfitStore.Option(1,selected,summary,"RETAINED_GARMENTS",List.of("request="+s.request()));
        if(s.assembled()!=null){
            if(!FashionSelectedOutfitStore.identityKey(option).equals(FashionSelectedOutfitStore.identityKey(s.assembled())))throw new IllegalArgumentException("本轮已固定另一组衣物，请明确发送新的搭配要求");
            return "已搭好："+summary+"。";
        }
        var board=boards.compose(s.user(),option);
        // Publish only after owned, versioned sources rendered successfully. Failed composition keeps prior state.
        if(temporary!=null)temporary.clearActiveSelection(s.user());if(external!=null)external.clear(s.user());
        outfits.open(s.user(),"retained:"+s.request(),"RETAINED_OUTFIT",List.of(option));outfits.select(s.user(),1);outfits.markBoardsComposed(s.user(),List.of(option));
        RetainedGarmentContext.bind(option);
        artifacts.add(AiArtifact.transientImage(board.bytes(),"已选单品搭配："+summary));
        artifacts.recordEvidence(ToolExecutionEvidence.stateChanged("compose_retained_outfit","COMPOSED",1));
        artifacts.recordEvidence(ToolExecutionEvidence.retrievalCompleted("compose_retained_outfit","EXTERNAL_CANDIDATE",selected.size()));
        artifacts.recordEvidence(ToolExecutionEvidence.sourceVerified("compose_retained_outfit","EXTERNAL_CANDIDATE",selected.size()));
        jdbc.update("UPDATE fashion_visual_guide_state SET state_json=JSON_SET(state_json,'$.query',CAST(? AS JSON),'$.version',?,'$.proposals',JSON_ARRAY(),'$.conflicts',JSON_ARRAY(),'$.asked',JSON_ARRAY(),'$.resultCodes',JSON_ARRAY(),'$.anchorCode',''),request_version=? WHERE journey_id=? AND scoped_user_id=?",
                encode(new StorefrontVisualGuideService.Query("","","","","","","",false,false,"")),s.request(),s.request(),s.journey(),s.user());
        PipelineDiagnostics.record("RETAINED_OUTFIT_COMPOSED",Map.of("garments",option.garments(),"identity",FashionSelectedOutfitStore.identityKey(option)));
        return "已搭好："+summary+"。";
    }
    private RetainedGarmentContext.Snapshot scope(){if(!RetainedGarmentContext.available())throw new IllegalArgumentException("当前没有同一账号和体验的有效已选衣物；引用图片请使用引用搭配工具");return RetainedGarmentContext.current();}
    private static boolean same(FashionExternalCandidate a,FashionExternalCandidate b){return a.candidateCode().equals(b.candidateCode())&&a.imageAssetId().equals(b.imageAssetId())&&a.imageAssetVersion()==b.imageAssetVersion()&&a.imageSha256().equalsIgnoreCase(b.imageSha256());}
    private static List<Map<String,Object>> items(List<FashionExternalCandidate> garments){return garments.stream().map(g->Map.<String,Object>of("candidateId",g.candidateCode(),"imageAssetId",g.imageAssetId(),"imageAssetVersion",g.imageAssetVersion(),"name",g.displayName(),"role",FashionCrossSourceCompanionService.externalGarment(g).role(),"color",g.colorPrimary())).toList();}
    private String encode(Object value){try{return json.writeValueAsString(value);}catch(Exception invalid){throw new IllegalStateException(invalid);}}
}
