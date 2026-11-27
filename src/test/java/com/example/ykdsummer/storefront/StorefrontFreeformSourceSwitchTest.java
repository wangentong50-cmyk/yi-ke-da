package com.example.ykdsummer.storefront;

import com.example.ykdsummer.ai.orchestration.*;
import com.example.ykdsummer.ai.service.*;
import com.example.ykdsummer.fashion.application.*;
import com.example.ykdsummer.fashion.domain.*;
import com.example.ykdsummer.localchat.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class StorefrontFreeformSourceSwitchTest {
    static GarmentTaskContract oldTask(){return new GarmentTaskContract("old",2,"user","journey","earlier",
        List.of(new FashionSelectedOutfitStore.Garment("EXTERNAL_CANDIDATE",0,"brown-shirt","棕色衬衫","TOP","SHIRT","BROWN","public","old-image",1)),
        new LlmToolRoutePlanner.Constraints("PANTS",Set.of(),Set.of(),List.of(),List.of(new FashionGarmentRequirement("BOTTOM","PANTS","裤子",List.of())),List.of(new FashionPreservedGarment("TOP","QUOTED","quoted:0",""))));}
    @ParameterizedTest @ValueSource(strings={"用自己照片中的上衣搭深色牛仔裤","用自己照片中的裤子搭浅色上衣","现在单独找红色上衣","用刚才另一件蓝色上衣重新找裤子"})
    void oldQuotedTaskNeverPreventsTheCurrentMessageReachingTheGuide(String prompt)throws Exception {
        var json=new ObjectMapper();var turns=mock(StorefrontTurnStore.class);var ingress=mock(LocalChatIngressService.class);
        var processor=new StorefrontMessageProcessor(ingress,mock(LocalImageAssetStore.class),turns,json);
        var guide=mock(StorefrontVisualGuideService.class);processor.setVisualGuide(guide);
        var tasks=mock(StorefrontGarmentTaskStore.class);ReflectionTestUtils.setField(processor,"garmentTasks",tasks);
        when(tasks.active("user","journey")).thenReturn(Optional.of(oldTask()));
        var payload=new StorefrontMessageProcessor.MessagePayload(prompt,"",List.of());
        var op=new StorefrontTurnStore.Operation("journey","request","MESSAGE",json.writeValueAsString(payload),"user");
        when(guide.handle(op,prompt,null)).thenAnswer(a->{assertThat(GarmentTaskContext.available()).isEqualTo(oldTask());return Optional.of(new StorefrontVisualGuideService.Result(new LocalChatController.MessageView("TEXT","new source classified",List.of())));});
        processor.execute(op,"worker");
        verify(guide).handle(op,prompt,null);verifyNoInteractions(ingress);
        verify(turns).completeOperation(eq(op),eq("worker"),eq(200),any(),any(),any());
    }
    @ParameterizedTest @ValueSource(strings={"CONTINUE","PHOTO_TOP","PHOTO_BOTTOM","INDEPENDENT","NEW_CATALOG","FULL_OUTFIT","UNSPECIFIED"})
    void oldQuoteIsDelegatedOnlyAfterThisTurnActuallyContinuesIt(String mode)throws Exception {
        var d=new ObjectMapper().createObjectNode().put("action","COMPANION_SEARCH").put("searchScope","COMPANION").put("anchorIntent","EXPLICIT").put("anchorCandidateId","brown-shirt");
        switch(mode){
            case "PHOTO_TOP","PHOTO_BOTTOM" -> d.put("action","PHOTO_CONTINUE").put("anchorSource","PHOTO");
            case "INDEPENDENT" -> d.put("anchorIntent","INDEPENDENT");
            case "NEW_CATALOG" -> d.put("anchorCandidateId","different-top");
            case "FULL_OUTFIT" -> d.put("searchScope","FULL_OUTFIT");
            case "UNSPECIFIED" -> d.put("anchorIntent","UNSPECIFIED");
        }
        try(var owner=RecommendationPreferenceContext.open("user","journey","request");var task=GarmentTaskContext.open()){
            GarmentTaskContext.offer(oldTask());assertThat(StorefrontVisualGuideService.continuesQuotedTask(d)).isEqualTo(mode.equals("CONTINUE"));
        }
    }
}
