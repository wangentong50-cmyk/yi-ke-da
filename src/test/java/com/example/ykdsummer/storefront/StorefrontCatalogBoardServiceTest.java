package com.example.ykdsummer.storefront;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import com.example.ykdsummer.ai.model.AiArtifact;
import com.example.ykdsummer.ai.tool.ToolArtifactCollector;
import com.example.ykdsummer.bot.service.ILinkReply;
import com.example.ykdsummer.fashion.application.FashionExternalSelectionStore;
import com.example.ykdsummer.fashion.application.FashionSelectedOutfitStore;
import com.example.ykdsummer.fashion.persistence.FashionSentArtifactBindingRepository.FashionSentArtifactBinding;
import com.example.ykdsummer.fashion.tool.FashionExternalCompanionTools;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

class StorefrontCatalogBoardServiceTest {
    @Test void returnsLockedPairWithAuthoritativeNamesAndRejectsAnotherPairOrLostLock() {
        var selections=new FashionExternalSelectionStore();var outfits=new FashionSelectedOutfitStore();
        var collector=new ToolArtifactCollector();var composer=mock(FashionExternalCompanionTools.class);
        @SuppressWarnings("unchecked") ObjectProvider<FashionExternalCompanionTools> provider=mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(composer);
        String user="storefront:guest";
        selections.selectAnchor(user,new FashionSentArtifactBinding("EXTERNAL_CANDIDATE","top","look",1,1,"hash","top-asset",1,1,Instant.now(),Instant.now().plusSeconds(600)));
        selections.openRecommendation(user,"rec","top",List.of(new FashionExternalSelectionStore.RecommendationOption(1,"wrong-bottom"),new FashionExternalSelectionStore.RecommendationOption(2,"bottom")));
        selections.selectOption(user,2);
        var correct=new FashionSelectedOutfitStore.Option(2,List.of(garment("top","格纹衬衫","TOP"),garment("bottom","灰色西裤","BOTTOM")),"格纹衬衫 + 灰色西裤","EXTERNAL_CANDIDATE_PAIR",List.of());
        when(composer.composeExternalOutfitBoard(null)).thenAnswer(call->{
            outfits.open(user,"rec","EXTERNAL_CANDIDATE_PAIR",List.of(correct));outfits.markBoardsComposed(user,List.of(correct));
            collector.add(AiArtifact.transientImage(new byte[]{1,2,3},"任意模型描述"));return "任意模型描述";
        });
        var service=new StorefrontCatalogBoardService(selections,outfits,collector,provider);
        var result=service.compose(user);
        assertThat(result.accepted()).isTrue();
        assertThat(((ILinkReply.Image)result.reply()).followUpText()).contains("格纹衬衫 + 灰色西裤").doesNotContain("任意模型描述");
        assertThat(collector.userId()).isEqualTo("unknown");
        when(composer.composeExternalOutfitBoard(null)).thenAnswer(call->{
            var wrong=new FashionSelectedOutfitStore.Option(1,List.of(garment("other-top","别的上衣","TOP"),garment("bottom","灰色西裤","BOTTOM")),"错误搭配","EXTERNAL_CANDIDATE_PAIR",List.of());
            outfits.open(user,"rec","EXTERNAL_CANDIDATE_PAIR",List.of(wrong));outfits.markBoardsComposed(user,List.of(wrong));
            collector.add(AiArtifact.transientImage(new byte[]{4},"别的图片"));return "错误搭配";
        });
        assertThat(service.compose(user).accepted()).isFalse();
        assertThat(collector.userId()).isEqualTo("unknown");
        selections.clear(user);
        assertThat(service.compose(user).statusCode()).isEqualTo(409);
        assertThat(service.supports("another-channel:user")).isFalse();
        verify(composer,times(2)).composeExternalOutfitBoard(null);
    }
    private static FashionSelectedOutfitStore.Garment garment(String id,String name,String role) {
        return new FashionSelectedOutfitStore.Garment("EXTERNAL_CANDIDATE",0,id,name,role,role,"GRAY","","asset-"+id,1);
    }
}
