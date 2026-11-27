package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.ai.orchestration.AgentExecutionBudgetHolder;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Optional no-tool LLM semantic critic. Hard structural validation remains
 * the first and mandatory quality gate in {@link OutfitRecommendationService}.
 */
@Component
@ConditionalOnProperty(prefix = "app.fashion.outfit-recommendation",
        name = "llm-soft-critic-enabled", havingValue = "true")
public final class LlmOutfitRecommendationSoftCritic implements OutfitRecommendationSoftCritic {
    private static final int MAX_ISSUES = 8;
    private static final int MAX_TEXT_LENGTH = 160;
    private static final String SYSTEM_PROMPT = """
            你是衣橱搭配结果的只读软评审员，不执行工具、不查询数据库、不修改数据。
            只返回 JSON：decision 只能是 PASS、REVISE、ABSTAIN；issues 和 warnings 必须是字符串数组；
            candidateIndexes 是你认为需要调整的候选下标数组，只能引用输入中存在的下标。
            只根据输入的场景事实、衣物描述和公共证据摘要判断是否明显不符合要求。
            信息不足时返回 ABSTAIN，不要把猜测当成阻断理由。
            """;

    private final ChatModel chatModel;
    private final ObjectMapper objectMapper;

    public LlmOutfitRecommendationSoftCritic(ChatModel chatModel, ObjectMapper objectMapper) {
        this.chatModel = chatModel;
        this.objectMapper = objectMapper;
    }

    @Override
    public OutfitRecommendationCriticReview review(OutfitRecommendationCriticInput input) {
        if (input == null) return abstain("soft_critic_input_missing");
        if (!AgentExecutionBudgetHolder.tryReserveModelRequest()) {
            return abstain("soft_critic_budget_exhausted");
        }
        try {
            ChatResponse response = chatModel.call(new Prompt(List.<Message>of(
                    new SystemMessage(SYSTEM_PROMPT),
                    new UserMessage(objectMapper.writeValueAsString(input)))));
            if (response == null || response.getResult() == null
                    || response.getResult().getOutput() == null) {
                return abstain("soft_critic_empty_response");
            }
            return parse(response.getResult().getOutput().getText(), input.candidates().size())
                    .orElseGet(() -> abstain("soft_critic_invalid_output"));
        } catch (Exception failure) {
            return abstain("soft_critic_unavailable");
        }
    }

    static Optional<OutfitRecommendationCriticReview> parse(String rawJson, int candidateCount) {
        try {
            JsonNode root = new ObjectMapper().readTree(extractJson(rawJson));
            String decision = text(root, "decision").toUpperCase(Locale.ROOT);
            if (!(decision.equals("PASS") || decision.equals("REVISE") || decision.equals("ABSTAIN"))) {
                return Optional.empty();
            }
            JsonNode candidateIndexesNode = root == null ? null : root.get("candidateIndexes");
            JsonNode issuesNode = root == null ? null : root.get("issues");
            JsonNode warningsNode = root == null ? null : root.get("warnings");
            if (candidateIndexesNode == null || issuesNode == null || warningsNode == null) {
                return Optional.empty();
            }
            Optional<List<Integer>> parsedIndexes = integers(candidateIndexesNode);
            Optional<List<String>> parsedIssues = strings(issuesNode);
            Optional<List<String>> parsedWarnings = strings(warningsNode);
            if (parsedIndexes.isEmpty() || parsedIssues.isEmpty() || parsedWarnings.isEmpty()) {
                return Optional.empty();
            }
            List<Integer> indexes = parsedIndexes.get();
            if (indexes.stream().anyMatch(index -> index < 0 || index >= Math.max(0, candidateCount))) {
                return Optional.empty();
            }
            List<String> issues = parsedIssues.get();
            List<String> warnings = parsedWarnings.get();
            if (decision.equals("PASS") && !issues.isEmpty()) return Optional.empty();
            if (decision.equals("REVISE") && issues.isEmpty()) return Optional.empty();
            if (decision.equals("ABSTAIN")) {
                List<String> abstainWarnings = new ArrayList<>(warnings);
                abstainWarnings.add("soft_critic_abstain");
                return Optional.of(new OutfitRecommendationCriticReview(List.of(), abstainWarnings, List.of()));
            }
            if (!indexes.isEmpty()) {
                issues = issues.stream().map(issue -> "candidate[" + indexes.getFirst() + "]:" + issue).toList();
            }
            return Optional.of(new OutfitRecommendationCriticReview(issues, warnings, indexes));
        } catch (Exception invalidJson) {
            return Optional.empty();
        }
    }

    private static OutfitRecommendationCriticReview abstain(String reason) {
        return new OutfitRecommendationCriticReview(List.of(), List.of(reason));
    }

    private static String extractJson(String raw) {
        String value = raw == null ? "" : raw.strip();
        int start = value.indexOf('{');
        int end = value.lastIndexOf('}');
        return start >= 0 && end > start ? value.substring(start, end + 1) : "";
    }

    private static String text(JsonNode root, String field) {
        JsonNode value = root == null ? null : root.get(field);
        return value == null || !value.isTextual() ? "" : value.asText().strip();
    }

    private static Optional<List<String>> strings(JsonNode node) {
        if (node == null || !node.isArray() || node.size() > MAX_ISSUES) return Optional.empty();
        List<String> values = new ArrayList<>();
        for (JsonNode value : node) {
            if (value == null || !value.isTextual() || value.asText().isBlank()) return Optional.empty();
            String text = value.asText().strip();
            values.add(text.length() <= MAX_TEXT_LENGTH ? text : text.substring(0, MAX_TEXT_LENGTH));
        }
        return Optional.of(List.copyOf(values));
    }

    private static Optional<List<Integer>> integers(JsonNode node) {
        if (node == null || !node.isArray() || node.size() > MAX_ISSUES) return Optional.empty();
        List<Integer> values = new ArrayList<>();
        for (JsonNode value : node) {
            if (value == null || !value.canConvertToInt()) return Optional.empty();
            values.add(value.intValue());
        }
        return Optional.of(List.copyOf(values));
    }
}
