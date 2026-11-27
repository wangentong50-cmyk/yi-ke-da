package com.example.ykdsummer.storefront;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class StorefrontMultiQuoteContractTest {
    final ObjectMapper json=new ObjectMapper();
    final StorefrontImageQuoteService service=new StorefrontImageQuoteService(null,json,null,null,null);
    StorefrontImageQuoteService.Selector selector(int n){return new StorefrontImageQuoteService.Selector("source-"+n,"assistant",n,0);}
    StorefrontImageQuoteService.Reference reference(int n){return new StorefrontImageQuoteService.Reference(selector(n),"CATALOG_ITEM","商品"+n,"/api/storefront/assets/image-"+n+"/1","a".repeat(64),"image-"+n,n+1,"catalog-"+n,"{}");}
    @Test void acceptsFourOrderedSelectorsAndRetainsLegacySingleParser()throws Exception{
        var selectors=List.of(selector(0),selector(1),selector(2),selector(3));
        assertThat(service.parseMany(json.writeValueAsString(selectors))).containsExactlyElementsOf(selectors);
        assertThat(service.parse(json.writeValueAsString(selectors.getFirst()))).isEqualTo(selectors.getFirst());
    }
    @Test void rejectsEmptyOversizedDuplicateAndNonArraySelection()throws Exception{
        for(String value:List.of("[]","{}","null",json.writeValueAsString(List.of(selector(0),selector(0))),json.writeValueAsString(List.of(selector(0),selector(1),selector(2),selector(3),selector(4)))))
            assertThatThrownBy(()->service.parseMany(value)).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void durablePayloadAndTimelineKeepAllReferencesAndTheirVersionsAcrossSerialization()throws Exception{
        var refs=List.of(reference(0),reference(1),reference(2),reference(3));
        var payload=new StorefrontMessageProcessor.MessagePayload("组合第一张上衣和第四张裤子",null,List.of(),"","","",StorefrontPhotoPurpose.AUTO,null,refs);
        var loaded=json.readValue(json.writeValueAsString(payload),StorefrontMessageProcessor.MessagePayload.class);
        assertThat(loaded.references()).containsExactlyElementsOf(refs);assertThat(loaded.quote()).isNull();
        var views=refs.stream().map(r->new StorefrontImageQuoteService.View(r.selector(),r.kind(),r.name(),r.url())).toList();
        var timeline=new StorefrontAgentController.TimelineMessage("user",payload.prompt(),List.of(),List.of(),"",null,views);
        assertThat(json.readValue(json.writeValueAsString(timeline),StorefrontAgentController.TimelineMessage.class).quotes()).containsExactlyElementsOf(views);
        assertThat(json.readTree(json.writeValueAsString(payload)).has("references")).isFalse();
    }
    @Test void legacyQueuedPayloadRemainsSingleQuoteWithoutManufacturingOtherSources()throws Exception{
        var payload=new StorefrontMessageProcessor.MessagePayload("找类似的",null,List.of(),"","","",StorefrontPhotoPurpose.AUTO,reference(0));
        var node=json.valueToTree(payload);((com.fasterxml.jackson.databind.node.ObjectNode)node).remove("quotes");
        assertThat(json.treeToValue(node,StorefrontMessageProcessor.MessagePayload.class).references()).containsExactly(reference(0));
        assertThatThrownBy(()->new StorefrontMessageProcessor.MessagePayload("x",null,List.of(),"","","",StorefrontPhotoPurpose.AUTO,reference(0),List.of(reference(1)))).isInstanceOf(IllegalArgumentException.class);
    }
}
