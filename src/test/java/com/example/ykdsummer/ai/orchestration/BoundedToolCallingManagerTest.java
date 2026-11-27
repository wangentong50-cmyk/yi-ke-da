package com.example.ykdsummer.ai.orchestration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.ykdsummer.ai.config.AiProperties;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.model.tool.ToolExecutionResult;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.metadata.ToolMetadata;

class BoundedToolCallingManagerTest {
    @Test void aTerminalPreparationOutageKeepsItsReasonWithoutConsumingAnyCorrection(){
        var tools=ToolResponseMessage.builder().responses(List.of(new ToolResponseMessage.ToolResponse("id","search_quoted_companions",AgentRecovery.error("ORIGINAL_GARMENT_PREPARATION_UNAVAILABLE","originalGarment","原衣物外观核对暂不可用，条件已保留，请稍后重试。","STOP")))).build();
        var result=ToolExecutionResult.builder().conversationHistory(List.of(tools)).build();
        ToolExecutionResult stopped=org.springframework.test.util.ReflectionTestUtils.invokeMethod(BoundedToolCallingManager.class,"recover",result,"INVALID_ARGUMENTS");
        assertThat(stopped.returnDirect()).isTrue();
        assertThat(((ToolResponseMessage)stopped.conversationHistory().getLast()).getResponses().getFirst().responseData()).contains("外观核对暂不可用");
        assertThat(AgentExecutionBudgetHolder.current().orElseThrow().correctionsUsed()).isZero();
    }
    private AgentExecutionBudgetHolder.Scope requestScope;
    @org.junit.jupiter.api.BeforeEach void requestBudget(){requestScope=AgentExecutionBudgetHolder.open(new AgentExecutionBudget(8,8));}
    @org.junit.jupiter.api.AfterEach void closeRequestBudget(){requestScope.close();}
    private static ChatResponse emptyToolResponse(){return new ChatResponse(List.of(new Generation(new AssistantMessage(""))));}
    @Test void aWeatherReceiptCannotReplaceTheTerminalClothingResult(){
        var delegate=mock(ToolCallingManager.class);
        var weather=new ToolResponseMessage.ToolResponse("weather","get_current_weather","当前18℃");
        var search=new ToolResponseMessage.ToolResponse("search","search_fashion_products","已找到长裤 TEST-001");
        when(delegate.executeToolCalls(any(),any())).thenReturn(ToolExecutionResult.builder()
            .conversationHistory(List.of(ToolResponseMessage.builder().responses(List.of(weather,search)).build())).returnDirect(false).build());
        var w=mock(ToolCallback.class);when(w.getToolDefinition()).thenReturn(ToolDefinition.builder().name(weather.name()).description("weather").inputSchema("{}").build());when(w.getToolMetadata()).thenReturn(ToolMetadata.builder().returnDirect(false).build());
        var s=mock(ToolCallback.class);when(s.getToolDefinition()).thenReturn(ToolDefinition.builder().name(search.name()).description("search").inputSchema("{}").build());when(s.getToolMetadata()).thenReturn(ToolMetadata.builder().returnDirect(true).build());
        var prompt=new Prompt("查天气并找长裤",ToolCallingChatOptions.builder().toolCallbacks(List.of(w,s)).build());
        var calls=AssistantMessage.builder().content("").toolCalls(List.of(
            new AssistantMessage.ToolCall(weather.id(),"function",weather.name(),"{}"),new AssistantMessage.ToolCall(search.id(),"function",search.name(),"{}"))).build();
        var result=new BoundedToolCallingManager(delegate,new AiProperties()).executeToolCalls(prompt,new ChatResponse(List.of(new Generation(calls))));
        assertThat(result.returnDirect()).isTrue();
        assertThat(((ToolResponseMessage)result.conversationHistory().getLast()).getResponses()).containsExactly(search,weather);
        verify(delegate,times(1)).executeToolCalls(any(),any());
    }
    @Test
    void promotedWorkflowCanUseTheFifthToolRoundWithoutResettingBudget() {
        ToolCallingManager delegate = mock(ToolCallingManager.class);
        when(delegate.executeToolCalls(any(), any())).thenReturn(ToolExecutionResult.builder()
                .conversationHistory(List.of()).returnDirect(false).build());
        var manager = new BoundedToolCallingManager(delegate, new AiProperties());
        var budget = AgentExecutionBudget.forRequest("推荐两套并解释原因", List.of(), List.of());
        budget.ensureWorkflowCapacity(8, 8);
        try (var ignored = AgentExecutionBudgetHolder.open(budget)) {
            budget.tryReserveModelRequest();
            for (int i = 0; i < 5; i++) manager.executeToolCalls(mock(Prompt.class), emptyToolResponse());
            assertThat(budget.toolRoundsUsed()).isEqualTo(5);
            assertThat(budget.modelRequestsUsed()).isEqualTo(6);
        }
        verify(delegate, times(5)).executeToolCalls(any(), any());
    }

    @Test
    void shadowWriteReturnsTerminalBlockWithoutExecutingOrReservingRetry() {
        ToolCallingManager delegate = mock(ToolCallingManager.class);
        var manager = new BoundedToolCallingManager(delegate, new AiProperties());
        ToolCallback write = mock(ToolCallback.class);
        when(write.getToolDefinition()).thenReturn(ToolDefinition.builder()
                .name("confirm_wardrobe_candidate").description("confirm").inputSchema("{}").build());
        var prompt = new Prompt("确认", ToolCallingChatOptions.builder().toolCallbacks(List.of(write)).build());
        var response = new ChatResponse(List.of(new Generation(AssistantMessage.builder()
                .toolCalls(List.of(new AssistantMessage.ToolCall("1", "function", "confirm_wardrobe_candidate", "{}")))
                .build())));
        var budget = new AgentExecutionBudget(4, 4);
        try (var mode = AgentExecutionModeContext.openShadow(); var scope = AgentExecutionBudgetHolder.open(budget)) {
            var result = manager.executeToolCalls(prompt, response);
            assertThat(result.returnDirect()).isTrue();
            assertThat(budget.modelRequestsUsed()).isZero();
            assertThat(((ToolResponseMessage) result.conversationHistory().getLast())
                    .getResponses().getFirst().responseData()).contains("SHADOW_BLOCKED");
        }
        verify(delegate, times(0)).executeToolCalls(any(), any());
    }

    @Test
    void permitsFourToolPlanningRoundsThenStopsBeforeExecutingTheFifth() {
        // This case isolates the gateway-local cap; parent promotion is covered separately.
        requestScope.close();
        ToolCallingManager delegate = mock(ToolCallingManager.class);
        when(delegate.executeToolCalls(any(Prompt.class), any(ChatResponse.class)))
                .thenReturn(mock(ToolExecutionResult.class));
        AiProperties properties = new AiProperties();
        properties.setMaxAgentRounds(4);
        BoundedToolCallingManager manager = new BoundedToolCallingManager(delegate, properties);
        Prompt prompt = mock(Prompt.class);
        ChatResponse response = emptyToolResponse();

        for (int round = 0; round < 4; round++) {
            manager.executeToolCalls(prompt, response);
        }

        assertThatThrownBy(() -> manager.executeToolCalls(prompt, response))
                .isInstanceOf(AgentRoundLimitExceededException.class)
                .hasMessageContaining("4");
        verify(delegate, times(4)).executeToolCalls(prompt, response);

        manager.clearRequest();
        manager.executeToolCalls(prompt, response);
        verify(delegate, times(5)).executeToolCalls(prompt, response);
    }

    @Test
    void sharedParentBudgetStopsRoundsAcrossTwoGatewayExecutions() {
        ToolCallingManager delegate = mock(ToolCallingManager.class);
        when(delegate.executeToolCalls(any(Prompt.class), any(ChatResponse.class)))
                .thenReturn(mock(ToolExecutionResult.class));
        BoundedToolCallingManager manager = new BoundedToolCallingManager(delegate, new AiProperties());
        Prompt prompt = mock(Prompt.class);
        ChatResponse response = emptyToolResponse();

        try (AgentExecutionBudgetHolder.Scope ignored = AgentExecutionBudgetHolder.open(
                new AgentExecutionBudget(4, 2))) {
            manager.executeToolCalls(prompt, response);
            manager.clearRequest(); // simulate a nested/retried gateway execution
            manager.executeToolCalls(prompt, response);

            assertThatThrownBy(() -> manager.executeToolCalls(prompt, response))
                    .isInstanceOf(AgentRoundLimitExceededException.class)
                    .hasMessageContaining("2");
        }

        verify(delegate, times(2)).executeToolCalls(prompt, response);
    }

    @Test
    void sharedParentModelBudgetDeliversTheCompletedToolResultWithoutContinuation() {
        ToolCallingManager delegate = mock(ToolCallingManager.class);
        when(delegate.executeToolCalls(any(Prompt.class), any(ChatResponse.class)))
                .thenReturn(mock(ToolExecutionResult.class));
        BoundedToolCallingManager manager = new BoundedToolCallingManager(delegate, new AiProperties());
        Prompt prompt = mock(Prompt.class);
        ChatResponse response = emptyToolResponse();

        try (AgentExecutionBudgetHolder.Scope ignored = AgentExecutionBudgetHolder.open(
                new AgentExecutionBudget(1, 4))) {
            assertThat(AgentExecutionBudgetHolder.tryReserveModelRequest()).isTrue();

            ToolExecutionResult result = manager.executeToolCalls(prompt, response);

            assertThat(result.returnDirect()).isTrue();
        }

        // The tool round completed, and the result is delivered directly because the next model request is blocked.
        verify(delegate).executeToolCalls(prompt, response);
    }

    @Test
    void childTaskBudgetAlsoBoundsToolContinuationRequests() {
        ToolCallingManager delegate = mock(ToolCallingManager.class);
        ToolExecutionResult first = ToolExecutionResult.builder()
                .conversationHistory(List.of(new org.springframework.ai.chat.messages.UserMessage("first")))
                .returnDirect(false)
                .build();
        ToolExecutionResult second = ToolExecutionResult.builder()
                .conversationHistory(List.of(new org.springframework.ai.chat.messages.UserMessage("second")))
                .returnDirect(false)
                .build();
        when(delegate.executeToolCalls(any(Prompt.class), any(ChatResponse.class)))
                .thenReturn(first, second);
        BoundedToolCallingManager manager = new BoundedToolCallingManager(delegate, new AiProperties());
        Prompt prompt = mock(Prompt.class);
        ChatResponse response = emptyToolResponse();

        try (AgentExecutionBudgetHolder.Scope parent = AgentExecutionBudgetHolder.open(
                new AgentExecutionBudget(4, 4));
             AgentExecutionBudgetHolder.TaskScope child = AgentExecutionBudgetHolder.openTaskBudget(2, 4)) {
            // The initial child model request has already been admitted.
            assertThat(AgentExecutionBudgetHolder.tryReserveTaskModelRequest()).isTrue();
            assertThat(AgentExecutionBudgetHolder.tryReserveModelRequest()).isTrue();

            ToolExecutionResult continued = manager.executeToolCalls(prompt, response);
            ToolExecutionResult stopped = manager.executeToolCalls(prompt, response);

            assertThat(continued.returnDirect()).isFalse();
            assertThat(stopped.returnDirect()).isTrue();
        }
        verify(delegate, times(2)).executeToolCalls(prompt, response);
    }

    @Test
    void returnsAResponseForEveryToolCallWhenOneToolIsOutsideTheRoute() {
        ToolCallingManager delegate = mock(ToolCallingManager.class);
        BoundedToolCallingManager manager = new BoundedToolCallingManager(delegate, new AiProperties());
        ToolCallback allowed = mock(ToolCallback.class);
        ToolDefinition definition = mock(ToolDefinition.class);
        when(allowed.getToolDefinition()).thenReturn(definition);
        when(definition.name()).thenReturn("get_current_weather");
        Prompt prompt = new Prompt("用户请求", ToolCallingChatOptions.builder()
                .toolCallbacks(List.of(allowed)).build());
        AssistantMessage assistant = AssistantMessage.builder()
                .content("")
                .toolCalls(List.of(
                        new AssistantMessage.ToolCall("allowed-1", "function", "get_current_weather", "{}"),
                        new AssistantMessage.ToolCall("blocked-1", "function", "confirm_wardrobe_candidate", "{}")))
                .build();

        ToolExecutionResult result = manager.executeToolCalls(
                prompt, new ChatResponse(List.of(new Generation(assistant))));

        ToolResponseMessage responseMessage =
                (ToolResponseMessage) result.conversationHistory().getLast();
        assertThat(responseMessage.getResponses()).hasSize(2);
        assertThat(responseMessage.getResponses()).extracting(ToolResponseMessage.ToolResponse::id)
                .containsExactly("allowed-1", "blocked-1");
        assertThat(responseMessage.getResponses().getFirst().responseData())
                .contains("整批工具调用已取消");
        assertThat(responseMessage.getResponses().getLast().responseData())
                .contains("不在本轮允许范围内");
        verify(delegate, times(0)).executeToolCalls(any(Prompt.class), any(ChatResponse.class));
    }

    @Test
    void respectsReturnDirectFromTheUnderlyingToolManager() {
        ToolCallingManager delegate = mock(ToolCallingManager.class);
        ToolExecutionResult delegated = ToolExecutionResult.builder()
                .conversationHistory(List.of(new org.springframework.ai.chat.messages.UserMessage("工具结果")))
                .returnDirect(true)
                .build();
        when(delegate.executeToolCalls(any(Prompt.class), any(ChatResponse.class))).thenReturn(delegated);
        BoundedToolCallingManager manager = new BoundedToolCallingManager(delegate, new AiProperties());

        ToolExecutionResult result = manager.executeToolCalls(mock(Prompt.class), emptyToolResponse());

        assertThat(result).isSameAs(delegated);
    }

    @Test
    void returnsCorrectionWhenModelRequestsToolOutsideCurrentRoute() {
        ToolCallingManager delegate = mock(ToolCallingManager.class);
        AiProperties properties = new AiProperties();
        BoundedToolCallingManager manager = new BoundedToolCallingManager(delegate, properties);
        ToolCallback allowed = mock(ToolCallback.class);
        ToolDefinition definition = mock(ToolDefinition.class);
        when(allowed.getToolDefinition()).thenReturn(definition);
        when(definition.name()).thenReturn("search_wardrobe");
        ToolCallingChatOptions options = ToolCallingChatOptions.builder()
                .toolCallbacks(List.of(allowed))
                .build();
        Prompt prompt = new Prompt("用户请求", options);
        AssistantMessage assistant = AssistantMessage.builder()
                .content("")
                .toolCalls(List.of(new AssistantMessage.ToolCall(
                        "call-1", "function", "show_selected_outfit_board", "{}")))
                .build();
        ChatResponse response = new ChatResponse(List.of(new Generation(assistant)));

        ToolExecutionResult result = manager.executeToolCalls(prompt, response);

        assertThat(result.conversationHistory()).hasSize(3);
        assertThat(result.conversationHistory().get(2)).isInstanceOf(ToolResponseMessage.class);
        assertThat(((ToolResponseMessage) result.conversationHistory().get(2))
                .getResponses().getFirst().responseData())
                .contains("不在本轮允许范围内")
                .contains("search_wardrobe");
        verify(delegate, times(0)).executeToolCalls(any(Prompt.class), any(ChatResponse.class));
    }

    @Test
    void rejectsEveryToolCallWhenCurrentRouteAllowsNoTools() {
        ToolCallingManager delegate = mock(ToolCallingManager.class);
        AiProperties properties = new AiProperties();
        BoundedToolCallingManager manager = new BoundedToolCallingManager(delegate, properties);
        Prompt prompt = new Prompt("用户请求", ToolCallingChatOptions.builder()
                .toolCallbacks(List.of())
                .build());
        AssistantMessage assistant = AssistantMessage.builder()
                .content("")
                .toolCalls(List.of(new AssistantMessage.ToolCall(
                        "call-1", "function", "confirm_wardrobe_candidate", "{}")))
                .build();

        ToolExecutionResult result = manager.executeToolCalls(
                prompt, new ChatResponse(List.of(new Generation(assistant))));

        assertThat(result.conversationHistory()).hasSize(3);
        assertThat(((ToolResponseMessage) result.conversationHistory().get(2))
                .getResponses().getFirst().responseData())
                .contains("本轮不允许调用任何工具")
                .contains("未执行");
        verify(delegate, times(0)).executeToolCalls(any(Prompt.class), any(ChatResponse.class));
    }

    @Test
    void forcesDirectReturnWhenAWeatherCallSharesARoundWithATerminalTool() {
        ToolCallingManager delegate = mock(ToolCallingManager.class);
        ToolExecutionResult delegatedResult = ToolExecutionResult.builder()
                .conversationHistory(List.of(new org.springframework.ai.chat.messages.UserMessage("用户请求")))
                .returnDirect(false)
                .build();
        when(delegate.executeToolCalls(any(Prompt.class), any(ChatResponse.class))).thenReturn(delegatedResult);
        AiProperties properties = new AiProperties();
        BoundedToolCallingManager manager = new BoundedToolCallingManager(delegate, properties);

        ToolCallback weather = mock(ToolCallback.class);
        ToolDefinition weatherDefinition = mock(ToolDefinition.class);
        when(weather.getToolDefinition()).thenReturn(weatherDefinition);
        when(weatherDefinition.name()).thenReturn("get_current_weather");
        when(weather.getToolMetadata()).thenReturn(ToolMetadata.builder().returnDirect(false).build());

        ToolCallback recommendation = mock(ToolCallback.class);
        ToolDefinition recommendationDefinition = mock(ToolDefinition.class);
        when(recommendation.getToolDefinition()).thenReturn(recommendationDefinition);
        when(recommendationDefinition.name()).thenReturn("recommend_outfits_from_wardrobe");
        when(recommendation.getToolMetadata()).thenReturn(ToolMetadata.builder().returnDirect(true).build());

        Prompt prompt = new Prompt("用户请求", ToolCallingChatOptions.builder()
                .toolCallbacks(List.of(weather, recommendation)).build());
        AssistantMessage assistant = AssistantMessage.builder()
                .content("")
                .toolCalls(List.of(
                        new AssistantMessage.ToolCall("weather-1", "function", "get_current_weather", "{}"),
                        new AssistantMessage.ToolCall("recommendation-1", "function",
                                "recommend_outfits_from_wardrobe", "{}")))
                .build();

        ToolExecutionResult result = manager.executeToolCalls(
                prompt, new ChatResponse(List.of(new Generation(assistant))));

        assertThat(result.returnDirect()).isTrue();
        verify(delegate).executeToolCalls(any(Prompt.class), any(ChatResponse.class));
    }
}
