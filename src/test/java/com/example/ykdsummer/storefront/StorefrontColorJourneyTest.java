package com.example.ykdsummer.storefront;

import com.example.ykdsummer.ai.model.AiArtifact.SelectionAction;
import com.example.ykdsummer.fashion.application.*;
import com.example.ykdsummer.fashion.domain.*;
import com.example.ykdsummer.bot.service.ILinkReply;
import com.example.ykdsummer.localchat.LocalChatController.AttachmentView;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class StorefrontColorJourneyTest {
    final ObjectMapper json=new ObjectMapper();
    static FashionExternalCandidate item(String id,String color){return new FashionExternalCandidate(id,id,"TOP","SHIRT","",color,List.of(),List.of(),List.of(),List.of(),"REGULAR","SOLID",0,"look",1,1,.8,"asset-"+id,1,"image/png","","hash-"+id);}
    static FashionExternalCandidate near(){return item("cyan","CYAN").withColorMatch(new FashionColorMatch("APPROXIMATE","BLUE","CYAN","PALETTE_REFERENCE",20d,"青色，与目标蓝色有差别",FashionColorTaxonomy.VERSION));}
    @Test void historyKeepsTargetAndMatchAcrossRebindingAndSerialization()throws Exception {
        var turns=mock(StorefrontTurnStore.class);var catalog=mock(FashionDatasetCandidateService.class);var selections=new FashionExternalSelectionStore();
        var first=new AttachmentView(near().displayLabel(),"image/png","",1,SelectionAction.catalogCandidate("old","cyan",1),FashionCandidateSnapshot.of(near(),"query-blue"));
        var last=new AttachmentView("新款","image/png","",1,SelectionAction.catalogCandidate("new","blue",1),FashionCandidateSnapshot.of(item("blue","BLUE"),"query-blue"));
        when(turns.timeline("journey")).thenReturn(List.of(json.readTree(json.writeValueAsString(Map.of("role","assistant","attachments",List.of(first)))),json.valueToTree(Map.of("role","assistant","attachments",List.of(last)))));
        when(catalog.findByCandidateCode("cyan")).thenReturn(Optional.of(item("cyan","CYAN")));
        when(catalog.image(any())).thenReturn(Optional.of(new byte[]{1}));
        var service=new StorefrontBrowseService(turns,catalog,mock(FashionExternalCompanionRecommendationService.class),selections,mock(FashionSearchContextStore.class));
        var result=service.browse("journey","user","PREVIOUS_BATCH");
        assertThat(((ILinkReply.ImageBatch)result.reply()).imageDescriptions()).singleElement().asString().contains("近似色","蓝色","青色");
        assertThat(selections.currentRecommendation("user").orElseThrow().options().getFirst().colorMatch()).isEqualTo(near().colorMatch());
        assertThat(service.reactivate("journey","user","old")).isTrue();
        assertThat(selections.currentRecommendation("user").orElseThrow().options().getFirst().colorMatch()).isEqualTo(near().colorMatch());
    }
    @Test void staleCatalogIdentityCannotAcquireAnOldColorQualification() {
        var snapshot=FashionCandidateSnapshot.of(near(),"blue-query");
        assertThat(StorefrontCandidatePresentation.restore(item("cyan","RED"),snapshot)).isNull();
        assertThat(StorefrontCandidatePresentation.restore(item("different","CYAN"),snapshot)).isNull();
        assertThat(StorefrontCandidatePresentation.restore(item("cyan","CYAN"),snapshot).colorMatch()).isEqualTo(near().colorMatch());
    }
    @Test void oldAttachmentWithoutMatchRemainsUnspecified()throws Exception {
        var old=json.readValue("{\"name\":\"old\",\"mediaType\":\"image/png\",\"dataUrl\":\"\",\"selectionRank\":1}",AttachmentView.class);
        assertThat(old.candidateSnapshot()).isNull();
        assertThat(StorefrontCandidatePresentation.restore(item("cyan","CYAN"),null).approximateColor()).isFalse();
    }
}
