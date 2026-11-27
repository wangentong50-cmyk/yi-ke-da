package com.example.ykdsummer.storefront;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import com.example.ykdsummer.ai.service.*;
import com.example.ykdsummer.fashion.application.*;
import com.example.ykdsummer.localchat.LocalChatController;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

class StorefrontOutfitHistoryServiceTest {
    @Test void restoreUsesExactSavedGarmentsAndImageWithoutCallingRecommendationOrGeneration() throws Exception {
        var jdbc=mock(JdbcTemplate.class);var json=new ObjectMapper().findAndRegisterModules();
        var selections=new FashionSelectedOutfitStore();var refs=mock(TemporaryGarmentReferenceStore.class);
        var images=mock(LocalImageAssetStore.class);var coordinator=mock(TemporaryGarmentSelectedOutfitCoordinator.class);
        var option=new FashionSelectedOutfitStore.Option(1,List.of(
            new FashionSelectedOutfitStore.Garment("EXTERNAL_CANDIDATE",0,"shirt","白上衣","UPPER","TOP","WHITE","owner","shirt-image",2),
            new FashionSelectedOutfitStore.Garment("EXTERNAL_CANDIDATE",0,"pants","黑裤子","LOWER","BOTTOM","BLACK","owner","pants-image",3)),
            "白上衣与黑裤子","CATALOG",List.of());
        var board=new LocalChatController.AttachmentView("搭配图","image/png","/api/storefront/timeline-assets/board/1",0,null);
        when(jdbc.query(anyString(),any(RowMapper.class),eq("journey"),eq("user"),eq("source")))
            .thenReturn(List.of(List.of(json.writeValueAsString(option),json.writeValueAsString(board))));
        var asset=mock(LocalImageAssetStore.StoredImage.class);
        when(images.find(anyString(),anyString(),anyInt())).thenReturn(Optional.of(asset));when(images.readBytes(asset)).thenReturn(new byte[]{1,2,3});
        var service=new StorefrontOutfitHistoryService(jdbc,json,selections,refs,images,coordinator);
        var external=new FashionExternalSelectionStore();
        external.openRecommendation("user","newer-unrelated","",List.of(new FashionExternalSelectionStore.RecommendationOption(1,"unrelated")));
        external.selectOption("user",1);service.setExternalSelections(external);
        var result=service.restore("journey","user","source");
        assertThat(external.currentRecommendation("user")).isEmpty();
        assertThat(result.attachments()).hasSize(1);assertThat(result.attachments().getFirst().selectionRank()).isZero();
        assertThat(selections.selected("user").orElseThrow().garments()).extracting(FashionSelectedOutfitStore.Garment::assetVersion).containsExactly(2,3);
        assertThat(selections.boardReadyForCurrentSelection("user")).isTrue();verifyNoInteractions(coordinator);
    }
    @Test void anotherJourneyCannotRestoreTheVersion() {
        var jdbc=mock(JdbcTemplate.class);when(jdbc.query(anyString(),any(RowMapper.class),anyString(),anyString(),anyString())).thenReturn(List.of());
        var images=mock(LocalImageAssetStore.class);var selections=new FashionSelectedOutfitStore();
        var service=new StorefrontOutfitHistoryService(jdbc,new ObjectMapper(),selections,mock(TemporaryGarmentReferenceStore.class),images,mock(TemporaryGarmentSelectedOutfitCoordinator.class));
        assertThatThrownBy(()->service.restore("other","user","source")).isInstanceOf(IllegalArgumentException.class);
        assertThat(selections.selected("user")).isEmpty();verifyNoInteractions(images);
    }
}
