package com.example.ykdsummer.storefront;

import com.example.ykdsummer.ai.orchestration.*;
import com.example.ykdsummer.ai.service.*;
import com.example.ykdsummer.fashion.application.*;
import com.example.ykdsummer.fashion.domain.*;
import com.example.ykdsummer.weather.StoreWeatherPolicy;
import com.fasterxml.jackson.databind.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import org.springframework.ai.openai.*;
import org.springframework.ai.openai.api.OpenAiApi;
import org.springframework.core.env.*;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Explicit main only: real text-model repair, isolated owned-reference fixture, no customer photos or image tasks. */
public final class StorefrontPhotoColorRepairLiveProbe {
    public static void main(String[] args)throws Exception{
        var json=new ObjectMapper();var environment=new StandardEnvironment();var values=new Properties();
        for(String name:List.of("src/main/resources/application.properties","src/main/resources/application-local.properties","application-local.properties")){
            var p=Path.of(name);if(Files.exists(p))try(var reader=Files.newBufferedReader(p,StandardCharsets.UTF_8)){values.load(reader);}
        }
        environment.getPropertySources().addLast(new PropertiesPropertySource("local-probe",values));
        var api=OpenAiApi.builder().baseUrl(environment.getRequiredProperty("spring.ai.openai.base-url"))
            .apiKey(environment.getRequiredProperty("spring.ai.openai.api-key"))
            .completionsPath(environment.getProperty("spring.ai.openai.chat.completions-path","/chat/completions")).build();
        var model=OpenAiChatModel.builder().openAiApi(api).defaultOptions(OpenAiChatOptions.builder()
            .model(environment.getProperty("app.ai.model","deepseek-flash")).temperature(0d).reasoningEffort("none").store(false).build()).build();
        var planner=new LlmToolRoutePlanner(model,json,Duration.ofSeconds(40));
        org.springframework.test.util.ReflectionTestUtils.setField(planner,"planningReasoningEffort","none");
        var rows=new ArrayList<Map<String,Object>>();
        for(int i=1;i<=3;i++){
            var guide=new StorefrontVisualGuideService(mock(JdbcTemplate.class),json,planner,mock(StorefrontTurnStore.class),mock(FashionDatasetCandidateService.class),
                mock(FashionExternalSelectionStore.class),mock(FashionRecommendationPreferences.class),mock(VisualMemoryPolicyStore.class),mock(StoreWeatherPolicy.class),
                mock(StorefrontCandidateFeedbackService.class),mock(FashionSearchContextStore.class));
            org.springframework.test.util.ReflectionTestUtils.setField(guide,"searchVerifier",new FashionSearchPlanVerifier(planner,json));
            String raw="用我照片里的上衣搭配除蓝色之外的裤子";
            var original=json.readTree("""
                {"action":"PHOTO_CONTINUE","searchScope":"COMPANION","colors":[],"query":{"category":"PANTS","excluded":{"COLOR":["BLUE"]}},
                 "anchorIntent":"EXPLICIT","anchorEvidence":"用我照片里的上衣","anchorSource":"PHOTO","anchorReferenceId":"fixture-top",
                 "anchorPhotoId":"fixture-original","anchorGarmentId":"top-1","excludedSource":"CURRENT_MESSAGE","negativeEvidence":"除蓝色之外的裤子"}
                """);
            var events=new ArrayList<Map<String,Object>>();var budget=new AgentExecutionBudget(8,8).limitDeadline(Instant.now().plusSeconds(150));
            var row=new LinkedHashMap<String,Object>();row.put("repeat",i);row.put("mode","REAL_TEXT_MODEL_REPAIR_WITH_FROZEN_PHOTO_FIXTURE");
            try(var owner=RecommendationPreferenceContext.open("isolated-probe","isolated",UUID.randomUUID().toString());
                var quota=AgentExecutionBudgetHolder.open(budget);var colors=EffectiveColorContext.open(EffectiveColorPolicy.empty());
                var diagnostics=PipelineDiagnostics.open("isolated","isolated",(k,d)->events.add(Map.of("kind",k,"snapshot",d)))){
                var repaired=guide.validateColorDecisionWithRecovery(new StorefrontTurnStore.Operation("isolated","request","MESSAGE","{}","isolated-probe"),
                    original,null,raw,json.writeValueAsString(Map.of("raw",raw,"prompt",raw,"state",Map.of(),"colorCatalog",FashionAttributeCatalog.manifest(),
                        "contextEnvelope",Map.of("facts",Map.of("photoObservation",Map.of("observationId","fixture-original","status","READY","garments",List.of(
                            Map.of("garmentId","top-1","category","TOP","color","BLACK","status","READY","referenceId","fixture-top"))))))));
                assertThat(repaired).isNotNull();
                assertThat(repaired.path("query")).isEqualTo(original.path("query"));
                assertThat(repaired.path("anchorReferenceId")).isEqualTo(original.path("anchorReferenceId"));
                assertThat(EffectiveColorContext.current().constraints()).anySatisfy(c->{assertThat(c.category()).isEqualTo("PANTS");assertThat(c.value()).isEqualTo("BLUE");assertThat(c.operation()).isEqualTo(ColorConstraint.Operation.EXCLUDE);assertThat(c.strength()).isEqualTo(ColorConstraint.Strength.HARD);});
                row.put("passed",true);row.put("repairedColors",repaired.path("colors"));
            }catch(Throwable failure){row.put("passed",false);row.put("failure",failure.getClass().getSimpleName()+": "+failure.getMessage());}
            row.put("corrections",budget.correctionsUsed());row.put("modelRequests",budget.modelRequestsUsed());row.put("events",events);rows.add(row);
            System.out.println("PHOTO_REPAIR_LIVE repeat="+i+" passed="+row.get("passed"));
        }
        var out=Path.of("target/color-or-photo-fix-20261026/live-photo-repair.json");Files.createDirectories(out.getParent());Files.writeString(out,json.writerWithDefaultPrettyPrinter().writeValueAsString(rows));
        assertThat(rows.stream().filter(r->!Boolean.TRUE.equals(r.get("passed"))).map(r->"repeat="+r.get("repeat")+" "+r.get("failure")).toList()).isEmpty();
    }
}
