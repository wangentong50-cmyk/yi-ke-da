package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.ai.service.JsonOutputContract;
import com.example.ykdsummer.ai.service.LlmToolRoutePlanner;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class ColorLongTailInterpreterTest {
    final ObjectMapper json=new ObjectMapper();
    final LlmToolRoutePlanner planner=mock(LlmToolRoutePlanner.class);
    final ColorLongTailInterpreter interpreter=new ColorLongTailInterpreter(planner,json);

    @Test void indigoReachesRestrictedModelAndOnlyOffersCandidatesForConfirmation()throws Exception {
        when(planner.proposeGuideJson(eq(JsonOutputContract.COLOR_INTERPRETATION),anyString(),anyString()))
            .thenReturn(Optional.of(json.readTree("{\"candidateColors\":[\"NAVY\"],\"ambiguous\":true}")));
        String raw="本次对话衬衫不要靛蓝色";
        assertThat(interpreter.question(raw,"fallback")).contains("靛蓝色","藏蓝色","确认前不会改成普通色系");
        var input=org.mockito.ArgumentCaptor.forClass(String.class);
        verify(planner).proposeGuideJson(eq(JsonOutputContract.COLOR_INTERPRETATION),anyString(),input.capture());
        assertThat(json.readTree(input.getValue()).path("currentUserInput").asText()).isEqualTo(raw);
        assertThat(json.readTree(input.getValue()).path("phrases").get(0).asText()).isEqualTo("靛蓝色");
    }
    @Test void unknownModelCodeCannotBecomeAnApprovedColor()throws Exception {
        when(planner.proposeGuideJson(eq(JsonOutputContract.COLOR_INTERPRETATION),anyString(),anyString()))
            .thenReturn(Optional.of(json.readTree("{\"candidateColors\":[\"INDIGO\"],\"ambiguous\":false}")));
        assertThat(interpreter.question("靛蓝色上衣","keep-original")).isEqualTo("keep-original");
    }
    @Test void unavailableModelKeepsOriginalClarification(){
        when(planner.proposeGuideJson(eq(JsonOutputContract.COLOR_INTERPRETATION),anyString(),anyString()))
            .thenReturn(Optional.empty());
        assertThat(interpreter.question("葡萄紫色上衣","keep-original")).isEqualTo("keep-original");
    }
    @Test void ordinaryKnownColorsAndAccentAmbiguityDoNotCallTheModel(){
        assertThat(interpreter.question("蓝色衬衫","fallback")).isEqualTo("fallback");
        assertThat(interpreter.question("一点点红色衬衫","ask-coverage")).isEqualTo("ask-coverage");
        verifyNoInteractions(planner);
    }
    @Test void schemaFailureGetsOneBudgetedFormatRepair()throws Exception {
        when(planner.proposeGuideJson(eq(JsonOutputContract.COLOR_INTERPRETATION),anyString(),anyString()))
            .thenReturn(Optional.empty(),Optional.of(json.readTree("{\"candidateColors\":[\"NAVY\"],\"ambiguous\":true}")));
        when(planner.lastJsonFailure()).thenReturn("SCHEMA_VIOLATION");
        assertThat(interpreter.question("靛蓝色上衣","keep-original")).contains("藏蓝色","确认");
        verify(planner,times(2)).proposeGuideJson(eq(JsonOutputContract.COLOR_INTERPRETATION),anyString(),anyString());
    }
    @Test void invalidOutputAfterRepairStillKeepsOriginalQuestion(){
        when(planner.proposeGuideJson(eq(JsonOutputContract.COLOR_INTERPRETATION),anyString(),anyString())).thenReturn(Optional.empty());
        when(planner.lastJsonFailure()).thenReturn("SCHEMA_VIOLATION");
        assertThat(interpreter.question("靛蓝色上衣","keep-original")).isEqualTo("keep-original");
        verify(planner,times(2)).proposeGuideJson(eq(JsonOutputContract.COLOR_INTERPRETATION),anyString(),anyString());
    }
    @Test void providerErrorDoesNotTriggerFormatRetry(){
        when(planner.proposeGuideJson(eq(JsonOutputContract.COLOR_INTERPRETATION),anyString(),anyString())).thenReturn(Optional.empty());
        when(planner.lastJsonFailure()).thenReturn("PROVIDER_ERROR");
        assertThat(interpreter.question("靛蓝色上衣","keep-original")).isEqualTo("keep-original");
        verify(planner,times(1)).proposeGuideJson(eq(JsonOutputContract.COLOR_INTERPRETATION),anyString(),anyString());
    }
}
