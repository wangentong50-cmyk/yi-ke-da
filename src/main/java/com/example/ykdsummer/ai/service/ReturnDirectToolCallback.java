package com.example.ykdsummer.ai.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.metadata.ToolMetadata;

/** Per-request wrapper that ends the model loop after a terminal business tool has executed. */
final class ReturnDirectToolCallback implements ToolCallback {
    private static final ToolMetadata RETURN_DIRECT = ToolMetadata.builder().returnDirect(true).build();
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private final ToolCallback delegate;

    ReturnDirectToolCallback(ToolCallback delegate) {
        this.delegate = delegate;
    }

    @Override
    public ToolDefinition getToolDefinition() {
        return delegate.getToolDefinition();
    }

    @Override
    public ToolMetadata getToolMetadata() {
        return RETURN_DIRECT;
    }

    @Override
    public String call(String toolInput) {
        return directOutput(delegate.call(toolInput));
    }

    @Override
    public String call(String toolInput, ToolContext toolContext) {
        return directOutput(delegate.call(toolInput, toolContext));
    }

    static String directOutput(String result) {
        if (result == null) return "";
        String value = result.strip();
        if (value.length() < 2 || value.charAt(0) != '"' || value.charAt(value.length() - 1) != '"') {
            return result;
        }
        try {
            return JSON.readValue(value, String.class);
        } catch (JsonProcessingException ignored) {
            return result;
        }
    }
}
