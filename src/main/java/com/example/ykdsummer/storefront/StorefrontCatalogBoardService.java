package com.example.ykdsummer.storefront;

import com.example.ykdsummer.ai.model.AiArtifact;
import com.example.ykdsummer.ai.orchestration.AgentSessionContext;
import com.example.ykdsummer.ai.tool.ToolArtifactCollector;
import com.example.ykdsummer.bot.service.ILinkReply;
import com.example.ykdsummer.fashion.application.FashionExternalSelectionStore;
import com.example.ykdsummer.fashion.application.FashionSelectedOutfitStore;
import com.example.ykdsummer.fashion.tool.FashionExternalCompanionTools;
import com.example.ykdsummer.localchat.LocalChatWorkflowActionService;
import java.util.Set;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/** A confirmed button composes the locked pair, without asking a model to pick a rank again. */
@Service
@ConditionalOnProperty(prefix="app.storefront",name="enabled",havingValue="true")
public class StorefrontCatalogBoardService {
    private final FashionExternalSelectionStore selections;
    private final FashionSelectedOutfitStore outfits;
    private final ToolArtifactCollector artifacts;
    private final ObjectProvider<FashionExternalCompanionTools> composers;

    public StorefrontCatalogBoardService(FashionExternalSelectionStore selections,FashionSelectedOutfitStore outfits,
            ToolArtifactCollector artifacts,ObjectProvider<FashionExternalCompanionTools> composers) {
        this.selections=selections;this.outfits=outfits;this.artifacts=artifacts;this.composers=composers;
    }
    public boolean supports(String user) {
        if(user==null||!user.startsWith("storefront:")||composers.getIfAvailable()==null)return false;
        var recommendation=selections.currentRecommendation(user).orElse(null);
        return recommendation!=null&&recommendation.selectedRank()!=null&&!recommendation.anchorCandidateCode().isBlank()
            &&selections.currentAnchor(user).filter(a->a.candidateCode().equals(recommendation.anchorCandidateCode())).isPresent();
    }
    public LocalChatWorkflowActionService.Result compose(String user) {
        if(!supports(user))return new LocalChatWorkflowActionService.Result(false,"当前搭配已变化，请重新选款。",null,409);
        var locked=selections.currentRecommendation(user).orElseThrow();
        var companion=locked.options().stream().filter(o->o.rank()==locked.selectedRank()).findFirst().orElse(null);
        if(companion==null)return new LocalChatWorkflowActionService.Result(false,"当前候选已失效，请重新选款。",null,409);
        artifacts.begin(user);
        try(var scope=AgentSessionContext.open(new AgentSessionContext.Snapshot(user,"storefront-workflow","MAKE_BOARD","MAKE_BOARD",null))) {
            String text=composers.getIfAvailable().composeExternalOutfitBoard(null);
            var snapshot=artifacts.finishSnapshot();
            var images=snapshot.artifacts().stream().filter(a->a.type()==AiArtifact.Type.IMAGE&&a.selectionRank()==0&&a.bytes()!=null&&a.bytes().length>0).toList();
            var selected=outfits.selected(user).orElse(null);
            var current=selections.currentRecommendation(user).orElse(null);
            boolean same=current!=null&&current.recommendationId().equals(locked.recommendationId())
                &&java.util.Objects.equals(current.selectedRank(),locked.selectedRank())
                &&selections.currentAnchor(user).filter(a->a.candidateCode().equals(locked.anchorCandidateCode())).isPresent();
            boolean exact=selected!=null&&selected.rank()==locked.selectedRank()&&selected.garments().size()==2
                &&selected.garments().stream().allMatch(g->"EXTERNAL_CANDIDATE".equals(g.scope()))
                &&selected.garments().stream().map(FashionSelectedOutfitStore.Garment::candidateCode).collect(java.util.stream.Collectors.toSet())
                    .equals(Set.of(locked.anchorCandidateCode(),companion.candidateCode()));
            if(!same||!exact||images.size()!=1||!outfits.boardReadyForCurrentSelection(user))
                return new LocalChatWorkflowActionService.Result(false,text,new ILinkReply.Text(text),409);
            var board=images.getFirst();
            String caption="这套搭配是："+selected.summary()+"。这是两件真实单品的拼接图，下一步可以试穿整套。";
            return new LocalChatWorkflowActionService.Result(true,"搭配图已完成",new ILinkReply.Image(board.bytes(),caption,caption),200);
        }finally{artifacts.discard();}
    }
}
