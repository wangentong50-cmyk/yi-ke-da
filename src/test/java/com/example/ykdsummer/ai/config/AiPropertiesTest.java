package com.example.ykdsummer.ai.config;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class AiPropertiesTest {

    @Test
    void reservesEnoughCompletionSpaceForStructuredVisionPayloads() {
        AiProperties properties = new AiProperties();

        assertEquals(2048, properties.getVisionMaxCompletionTokens());

        properties.setVisionMaxCompletionTokens(128);
        assertEquals(256, properties.getVisionMaxCompletionTokens());
    }
}
