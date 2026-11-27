package com.example.ykdsummer.ai.service;

import com.example.ykdsummer.ai.config.AiProperties;
import com.example.ykdsummer.ai.orchestration.ScheduledAgentExecutionContext;
import com.example.ykdsummer.ai.orchestration.CurrentAgentWorkflowIntent;
import com.example.ykdsummer.ai.model.ConversationMessage;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.example.ykdsummer.ai.tool.WeatherTools;
import com.example.ykdsummer.ai.tool.ImageTools;
import com.example.ykdsummer.ai.tool.SpeechTools;
import com.example.ykdsummer.ai.tool.ToolArtifactCollector;
import com.example.ykdsummer.ai.tool.VoiceSettingsTools;
import com.example.ykdsummer.ai.tool.DocumentTools;
import com.example.ykdsummer.ai.tool.FileProductionTools;
import com.example.ykdsummer.ai.tool.ConversationMemoryTools;
import com.example.ykdsummer.ai.tool.AssetManagementTools;
import com.example.ykdsummer.ai.tool.ImageTaskStatusTools;
import com.example.ykdsummer.bot.document.DocumentTextExtractor;
import com.example.ykdsummer.bot.document.DocumentRenderer;
import com.example.ykdsummer.bot.file.LocalDocumentAssetStore;
import com.example.ykdsummer.bot.audio.TextToSpeechService;
import com.example.ykdsummer.bot.audio.TtsVoiceSelectionService;
import com.example.ykdsummer.bot.file.FileSessionService;
import com.example.ykdsummer.fashion.application.FashionCoreService;
import com.example.ykdsummer.fashion.application.FashionPersonTemplateService;
import com.example.ykdsummer.fashion.application.FashionWardrobeIngestionService;
import com.example.ykdsummer.fashion.tool.FashionPersonTemplateTools;
import com.example.ykdsummer.fashion.tool.FashionTools;
import com.example.ykdsummer.fashion.tool.FashionWardrobeIntakeTools;
import com.example.ykdsummer.reminder.application.ReminderService;
import com.example.ykdsummer.reminder.tool.ChinaTimeTools;
import com.example.ykdsummer.reminder.tool.ReminderTools;
import com.example.ykdsummer.weather.WeatherInfo;
import com.example.ykdsummer.weather.WeatherService;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.api.OpenAiApi;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.ai.tool.annotation.Tool;
import com.example.ykdsummer.ai.orchestration.ToolRegistry;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.any;

class SpringAiChatCompletionsGatewayContractTest {

    private com.example.ykdsummer.ai.orchestration.AgentExecutionBudgetHolder.Scope budgetScope;

    @org.junit.jupiter.api.BeforeEach
    void openBudgetScope() {
        budgetScope = com.example.ykdsummer.ai.orchestration.AgentExecutionBudgetHolder.open(
                new com.example.ykdsummer.ai.orchestration.AgentExecutionBudget(16, 16));
    }

    @org.junit.jupiter.api.AfterEach
    void closeBudgetScope() {
        if (budgetScope != null) budgetScope.close();
    }

    @Test
    void routeContextKeepsCurrentVisualAnchorWithinBoundedState() {
        String old = "[内部旧状态]" + "历史说明".repeat(8000) + "[/内部旧状态]";
        String current = "[内部当前视觉锚点]temporaryReference=garment-current | asset=img_current#v2"
                + "[/内部当前视觉锚点]";
        String result = SpringAiChatCompletionsGateway.appendWorkflowStateForRouting(
                "用这条裤子找上衣", old + current);
        assertThat(result).contains("temporaryReference=garment-current", "asset=img_current#v2");
        assertThat(result.length()).isLessThan(12_500);
    }

    @Test
    void trustedStorefrontPhotoContinuationIsAddedToPlannerContextWithoutChangingUserText() {
        try (CurrentAgentWorkflowIntent.Scope ignored = CurrentAgentWorkflowIntent.open(
                CurrentAgentWorkflowIntent.TRY_ON_SELECTED_OUTFIT, "selected-board-request")) {
            String result = SpringAiChatCompletionsGateway.appendWorkflowStateForRouting(
                    "请看这些照片", "");
            assertThat(result).startsWith("请看这些照片").contains(
                    "[受信任的门店工作流：TRY_ON_SELECTED_OUTFIT]",
                    "virtual_try_on_selected_outfit", "顾客无附言上传本轮人物照片是在回应这个询问", "本轮明确拒绝或换目标时应遵循新目标");
        }
    }

    @Test
    void activePlannerCanChooseOrdinalCompositionForAValidPendingTemporaryCandidatePage(
            @TempDir Path tempDir
    ) throws IOException {
        AtomicReference<String> mainRequestBody = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            mainRequestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            sendJson(exchange, """
                    {"id":"temporary-board-tool-call","object":"chat.completion","created":1,
                     "model":"gpt-5.6-sol","choices":[{"index":0,"message":{"role":"assistant","content":null,
                     "tool_calls":[{"id":"call_temporary_board","type":"function","function":{
                       "name":"compose_temporary_garment_outfit_board",
                       "arguments":"{\\"candidateOrdinal\\":2}"}}]},"finish_reason":"tool_calls"}],
                     "usage":{"prompt_tokens":20,"completion_tokens":8,"total_tokens":28}}
                    """);
        });
        server.start();
        ChatModel plannerModel = mock(ChatModel.class);
        when(plannerModel.call(any(Prompt.class))).thenReturn(new ChatResponse(List.of(
                new Generation(new AssistantMessage("""
                        {"decision":"ROUTE","tools":["compose_temporary_garment_outfit_board"],"question":""}
                        """)))));
        LlmToolRoutePlanner planner = new LlmToolRoutePlanner(
                plannerModel, new ObjectMapper(), java.time.Duration.ofSeconds(2),
                java.util.concurrent.Executors.newSingleThreadExecutor());
        String instanceId = "12803d99-b1ef-4817-aeb2-039a17e49a72";
        String userId = "managed:" + instanceId + ":wechat-user";

        try {
            SpringAiChatCompletionsGateway gateway = new SpringAiChatCompletionsGateway(
                    createModel(server), new AiProperties(), new WeatherTools(mock(WeatherService.class)));
            LocalImageAssetStore images = new LocalImageAssetStore(tempDir);
            var image = images.saveIncoming(userId, "upload", new byte[]{1, 2, 3}, "image/png");
            TemporaryGarmentReferenceStore references = new TemporaryGarmentReferenceStore();
            var anchor = references.remember(userId, new TemporaryGarmentImageAnalyzer.Result(
                    TemporaryGarmentImageAnalyzer.Status.GARMENTS_FOUND,
                    TemporaryGarmentImageAnalyzer.SCHEMA_VERSION,
                    com.example.ykdsummer.common.security.OpaqueUserKey.from(userId),
                    "turn-1", image.assetId(), image.version(), image.contentHash(), "黑色上衣",
                    List.of(new TemporaryGarmentImageAnalyzer.Garment(
                            "garment-1", "TOP", "BLACK", "SOLID", "黑色上衣", "上半身",
                            new java.math.BigDecimal("0.95"))))).getFirst();
            references.rememberExternalCandidates(userId, anchor.id(), "COMPANION", "BOTTOM",
                    "给上衣找裤子", "", List.of(
                            new TemporaryGarmentReferenceStore.ExternalCandidate(
                                    "DATASET-1", "灰色长裤", "BOTTOM", "TROUSERS",
                                    "dataset-1", 1, "EXACT", "ACCEPTED"),
                            new TemporaryGarmentReferenceStore.ExternalCandidate(
                                    "DATASET-2", "黑色长裤", "BOTTOM", "TROUSERS",
                                    "dataset-2", 1, "EXACT", "ACCEPTED")));
            PendingTemporaryChoiceProbe probe = new PendingTemporaryChoiceProbe();
            ToolRegistry registry = mock(ToolRegistry.class);
            when(registry.allToolCallbacks()).thenReturn(
                    java.util.Arrays.asList(ToolCallbacks.from(probe)));
            gateway.setToolRegistry(registry);
            gateway.setTemporaryGarmentReferences(references);
            gateway.setLocalImageAssetStore(images);
            gateway.setLlmToolRoutePlanner(planner);

            String request = """
                    我要第二个，帮我拼接看看效果
                    [内部临时图片衣物参考]
                    [内部临时候选状态=WAITING_FOR_SELECTION; selectionTool=select_temporary_garment_candidate]
                    上一轮实际发送的外部候选顺序：候选1 灰色长裤；候选2 黑色长裤
                    [/内部临时图片衣物参考]
                    """;
            LlmGateway.ModelReply reply = gateway.generate(userId, List.of(), request, List.of(), List.of(), null);

            assertThat(reply.text()).contains("已完成临时衣物与候选拼接板");
            assertThat(probe.compositionOrdinal()).hasValue(2);
            org.mockito.ArgumentCaptor<Prompt> plannerRequest =
                    org.mockito.ArgumentCaptor.forClass(Prompt.class);
            verify(plannerModel).call(plannerRequest.capture());
            assertThat(plannerRequest.getValue().getUserMessage().getText())
                    .contains("select_temporary_garment_candidate", "compose_temporary_garment_outfit_board")
                    .doesNotContain("select_current_outfit", "show_selected_outfit_board");
            assertThat(mainRequestBody.get())
                    .contains("\"name\":\"compose_temporary_garment_outfit_board\"")
                    .doesNotContain("\"name\":\"select_current_outfit\"");
        } finally {
            planner.shutdown();
            server.stop(0);
        }
    }

    @Test
    void activePlannerChoosesImageInspectionForCurrentGarmentDescription()
            throws IOException {
        List<String> mainRequestBodies = new CopyOnWriteArrayList<>();
        AtomicInteger mainModelCalls = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            mainRequestBodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            if (mainModelCalls.incrementAndGet() == 1) {
                sendJson(exchange, """
                        {"id":"visual-boundary-tool-call","object":"chat.completion","created":1,
                         "model":"gpt-5.6-sol","choices":[{"index":0,"message":{"role":"assistant","content":null,
                         "tool_calls":[{"id":"call_inspect_image","type":"function","function":{
                           "name":"inspect_image","arguments":"{}"}}]},"finish_reason":"tool_calls"}],
                         "usage":{"prompt_tokens":20,"completion_tokens":8,"total_tokens":28}}
                        """);
            } else {
                sendJson(exchange, """
                        {"id":"visual-boundary-final","object":"chat.completion","created":2,
                         "model":"gpt-5.6-sol","choices":[{"index":0,"message":{"role":"assistant",
                         "content":"我能确认这是黑色短袖、带翻领和前襟纽扣；材质和实际尺寸仅凭图片无法确认。"},
                         "finish_reason":"stop"}],
                         "usage":{"prompt_tokens":40,"completion_tokens":12,"total_tokens":52}}
                        """);
            }
        });
        server.start();
        ChatModel plannerModel = mock(ChatModel.class);
        when(plannerModel.call(any(Prompt.class))).thenReturn(new ChatResponse(List.of(
                new Generation(new AssistantMessage(
                        "{\"decision\":\"ROUTE\",\"tools\":[\"inspect_image\"],\"question\":\"\"}")))));
        LlmToolRoutePlanner planner = new LlmToolRoutePlanner(
                plannerModel, new ObjectMapper(), java.time.Duration.ofSeconds(2),
                java.util.concurrent.Executors.newSingleThreadExecutor());

        try {
            SpringAiChatCompletionsGateway gateway = new SpringAiChatCompletionsGateway(
                    createModel(server), new AiProperties(), new WeatherTools(mock(WeatherService.class)));
            InspectImageProbe probe = new InspectImageProbe();
            ToolRegistry registry = mock(ToolRegistry.class);
            when(registry.allToolCallbacks()).thenReturn(List.of(ToolCallbacks.from(probe)[0]));
            gateway.setToolRegistry(registry);
            gateway.setLlmToolRoutePlanner(planner);
            String instanceId = "12803d99-b1ef-4817-aeb2-039a17e49a72";

            LlmGateway.ModelReply reply = gateway.generate(
                    "managed:" + instanceId + ":wechat-user", List.of(),
                    "多描述一下这个衣服呗",
                    List.of(new com.example.ykdsummer.ai.model.AiImage("image/png", new byte[]{1, 2, 3})),
                    List.of(), null);

            assertThat(reply.text()).contains("材质和实际尺寸仅凭图片无法确认");
            assertThat(probe.invocations()).hasValue(1);
            assertThat(mainModelCalls).hasValue(2);
            assertThat(mainRequestBodies.getFirst())
                    .contains("\"name\":\"inspect_image\"", "\"tool_choice\":\"required\"");
            assertThat(mainRequestBodies.get(1)).contains("\"role\":\"tool\"", "严格视觉观察结果");
        } finally {
            planner.shutdown();
            server.stop(0);
        }
    }

    @Test
    void activeLlmRoutingRunsForTemporaryGarmentAnalysisButCannotSelectUnauthorizedTools()
            throws IOException {
        List<String> mainRequestBodies = new CopyOnWriteArrayList<>();
        AtomicInteger mainModelCalls = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            mainRequestBodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            if (mainModelCalls.incrementAndGet() == 1) {
                sendJson(exchange, """
                        {
                          "id":"active-visual-tool-call",
                          "object":"chat.completion",
                          "created":1,
                          "model":"gpt-5.6-sol",
                          "choices":[{"index":0,"message":{"role":"assistant","content":null,
                            "tool_calls":[{"id":"call_analyze_image","type":"function","function":
                              {"name":"analyze_image_garments","arguments":"{}"}}]},
                            "finish_reason":"tool_calls"}],
                          "usage":{"prompt_tokens":20,"completion_tokens":8,"total_tokens":28}
                        }
                        """);
            } else {
                sendJson(exchange, """
                        {
                          "id":"active-visual-tool-result",
                          "object":"chat.completion",
                          "created":2,
                          "model":"gpt-5.6-sol",
                          "choices":[{"index":0,"message":{"role":"assistant",
                            "content":"我看到了图片里的上衣，可以结合你的需求继续搭配。"},
                            "finish_reason":"stop"}],
                          "usage":{"prompt_tokens":40,"completion_tokens":12,"total_tokens":52}
                        }
                        """);
            }
        });
        server.start();
        ChatModel plannerModel = mock(ChatModel.class);
        when(plannerModel.call(any(Prompt.class))).thenReturn(new ChatResponse(List.of(
                new Generation(new AssistantMessage("""
                        {"decision":"ROUTE","tools":["analyze_image_garments"],"question":""}
                        """)))));
        LlmToolRoutePlanner planner = new LlmToolRoutePlanner(
                plannerModel, new ObjectMapper(), java.time.Duration.ofSeconds(2),
                java.util.concurrent.Executors.newSingleThreadExecutor());

        try {
            SpringAiChatCompletionsGateway gateway = new SpringAiChatCompletionsGateway(
                    createModel(server), new AiProperties(), new WeatherTools(mock(WeatherService.class)));
            TemporaryImageAnalysisProbe probe = new TemporaryImageAnalysisProbe();
            ToolCallback analysisCallback = ToolCallbacks.from(probe)[0];
            ToolCallback writeCallback = ToolCallbacks.from(new UnauthorizedSideEffectProbe())[0];
            ToolRegistry registry = mock(ToolRegistry.class);
            when(registry.allToolCallbacks()).thenReturn(List.of(analysisCallback, writeCallback));
            gateway.setToolRegistry(registry);
            gateway.setLlmToolRoutePlanner(planner);
            String instanceId = "12803d99-b1ef-4817-aeb2-039a17e49a72";
            String managedUserId = "managed:" + instanceId + ":wechat-user";

            LlmGateway.ModelReply reply = gateway.generate(
                    managedUserId, List.of(),
                    "描述一下这个图，告诉我里面是什么衣服、颜色和主要特点",
                    List.of(new com.example.ykdsummer.ai.model.AiImage("image/png", new byte[]{1, 2, 3})),
                    List.of(), null);

            assertThat(reply.text()).isEqualTo("我看到了图片里的上衣，可以结合你的需求继续搭配。");
            assertThat(reply.text()).doesNotContain(
                    "临时图片识别结果", "assetId", "confidence", "CURRENT_IMAGE");
            assertThat(probe.invocations()).hasValue(1);
            assertThat(mainModelCalls).hasValue(2);
            assertThat(mainRequestBodies.getFirst())
                    .contains("\"name\":\"analyze_image_garments\"")
                    .contains("\"tool_choice\":\"required\"")
                    .doesNotContain("\"name\":\"get_current_weather\"");
            assertThat(mainRequestBodies.get(1))
                    .contains("\"role\":\"tool\"", "call_analyze_image", "临时图片识别结果");
            org.mockito.ArgumentCaptor<Prompt> plannerRequest =
                    org.mockito.ArgumentCaptor.forClass(Prompt.class);
            verify(plannerModel).call(plannerRequest.capture());
            assertThat(plannerRequest.getValue().getInstructions().toString())
                    .contains("analyze_image_garments")
                    .contains("save_person_tryon_template");
            assertThat(mainRequestBodies.getFirst())
                    .contains("\"name\":\"analyze_image_garments\"")
                    .doesNotContain("\"name\":\"save_person_tryon_template\"");
        } finally {
            planner.shutdown();
            server.stop(0);
        }
    }

    @Test
    void activeTemporaryGarmentAnalysisCarriesNonClothingAndUncertainResultsIntoFinalReply()
            throws IOException {
        assertActiveTemporaryAnalysisResult(
                "图片识别完成：这张图片里没有看到衣物。",
                "这是一张零食图片，我没有识别到衣物。");
        assertActiveTemporaryAnalysisResult(
                "这张图片有些模糊、遮挡或不完整，我暂时不能确定里面是否有衣物。请发一张更清晰、衣物更完整的图片。",
                "图片有些模糊，我暂时不能确定里面是否有衣物。");
    }

    private static void assertActiveTemporaryAnalysisResult(String toolResult, String finalReply)
            throws IOException {
        List<String> mainRequestBodies = new CopyOnWriteArrayList<>();
        AtomicInteger mainModelCalls = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            mainRequestBodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            if (mainModelCalls.incrementAndGet() == 1) {
                sendJson(exchange, """
                        {"id":"active-visual-result","object":"chat.completion","created":1,
                         "model":"gpt-5.6-sol","choices":[{"index":0,
                         "message":{"role":"assistant","content":null,"tool_calls":[
                           {"id":"call_analyze_image","type":"function","function":{
                             "name":"analyze_image_garments","arguments":"{}"}}]},
                         "finish_reason":"tool_calls"}],
                         "usage":{"prompt_tokens":20,"completion_tokens":8,"total_tokens":28}}
                        """);
            } else {
                sendJson(exchange, """
                        {"id":"active-visual-final","object":"chat.completion","created":2,
                         "model":"gpt-5.6-sol","choices":[{"index":0,
                         "message":{"role":"assistant","content":"%s"},"finish_reason":"stop"}],
                         "usage":{"prompt_tokens":40,"completion_tokens":12,"total_tokens":52}}
                        """.formatted(finalReply));
            }
        });
        server.start();
        ChatModel plannerModel = mock(ChatModel.class);
        when(plannerModel.call(any(Prompt.class))).thenReturn(new ChatResponse(List.of(
                new Generation(new AssistantMessage(
                        "{\"decision\":\"ROUTE\",\"tools\":[\"analyze_image_garments\"],\"question\":\"\"}")))));
        LlmToolRoutePlanner planner = new LlmToolRoutePlanner(
                plannerModel, new ObjectMapper(), java.time.Duration.ofSeconds(2),
                java.util.concurrent.Executors.newSingleThreadExecutor());

        try {
            SpringAiChatCompletionsGateway gateway = new SpringAiChatCompletionsGateway(
                    createModel(server), new AiProperties(), new WeatherTools(mock(WeatherService.class)));
            TemporaryImageAnalysisProbe probe = new TemporaryImageAnalysisProbe(toolResult);
            ToolRegistry registry = mock(ToolRegistry.class);
            when(registry.allToolCallbacks()).thenReturn(List.of(ToolCallbacks.from(probe)[0]));
            gateway.setToolRegistry(registry);
            gateway.setLlmToolRoutePlanner(planner);
            String instanceId = "12803d99-b1ef-4817-aeb2-039a17e49a72";

            LlmGateway.ModelReply reply = gateway.generate(
                    "managed:" + instanceId + ":wechat-user", List.of(), "描述一下这个图",
                    List.of(new com.example.ykdsummer.ai.model.AiImage("image/png", new byte[]{1, 2, 3})),
                    List.of(), null);

            assertThat(reply.text()).isEqualTo(finalReply)
                    .doesNotContain("上衣", "裤子", "裙子", "衣物搭配");
            assertThat(probe.invocations()).hasValue(1);
            assertThat(mainModelCalls).hasValue(2);
            assertThat(mainRequestBodies.getFirst())
                    .contains("\"tool_choice\":\"required\"");
            assertThat(mainRequestBodies.get(1))
                    .contains("\"role\":\"tool\"", toolResult);
        } finally {
            planner.shutdown();
            server.stop(0);
        }
    }

    @Test
    void activeLlmClarificationReplacesDeterministicSourceQuestion() throws IOException {
        AtomicReference<String> mainRequestBody = new AtomicReference<>();
        HttpServer server = startSingleReplyServer(mainRequestBody, "主模型不应在澄清前调用。");
        ChatModel plannerModel = mock(ChatModel.class);
        String question = "我先识别图片里的衣服，再按你的要求找搭配，可以吗？";
        when(plannerModel.call(any(Prompt.class))).thenReturn(new ChatResponse(List.of(
                new Generation(new AssistantMessage("""
                        {"decision":"CLARIFY","tools":[],"question":"我先识别图片里的衣服，再按你的要求找搭配，可以吗？"}
                        """)))));
        LlmToolRoutePlanner planner = new LlmToolRoutePlanner(
                plannerModel, new ObjectMapper(), java.time.Duration.ofSeconds(2),
                java.util.concurrent.Executors.newSingleThreadExecutor());

        try {
            SpringAiChatCompletionsGateway gateway = new SpringAiChatCompletionsGateway(
                    createModel(server), new AiProperties(), new WeatherTools(mock(WeatherService.class)));
            TemporaryImageAnalysisProbe probe = new TemporaryImageAnalysisProbe();
            ToolRegistry registry = mock(ToolRegistry.class);
            when(registry.allToolCallbacks()).thenReturn(List.of(ToolCallbacks.from(probe)[0]));
            gateway.setToolRegistry(registry);
            gateway.setLlmToolRoutePlanner(planner);
            String instanceId = "12803d99-b1ef-4817-aeb2-039a17e49a72";

            LlmGateway.ModelReply reply = gateway.generate(
                    "managed:" + instanceId + ":wechat-user", List.of(),
                    "描述一下这个图，告诉我里面是什么衣服、颜色和主要特点",
                    List.of(new com.example.ykdsummer.ai.model.AiImage("image/png", new byte[]{1, 2, 3})),
                    List.of(), null);

            assertThat(reply.text()).isEqualTo(question);
            assertThat(reply.protocol()).isEqualTo("llm-tool-route-planner");
            assertThat(mainRequestBody.get()).isNull();
            verify(plannerModel).call(any(Prompt.class));
        } finally {
            planner.shutdown();
            server.stop(0);
        }
    }

    @Test
    void activeRoutePlannerClarificationStopsBeforeTheMainModel() throws IOException {
        AtomicReference<String> mainRequestBody = new AtomicReference<>();
        HttpServer server = startSingleReplyServer(mainRequestBody, "杭州现在小雨，26℃。");
        ChatModel plannerModel = mock(ChatModel.class);
        when(plannerModel.call(any(Prompt.class))).thenReturn(new ChatResponse(List.of(
                new Generation(new AssistantMessage("""
                        {"decision":"CLARIFY","tools":[],"question":"你想查询哪里的天气？"}
                        """)))));
        LlmToolRoutePlanner planner = new LlmToolRoutePlanner(
                plannerModel, new ObjectMapper(), java.time.Duration.ofSeconds(2),
                java.util.concurrent.Executors.newSingleThreadExecutor());

        try {
            SpringAiChatCompletionsGateway gateway = new SpringAiChatCompletionsGateway(
                    createModel(server), new AiProperties(), new WeatherTools(mock(WeatherService.class)));
            configureShadowPlanner(gateway, planner);

            LlmGateway.ModelReply reply = gateway.generate("test-user", List.of(), "杭州现在天气怎么样？");

            assertThat(reply.text()).isEqualTo("你想查询哪里的天气？");
            assertThat(mainRequestBody.get()).isNull();
            org.mockito.Mockito.verify(plannerModel).call(any(Prompt.class));
        } finally {
            planner.shutdown();
            server.stop(0);
        }
    }

    @Test
    void activeRoutePlannerRetriesInvalidPlanAndAsksForMissingInformation() throws IOException {
        AtomicReference<String> mainRequestBody = new AtomicReference<>();
        HttpServer server = startSingleReplyServer(mainRequestBody, "不应调用主模型");
        ChatModel plannerModel = mock(ChatModel.class);
        when(plannerModel.call(any(Prompt.class))).thenReturn(
                new ChatResponse(List.of(new Generation(new AssistantMessage("invalid plan")))),
                new ChatResponse(List.of(new Generation(new AssistantMessage(
                        "{\"decision\":\"CLARIFY\",\"tools\":[],\"question\":\"你想查询哪里的天气？\"}")))));
        LlmToolRoutePlanner planner = new LlmToolRoutePlanner(
                plannerModel, new ObjectMapper(), java.time.Duration.ofSeconds(2),
                java.util.concurrent.Executors.newSingleThreadExecutor());

        try {
            SpringAiChatCompletionsGateway gateway = new SpringAiChatCompletionsGateway(
                    createModel(server), new AiProperties(), new WeatherTools(mock(WeatherService.class)));
            gateway.setLlmToolRoutePlanner(planner);

            LlmGateway.ModelReply reply = gateway.generate("test-user", List.of(), "查一下天气");

            assertThat(reply.text()).isEqualTo("你想查询哪里的天气？");
            assertThat(mainRequestBody.get()).isNull();
            org.mockito.Mockito.verify(plannerModel, org.mockito.Mockito.times(2)).call(any(Prompt.class));
        } finally {
            planner.shutdown();
            server.stop(0);
        }
    }

    @Test
    void activeRoutePlannerFailureFailsClosedBeforeTheMainModel() throws IOException {
        AtomicReference<String> mainRequestBody = new AtomicReference<>();
        HttpServer server = startSingleReplyServer(mainRequestBody, "杭州天气已查询。");
        ChatModel plannerModel = mock(ChatModel.class);
        when(plannerModel.call(any(Prompt.class))).thenThrow(new IllegalStateException("planner unavailable"));
        LlmToolRoutePlanner planner = new LlmToolRoutePlanner(
                plannerModel, new ObjectMapper(), java.time.Duration.ofSeconds(2),
                java.util.concurrent.Executors.newSingleThreadExecutor());

        try {
            SpringAiChatCompletionsGateway gateway = new SpringAiChatCompletionsGateway(
                    createModel(server), new AiProperties(), new WeatherTools(mock(WeatherService.class)));
            configureShadowPlanner(gateway, planner);

            LlmGateway.ModelReply reply = gateway.generate("test-user", List.of(), "杭州现在天气怎么样？");

            assertThat(reply.text()).contains("请稍后重试").contains("接着刚才的对话继续");
            assertThat(mainRequestBody.get()).isNull();
            org.mockito.Mockito.verify(plannerModel, org.mockito.Mockito.times(2)).call(any(Prompt.class));
        } finally {
            planner.shutdown();
            server.stop(0);
        }
    }

    @Test
    void keepsConfiguredReasoningForRegularQwenPrompt() {
        AiProperties properties = new AiProperties();
        properties.setModel("qwen3.7-plus");
        properties.setReasoningEffort("medium");
        SpringAiChatCompletionsGateway gateway = promptGateway(properties);

        OpenAiChatOptions options = (OpenAiChatOptions) gateway
                .buildPrompt(List.of(), "你好", 321, false)
                .getOptions();

        assertThat(options.getReasoningEffort()).isEqualTo("medium");
        assertThat(options.getToolChoice()).isNull();
    }

    @Test
    void disablesQwenReasoningWhenToolExecutionIsRequired() {
        AiProperties properties = new AiProperties();
        properties.setModel("qwen3.7-plus");
        properties.setReasoningEffort("medium");
        SpringAiChatCompletionsGateway gateway = promptGateway(properties);

        OpenAiChatOptions options = (OpenAiChatOptions) gateway
                .buildPrompt(List.of(), "看看我的衣柜有什么", 321, true)
                .getOptions();

        assertThat(options.getReasoningEffort()).isEqualTo("none");
        assertThat(options.getToolChoice()).isEqualTo("required");
    }

    @Test
    void skipsOptionalMultiAgentPreparationForSimplePersonalRecommendation() {
        FashionIntentAnalyzer.Analysis intent = new FashionIntentAnalyzer.Analysis(
                FashionIntentAnalyzer.Intent.RECOMMEND_OUTFIT,
                FashionIntentAnalyzer.SourcePolicy.PERSONAL_WARDROBE,
                com.example.ykdsummer.fashion.domain.FashionRequestIntent.Entity.UNKNOWN,
                java.util.Set.of(), false, "", "RECOMMEND_PERSONAL");

        assertThat(SpringAiChatCompletionsGateway.shouldPrepareMultiAgent(
                true, true, intent, FashionTaskTriage.classify(intent, routePlan(
                        "RECOMMEND_OUTFIT", "PERSONAL_WARDROBE",
                        List.of("recommend_outfits_from_wardrobe"), List.of())))).isFalse();
        assertThat(SpringAiChatCompletionsGateway.shouldPrepareMultiAgent(
                true, true, intent, FashionTaskTriage.classify(intent, routePlan(
                        "RECOMMEND_OUTFIT", "PERSONAL_WARDROBE",
                        List.of("recommend_outfits_from_wardrobe"), List.of())))).isFalse();
    }

    @Test
    void keepsComplexAndCrossSourceRecommendationsOnMultiAgentPath() {
        FashionIntentAnalyzer.Analysis personal = new FashionIntentAnalyzer.Analysis(
                FashionIntentAnalyzer.Intent.RECOMMEND_OUTFIT,
                FashionIntentAnalyzer.SourcePolicy.PERSONAL_WARDROBE,
                com.example.ykdsummer.fashion.domain.FashionRequestIntent.Entity.UNKNOWN,
                java.util.Set.of(), false, "", "RECOMMEND_PERSONAL");
        FashionIntentAnalyzer.Analysis crossSource = new FashionIntentAnalyzer.Analysis(
                FashionIntentAnalyzer.Intent.RECOMMEND_OUTFIT,
                FashionIntentAnalyzer.SourcePolicy.CROSS_SOURCE,
                com.example.ykdsummer.fashion.domain.FashionRequestIntent.Entity.UNKNOWN,
                java.util.Set.of(), false, "", "RECOMMEND_CROSS_SOURCE");

        assertThat(SpringAiChatCompletionsGateway.shouldPrepareMultiAgent(
                true, true, personal, FashionTaskTriage.classify(personal, routePlan(
                        "RECOMMEND_OUTFIT", "PERSONAL_WARDROBE",
                        List.of("recommend_outfits_from_wardrobe", "review_current_outfits",
                                "show_selected_outfit_board"),
                        List.of("formal", "comfort", "color"))))).isTrue();
        assertThat(SpringAiChatCompletionsGateway.shouldPrepareMultiAgent(
                true, true, crossSource, FashionTaskTriage.classify(crossSource, routePlan(
                        "RECOMMEND_OUTFIT", "CROSS_SOURCE",
                        List.of("recommend_cross_source_companion"), List.of())))).isTrue();
    }

    @Test
    void skipsOptionalPreparationForExternalRecommendationsBecauseRootToolsAreAuthoritative() {
        FashionIntentAnalyzer.Analysis external = new FashionIntentAnalyzer.Analysis(
                FashionIntentAnalyzer.Intent.RECOMMEND_OUTFIT,
                FashionIntentAnalyzer.SourcePolicy.EXTERNAL_CANDIDATE,
                com.example.ykdsummer.fashion.domain.FashionRequestIntent.Entity.UNKNOWN,
                java.util.Set.of(), false, "", "RECOMMEND_EXTERNAL");

        assertThat(SpringAiChatCompletionsGateway.shouldPrepareMultiAgent(
                true, true, external, FashionTaskTriage.classify(external, routePlan(
                        "RECOMMEND_OUTFIT", "EXTERNAL_CANDIDATE",
                        List.of("find_external_outfits"), List.of())))).isFalse();
        assertThat(SpringAiChatCompletionsGateway.shouldPrepareMultiAgent(
                true, true, external, FashionTaskTriage.classify(external, routePlan(
                        "RECOMMEND_OUTFIT", "EXTERNAL_CANDIDATE",
                        List.of("find_external_outfits"), List.of())))).isFalse();
    }

    @Test
    void keepsConfiguredReasoningForRequiredToolOnOtherModels() {
        AiProperties properties = new AiProperties();
        properties.setModel("gpt-5.6-sol");
        properties.setReasoningEffort("high");
        SpringAiChatCompletionsGateway gateway = promptGateway(properties);

        OpenAiChatOptions options = (OpenAiChatOptions) gateway
                .buildPrompt(List.of(), "查看天气", 321, true)
                .getOptions();

        assertThat(options.getReasoningEffort()).isEqualTo("high");
        assertThat(options.getToolChoice()).isEqualTo("required");
    }

    @Test
    void serializesQwenRequiredToolPromptWithReasoningDisabled() throws IOException {
        AtomicReference<String> requestBody = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            requestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            sendJson(exchange, """
                    {"id":"tool-contract","object":"chat.completion","created":1,"model":"qwen3.7-plus",
                    "choices":[{"index":0,"message":{"role":"assistant","content":"已读取。"},"finish_reason":"stop"}]}
                    """);
        });
        server.start();

        try {
            AiProperties properties = new AiProperties();
            properties.setModel("qwen3.7-plus");
            properties.setReasoningEffort("medium");
            SpringAiChatCompletionsGateway gateway = promptGateway(properties);

            createModel(server).call(gateway.buildPrompt(List.of(), "看看我的衣柜有什么", 321, true));

            assertThat(requestBody.get())
                    .contains("\"reasoning_effort\":\"none\"")
                    .contains("\"tool_choice\":\"required\"")
                    .doesNotContain("\"reasoning_effort\":\"medium\"");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void scheduledAgentTaskDoesNotReceiveReminderManagementTools() throws IOException {
        AtomicReference<String> requestBody = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            requestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            sendJson(exchange, """
                    {"id":"scheduled-task","object":"chat.completion","created":1,"model":"gpt-5.6-sol",
                    "choices":[{"index":0,"message":{"role":"assistant","content":"已完成。"},"finish_reason":"stop"}],
                    "usage":{"prompt_tokens":10,"completion_tokens":2,"total_tokens":12}}
                    """);
        });
        server.start();

        try {
            ToolArtifactCollector collector = new ToolArtifactCollector();
            SpringAiChatCompletionsGateway gateway = new SpringAiChatCompletionsGateway(
                    createModel(server), new AiProperties(), new WeatherTools(mock(WeatherService.class)),
                    null, collector, AiTraceLogger.disabled());
            gateway.setReminderTools(new ReminderTools(mock(ReminderService.class), collector, AiTraceLogger.disabled()));
            gateway.setChinaTimeTools(new ChinaTimeTools(AiTraceLogger.disabled()));
            attachRoutePlanner(gateway, "[\"get_current_weather\",\"get_current_china_time\"]", false);

            try (ScheduledAgentExecutionContext.Scope ignored = ScheduledAgentExecutionContext.enter()) {
                assertThat(gateway.generate("user", List.of(), "现在执行定时任务").text()).isEqualTo("已完成。");
            }

            assertThat(requestBody.get()).contains("get_current_weather", "get_current_china_time");
            assertThat(requestBody.get()).doesNotContain("create_wechat_reminder", "create_scheduled_agent_task",
                    "list_wechat_reminders", "cancel_wechat_reminder");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void imageToolCallReportsTaskSubmissionWithoutReturningAnAttachment() throws IOException {
        byte[] png = {9, 8, 7, 6};
        AtomicInteger calls = new AtomicInteger();
        List<String> requestBodies = new CopyOnWriteArrayList<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            requestBodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            if (calls.incrementAndGet() == 1) {
                sendJson(exchange, """
                        {
                          "id":"chatcmpl_image_tool_request",
                          "object":"chat.completion",
                          "created":1,
                          "model":"gpt-5.6-sol",
                          "choices":[{"index":0,"message":{"role":"assistant","content":null,
                            "tool_calls":[{"id":"call_generate_image","type":"function","function":
                              {"name":"generate_image","arguments":"{\\\"prompt\\\":\\\"一只在草地上的小狗\\\"}"}}]},"finish_reason":"tool_calls"}],
                          "usage":{"prompt_tokens":20,"completion_tokens":8,"total_tokens":28}
                        }
                        """);
            } else {
                sendJson(exchange, """
                        {
                          "id":"chatcmpl_image_tool_result",
                          "object":"chat.completion",
                          "created":2,
                          "model":"gpt-5.6-sol",
                          "choices":[{"index":0,"message":{"role":"assistant","content":"图片已经为你生成。"},"finish_reason":"stop"}],
                          "usage":{"prompt_tokens":40,"completion_tokens":12,"total_tokens":52}
                        }
                        """);
            }
        });
        server.start();

        try {
            AiImageGenerationService imageService = mock(AiImageGenerationService.class);
            when(imageService.generate(eq("image-user"), anyString()))
                    .thenReturn(AiImageGenerationService.Result.image(png));
            LocalImageAssetStore failingStore = new LocalImageAssetStore() {
                @Override
                public StoredImage saveGenerated(String userId, String prompt, byte[] bytes, String remoteUrl) {
                    throw new IllegalStateException("OSS unavailable");
                }
            };
            ToolArtifactCollector collector = new ToolArtifactCollector();
            ImageTools imageTools = new ImageTools(imageService, failingStore, collector);
            SpringAiChatCompletionsGateway gateway = new SpringAiChatCompletionsGateway(
                    createModel(server), new AiProperties(), new WeatherTools(mock(WeatherService.class)),
                    imageTools, collector, AiTraceLogger.disabled());
            attachRoutePlanner(gateway, "[\"generate_image\"]", true);

            LlmGateway.ModelReply reply = gateway.generate(
                    "image-user", List.of(), "给我生成一张小狗图片");

            assertThat(reply.text()).contains("图片任务已提交后台执行", "任务编号", "执行中");
            assertThat(reply.artifacts()).isEmpty();
            assertThat(calls).hasValue(1);
            assertThat(requestBodies.get(0)).contains("generate_image", "给我生成一张小狗图片");
            verify(imageService).generate(eq("image-user"), anyString());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void executesToolCallAndSendsToolResultBackToCompletions() throws IOException {
        AtomicInteger calls = new AtomicInteger();
        List<String> requestBodies = new CopyOnWriteArrayList<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            requestBodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            if (calls.incrementAndGet() == 1) {
                sendJson(exchange, """
                        {
                          "id":"chatcmpl_tool_request",
                          "object":"chat.completion",
                          "created":1,
                          "model":"gpt-5.6-sol",
                          "choices":[{
                            "index":0,
                            "message":{
                              "role":"assistant",
                              "content":null,
                              "tool_calls":[{
                                "id":"call_weather",
                                "type":"function",
                                "function":{
                                  "name":"get_current_weather",
                                  "arguments":"{\\\"city\\\":\\\"杭州\\\"}"
                                }
                              }]
                            },
                            "finish_reason":"tool_calls"
                          }],
                          "usage":{"prompt_tokens":20,"completion_tokens":8,"total_tokens":28}
                        }
                        """);
            } else {
                sendJson(exchange, """
                        {
                          "id":"chatcmpl_tool_result",
                          "object":"chat.completion",
                          "created":2,
                          "model":"gpt-5.6-sol",
                          "choices":[{
                            "index":0,
                            "message":{"role":"assistant","content":"杭州现在小雨，26℃，湿度95%。"},
                            "finish_reason":"stop"
                          }],
                          "usage":{"prompt_tokens":40,"completion_tokens":12,"total_tokens":52}
                        }
                        """);
            }
        });
        server.start();

        try {
            OpenAiChatModel model = createModel(server);
            AiProperties properties = new AiProperties();
            properties.setModel("gpt-5.6-sol");
            WeatherService weatherService = mock(WeatherService.class);
            when(weatherService.getCurrentWeather("杭州")).thenReturn(new WeatherInfo(
                    "浙江省", "杭州市", "小雨", 26,
                    "西南风", "2级", 95, "5 分钟前发布"
            ));
            SpringAiChatCompletionsGateway gateway = new SpringAiChatCompletionsGateway(
                    model, properties, new WeatherTools(weatherService)
            );
            attachRoutePlanner(gateway, "[\"get_current_weather\"]", false);

            LlmGateway.ModelReply reply = gateway.generate(List.of(), "杭州现在天气怎么样？");

            assertThat(reply.text()).isEqualTo("杭州现在小雨，26℃，湿度95%。");
            assertThat(reply.protocol()).isEqualTo("chat-completions");
            // Spring AI 会把工具调用前、后的两次模型请求 usage 汇总为本轮总用量：28 + 52 = 80。
            assertThat(reply.usage()).isEqualTo(AiModelUsage.reported(60, 20, 80));
            assertThat(calls).hasValue(2);
            assertThat(requestBodies.get(0)).contains("get_current_weather", "杭州现在天气怎么样");
            assertThat(requestBodies.get(1))
                    .contains("\"role\":\"tool\"")
                    .contains("call_weather")
                    .contains("杭州市", "小雨", "temperatureCelsius");
            verify(weatherService).getCurrentWeather("杭州");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void sendsSystemHistoryAndUserMessagesToChatCompletions() throws IOException {
        AtomicReference<String> requestPath = new AtomicReference<>();
        AtomicReference<String> requestBody = new AtomicReference<>();
        AtomicReference<String> authorization = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions",
                exchange -> respond(exchange, requestPath, requestBody, authorization));
        server.start();

        try {
            OpenAiChatModel model = createModel(server);
            AiProperties properties = new AiProperties();
            properties.setModel("gpt-5.6-sol");
            properties.setMaxCompletionTokens(321);
            ToolArtifactCollector collector = new ToolArtifactCollector();
            TtsVoiceSelectionService voices = mock(TtsVoiceSelectionService.class);
            ConversationMemoryTools memoryTools = new ConversationMemoryTools(
                    new AiChatService(properties, (history, prompt, images, files) -> new LlmGateway.ModelReply("", "test")),
                    new FileSessionService(), new LocalImageAssetStore(), new LocalDocumentAssetStore(), collector
            );
            ImageTaskStatusStore taskStore = new ImageTaskStatusStore();
            ImageTools imageTools = new ImageTools(mock(AiImageGenerationService.class), mock(LocalImageAssetStore.class),
                    collector, ImageInspectionService.unavailable(), taskStore, AiTraceLogger.disabled());
            SpringAiChatCompletionsGateway gateway = new SpringAiChatCompletionsGateway(
                    model,
                    properties,
                    new WeatherTools(mock(WeatherService.class)),
                    imageTools,
                    collector,
                    new SpeechTools(mock(TextToSpeechService.class), voices, collector),
                    new VoiceSettingsTools(voices, collector),
                    new DocumentTools(new LocalDocumentAssetStore(), new DocumentTextExtractor(), collector),
                    new FileProductionTools(new LocalDocumentAssetStore(), collector),
                    memoryTools,
                    new AssetManagementTools(new LocalImageAssetStore(), new LocalDocumentAssetStore(), collector),
                    new ImageTaskStatusTools(taskStore, imageTools, collector),
                    AiTraceLogger.disabled()
            );
            gateway.setFashionTools(new FashionTools(mock(FashionCoreService.class), collector, AiTraceLogger.disabled()));
            gateway.setFashionPersonTemplateTools(new FashionPersonTemplateTools(
                    mock(FashionPersonTemplateService.class), collector, AiTraceLogger.disabled()));
            gateway.setFashionWardrobeIntakeTools(new FashionWardrobeIntakeTools(
                    mock(FashionWardrobeIngestionService.class), collector, AiTraceLogger.disabled()));
            attachRoutePlanner(gateway, "[]", false);

            LlmGateway.ModelReply reply = gateway.generate(
                    "chat-user",
                    List.of(
                            new ConversationMessage(ConversationMessage.Role.USER, "上一问"),
                            new ConversationMessage(ConversationMessage.Role.ASSISTANT, "上一答")
                    ),
                    "这次直接说重点",
                    new AiRequestBudget(AiRequestBudget.TaskClass.STANDARD, 777, 200, 977)
            );

            assertThat(reply.text()).isEqualTo("收到，直接说重点。");
            assertThat(reply.model()).isEqualTo("gpt-5.6-sol");
            assertThat(requestPath.get()).isEqualTo("/v1/chat/completions");
            assertThat(authorization.get()).isEqualTo("Bearer test-only");
            assertThat(requestBody.get())
                    .contains("\"model\":\"gpt-5.6-sol\"")
                    .contains("\"store\":false")
                    .contains("\"max_completion_tokens\":777")
                    .doesNotContain("synthesize_speech", "set_voice", "create_document", "produce_file",
                            "clear_current_memory", "list_recent_assets", "get_running_tasks", "search_web",
                            "feishu_", "get_bilibili_user", "get_steam_user")
                    .contains("\"role\":\"system\"")
                    .contains("你是 AI 穿搭助手")
                    .contains("上一问", "上一答", "这次直接说重点");
        } finally {
            server.stop(0);
        }
    }

    private static OpenAiChatModel createModel(HttpServer server) {
        OpenAiApi api = OpenAiApi.builder()
                .baseUrl("http://127.0.0.1:" + server.getAddress().getPort())
                .apiKey("test-only")
                .completionsPath("/v1/chat/completions")
                .build();
        return OpenAiChatModel.builder()
                .openAiApi(api)
                .defaultOptions(OpenAiChatOptions.builder().model("default-model").build())
                .build();
    }

    static final class TemporaryImageAnalysisProbe {
        private final AtomicInteger invocations = new AtomicInteger();
        private final String result;

        TemporaryImageAnalysisProbe() {
            this("临时图片识别结果：识别到一件蓝色上衣。");
        }

        TemporaryImageAnalysisProbe(String result) {
            this.result = result;
        }

        @Tool(name = "analyze_image_garments", description = "只读临时识别当前上传图片中的服装")
        public String analyze() {
            invocations.incrementAndGet();
            return result;
        }

        AtomicInteger invocations() {
            return invocations;
        }
    }

    static final class InspectImageProbe {
        private final AtomicInteger invocations = new AtomicInteger();

        @Tool(name = "inspect_image", description = "只读检查当前图片的可见内容")
        public String inspect() {
            invocations.incrementAndGet();
            return "严格视觉观察结果：黑色短袖、翻领、前襟纽扣；材质和实际尺寸无法从图片确认。";
        }

        AtomicInteger invocations() {
            return invocations;
        }
    }

    static final class UnauthorizedSideEffectProbe {
        @Tool(name = "save_person_tryon_template", description = "写入用户人物模板")
        public String save() {
            throw new AssertionError("An unauthorized write tool must never execute");
        }
    }

    static final class PendingTemporaryChoiceProbe {
        private final AtomicInteger compositionOrdinal = new AtomicInteger();

        @Tool(name = "select_temporary_garment_candidate", description = "锁定用户已看到的临时搭配候选")
        public String select(@ToolParam(description = "用户看到的候选序号") int ordinal) {
            return "已锁定候选" + ordinal;
        }

        @Tool(name = "compose_temporary_garment_outfit_board", description = "拼接临时上传衣物和外部候选")
        public String compose(
                @ToolParam(required = false, description = "按上一轮候选顺序选择并拼接")
                Integer candidateOrdinal
        ) {
            compositionOrdinal.set(candidateOrdinal == null ? -1 : candidateOrdinal);
            return "工具返回：已完成临时衣物与候选拼接板。";
        }

        AtomicInteger compositionOrdinal() {
            return compositionOrdinal;
        }
    }

    private static HttpServer startSingleReplyServer(AtomicReference<String> requestBody, String reply)
            throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            requestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            sendJson(exchange, """
                    {"id":"shadow-route-main","object":"chat.completion","created":1,
                     "model":"gpt-5.6-sol","choices":[{"index":0,
                     "message":{"role":"assistant","content":"%s"},"finish_reason":"stop"}],
                     "usage":{"prompt_tokens":10,"completion_tokens":4,"total_tokens":14}}
                    """.formatted(reply));
        });
        server.start();
        return server;
    }

    private static void configureShadowPlanner(
            SpringAiChatCompletionsGateway gateway, LlmToolRoutePlanner planner
    ) {
        gateway.setLlmToolRoutePlanner(planner);
    }

    private static void attachRoutePlanner(
            SpringAiChatCompletionsGateway gateway,
            String toolsJson,
            boolean generateImage
    ) {
        ChatModel plannerModel = mock(ChatModel.class);
        String json = """
                {"decision":"ROUTE","intent":"","action":"","tools":%s,
                 "capabilityPackages":[],"references":[],"source":"UNSPECIFIED",
                 "targetSlot":"UNSPECIFIED","constraints":{"category":"","hard":[],"soft":[],"colors":[],"preserved":[],"garments":[]},
                 "steps":[],"generateImage":%s,"confidence":1.0,"question":"","experts":[]}
                """.formatted(toolsJson, generateImage);
        when(plannerModel.call(any(Prompt.class))).thenReturn(new ChatResponse(List.of(
                new Generation(new AssistantMessage(json)))));
        LlmToolRoutePlanner planner = new LlmToolRoutePlanner(
                plannerModel, new ObjectMapper(), java.time.Duration.ofSeconds(2),
                java.util.concurrent.Executors.newSingleThreadExecutor());
        gateway.setLlmToolRoutePlanner(planner);
    }

    private static LlmToolRoutePlanner.Plan routePlan(
            String intent,
            String source,
            List<String> tools,
            List<String> hardConstraints
    ) {
        List<LlmToolRoutePlanner.Step> steps = tools.stream()
                .map(tool -> new LlmToolRoutePlanner.Step(tool, tool, tool, List.of()))
                .toList();
        return new LlmToolRoutePlanner.Plan(
                LlmToolRoutePlanner.Decision.ROUTE,
                tools,
                "",
                intent,
                intent,
                java.util.Set.of(),
                List.of(),
                source,
                "UNSPECIFIED",
                new LlmToolRoutePlanner.Constraints(
                        "",
                        java.util.Set.copyOf(hardConstraints),
                        java.util.Set.of()),
                steps,
                false,
                1.0);
    }

    private static SpringAiChatCompletionsGateway promptGateway(AiProperties properties) {
        return new SpringAiChatCompletionsGateway(
                mock(OpenAiChatModel.class), properties, new WeatherTools(mock(WeatherService.class)));
    }

    private static void respond(
            HttpExchange exchange,
            AtomicReference<String> requestPath,
            AtomicReference<String> requestBody,
            AtomicReference<String> authorization
    ) throws IOException {
        requestPath.set(exchange.getRequestURI().getPath());
        requestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
        sendJson(exchange, """
                {
                  "id":"chatcmpl_test",
                  "object":"chat.completion",
                  "created":1,
                  "model":"gpt-5.6-sol",
                  "choices":[
                    {
                      "index":0,
                      "message":{"role":"assistant","content":"收到，直接说重点。"},
                      "finish_reason":"stop"
                    }
                  ],
                  "usage":{"prompt_tokens":20,"completion_tokens":8,"total_tokens":28}
                }
                """);
    }

    private static void sendJson(HttpExchange exchange, String json) throws IOException {
        byte[] response = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(200, response.length);
        exchange.getResponseBody().write(response);
        exchange.close();
    }
}
