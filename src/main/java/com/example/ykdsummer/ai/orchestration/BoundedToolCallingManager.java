package com.example.ykdsummer.ai.orchestration;

import com.example.ykdsummer.ai.config.AiProperties;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.model.tool.ToolExecutionResult;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;

/**
 * Limits Agent planning rounds, not the number of tools in one model response.
 * Spring AI invokes {@link #executeToolCalls(Prompt, ChatResponse)} once after each model response that
 * contains one or more tool calls, so this is the correct boundary for a round limit.
 */
public final class BoundedToolCallingManager implements ToolCallingManager {
    private final ToolCallingManager delegate;
    private final AiProperties properties;
    private AgentPlanStore plans;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void setPlans(AgentPlanStore value){plans=value;}
    private final ThreadLocal<Integer> rounds = ThreadLocal.withInitial(() -> 0);

    public BoundedToolCallingManager(ToolCallingManager delegate, AiProperties properties) {
        this.delegate = delegate;
        this.properties = properties;
    }

    @Override
    public List<ToolDefinition> resolveToolDefinitions(ToolCallingChatOptions chatOptions) {
        return delegate.resolveToolDefinitions(chatOptions);
    }

    @Override
    public ToolExecutionResult executeToolCalls(Prompt prompt, ChatResponse chatResponse) {
        if(plans!=null)plans.ensureExecutionBudget();
        if (!AgentExecutionBudgetHolder.tryReserveTaskToolRound()) {
            throw new AgentRoundLimitExceededException(properties.getMaxAgentRounds());
        }
        if (!AgentExecutionBudgetHolder.tryReserveToolRound()) {
            AgentExecutionBudgetHolder.current().ifPresent(budget ->
                    throwSharedRoundLimit(budget.maxToolRounds()));
        }
        int nextRound = rounds.get() + 1;
        int maxRounds = AgentExecutionBudgetHolder.current()
                .map(budget -> Math.max(properties.getMaxAgentRounds(), budget.maxToolRounds()))
                .orElse(properties.getMaxAgentRounds());
        if (nextRound > maxRounds) {
            throw new AgentRoundLimitExceededException(maxRounds);
        }
        rounds.set(nextRound);
        var mixed=rejectMixedControl(prompt,chatResponse);
        if(mixed!=null)return recover(mixed,"MIXED_CONTROL_BATCH");
        ToolExecutionResult correction = rejectUnauthorizedToolCalls(prompt, chatResponse);
        if (correction != null) {
            return recover(correction,"UNAUTHORIZED_TOOL");
        }
        ToolExecutionResult shadowBlock = rejectShadowSideEffects(prompt, chatResponse);
        if (shadowBlock != null) {
            // Retrying cannot make a prohibited write legal; return the refusal once.
            return asDirectResult(shadowBlock);
        }
        var calls=chatResponse.getResult().getOutput().getToolCalls();
        AgentReplanControl.beforeBusinessTools(calls==null?List.of():calls.stream().map(AssistantMessage.ToolCall::name).toList());
        ToolExecutionResult result = delegate.executeToolCalls(prompt, chatResponse);
        if(hasCorrectableError(result)){
            if(requestExplicitCapabilityRepair(result))return asDirectResult(result);
            return recover(result,"INVALID_ARGUMENTS");
        }
        if(needsPhotoConfirmation(result))return asDirectResult(result);
        if (containsDirectToolCall(prompt, chatResponse) || result.returnDirect()) {
            // Spring AI combines returnDirect across every call in one model response.
            // A weather lookup followed by a terminal fashion tool would otherwise turn
            // the whole round into a non-terminal response and invite the model to repeat it.
            var ordered=terminalResultsFirst(prompt,result);
            return ordered.returnDirect() ? ordered : asDirectResult(ordered);
        }
        // Spring AI will issue another model request after this tool round. Reserve that
        // request here so an inner continuation cannot bypass the parent request budget.
        return reserveOrReturnDirect(result);
    }

    private ToolExecutionResult rejectMixedControl(Prompt prompt,ChatResponse response){
        if(response==null||response.getResult()==null||response.getResult().getOutput()==null)return null;
        var assistant=response.getResult().getOutput();var calls=assistant.getToolCalls();
        if(calls==null||calls.size()<2||calls.stream().noneMatch(c->AgentReplanControl.TOOL.equals(c.name())||"review_temporary_garment_photo".equals(c.name())))return null;
        var history=new ArrayList<Message>(prompt.getInstructions());history.add(assistant);
        history.add(ToolResponseMessage.builder().responses(calls.stream().map(c->new ToolResponseMessage.ToolResponse(c.id(),c.name(),AgentRecovery.error("MIXED_CONTROL_BATCH","tools","重规划或原图复查须单独调用，本批所有工具均未执行","REPAIR_ARGUMENTS"))).toList()).build());
        return ToolExecutionResult.builder().conversationHistory(history).build();
    }
    private static boolean hasCorrectableError(ToolExecutionResult result){
        var history=result.conversationHistory();
        if(history.isEmpty()||!(history.getLast() instanceof ToolResponseMessage tools))return false;
        for(var response:tools.getResponses())try{
            var n=toolJson(response.responseData());
            if(n!=null&&n.isObject()&&n.hasNonNull("error")&&n.has("executed")&&!n.path("executed").asBoolean(true))return true;
        }catch(Exception ignored){/* Successful plain-text tool replies are not contract errors. */}
        return false;
    }
    private static boolean requestExplicitCapabilityRepair(ToolExecutionResult result){
        var history=result.conversationHistory();
        if(history.isEmpty()||!(history.getLast() instanceof ToolResponseMessage tools))return false;
        for(var r:tools.getResponses()){
            var n=toolJson(r.responseData());
            if(n!=null&&n.isObject()&&n.hasNonNull("error")&&n.has("executed")&&!n.path("executed").asBoolean(true)
                    &&n.path("recovery").asText().equals("REQUEST_REPLAN")
                    &&AgentReplanControl.requestFromToolFeedback(r.name(),n.path("error").asText(),n.path("message").asText()))return true;
        }
        return false;
    }
    private static com.fasterxml.jackson.databind.JsonNode toolJson(String value){
        try{var json=new com.fasterxml.jackson.databind.ObjectMapper();var n=json.readTree(value);for(int i=0;i<2&&n!=null&&n.isTextual();i++)n=json.readTree(n.asText());return n;}catch(Exception invalid){return null;}
    }
    private static boolean notExecuted(ToolResponseMessage.ToolResponse response){var n=toolJson(response.responseData());return n!=null&&n.isObject()&&n.has("executed")&&!n.path("executed").asBoolean(true);}
    private static boolean needsPhotoConfirmation(ToolExecutionResult result){
        return !result.conversationHistory().isEmpty()&&result.conversationHistory().getLast() instanceof ToolResponseMessage tools&&tools.getResponses().stream().anyMatch(r->{var n=toolJson(r.responseData());return r.name().equals("review_temporary_garment_photo")&&n!=null&&n.path("status").asText().equals("NEEDS_CONFIRMATION");});
    }
    private static ToolExecutionResult recover(ToolExecutionResult result,String code){
        var history=result.conversationHistory();
        String detail=history.isEmpty()?code:history.getLast().toString();
        boolean stop=false;
        if(!history.isEmpty()&&history.getLast() instanceof ToolResponseMessage tools){
            detail=tools.getResponses().stream().map(r->r.name()+"|"+r.responseData()).sorted().collect(Collectors.joining("\n"));
            stop=tools.getResponses().stream().anyMatch(r->{var n=toolJson(r.responseData());return n!=null&&n.path("recovery").asText().equals("STOP");});
            stop|=tools.getResponses().stream().anyMatch(r->!notExecuted(r)&&AgentToolCatalog.find(r.name()).map(d->d.risk()!=AgentToolCatalog.Risk.READ_ONLY).orElse(false));
        }
        if(!stop&&AgentRecovery.reserve("MAIN_TOOL",code,detail,false)){
            var continuation=ToolExecutionResult.builder().conversationHistory(history).returnDirect(false).build();
            try{reserveFollowUpModelRequest();return continuation;}catch(AgentRoundLimitExceededException exhausted){/* Deliver a safe terminal reply below. */}
        }
        var safe=new ArrayList<Message>(history);
        if(!safe.isEmpty()&&safe.getLast() instanceof ToolResponseMessage tools){
            // Keep successful responses in a mixed batch; never replay their side effects.
            safe.set(safe.size()-1,ToolResponseMessage.builder().responses(tools.getResponses().stream().map(r->
                notExecuted(r)||code.equals("UNAUTHORIZED_TOOL")
                    ?new ToolResponseMessage.ToolResponse(r.id(),r.name(),terminalErrorMessage(r)):r).toList()).build());
        }
        return ToolExecutionResult.builder().conversationHistory(safe).returnDirect(true).build();
    }

    private static String terminalErrorMessage(ToolResponseMessage.ToolResponse response){
        var value=toolJson(response.responseData());
        if(value!=null&&value.path("recovery").asText().equals("STOP")&&!value.path("message").asText().isBlank())return value.path("message").asText();
        return AgentRecovery.stopped();
    }

    private static ToolExecutionResult reserveOrReturnDirect(ToolExecutionResult result) {
        try {
            reserveFollowUpModelRequest();
            return result;
        } catch (AgentRoundLimitExceededException exhausted) {
            // The tool already ran. Deliver its authoritative result directly instead of
            // discarding artifacts and reporting the whole request as a failure.
            return asDirectResult(result);
        }
    }

    private static ToolExecutionResult asDirectResult(ToolExecutionResult result) {
        var history=new ArrayList<Message>(result.conversationHistory());
        if(!history.isEmpty()&&history.getLast() instanceof ToolResponseMessage tools)
            history.set(history.size()-1,ToolResponseMessage.builder().responses(tools.getResponses().stream().map(r->{
                if(!r.name().equals("review_temporary_garment_photo"))return r;
                var n=toolJson(r.responseData());
                return new ToolResponseMessage.ToolResponse(r.id(),r.name(),n!=null&&n.path("status").asText().equals("NEEDS_CONFIRMATION")
                    ?"自动复核后还有衣物属性不确定，请确认照片卡片中的剩余选项；你的搭配条件已保留。"
                    :"已保留复核后的衣物资料，这次检索尚未完成，可以按原条件继续。");
            }).toList()).build());
        return ToolExecutionResult.builder()
                .conversationHistory(history)
                .returnDirect(true)
                .build();
    }

    /** Spring AI turns direct tool responses into generations in response order. Keep the business
     * result first so extractText cannot deliver a weather receipt instead of the successful search.
     * Execution order and all response IDs/data remain untouched. */
    private static ToolExecutionResult terminalResultsFirst(Prompt prompt,ToolExecutionResult result){
        if(!(prompt.getOptions() instanceof ToolCallingChatOptions options)||options.getToolCallbacks()==null)return result;
        var terminal=options.getToolCallbacks().stream().filter(c->c.getToolDefinition()!=null)
            .filter(c->c.getToolMetadata()!=null&&c.getToolMetadata().returnDirect()
                ||AgentToolCatalog.find(c.getToolDefinition().name()).map(AgentToolCatalog.Definition::routeTerminal).orElse(false))
            .map(c->c.getToolDefinition().name()).collect(Collectors.toSet());
        var history=new ArrayList<Message>(result.conversationHistory());
        if(terminal.isEmpty()||history.isEmpty()||!(history.getLast() instanceof ToolResponseMessage tools))return result;
        var responses=tools.getResponses().stream().sorted(java.util.Comparator.comparingInt(r->terminal.contains(r.name())?0:1)).toList();
        history.set(history.size()-1,ToolResponseMessage.builder().responses(responses).build());
        return ToolExecutionResult.builder().conversationHistory(history).returnDirect(result.returnDirect()).build();
    }

    private static void reserveFollowUpModelRequest() {
        if (!AgentExecutionBudgetHolder.tryReserveTaskModelRequest()) {
            throw new AgentRoundLimitExceededException(
                    AgentExecutionBudgetHolder.taskModelRequestLimit());
        }
        if (AgentExecutionBudgetHolder.tryReserveModelRequest()) return;
        throw new AgentRoundLimitExceededException(AgentExecutionBudgetHolder.current()
                .map(AgentExecutionBudget::maxModelRequests).orElse(0));
    }

    private static void throwSharedRoundLimit(int maxRounds) {
        throw new AgentRoundLimitExceededException(maxRounds);
    }

    private boolean containsDirectToolCall(Prompt prompt, ChatResponse response) {
        if (prompt == null || response == null || response.getResult() == null
                || response.getResult().getOutput() == null
                || !(prompt.getOptions() instanceof ToolCallingChatOptions options)) {
            return false;
        }
        Set<String> directTools = (options.getToolCallbacks() == null ? List.<ToolCallback>of()
                : options.getToolCallbacks()).stream()
                .filter(callback -> callback != null && callback.getToolDefinition() != null
                        && callback.getToolMetadata() != null && callback.getToolMetadata().returnDirect())
                .map(callback -> callback.getToolDefinition().name())
                .filter(name -> name != null && !name.isBlank())
                .collect(Collectors.toSet());
        List<AssistantMessage.ToolCall> toolCalls = response.getResult().getOutput().getToolCalls();
        return !directTools.isEmpty() && toolCalls != null && toolCalls.stream()
                .anyMatch(call -> call != null && directTools.contains(call.name()));
    }

    /**
     * Some providers copy a tool name from the global system prompt even when that tool was
     * intentionally removed from this turn's route. Returning a normal tool response lets the
     * model correct itself without executing an operation outside the current source boundary.
     */
    private ToolExecutionResult rejectUnauthorizedToolCalls(Prompt prompt, ChatResponse response) {
        if (prompt == null || response == null || response.getResult() == null
                || response.getResult().getOutput() == null) {
            return null;
        }
        AssistantMessage assistant = response.getResult().getOutput();
        List<AssistantMessage.ToolCall> toolCalls = assistant.getToolCalls();
        Set<String> allowed = allowedToolNames(prompt);
        if (toolCalls == null || toolCalls.isEmpty()) {
            return null;
        }
        List<AssistantMessage.ToolCall> unauthorized = toolCalls.stream()
                .filter(call -> call != null && !allowed.contains(call.name()))
                .toList();
        if (unauthorized.isEmpty()) {
            return null;
        }
        String correction = allowed.isEmpty()
                ? "本轮不允许调用任何工具，该工具未执行。请直接回答用户或说明当前能力不可用。"
                : "该工具不在本轮允许范围内，未执行。请只使用当前允许工具："
                        + allowed.stream().sorted().collect(Collectors.joining(", "));
        List<ToolResponseMessage.ToolResponse> responses = toolCalls.stream()
                .filter(java.util.Objects::nonNull)
                .map(call -> new ToolResponseMessage.ToolResponse(
                        call.id(), call.name(), allowed.contains(call.name())
                                ? "本轮包含未授权工具，整批工具调用已取消；该工具本轮未执行。请重新发起允许的工具调用。"
                                : AgentRecovery.error("UNAUTHORIZED_TOOL","tool",correction,"REQUEST_REPLAN_OR_REPAIR")))
                .toList();
        List<Message> conversation = new ArrayList<>(prompt.getInstructions());
        conversation.add(assistant);
        conversation.add(ToolResponseMessage.builder().responses(responses).build());
        return ToolExecutionResult.builder().conversationHistory(conversation).build();
    }

    /** Shadow replay is enforced at the common dispatch boundary, including children. */
    private ToolExecutionResult rejectShadowSideEffects(Prompt prompt, ChatResponse response) {
        if (!AgentExecutionModeContext.shadowReadOnly() || response == null
                || response.getResult() == null || response.getResult().getOutput() == null) {
            return null;
        }
        List<AssistantMessage.ToolCall> toolCalls = response.getResult().getOutput().getToolCalls();
        if (toolCalls == null || toolCalls.isEmpty()) return null;
        boolean containsSideEffect = toolCalls.stream().filter(java.util.Objects::nonNull)
                .map(AssistantMessage.ToolCall::name)
                .anyMatch(name -> AgentToolCatalog.find(name)
                        .map(definition -> definition.risk() != AgentToolCatalog.Risk.READ_ONLY)
                        .orElse(true));
        if (!containsSideEffect) return null;
        List<Message> conversation = new ArrayList<>(prompt == null ? List.of() : prompt.getInstructions());
        conversation.add(response.getResult().getOutput());
        List<ToolResponseMessage.ToolResponse> responses = toolCalls.stream()
                .filter(java.util.Objects::nonNull)
                .map(call -> new ToolResponseMessage.ToolResponse(call.id(), call.name(),
                        "SHADOW_BLOCKED：影子回放禁止业务写入和外部副作用；本次工具未执行。"))
                .toList();
        conversation.add(ToolResponseMessage.builder().responses(responses).build());
        return ToolExecutionResult.builder().conversationHistory(conversation).build();
    }

    private Set<String> allowedToolNames(Prompt prompt) {
        if (!(prompt.getOptions() instanceof ToolCallingChatOptions options)) {
            return Set.of();
        }
        List<ToolCallback> callbacks = options.getToolCallbacks();
        if (callbacks != null && !callbacks.isEmpty()) {
            return callbacks.stream()
                    .filter(callback -> callback != null && callback.getToolDefinition() != null)
                    .map(callback -> callback.getToolDefinition().name())
                    .filter(name -> name != null && !name.isBlank())
                    .collect(Collectors.toCollection(LinkedHashSet::new));
        }
        return options.getToolNames() == null ? Set.of() : Set.copyOf(options.getToolNames());
    }

    /** The chat gateway calls this in finally so pooled worker threads never inherit a prior request's count. */
    public void clearRequest() {
        rounds.remove();
    }
}
