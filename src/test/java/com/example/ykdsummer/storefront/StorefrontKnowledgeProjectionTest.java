package com.example.ykdsummer.storefront;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class StorefrontKnowledgeProjectionTest {
    @Test void contextProjectionAllowsOnlyVisibleQueryAndWeatherFacts()throws Exception {
        var node=new ObjectMapper().readTree("{\"anchorPresent\":true,\"preferenceCount\":7,\"occasion\":\"COMMUTE\",\"query\":{\"category\":\"BOTTOM\",\"description\":\"private\",\"userId\":\"owner\"},\"weather\":{\"city\":\"武汉\",\"temperature\":25,\"apiKey\":\"secret\"},\"preferences\":[\"private\"]}");
        var safe=StorefrontJourneyInsightsController.safeFacts(node);
        assertThat(safe).containsKeys("occasion","query","weather").doesNotContainKeys("preferences");
        assertThat(safe.get("query").toString()).doesNotContain("private","owner");
        assertThat(safe.get("weather").toString()).doesNotContain("secret","apiKey");
    }
    @Test void vectorCountsAreVisibleWithoutExposingRawPayloadOrCredentials() throws Exception {
        var node=new ObjectMapper().readTree("{\"effectiveHits\":6,\"diagnostics\":{\"collection\":\"new-shadow\",\"execution\":\"LIVE_VECTOR\",\"returnedDocuments\":30,\"versionAccepted\":30,\"provenanceRejected\":0,\"apiKey\":\"secret\",\"rawPayload\":{}},\"query\":\"private context\"}");
        var safe=StorefrontJourneyInsightsController.safeFacts(node);
        assertThat(safe).containsKeys("diagnostics","effectiveHits").doesNotContainKeys("query");
        @SuppressWarnings("unchecked") var diagnostic=(java.util.Map<String,Object>)safe.get("diagnostics");
        assertThat(diagnostic).containsKeys("collection","execution","returnedDocuments","versionAccepted","provenanceRejected").doesNotContainKeys("apiKey","rawPayload");
    }
    @Test void publicKnowledgeProvenanceIsVisibleWithoutOpeningArbitraryDiagnosticFields()throws Exception {
        var json=new ObjectMapper();
        var node=json.readTree("{\"scope\":\"PUBLIC_ADVISORY\",\"status\":\"RETRIEVED\",\"corpusHash\":\"v2\",\"evidence\":[{\"ruleId\":\"R004\"}],\"apiKey\":\"secret\",\"privateProfile\":{}}");
        assertThat(StorefrontJourneyInsightsController.safeFacts(node)).containsKeys("status","corpusHash","evidence").doesNotContainKeys("apiKey","privateProfile");
        assertThat(StorefrontJourneyInsightsController.safeFacts(json.readTree("{\"scope\":\"PRIVATE\",\"evidence\":[\"customer\"]}"))).doesNotContainKeys("scope","evidence");
    }
}
