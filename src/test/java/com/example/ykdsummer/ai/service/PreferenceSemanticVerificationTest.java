package com.example.ykdsummer.ai.service;

import static org.assertj.core.api.Assertions.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

class PreferenceSemanticVerificationTest {
    @Test void requiresExactAttributePolarityAndConfidentSemanticDecision() {
        ObjectMapper mapper=new ObjectMapper();
        String confirmed="{\"allowed\":true,\"confidence\":0.95,\"dimension\":\"COLOR\",\"value\":\"BLACK\",\"polarity\":\"NEGATIVE\"}";
        assertThat(LlmToolRoutePlanner.verifiesPreferenceJson(confirmed,"COLOR","BLACK","NEGATIVE",mapper)).isTrue();
        assertThat(LlmToolRoutePlanner.verifiesPreferenceJson(confirmed,"COLOR","RED","NEGATIVE",mapper)).isFalse();
        assertThat(LlmToolRoutePlanner.verifiesPreferenceJson(confirmed,"COLOR","BLACK","POSITIVE",mapper)).isFalse();
        assertThat(LlmToolRoutePlanner.verifiesPreferenceJson(confirmed.replace("0.95","0.5"),"COLOR","BLACK","NEGATIVE",mapper)).isFalse();
        assertThat(LlmToolRoutePlanner.verifiesPreferenceJson(confirmed.replace("true","false"),"COLOR","BLACK","NEGATIVE",mapper)).isFalse();
        assertThat(LlmToolRoutePlanner.verifiesPreferenceJson("not JSON","COLOR","BLACK","NEGATIVE",mapper)).isFalse();
    }
}
