package com.example.ykdsummer.ai.orchestration;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** Immutable facts, never instructions or executable authorization. */
public record AgentContextEnvelope(String schema, String owner, String journeyId,
        String factVersion, Map<String,Object> facts) {
    public AgentContextEnvelope {
        if (owner == null || owner.isBlank() || journeyId == null || journeyId.isBlank())
            throw new IllegalArgumentException("Context ownership is required");
        facts = Collections.unmodifiableMap(new LinkedHashMap<>(facts));
    }
    public static AgentContextEnvelope of(String owner,String journey,Map<String,Object> facts,ObjectMapper json) {
        try {
            // Canonical Jackson tree avoids hash changes caused by map iteration order.
            @SuppressWarnings("unchecked") Map<String,Object> ordered=(Map<String,Object>)canonical(json.valueToTree(facts));
            String payload=json.writeValueAsString(ordered);
            return new AgentContextEnvelope("agent-context-v1",owner,journey,sha(payload),ordered);
        } catch(Exception failure) {throw new IllegalArgumentException("Cannot build context envelope",failure);}
    }
    private static Object canonical(com.fasterxml.jackson.databind.JsonNode node) {
        if(node.isObject()) {
            Map<String,Object> sorted=new java.util.TreeMap<>();
            node.fields().forEachRemaining(e->sorted.put(e.getKey(),canonical(e.getValue())));
            return Collections.unmodifiableMap(sorted);
        }
        if(node.isArray()) {var values=new java.util.ArrayList<>();node.forEach(v->values.add(canonical(v)));return Collections.unmodifiableList(values);}
        if(node.isNull())return null;
        if(node.isNumber())return node.numberValue();
        if(node.isBoolean())return node.booleanValue();
        return node.asText();
    }
    public static String sha(String text) {
        try {return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(text.getBytes(StandardCharsets.UTF_8)));}
        catch(Exception failure){throw new IllegalStateException(failure);}
    }
}
