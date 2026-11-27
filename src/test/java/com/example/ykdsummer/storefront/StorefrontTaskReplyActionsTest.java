package com.example.ykdsummer.storefront;

import com.example.ykdsummer.ai.model.AiArtifact;
import com.example.ykdsummer.ai.orchestration.GarmentTaskContext;
import com.example.ykdsummer.fashion.application.RecommendationPreferenceContext;
import com.example.ykdsummer.fashion.application.GarmentTaskContract;
import com.example.ykdsummer.localchat.LocalChatController;
import com.example.ykdsummer.localchat.LocalChatCandidateActionService.QuickAction;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class StorefrontTaskReplyActionsTest {
    @ParameterizedTest @ValueSource(strings={"OUTFIT","SINGLE","TEXT","UNBOUND"})
    void onlyDeliveredOutfitsFromTheCurrentTaskReceiveItsContinuationAction(String mode){
        var service=mock(StorefrontQuotedOutfitService.class);var task=mock(GarmentTaskContract.class);
        when(task.user()).thenReturn("user");when(task.journey()).thenReturn("journey");
        var more=new QuickAction("GARMENT_MORE|request|1","换一批");when(service.taskActions(false)).thenReturn(List.of(more));
        var action=mode.equals("SINGLE")?AiArtifact.SelectionAction.temporaryExternalCandidate("session","candidate",1):AiArtifact.SelectionAction.externalOutfit("recommendation","option",1);
        var images=mode.equals("TEXT")?List.<LocalChatController.AttachmentView>of():List.of(new LocalChatController.AttachmentView("outfit","image/png","/owned-image",1,action));
        var original=new LocalChatController.MessageView("IMAGE","搭配结果",images,List.of(new QuickAction("EXISTING","保留原操作")));
        try(var owner=RecommendationPreferenceContext.open("user","journey","request");var scope=GarmentTaskContext.open()){
            if(!mode.equals("UNBOUND"))GarmentTaskContext.bind(task);
            var reply=StorefrontMessageProcessor.withGarmentTaskActions(original,images,service);
            assertThat(reply.attachments()).isEqualTo(images);assertThat(reply.text()).isEqualTo(original.text());
            if(mode.equals("OUTFIT")){assertThat(reply.actions()).containsExactly(more);verify(service).taskActions(false);}
            else {assertThat(reply.actions()).isEqualTo(original.actions());verifyNoInteractions(service);}
        }
    }
}
