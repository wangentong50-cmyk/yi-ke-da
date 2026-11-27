package com.example.ykdsummer.storefront;

import com.example.ykdsummer.ai.service.LlmToolRoutePlanner;
import com.fasterxml.jackson.databind.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.ai.openai.*;
import org.springframework.ai.openai.api.OpenAiApi;
import static org.assertj.core.api.Assertions.*;

/** Real semantic proposals only. No tool callbacks, account writes or image tasks are executed. */
@EnabledIfEnvironmentVariable(named="FASHION_GUIDE_MATRIX_LIVE_TEST",matches="true")
class StorefrontGuideSemanticMatrixLiveTest {
    @Test void frozenHundredTwentyCaseSemanticMatrix() throws Exception {
        var json=new ObjectMapper();var settings=new Properties();
        try(var reader=Files.newBufferedReader(Path.of("src/main/resources/application-local.properties"),StandardCharsets.UTF_8)){settings.load(reader);}
        var api=OpenAiApi.builder().baseUrl(settings.getProperty("spring.ai.openai.base-url"))
            .apiKey(settings.getProperty("spring.ai.openai.api-key")).completionsPath("/chat/completions").build();
        var model=OpenAiChatModel.builder().openAiApi(api).defaultOptions(OpenAiChatOptions.builder()
            .model(settings.getProperty("app.ai.model","deepseek-flash")).store(false).build()).build();
        var planner=new LlmToolRoutePlanner(model,json,Duration.ofSeconds(20));
        var results=new ArrayList<Map<String,Object>>();
        var cases=json.readTree(Files.readString(Path.of("src/test/resources/fashion-guide-semantic-cases.json")));
        assertThat(cases.size()).isEqualTo(120);
        try {
            for(var c:cases) {
                long started=System.nanoTime();var actual=planner.proposeGuideJson(com.example.ykdsummer.ai.service.JsonOutputContract.GUIDE_ACTION,StorefrontVisualGuideService.SYSTEM,json.writeValueAsString(c.path("data"))).orElse(json.createObjectNode());
                var errors=new ArrayList<String>();var expected=c.path("expected");
                for(String key:List.of("action","anchorCandidateId","candidateId","conflictKey"))if(expected.has(key)&&!expected.path(key).asText().equals(actual.path(key).asText()))errors.add(key);
                expected.path("fields").fields().forEachRemaining(e->{if(!e.getValue().asText().equals(actual.path("query").path(e.getKey()).asText()))errors.add("query."+e.getKey());});
                if(expected.has("reason")&&!actual.path("reasons").toString().contains(expected.path("reason").asText()))errors.add("reason");
                if(expected.has("proposalIndex")&&actual.path("proposalIndex").asInt(-1)!=expected.path("proposalIndex").asInt())errors.add("proposalIndex");
                if(expected.path("unverifiable").asBoolean()&&actual.path("query").path("unverifiable").asText().isBlank())errors.add("unverifiable");
                results.add(Map.of("id",c.path("id").asText(),"family",c.path("family").asText(),"passed",errors.isEmpty(),"errors",errors,
                    "elapsedMs",(System.nanoTime()-started)/1_000_000,"actual",actual));
            }
        } finally {org.springframework.test.util.ReflectionTestUtils.invokeMethod(planner,"shutdown");}
        long passed=results.stream().filter(r->Boolean.TRUE.equals(r.get("passed"))).count();
        json.writerWithDefaultPrettyPrinter().writeValue(Path.of("target/guide-semantic-matrix-live-report.json").toFile(),
            Map.of("version","guide-semantic-matrix-v2","source","ENGINEERED_CONTRACT","humanGold",false,"model",settings.getProperty("app.ai.model"),"logicalModelRequests",120,"total",120,"passed",passed,"cases",results));
        assertThat(passed).as("See target/guide-semantic-matrix-live-report.json; engineered semantic contracts, not human quality labels").isGreaterThanOrEqualTo(114);
    }
}
