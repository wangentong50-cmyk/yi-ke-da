package com.example.ykdsummer.ai.service;

import com.example.ykdsummer.ai.model.AiImage;
import com.example.ykdsummer.ai.config.AiProperties;
import com.example.ykdsummer.ai.config.ChatCompletionsConnectionProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

/** Opt-in separate vision assessment of approved synthetic images; never changes business state. */
@EnabledIfEnvironmentVariable(named="STOREFRONT_APPEARANCE_JUDGE",matches="true")
class StorefrontAppearanceJudgeLiveProbeTest {
    final ObjectMapper json=new ObjectMapper();
    ChatCompletionsVisionGateway vision;

    @Test void comparePantsWithControlsWithoutPromotingUncertaintyToPass() throws Exception {
        // No Spring application context: this probe must never start background
        // schedulers, workers, reminder dispatch, migrations or cleanup jobs.
        var config=new Properties();
        for(Path file:List.of(Path.of("src/main/resources/application-local.properties"),Path.of("application-local.properties")))
            if(Files.isRegularFile(file))try(var reader=Files.newBufferedReader(file)){config.load(reader);}
        String key=System.getenv("SPRING_AI_API_KEY");
        if(key==null||key.isBlank())key=config.getProperty("spring.ai.openai.api-key","");
        if(key.isBlank()||key.contains("${"))throw new IllegalStateException("Vision key unavailable in environment or local configuration");
        var connection=new ChatCompletionsConnectionProperties();
        connection.setApiKey(key);
        connection.setBaseUrl(config.getProperty("spring.ai.openai.base-url",connection.getBaseUrl()));
        var properties=new AiProperties();
        properties.setVisionModel(config.getProperty("app.ai.vision-model",properties.getVisionModel()));
        vision=new ChatCompletionsVisionGateway(json,connection,properties);
        Path fixture=Path.of("docs/evaluation/storefront-cases-20261031/assets/synthetic-striped-top-olive-cargo.png");
        Path different=Path.of("docs/evaluation/storefront-cases-20261031/assets/synthetic-ivory-polo-blue-jeans.png");
        Path output=Path.of("target/storefront-eval-20261101/own06/tryon.png");
        var original=new AiImage("image/png",Files.readAllBytes(fixture),AiImage.Detail.HIGH);
        var other=new AiImage("image/png",Files.readAllBytes(different),AiImage.Detail.HIGH);
        var generated=new AiImage("image/png",Files.readAllBytes(output),AiImage.Detail.HIGH);
        var result=new LinkedHashMap<String,Object>();
        result.put("method","separate vision inference; model opinion, not human gold");
        result.put("model",vision.visionModelName());
        result.put("positiveControl",assess(original,original));
        result.put("negativeControl",assess(original,other));
        result.put("generated",assess(original,generated));
        Path report=Path.of("target/storefront-eval-20261101/own06/independent-vision.json");
        Files.writeString(report,json.writerWithDefaultPrettyPrinter().writeValueAsString(result));
        assertThat(((JsonNode)result.get("positiveControl")).path("verdict").asText()).as("same-image control").isEqualTo("PASS");
        assertThat(((JsonNode)result.get("negativeControl")).path("verdict").asText()).as("different-garment control").isEqualTo("FAIL");
        String generatedVerdict=((JsonNode)result.get("generated")).path("verdict").asText();
        assumeFalse("UNCERTAIN".equals(generatedVerdict),"Visual result is unassessed; do not treat uncertainty as a pass");
        assertThat(generatedVerdict).as("generated clothing appearance").isEqualTo("PASS");
    }

    private JsonNode assess(AiImage original,AiImage actual) throws Exception {
        String prompt="你是单独的图像评测员。图1是原照片，图2是结果。只比较人物下装的可见颜色、款式和主要结构细节；上衣允许不同。轻微光照或明暗变化可以接受，明显改色、款式或主要细节改变为FAIL；无法看清或不能判断为UNCERTAIN。不要根据之前任何判断推测。只输出严格JSON对象，字段verdict为PASS、FAIL或UNCERTAIN之一，reason为简短原因。";
        String raw=vision.inspectWithReferencesBounded(prompt,List.of(original,actual),Duration.ofSeconds(75));
        int first=raw.indexOf('{'),last=raw.lastIndexOf('}');
        if(first<0||last<first)throw new IllegalStateException("Vision response contained no JSON");
        JsonNode answer=json.readTree(raw.substring(first,last+1));
        if(!Set.of("PASS","FAIL","UNCERTAIN").contains(answer.path("verdict").asText()))throw new IllegalStateException("Invalid visual verdict");
        return answer;
    }
}
