package com.example.ykdsummer.ai.service;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.assertj.core.api.Assertions.*;
class RouteColorContractTest {
    final ObjectMapper json=new ObjectMapper();
    String plan(String value){return "{\"decision\":\"ROUTE\",\"tools\":[],\"constraints\":{\"category\":\"SHIRT\",\"hard\":[],\"soft\":[],\"colors\":[{\"category\":\"SHIRT\",\"value\":\""+value+"\",\"operation\":\"EXCLUDE\",\"strength\":\"HARD\",\"matchScope\":\"SHADE\",\"coverage\":\"SIGNIFICANT_COLORS\",\"lifetime\":\"JOURNEY\",\"requirement\":\"REQUIRED\",\"relatedPenalty\":true,\"interpretedAlternatives\":[],\"interpretationFamily\":\"\",\"anyOfGroup\":\"\",\"evidence\":\"本次不要暗红色衬衫\"}]}}";}
    @Test void typedColorContractPreservesSpecificShadeAndLifetime(){
        var p=LlmToolRoutePlanner.parse(plan("暗红色"),List.of(),json).orElseThrow();
        assertThat(p.constraints().colors()).singleElement().satisfies(c->{assertThat(c.value()).isEqualTo("DARK_RED");assertThat(c.lifetime().name()).isEqualTo("JOURNEY");});
    }
    @Test void malformedColorCannotBeSilentlyDiscardedAsOptionalPlanningHint(){
        assertThat(LlmToolRoutePlanner.parse(plan("MADE_UP_COLOR"),List.of(),json)).isEmpty();
        assertThat(LlmToolRoutePlanner.parse(plan("BLACK").replace("SIGNIFICANT_COLORS","ALL_UNOBSERVED"),List.of(),json)).isEmpty();
    }
    @Test void strictProviderContractIsVersionedAfterPreservedGarmentSchemaChange(){
        assertThat(JsonOutputContract.ROUTE.schemaName()).isEqualTo("route_v9");
        assertThat(json.valueToTree(JsonOutputContract.ROUTE.schema()).path("properties").path("constraints").path("properties").has("preserved")).isTrue();
    }
}
