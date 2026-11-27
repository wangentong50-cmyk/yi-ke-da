package com.example.ykdsummer.storefront;

import com.example.ykdsummer.ai.model.AiArtifact;
import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import com.example.ykdsummer.fashion.application.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.*;
import org.springframework.test.util.ReflectionTestUtils;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class StorefrontQuotedCandidateProvenanceTest {
    @Test void anUnselectedOutfitCandidateResolvesOnlyItsExactOwnedFrozenOption()throws Exception{
        var json=new ObjectMapper();var jdbc=mock(JdbcTemplate.class);var images=mock(LocalImageAssetStore.class);var pages=mock(FashionExternalOutfitPageStore.class);
        var service=new StorefrontImageQuoteService(jdbc,json,images,null,null);ReflectionTestUtils.setField(service,"outfitPages",pages);
        var top=new FashionSelectedOutfitStore.Garment("EXTERNAL_CANDIDATE",0,"top","上衣","TOP","SHIRT","BLUE","public","top",1);
        var pants=new FashionSelectedOutfitStore.Garment("EXTERNAL_CANDIDATE",0,"pants","裤子","BOTTOM","PANTS","GRAY","public","pants",1);
        var wanted=new FashionSelectedOutfitStore.Option(2,List.of(top,pants),"wanted","catalog",List.of());
        var other=new FashionSelectedOutfitStore.Option(1,List.of(pants,top),"other","catalog",List.of());
        var action=AiArtifact.SelectionAction.externalOutfit("page",FashionExternalOutfitPageStore.optionKey(wanted),2);
        var node=json.createObjectNode();var attachment=node.putArray("attachments").addObject();attachment.put("mediaType","image/png").put("dataUrl","/api/storefront/timeline-assets/board/1");attachment.set("selectionAction",json.valueToTree(action));
        when(jdbc.queryForObject(anyString(),eq(Integer.class),eq("journey"),eq("owner"))).thenReturn(1);
        doReturn(List.of(node)).when(jdbc).query(anyString(),any(RowMapper.class),eq("journey"),eq("source"),eq("assistant"));
        when(images.find("storefront-timeline:journey","board",1)).thenReturn(Optional.of(mock(LocalImageAssetStore.StoredImage.class)));
        when(pages.find("owner","page")).thenReturn(List.of(other,wanted));
        var ref=new StorefrontImageQuoteService.Reference(new StorefrontImageQuoteService.Selector("source","assistant",0,0),"RESULT_IMAGE","搭配候选","/private","hash","model-image",1,"","");
        assertThat(service.outfit("journey","owner",ref)).containsExactly(top,pants);
        when(pages.find("owner","page")).thenReturn(List.of(other));
        assertThatThrownBy(()->service.outfit("journey","owner",ref)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("原衣物已失效");
    }
}
