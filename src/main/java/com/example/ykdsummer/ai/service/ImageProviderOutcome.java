package com.example.ykdsummer.ai.service;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Evidence for a second submission; an HTTP error alone does not prove an upstream job stopped. */
final class ImageProviderOutcome {
    private static final Set<String> ACTIVE = Set.of("pending", "queued", "submitted", "accepted", "running", "processing", "in_progress");
    private static final Set<String> FAILED = Set.of("failed", "failure", "rejected", "cancelled", "canceled", "expired");
    private static final Set<String> DONE = Set.of("completed", "complete", "succeeded", "success", "done");
    private static final Set<String> REJECTION_CODES = Set.of("invalid_api_key", "insufficient_quota", "insufficient_balance",
            "billing_hard_limit_reached", "model_not_found", "unsupported_model", "invalid_request_error",
            "content_policy_violation", "no_available_accounts", "no_available_compatible_accounts");
    private ImageProviderOutcome() { }

    static boolean uncertain(int status, JsonNode body) {
        if (status == 202 || status == 408 || status == 409 || status == 504 || status == 524) return true;
        for (JsonNode node : nodes(body)) {
            if (ACTIVE.contains(state(node))) return true;
            String message = (node.isTextual()?node.asText():node.path("message").asText("")).toLowerCase(Locale.ROOT);
            if (message.contains("待核实") || message.contains("请勿重复提交") || message.contains("提交结果未知")
                    || message.contains("outcome uncertain") || message.contains("submission unknown")
                    || message.contains("timeout") || message.contains("timed out") || message.contains("超时")) return true;
        }
        return false;
    }

    static boolean confirmedFailure(int status, JsonNode body) {
        if (uncertain(status, body) || hasOutput(body)) return false;
        if (nodes(body).stream().anyMatch(n -> FAILED.contains(state(n)))) return true;
        if (hasTask(body)) return false;
        if (ImageFallbackService.explicitRejection(status)) return true;
        if(body!=null&&nodes(body).stream().anyMatch(n->REJECTION_CODES.contains(n.path("code").asText(""))))return true;
        if (status != 503 || body == null || !body.isObject()) return false;
        JsonNode error = body.path("error");
        String code = error.path("code").asText(body.path("code").asText("")).toLowerCase(Locale.ROOT);
        String message = error.path("message").asText(body.path("message").asText("")).strip().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
        return Set.of("no_available_accounts", "no_available_compatible_accounts").contains(code)
                || "no available compatible accounts".equals(message);
    }

    /** A complete synchronous Images response can finish with empty or invalid image content. */
    static boolean completedSynchronously(int status, JsonNode body) {
        if (status < 200 || status >= 300 || uncertain(status, body) || body == null || !body.isObject()) return false;
        if (nodes(body).stream().anyMatch(n -> DONE.contains(state(n)))) return true;
        return !hasTask(body) && body.path("data").isArray();
    }

    private static boolean hasTask(JsonNode body) {
        return nodes(body).stream().anyMatch(n -> !n.path("task_id").asText("").isBlank()
                || !n.path("taskId").asText("").isBlank() || !n.path("job_id").asText("").isBlank());
    }

    private static boolean hasOutput(JsonNode body) {
        return body != null && (body.path("data").isArray() && !body.path("data").isEmpty()
                || !body.path("url").asText("").isBlank() || !body.path("b64_json").asText("").isBlank());
    }

    private static String state(JsonNode node) {
        return node.path("status").asText(node.path("state").asText("")).toLowerCase(Locale.ROOT);
    }

    private static List<JsonNode> nodes(JsonNode body) {
        return body == null ? List.of() : List.of(body, body.path("error"), body.path("data"), body.path("output"), body.path("data").path(0));
    }
}
