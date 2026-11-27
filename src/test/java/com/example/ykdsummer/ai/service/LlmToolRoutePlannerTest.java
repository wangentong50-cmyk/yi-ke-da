package com.example.ykdsummer.ai.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.example.ykdsummer.ai.orchestration.AgentToolCatalog;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;

class LlmToolRoutePlannerTest {
    private final ObjectMapper mapper = new ObjectMapper();

    @Test void explicitlyConfiguredPlanningEffortIsSentWithoutToolAuthority() {
        var model=mock(org.springframework.ai.chat.model.ChatModel.class);
        when(model.call(org.mockito.ArgumentMatchers.any(org.springframework.ai.chat.prompt.Prompt.class))).thenReturn(
            new org.springframework.ai.chat.model.ChatResponse(List.of(new org.springframework.ai.chat.model.Generation(
                new org.springframework.ai.chat.messages.AssistantMessage("{\"action\":\"OTHER\"}")))));
        var planner=new LlmToolRoutePlanner(model,mapper,Duration.ofSeconds(2));planner.setPlanningReasoningEffort("none");
        try {
            assertThat(planner.proposeGuideJson("只返回JSON","{}")).isPresent();
            var captured=org.mockito.ArgumentCaptor.forClass(org.springframework.ai.chat.prompt.Prompt.class);
            org.mockito.Mockito.verify(model).call(captured.capture());
            var options=(org.springframework.ai.openai.OpenAiChatOptions)captured.getValue().getOptions();
            assertThat(options.getReasoningEffort()).isEqualTo("none");assertThat(options.getMaxTokens()).isEqualTo(4096);
            assertThat(options.getToolChoice()).isEqualTo("none");
        } finally {planner.shutdown();}
    }

    @Test
    void acceptsOnlyExactCandidateNamesAndDeduplicatesSelections() {
        ToolCallback weather = callback("get_current_weather");
        ToolCallback wardrobe = callback("search_wardrobe");

        var plan = LlmToolRoutePlanner.parse("""
                {"decision":"ROUTE","tools":["search_wardrobe","get_current_weather","search_wardrobe"],
                 "question":""}
                """, List.of(weather, wardrobe), mapper).orElseThrow();

        assertThat(plan.decision()).isEqualTo(LlmToolRoutePlanner.Decision.ROUTE);
        assertThat(plan.selectedTools()).containsExactly("search_wardrobe", "get_current_weather");
    }

    @Test
    void rejectsUnknownToolsAndMalformedPlannerOutput() {
        ToolCallback weather = callback("get_current_weather");

        assertThat(LlmToolRoutePlanner.parse("""
                {"decision":"ROUTE","tools":["delete_everything"],"question":""}
                """, List.of(weather), mapper)).isEmpty();
        assertThat(LlmToolRoutePlanner.parse("not json", List.of(weather), mapper)).isEmpty();
    }

    @Test
    void incompleteOptionalReferenceDoesNotDiscardAnAuthorizedToolPlan() {
        var plan = LlmToolRoutePlanner.parse("""
                {"decision":"ROUTE","tools":["compose_temporary_garment_outfit_board"],
                 "references":[{"type":"EXTERNAL_CANDIDATE","id":"","assetId":"","version":0}],
                 "source":"EXTERNAL_CANDIDATE","generateImage":true}
                """, List.of(callback("compose_temporary_garment_outfit_board")), mapper).orElseThrow();

        assertThat(plan.selectedTools()).containsExactly("compose_temporary_garment_outfit_board");
        assertThat(plan.references()).isEmpty();
    }

    @Test
    void toleratesFieldVariantsOnlyWithinOneCompleteJsonObject() {
        var plan = LlmToolRoutePlanner.parse("""
                {"decision":"ROUTE","selectedTools":[{"name":"search_temporary_garment_candidates"}],
                 "source":"TEMPORARY_GARMENT","confidence":0.8}
                """, List.of(callback("search_temporary_garment_candidates")), mapper).orElseThrow();

        assertThat(plan.selectedTools()).containsExactly("search_temporary_garment_candidates");
        assertThat(plan.source()).isEqualTo("UNSPECIFIED");
    }

    @Test void rejectsProseDuplicateFieldsAndTrailingJsonBeforeToolAuthorization() {
        String valid = "{\"decision\":\"ROUTE\",\"tools\":[]}";
        assertThat(LlmToolRoutePlanner.parse("计划如下：" + valid, List.of(), mapper)).isEmpty();
        assertThat(LlmToolRoutePlanner.parse(valid + "附注", List.of(), mapper)).isEmpty();
        assertThat(LlmToolRoutePlanner.parse(valid + "{}", List.of(), mapper)).isEmpty();
        assertThat(LlmToolRoutePlanner.parse("{\"decision\":\"CLARIFY\",\"decision\":\"ROUTE\",\"tools\":[]}", List.of(), mapper)).isEmpty();
    }

    @Test
    void supportsClarificationAndNoToolConversation() {
        var clarify = LlmToolRoutePlanner.parse("""
                {"decision":"CLARIFY","tools":[],"question":"你要查衣柜还是看外部商品？"}
                """, List.of(callback("search_wardrobe")), mapper).orElseThrow();
        var conversation = LlmToolRoutePlanner.parse("""
                {"decision":"ROUTE","tools":[],"question":""}
                """, List.of(callback("search_wardrobe")), mapper).orElseThrow();

        assertThat(clarify.decision()).isEqualTo(LlmToolRoutePlanner.Decision.CLARIFY);
        assertThat(clarify.clarificationQuestion()).contains("衣柜");
        assertThat(conversation.decision()).isEqualTo(LlmToolRoutePlanner.Decision.ROUTE);
        assertThat(conversation.selectedTools()).isEmpty();
    }

    @Test
    void parsesStructuredRoutePlanWithOrderedDependenciesAndConstraints() {
        ToolCallback analyze = callback("analyze_image_garments");
        ToolCallback search = callback("search_temporary_garment_candidates");
        var plan = LlmToolRoutePlanner.parse("""
                {
                  "decision":"ROUTE",
                  "intent":"TEMPORARY_GARMENT_SEARCH",
                  "action":"SEARCH_AND_SHOW_CANDIDATES",
                  "capabilityPackages":["VISUAL_REFERENCE","TEMPORARY_GARMENT_SEARCH"],
                  "tools":["analyze_image_garments","search_temporary_garment_candidates"],
                  "references":[
                    {"type":"TEMPORARY_IMAGE","id":"","assetId":"asset_123","version":2}
                  ],
                  "source":"TEMPORARY_IMAGE",
                  "targetSlot":"BOTTOM",
                  "constraints":{"category":"裤子","hard":["不要牛仔"],"soft":["深色"],"colors":[]},
                  "steps":[
                    {"id":"read","operation":"READ_REFERENCE","tool":"analyze_image_garments","dependsOn":[]},
                    {"id":"search","operation":"SEARCH_CANDIDATES",
                     "tool":"search_temporary_garment_candidates","dependsOn":["read"]}
                  ],
                  "generateImage":false,
                  "confidence":0.91,
                  "question":""
                }
                """, List.of(analyze, search), mapper).orElseThrow();

        assertThat(plan.intent()).isEqualTo("TEMPORARY_GARMENT_SEARCH");
        assertThat(plan.capabilityPackages()).containsExactlyInAnyOrder(
                AgentToolCatalog.CapabilityPackage.VISUAL_REFERENCE,
                AgentToolCatalog.CapabilityPackage.TEMPORARY_GARMENT_SEARCH);
        assertThat(plan.references()).containsExactly(
                new LlmToolRoutePlanner.Reference("TEMPORARY_IMAGE", "", "asset_123", 2));
        assertThat(plan.targetSlot()).isEqualTo("BOTTOM");
        assertThat(plan.constraints().hard()).containsExactly("不要牛仔");
        assertThat(plan.steps()).extracting(LlmToolRoutePlanner.Step::id).containsExactly("read", "search");
        assertThat(plan.steps().get(1).dependsOn()).containsExactly("read");
        assertThat(plan.generateImage()).isFalse();
    }

    @Test
    void discardsMalformedStepHintsButKeepsTheAuthorizedToolList() {
        String unselectedTool = """
                {"decision":"ROUTE","tools":["search_wardrobe"],"steps":[
                  {"id":"lookup","operation":"SEARCH","tool":"get_current_weather","dependsOn":[]}]}
                """;
        String forwardDependency = """
                {"decision":"ROUTE","tools":["search_wardrobe"],"steps":[
                  {"id":"first","operation":"SEARCH","tool":"search_wardrobe","dependsOn":["later"]},
                  {"id":"later","operation":"READ","tool":"","dependsOn":[]}]}
                """;

        var unselected = LlmToolRoutePlanner.parse(unselectedTool, List.of(callback("search_wardrobe"),
                callback("get_current_weather")), mapper).orElseThrow();
        var forward = LlmToolRoutePlanner.parse(forwardDependency,
                List.of(callback("search_wardrobe")), mapper).orElseThrow();
        assertThat(unselected.selectedTools()).containsExactly("search_wardrobe");
        assertThat(unselected.steps()).isEmpty();
        assertThat(forward.selectedTools()).containsExactly("search_wardrobe");
        assertThat(forward.steps()).isEmpty();
    }

    @Test
    void discardsMalformedAdvisoryFieldsWithoutAddingTools() {
        var confidence = LlmToolRoutePlanner.parse("""
                {"decision":"ROUTE","tools":[],"confidence":1.1}
                """, List.of(), mapper).orElseThrow();
        var packages = LlmToolRoutePlanner.parse("""
                {"decision":"ROUTE","tools":[],"capabilityPackages":["MAGIC"]}
                """, List.of(), mapper).orElseThrow();
        assertThat(confidence.confidence()).isZero();
        assertThat(packages.capabilityPackages()).isEmpty();
    }

    @Test
    void honorsConfiguredPlannerTimeout() throws Exception {
        var executor = Executors.newSingleThreadExecutor();
        var planner = new LlmToolRoutePlanner(mock(org.springframework.ai.chat.model.ChatModel.class),
                mapper, Duration.ofSeconds(27), executor);
        var timeoutField = LlmToolRoutePlanner.class.getDeclaredField("timeout");
        timeoutField.setAccessible(true);

        try {
            assertThat(timeoutField.get(planner)).isEqualTo(Duration.ofSeconds(27));
        } finally {
            planner.shutdown();
        }
    }

    private static ToolCallback callback(String name) {
        ToolCallback callback = mock(ToolCallback.class);
        when(callback.getToolDefinition()).thenReturn(ToolDefinition.builder()
                .name(name).description(name).inputSchema("{}").build());
        return callback;
    }
}
