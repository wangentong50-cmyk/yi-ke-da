package com.example.ykdsummer.ai.service;

import com.example.ykdsummer.ai.orchestration.*;
import com.example.ykdsummer.fashion.application.*;
import com.example.ykdsummer.fashion.domain.*;
import com.example.ykdsummer.storefront.StorefrontQuotedOutfitService;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import java.math.BigDecimal;
import java.time.Instant;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class ConfirmedPhotoOriginContractTest {
    final ObjectMapper json=new ObjectMapper();
    TemporaryGarmentReferenceStore.Reference reference(String role){return new TemporaryGarmentReferenceStore.Reference("own","photo",2,"anchor","hash","本人衣物",role,"BLUE","SOLID",new BigDecimal(".98"),Instant.now());}
    ObjectNode proposal(String origin,String role,String target)throws Exception{
        var p=(ObjectNode)json.readTree("{\"decision\":\"ROUTE\",\"tools\":[\"search_temporary_garment_candidates\"],\"source\":\"TEMPORARY_IMAGE\",\"targetSlot\":\""+target+"\",\"generateImage\":false,\"references\":[{\"type\":\"TEMPORARY_GARMENT\",\"id\":\"own\",\"assetId\":\"photo\",\"version\":2}],\"constraints\":{\"category\":\""+target+"\",\"hard\":[],\"soft\":[],\"colors\":[],\"garments\":[],\"preserved\":[{\"role\":\""+role+"\",\"origin\":\""+origin+"\",\"id\":\"own\",\"evidence\":\"保留照片这件衣服\"}]}}");return p;
    }
    @ParameterizedTest @CsvSource({"TOP,BOTTOM,QUOTED","TOP,BOTTOM,TEMPORARY_IMAGE","BOTTOM,TOP,QUOTED","BOTTOM,TOP,TEMPORARY_IMAGE","OUTERWEAR,BOTTOM,QUOTED","TOP,BOTTOM,OWN_PHOTO"})
    void confirmedOriginalBindsTheOwnedSourceWithoutChangingOtherRequirements(String role,String target,String origin)throws Exception{
        var p=proposal(origin,role,target);var constraints=p.path("constraints").deepCopy();
        try(var owner=RecommendationPreferenceContext.open("u","j","r");var scope=ConfirmedPhotoMatchContext.open("u",reference(role),target)){
            var bound=ConfirmedPhotoMatchContext.bindOriginal(p);assertThat(bound.path("constraints").path("preserved").path(0).path("origin").asText()).isEqualTo("OWN_PHOTO");
            var copy=bound.deepCopy();((ObjectNode)copy.path("constraints").path("preserved").path(0)).put("origin",origin);
            assertThat(copy).isEqualTo(p);assertThat(p.path("constraints")).isEqualTo(constraints);
        }
    }
    @Test void theRealPlannerParserAcceptsThePreviouslyFailingPhotoPlan()throws Exception{
        var cb=mock(ToolCallback.class);when(cb.getToolDefinition()).thenReturn(ToolDefinition.builder().name("search_temporary_garment_candidates").description("photo search").inputSchema("{}").build());
        try(var owner=RecommendationPreferenceContext.open("u","j","r");var scope=ConfirmedPhotoMatchContext.open("u",reference("TOP"),"BOTTOM")){
            for(String origin:List.of("QUOTED","TEMPORARY_IMAGE")){
                var parsed=LlmToolRoutePlanner.parse(json.writeValueAsString(proposal(origin,"TOP","BOTTOM")),List.of(cb),json).orElseThrow();
                assertThat(parsed.constraints().preserved()).singleElement().satisfies(p->assertThat(p.origin()).isEqualTo("OWN_PHOTO"));
            }
        }
    }
    @ParameterizedTest @ValueSource(strings={"id","assetId","version"})
    void otherReferencesAreNeverRebound(String field)throws Exception{
        var p=proposal("QUOTED","TOP","BOTTOM");var ref=(ObjectNode)p.path("references").path(0);if(field.equals("version"))ref.put(field,99);else ref.put(field,"other");
        try(var owner=RecommendationPreferenceContext.open("u","j","r");var scope=ConfirmedPhotoMatchContext.open("u",reference("TOP"),"BOTTOM")){assertThat(ConfirmedPhotoMatchContext.bindOriginal(p)).isSameAs(p);}
    }
    @Test void anIncorrectPreservedObjectCannotBeSilentlyReplaced()throws Exception{
        var p=proposal("QUOTED","TOP","BOTTOM");((ObjectNode)p.path("constraints").path("preserved").path(0)).put("id","foreign");
        try(var owner=RecommendationPreferenceContext.open("u","j","r");var scope=ConfirmedPhotoMatchContext.open("u",reference("TOP"),"BOTTOM")){assertThatThrownBy(()->ConfirmedPhotoMatchContext.bindOriginal(p)).hasMessageContaining("句柄");}
    }
    @ParameterizedTest @ValueSource(strings={"QUOTED","CATALOG","WARDROBE","OWN_PHOTO"})
    void ordinaryAndQuotedFlowsRemainUnchangedWhenNoConfirmedPhotoExists(String origin)throws Exception{
        var p=proposal(origin,"TOP","BOTTOM");assertThat(ConfirmedPhotoMatchContext.bindOriginal(p)).isSameAs(p);
        assertThat(new FashionPreservedGarment("TOP",origin,"valid","证据").origin()).isEqualTo(origin);
    }
    @Test void schemaAndQuotedToolsShareTheSameOriginVocabulary(){
        var origins=Arrays.stream(StorefrontQuotedOutfitService.Origin.values()).map(Enum::name).toList();assertThat(FashionPreservedGarment.ORIGINS).containsExactlyInAnyOrderElementsOf(origins);
        var schema=json.valueToTree(JsonOutputContract.ROUTE.schema()).path("properties").path("constraints").path("properties").path("preserved").path("items").path("properties").path("origin").path("enum");
        var codes=new ArrayList<String>();schema.forEach(n->codes.add(n.asText()));assertThat(codes).containsExactlyInAnyOrderElementsOf(origins).doesNotContain("TEMPORARY_IMAGE");
    }
    @Test void selectedCatalogOriginsAreBoundOnlyWhenTheAssetAndOwnerMatch()throws Exception{
        var p=proposal("QUOTED","TOP","BOTTOM");p.put("source","EXTERNAL_CANDIDATE");p.putArray("tools").add("recommend_external_companion_garments");((ObjectNode)p.path("references").path(0)).put("type","EXTERNAL_CANDIDATE");
        var garment=mock(FashionExternalCandidate.class);when(garment.candidateCode()).thenReturn("own");when(garment.imageAssetId()).thenReturn("photo");when(garment.imageAssetVersion()).thenReturn(2);when(garment.categoryCode()).thenReturn("TOP");
        try(var owner=RecommendationPreferenceContext.open("u","j","r");var retained=RetainedGarmentContext.open("u","j","r",List.of(garment))){
            assertThat(RetainedGarmentContext.bindOriginal(p).path("constraints").path("preserved").path(0).path("origin").asText()).isEqualTo("CATALOG");
            ((ObjectNode)p.path("references").path(0)).put("version",3);assertThat(RetainedGarmentContext.bindOriginal(p)).isSameAs(p);
        }
        assertThat(RetainedGarmentContext.bindOriginal(p)).isSameAs(p);
    }
    @Test void paidPlansAndForeignOwnersCannotBorrowPhotoAuthority()throws Exception{
        var p=proposal("QUOTED","TOP","BOTTOM");p.put("generateImage",true);
        try(var owner=RecommendationPreferenceContext.open("u","j","r");var photo=ConfirmedPhotoMatchContext.open("u",reference("TOP"),"BOTTOM")){assertThat(ConfirmedPhotoMatchContext.bindOriginal(p)).isSameAs(p);}
        p.put("generateImage",false);
        try(var owner=RecommendationPreferenceContext.open("other","j","r");var photo=ConfirmedPhotoMatchContext.open("u",reference("TOP"),"BOTTOM")){assertThat(ConfirmedPhotoMatchContext.bindOriginal(p)).isSameAs(p);}
    }
}
