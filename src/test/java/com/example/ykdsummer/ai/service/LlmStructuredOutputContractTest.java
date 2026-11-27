package com.example.ykdsummer.ai.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.example.ykdsummer.ai.orchestration.AgentExecutionBudget;
import com.example.ykdsummer.ai.orchestration.AgentExecutionBudgetHolder;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatGenerationMetadata;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.api.OpenAiApi;
import org.springframework.ai.openai.api.ResponseFormat;

class LlmStructuredOutputContractTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private static final String REVIEW = "{\"decision\":\"PASS\",\"approvedProposalHash\":\"hash\",\"issues\":[]}";

    private ChatModel model(String raw) {
        ChatModel model = mock(ChatModel.class);
        when(model.call(any(Prompt.class))).thenReturn(new ChatResponse(List.of(new Generation(new AssistantMessage(raw)))));
        return model;
    }
    private OpenAiChatOptions options(ChatModel model) {
        var prompt = ArgumentCaptor.forClass(Prompt.class);
        verify(model).call(prompt.capture());
        assertThat(prompt.getValue().getSystemMessage().getText()).contains("JSON");
        return (OpenAiChatOptions) prompt.getValue().getOptions();
    }

    @Test void defaultsToJsonModeWithoutGrantingToolsOrAddingRetries() {
        var model = model(REVIEW);
        var planner = new LlmToolRoutePlanner(model, mapper, Duration.ofSeconds(2));
        try {
            assertThat(planner.proposeGuideJson(JsonOutputContract.EXPERT_REVIEW, "审核", "{}")).isPresent();
            var options = options(model);
            assertThat(options.getResponseFormat().getType()).isEqualTo(ResponseFormat.Type.JSON_OBJECT);
            assertThat(options.getToolChoice()).isEqualTo("none");
            assertThat(options.getToolCallbacks()).isEmpty();
            assertThat(options.getInternalToolExecutionEnabled()).isFalse();
            assertThat(planner.lastJsonFailure()).isEqualTo("NONE");
        } finally { planner.shutdown(); }
    }

    @Test void strictSchemaIsChosenByTaskRatherThanAppliedToEveryJsonCall() {
        var model = model(REVIEW);
        var planner = new LlmToolRoutePlanner(model, mapper, Duration.ofSeconds(2));
        planner.setJsonMode("JSON_SCHEMA");
        try {
            assertThat(planner.proposeGuideJson(JsonOutputContract.EXPERT_REVIEW, "审核", "{}")).isPresent();
            var schema = options(model).getResponseFormat();
            assertThat(schema.getType()).isEqualTo(ResponseFormat.Type.JSON_SCHEMA);
            assertThat(schema.getJsonSchema().getName()).isEqualTo("expert_review_v1");
            assertThat(schema.getJsonSchema().getStrict()).isTrue();
            clearInvocations(model);
            assertThat(planner.proposeGuideJson(JsonOutputContract.GENERIC, "普通JSON", "{}")).isPresent();
            assertThat(options(model).getResponseFormat().getType()).isEqualTo(ResponseFormat.Type.JSON_OBJECT);
            assertThatThrownBy(() -> planner.setStrictContracts("GUIDE_ACTION")).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> planner.setJsonMode("unsupported")).isInstanceOf(IllegalArgumentException.class);
        } finally { planner.shutdown(); }
    }

    @Test void offDisablesApiFormatButKeepsStrictApplicationParsing() {
        var model = model("{}附注");
        var planner = new LlmToolRoutePlanner(model, mapper, Duration.ofSeconds(2));
        planner.setJsonMode("OFF");
        try {
            assertThat(planner.proposeGuideJson("只返回 JSON", "{}")).isEmpty();
            assertThat(options(model).getResponseFormat()).isNull();
            assertThat(planner.lastJsonFailure()).isEqualTo("INVALID_JSON");
        } finally { planner.shutdown(); }
    }

    @Test void persistentSchemaViolationIsObservableAfterOneBoundedRepair() {
        var model = model("{\"decision\":\"PASS\",\"issues\":[]}");
        var planner = new LlmToolRoutePlanner(model, mapper, Duration.ofSeconds(2));
        var meters = new SimpleMeterRegistry(); planner.setJsonMetrics(meters); planner.setJsonMode("JSON_SCHEMA");
        try {
            assertThat(planner.proposeGuideJson(JsonOutputContract.EXPERT_REVIEW, "审核", "{}")).isEmpty();
            assertThat(planner.lastJsonFailure()).isEqualTo("SCHEMA_VIOLATION");
            assertThat(meters.get("agent.json.outputs").tag("contract", "EXPERT_REVIEW")
                .tag("outcome", "SCHEMA_VIOLATION").counter().count()).isEqualTo(2);
            verify(model, times(2)).call(any(Prompt.class));
        } finally { planner.shutdown(); meters.close(); }
    }

    @Test void providerFailureDoesNotTriggerSilentFormatDowngradeOrExtraLogicalCalls() {
        var model = mock(ChatModel.class);
        when(model.call(any(Prompt.class))).thenThrow(new IllegalArgumentException("provider rejected response format"));
        var planner = new LlmToolRoutePlanner(model, mapper, Duration.ofSeconds(2));
        planner.setJsonMode("JSON_SCHEMA");
        try {
            assertThat(planner.proposeGuideJson(JsonOutputContract.EXPERT_REVIEW, "审核", "{}")).isEmpty();
            assertThat(planner.lastJsonFailure()).isEqualTo("PROVIDER_ERROR");
            verify(model, times(1)).call(any(Prompt.class));
        } finally { planner.shutdown(); }
    }

    @Test void exhaustedSharedBudgetPreventsSubmission() {
        var model = model("{}");
        var planner = new LlmToolRoutePlanner(model, mapper, Duration.ofSeconds(2));
        var budget = new AgentExecutionBudget(1, 0); budget.tryReserveModelRequest();
        try (var scope = AgentExecutionBudgetHolder.open(budget)) {
            assertThat(planner.proposeGuideJson(JsonOutputContract.RECOVERY, "恢复", "{}")).isEmpty();
            assertThat(planner.lastJsonFailure()).isEqualTo("BUDGET_EXHAUSTED");
            verifyNoInteractions(model);
        } finally { planner.shutdown(); }
    }

    @Test void routeRejectsTruncationBeforeAuthorizedToolParsing() {
        var model = mock(ChatModel.class);
        when(model.call(any(Prompt.class))).thenReturn(new ChatResponse(List.of(new Generation(
            new AssistantMessage("{\"decision\":\"ROUTE\",\"tools\":[]}"),
            ChatGenerationMetadata.builder().finishReason("LENGTH").build()))));
        var planner = new LlmToolRoutePlanner(model, mapper, Duration.ofSeconds(2));
        try {
            assertThat(planner.plan("你好", List.of(), List.of(), 0)).isEmpty();
            assertThat(planner.lastJsonFailure()).isEqualTo("TRUNCATED");
        } finally { planner.shutdown(); }
    }

    @Test void memoryAuthorizationCannotAcceptStringConfidenceOrTrailingOverride() {
        String approved = "{\"allowed\":true,\"confidence\":0.99,\"dimension\":\"COLOR\",\"value\":\"BLACK\",\"polarity\":\"NEGATIVE\",\"category\":\"JACKET\"}";
        var model = model(approved);
        var planner = new LlmToolRoutePlanner(model, mapper, Duration.ofSeconds(2));
        try {
            assertThat(planner.verifiesLongTermPreference("记住不喜欢黑外套", "COLOR", "BLACK", "NEGATIVE", "JACKET")).isTrue();
            assertThat(planner.verifiesLongTermPreference("记住不喜欢黑外套", "COLOR", "BLACK", "NEGATIVE", "T_SHIRT")).isFalse();
            assertThat(LlmToolRoutePlanner.verifiesPreferenceJson(approved.replace("0.99", "\"0.99\""),
                "COLOR", "BLACK", "NEGATIVE", mapper)).isFalse();
            assertThat(LlmToolRoutePlanner.verifiesPreferenceJson(approved + "{}", "COLOR", "BLACK", "NEGATIVE", mapper)).isFalse();
        } finally { planner.shutdown(); }
    }

    @Test void longTermNegativeStrengthMustMatchTheVerifiedMeaning() {
        String soft="{\"allowed\":true,\"confidence\":0.99,\"dimension\":\"COLOR\",\"value\":\"BLUE\",\"polarity\":\"NEGATIVE\",\"category\":\"POLO\",\"strength\":\"SOFT\"}";
        var planner=new LlmToolRoutePlanner(model(soft),mapper,Duration.ofSeconds(2));
        try {
            assertThat(planner.verifiesLongTermPreference("以后少推荐蓝色 POLO", "COLOR", "BLUE", "NEGATIVE", "POLO", "SOFT")).isTrue();
            assertThat(planner.verifiesLongTermPreference("以后少推荐蓝色 POLO", "COLOR", "BLUE", "NEGATIVE", "POLO", "EXCLUDE")).isFalse();
            assertThat(LlmToolRoutePlanner.verifiesPreferencePolicyJson(soft,"COLOR","BLUE","NEGATIVE","T_SHIRT","SOFT",mapper)).isFalse();
            assertThat(LlmToolRoutePlanner.verifiesPreferencePolicyJson(soft.replace("0.99","\"0.99\""),
                "COLOR","BLUE","NEGATIVE","POLO","SOFT",mapper)).isFalse();
            assertThat(LlmToolRoutePlanner.verifiesPreferencePolicyJson(soft+"{}",
                "COLOR","BLUE","NEGATIVE","POLO","SOFT",mapper)).isFalse();
        } finally {planner.shutdown();}
    }

    @Test void realSpringAiWireSendsStrictSchemaAndPreservesRefusalMetadata() throws Exception {
        var request = new AtomicReference<String>();
        var refusal = new AtomicReference<String>("");
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            request.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] body = mapper.writeValueAsBytes(Map.of("id", "test", "object", "chat.completion", "created", 1,
                "model", "test-model", "choices", List.of(Map.of("index", 0, "finish_reason", "stop", "message",
                    Map.of("role", "assistant", "content", REVIEW, "refusal", refusal.get())))));
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length); exchange.getResponseBody().write(body); exchange.close();
        });
        server.start();
        var api = OpenAiApi.builder().baseUrl("http://127.0.0.1:" + server.getAddress().getPort())
            .apiKey("local-test-only").build();
        var model = OpenAiChatModel.builder().openAiApi(api)
            .defaultOptions(OpenAiChatOptions.builder().model("test-model").build()).build();
        var planner = new LlmToolRoutePlanner(model, mapper, Duration.ofSeconds(5));
        try {
            assertThat(planner.proposeGuideJson(JsonOutputContract.EXPERT_REVIEW, "审核", "{}")).isPresent();
            assertThat(mapper.readTree(request.get()).path("response_format").path("type").asText()).isEqualTo("json_object");
            planner.setJsonMode("JSON_SCHEMA");
            assertThat(planner.proposeGuideJson(JsonOutputContract.EXPERT_REVIEW, "审核", "{}")).isPresent();
            var wire = mapper.readTree(request.get());
            assertThat(wire.path("response_format").path("type").asText()).isEqualTo("json_schema");
            assertThat(wire.path("response_format").path("json_schema").path("strict").asBoolean()).isTrue();
            assertThat(wire.path("response_format").path("json_schema").path("name").asText()).isEqualTo("expert_review_v1");
            assertThat(wire.path("tools").isMissingNode() || wire.path("tools").isEmpty()).isTrue();
            refusal.set("refused");
            assertThat(planner.proposeGuideJson(JsonOutputContract.EXPERT_REVIEW, "审核", "{}")).isEmpty();
            assertThat(planner.lastJsonFailure()).isEqualTo("REFUSAL");
        } finally { planner.shutdown(); server.stop(0); }
    }
}
