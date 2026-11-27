package com.example.ykdsummer.storefront;

import com.example.ykdsummer.ai.service.JsonOutputContract;
import com.example.ykdsummer.ai.service.LlmToolRoutePlanner;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.api.OpenAiApi;
import static org.assertj.core.api.Assertions.assertThat;

/** Opt-in real-model semantic regression. It never executes tools or writes preferences. */
@EnabledIfEnvironmentVariable(named="PREFERENCE_MEMORY_LIVE_TEST",matches="true")
class PreferenceMemorySemanticsLiveTest {
    private record Case(String id,String input,String guideAction,String excludedColor,
            boolean softAllowed,boolean excludeAllowed) { }

    @Test void temporalScopeAndNegativeStrengthStayDistinctInCompoundMessages() throws Exception {
        var settings=new Properties();
        Path local=Path.of("src/main/resources/application-local.properties");
        if(Files.exists(local))try(var reader=Files.newBufferedReader(local,StandardCharsets.UTF_8)){settings.load(reader);}
        String key=setting(settings,"SPRING_AI_API_KEY","spring.ai.openai.api-key");
        if(key.isBlank())key=System.getenv().getOrDefault("DEEPSEEK_API_KEY","");
        assertThat(key).as("Set SPRING_AI_API_KEY or ignored application-local.properties before the opt-in live test")
            .isNotBlank().isNotEqualTo("not-configured");
        String base=setting(settings,"SPRING_AI_BASE_URL","spring.ai.openai.base-url");
        if(base.isBlank())base="https://api.deepseek.com/v1";
        String modelName=setting(settings,"SPRING_AI_MODEL","app.ai.model");
        if(modelName.isBlank())modelName="deepseek-flash";
        var api=OpenAiApi.builder().baseUrl(base).apiKey(key).completionsPath("/chat/completions").build();
        var model=OpenAiChatModel.builder().openAiApi(api).defaultOptions(OpenAiChatOptions.builder()
            .model(modelName).store(false).build()).build();
        var json=new ObjectMapper();
        var planner=new LlmToolRoutePlanner(model,json,Duration.ofSeconds(25));
        var cases=List.of(
            new Case("current-only","这次不要蓝色POLO，其他颜色随便给我看看","SEARCH","BLUE",false,false),
            new Case("future-soft","以后少推荐蓝色POLO","OTHER","",true,false),
            new Case("future-hard","以后不要蓝色POLO","OTHER","",false,true),
            new Case("soft-with-current-request","以后少推荐蓝色POLO，但这次我要看蓝色POLO","OTHER","",true,false),
            new Case("refuse-storage","请别记成长期偏好，这次不要蓝色POLO，给我推荐别的颜色","SEARCH","BLUE",false,false),
            new Case("quoted-not-authorized","朋友说‘以后少推荐蓝色POLO’，我只是转述，不要记我的偏好","","",false,false));
        var results=new ArrayList<Map<String,Object>>();
        try {
            for(var c:cases) {
                JsonNode actual=planner.proposeGuideJson(JsonOutputContract.GUIDE_ACTION,
                    StorefrontVisualGuideService.SYSTEM,json.writeValueAsString(Map.of(
                        "message",c.input(),"scenario","","state",Map.of(),"recent",List.of(),
                        "candidates",List.of(),"retainedGarments",List.of(),"categoryCatalog",StorefrontVisualGuideService.CATEGORY_CATALOG)))
                    .orElse(json.createObjectNode());
                boolean soft=planner.verifiesLongTermPreference(c.input(),"COLOR","BLUE","NEGATIVE","POLO","SOFT");
                boolean exclude=planner.verifiesLongTermPreference(c.input(),"COLOR","BLUE","NEGATIVE","POLO","EXCLUDE");
                boolean guideOk=(c.guideAction().isBlank()||c.guideAction().equals(actual.path("action").asText()))
                    &&(c.excludedColor().isBlank()?actual.path("query").path("excluded").isEmpty()
                        :actual.path("query").path("excluded").path("COLOR").toString().contains(c.excludedColor()));
                results.add(Map.of("id",c.id(),"input",c.input(),"expectedGuideAction",c.guideAction(),
                    "actualGuide",actual,"guidePassed",guideOk,"expectedSoft",c.softAllowed(),"actualSoft",soft,
                    "expectedExclude",c.excludeAllowed(),"actualExclude",exclude,
                    "passed",guideOk&&soft==c.softAllowed()&&exclude==c.excludeAllowed()));
            }
        } finally {org.springframework.test.util.ReflectionTestUtils.invokeMethod(planner,"shutdown");}
        Files.createDirectories(Path.of("target"));
        json.writerWithDefaultPrettyPrinter().writeValue(Path.of("target/preference-memory-semantics-live-report.json").toFile(),
            Map.of("model",modelName,"total",cases.size(),"passed",results.stream().filter(r->Boolean.TRUE.equals(r.get("passed"))).count(),"cases",results));
        assertThat(results).as("Inspect target/preference-memory-semantics-live-report.json")
            .allMatch(r->Boolean.TRUE.equals(r.get("passed")));
    }

    private static String setting(Properties local,String env,String property) {
        String fromEnv=System.getenv(env);
        return fromEnv!=null&&!fromEnv.isBlank()?fromEnv.strip():local.getProperty(property,"").strip();
    }
}
