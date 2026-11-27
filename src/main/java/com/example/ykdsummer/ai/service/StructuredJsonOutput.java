package com.example.ykdsummer.ai.service;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.json.JsonReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import java.util.Locale;
import java.util.Optional;
import org.springframework.ai.chat.model.ChatResponse;

/** Rejects ambiguous or incomplete output before any business validation or side effect. */
final class StructuredJsonOutput {
    static final int MAX_CHARACTERS = 65_536;
    enum Failure {
        NONE, EMPTY_RESPONSE, REFUSAL, TRUNCATED, CONTENT_FILTER, UNEXPECTED_FINISH,
        UNEXPECTED_TOOL_CALL, TOO_LARGE, INVALID_JSON, ROOT_NOT_OBJECT, SCHEMA_VIOLATION,
        TIMEOUT, INTERRUPTED, BUDGET_EXHAUSTED, CAPACITY_EXHAUSTED, PROVIDER_ERROR
    }
    record Result(JsonNode value, Failure failure) {
        Optional<JsonNode> optional() { return Optional.ofNullable(value); }
    }

    private final ObjectMapper mapper;
    private final ObjectReader reader;

    StructuredJsonOutput(ObjectMapper mapper) {
        // Copy: never change the application's shared Jackson parser or other HTTP endpoints.
        this.mapper = mapper.copy();
        for (JsonReadFeature feature : JsonReadFeature.values())
            this.mapper.getFactory().disable(feature.mappedFeature());
        this.mapper.getFactory().setStreamReadConstraints(StreamReadConstraints.builder()
            .maxNestingDepth(48).maxStringLength(MAX_CHARACTERS).build());
        this.reader = this.mapper.reader()
            .with(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
            .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    }

    Result read(ChatResponse response, JsonOutputContract contract, boolean enforceSchema) {
        if (response == null || response.getResult() == null || response.getResult().getOutput() == null)
            return rejected(Failure.EMPTY_RESPONSE);
        var generation = response.getResult();
        var output = generation.getOutput();
        Object refusal = output.getMetadata().get("refusal");
        if (refusal != null && !refusal.toString().isBlank()) return rejected(Failure.REFUSAL);
        var metadata = generation.getMetadata();
        if (metadata != null) {
            Object generationRefusal = metadata.get("refusal");
            if (generationRefusal != null && !generationRefusal.toString().isBlank()) return rejected(Failure.REFUSAL);
            String finish = metadata.getFinishReason();
            if (finish != null && !finish.isBlank()) {
                switch (finish.toLowerCase(Locale.ROOT)) {
                    case "stop" -> { }
                    case "length", "max_tokens" -> { return rejected(Failure.TRUNCATED); }
                    case "content_filter" -> { return rejected(Failure.CONTENT_FILTER); }
                    case "tool_calls", "function_call" -> { return rejected(Failure.UNEXPECTED_TOOL_CALL); }
                    default -> { return rejected(Failure.UNEXPECTED_FINISH); }
                }
            }
            if (!metadata.getContentFilters().isEmpty()) return rejected(Failure.CONTENT_FILTER);
        }
        if (output.hasToolCalls()) return rejected(Failure.UNEXPECTED_TOOL_CALL);
        return read(output.getText(), contract, enforceSchema);
    }

    Result read(String raw, JsonOutputContract contract, boolean enforceSchema) {
        if (raw == null || raw.isBlank()) return rejected(Failure.EMPTY_RESPONSE);
        if (raw.length() > MAX_CHARACTERS) return rejected(Failure.TOO_LARGE);
        try {
            JsonNode node = reader.readTree(raw);
            if (node == null || !node.isObject()) return rejected(Failure.ROOT_NOT_OBJECT);
            if (enforceSchema && !contract.matches(node, mapper)) return rejected(Failure.SCHEMA_VIOLATION);
            return new Result(node, Failure.NONE);
        } catch (Exception invalid) {
            return rejected(Failure.INVALID_JSON);
        }
    }

    private static Result rejected(Failure failure) { return new Result(null, failure); }
}
