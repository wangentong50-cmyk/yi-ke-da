package com.example.ykdsummer.ai.service;

import com.example.ykdsummer.ai.orchestration.ConfirmedPhotoMatchContext;
import com.example.ykdsummer.fashion.application.*;
import com.fasterxml.jackson.databind.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import com.example.ykdsummer.fashion.domain.ColorConstraint;
import org.springframework.ai.tool.*;
import org.springframework.ai.tool.definition.ToolDefinition;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class FashionConfirmedPhotoSchemaTest {
    final ObjectMapper json=new ObjectMapper();
    ToolCallback callback(){
        var callback=mock(ToolCallback.class);
        when(callback.getToolDefinition()).thenReturn(ToolDefinition.builder().name("search_temporary_garment_candidates").description("搭配检索").inputSchema("""
            {"type":"object","required":["referenceId","searchMode","targetCategory"],"properties":{
              "referenceId":{"type":"string"},"searchMode":{"type":"string"},"targetCategory":{"type":"string"},
              "color":{"type":"string"},"fitCode":{"type":"string"},"styleTag":{"type":"string"},
              "excludedColors":{"type":"array","items":{"type":"string"}},"excludedCategories":{"type":"array","items":{"type":"string"}},
              "excludedPatterns":{"type":"array","items":{"type":"string"}},"filters":{"type":"object"},"limit":{"type":"integer"}}}
            """).build());
        when(callback.call(anyString())).thenReturn("ok");return callback;
    }
    TemporaryGarmentReferenceStore.Reference reference(){
        var r=mock(TemporaryGarmentReferenceStore.Reference.class);when(r.id()).thenReturn("own-top");when(r.assetId()).thenReturn("original");when(r.version()).thenReturn(1);when(r.category()).thenReturn("TOP");return r;
    }
    VisualRecommendationContext.State facts(){return new VisualRecommendationContext.State(Set.of(),g->true,"",new VisualRecommendationContext.Facts(Map.of("category","BOTTOM","excluded",Map.of("COLOR",List.of("BLUE"))),null,false));}
    @Test void confirmedPhotoExposesOnlyFrozenIdentitySlotAndCanonicalExclusions()throws Exception{
        var wrapped=FashionToolContract.wrap(callback());
        try(var photo=ConfirmedPhotoMatchContext.open("user",reference(),"BOTTOM");var facts=VisualRecommendationContext.open(facts());var colors=EffectiveColorContext.open(EffectiveColorPolicy.empty())){
            var properties=json.readTree(wrapped.getToolDefinition().inputSchema()).path("properties");
            assertThat(properties.path("referenceId").path("enum").toString()).isEqualTo("[\"own-top\"]");
            assertThat(properties.path("targetCategory").path("enum").toString()).isEqualTo("[\"BOTTOM\"]");
            assertThat(properties.path("searchMode").path("enum").toString()).isEqualTo("[\"COMPANION\"]");
            assertThat(properties.path("excludedColors").path("items").path("enum").toString()).isEqualTo("[\"BLUE\"]");
            assertThat(properties.path("excludedCategories").path("maxItems").asInt(-1)).isZero();
            var filters=properties.path("filters").path("properties");
            assertThat(filters.path("excluded").path("properties").path("COLOR").path("items").path("enum").toString()).isEqualTo("[\"BLUE\"]");
            assertThat(filters.path("style").path("enum").toString()).isEqualTo("[\"\"]");
        }
        assertThat(json.readTree(wrapped.getToolDefinition().inputSchema()).path("properties").path("targetCategory").path("enum").toString()).contains("PANTS");
    }
    @Test void schemaNarrowingKeepsTheBackendGateAgainstIgnoredEnums(){
        var delegate=callback();var wrapped=FashionToolContract.wrap(delegate);
        try(var photo=ConfirmedPhotoMatchContext.open("user",reference(),"BOTTOM");var facts=VisualRecommendationContext.open(facts());var colors=EffectiveColorContext.open(EffectiveColorPolicy.empty())){
            assertThat(wrapped.call("{\"referenceId\":\"own-top\",\"searchMode\":\"COMPANION\",\"targetCategory\":\"PANTS\"}")).contains("executed\":false");
            assertThat(wrapped.call("{\"referenceId\":\"own-top\",\"searchMode\":\"COMPANION\",\"targetCategory\":\"BOTTOM\",\"excludedColors\":[\"LIGHT_BLUE\"]}")).contains("executed\":false");
            assertThat(wrapped.call("{\"referenceId\":\"own-top\",\"searchMode\":\"COMPANION\",\"targetCategory\":\"BOTTOM\",\"excludedColors\":[\"BLUE\"]}")).isEqualTo("ok");
        }
        verify(delegate,times(1)).call(anyString());
    }
    EffectiveColorPolicy darkJeans(){return new EffectiveColorPolicy(List.of(new ColorConstraint("JEANS","DARK",ColorConstraint.Operation.INCLUDE,
        ColorConstraint.Strength.HARD,ColorConstraint.MatchScope.TONE,ColorConstraint.Coverage.PRIMARY,ColorConstraint.Lifetime.TARGET,
        "深色牛仔裤",ColorConstraint.Requirement.PREFERRED,true)));}
    VisualRecommendationContext.State jeansFacts(){return new VisualRecommendationContext.State(Set.of(),g->true,"",
        new VisualRecommendationContext.Facts(Map.of("category","JEANS"),null,false));}
    @ParameterizedTest @ValueSource(strings={"color","filters"})
    void alreadyBoundToneExecutesTheCompletePolicyWithoutInventingAScalarColor(String field)throws Exception{
        var delegate=callback();var wrapped=FashionToolContract.wrap(delegate);var policy=darkJeans();
        var input=json.createObjectNode().put("referenceId","own-top").put("searchMode","COMPANION").put("targetCategory","BOTTOM");
        if(field.equals("color"))input.put("color","DARK");else input.putObject("filters").put("color","DARK");
        try(var photo=ConfirmedPhotoMatchContext.open("user",reference(),"BOTTOM");var facts=VisualRecommendationContext.open(jeansFacts());var colors=EffectiveColorContext.open(policy)){
            assertThat(wrapped.call(input.toString())).isEqualTo("ok");
            assertThat(EffectiveColorContext.current().hash()).isEqualTo(policy.hash());
            assertThat(json.readTree(wrapped.getToolDefinition().inputSchema()).path("properties").path("color").path("enum").toString()).isEqualTo("[\"\"]");
        }
        var argument=org.mockito.ArgumentCaptor.forClass(String.class);verify(delegate).call(argument.capture());
        var actual=json.readTree(argument.getValue());
        assertThat((field.equals("color")?actual:actual.path("filters")).path("color").asText()).isEmpty();
        assertThat(actual.path("referenceId").asText()).isEqualTo("own-top");assertThat(actual.path("targetCategory").asText()).isEqualTo("BOTTOM");
    }
    @ParameterizedTest @ValueSource(strings={"LIGHT","DENIM_BLUE"})
    void conflictingToneOrSpecificColorStillCannotRewriteTheBoundPolicy(String color){
        var delegate=callback();var wrapped=FashionToolContract.wrap(delegate);
        try(var photo=ConfirmedPhotoMatchContext.open("user",reference(),"BOTTOM");var facts=VisualRecommendationContext.open(jeansFacts());var colors=EffectiveColorContext.open(darkJeans())){
            assertThat(wrapped.call("{\"referenceId\":\"own-top\",\"searchMode\":\"COMPANION\",\"targetCategory\":\"BOTTOM\",\"color\":\""+color+"\"}")).contains("executed\":false");
        }
        verify(delegate,never()).call(anyString());
    }
    @Test void toneWithoutAnAuthoritativePolicyIsRejected(){
        var delegate=callback();var wrapped=FashionToolContract.wrap(delegate);
        try(var photo=ConfirmedPhotoMatchContext.open("user",reference(),"BOTTOM");var facts=VisualRecommendationContext.open(jeansFacts());var colors=EffectiveColorContext.open(EffectiveColorPolicy.empty())){
            assertThat(wrapped.call("{\"referenceId\":\"own-top\",\"searchMode\":\"COMPANION\",\"targetCategory\":\"BOTTOM\",\"color\":\"DARK\"}")).contains("executed\":false");
        }
        verify(delegate,never()).call(anyString());
    }
}
