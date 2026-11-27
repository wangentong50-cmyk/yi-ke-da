package com.example.ykdsummer.ai.service;

import com.example.ykdsummer.ai.config.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

/** One public, face-free fixture; at most one inventory and one mandatory color review request. */
@EnabledIfEnvironmentVariable(named="PHOTO_CHAT_LIVE",matches="true")
class PhotoChatInventoryLiveProbeTest {
    @Test void supplierInventoryAndSelectedTopReviewUseTheSameOriginal(@TempDir Path directory)throws Exception{
        var local=new Properties();var file=Path.of("src/main/resources/application-local.properties");if(Files.exists(file))try(var reader=Files.newBufferedReader(file)){local.load(reader);}
        String base=System.getenv("SPRING_AI_BASE_URL"),key=System.getenv("SPRING_AI_API_KEY"),model=System.getenv("AI_VISION_MODEL");
        if(base==null||base.isBlank())base=local.getProperty("spring.ai.openai.base-url","");
        if(key==null||key.isBlank())key=local.getProperty("spring.ai.openai.api-key","");
        if(model==null||model.isBlank())model=local.getProperty("app.ai.vision-model","deepseek-flash");
        assumeTrue(!key.isBlank()&&!key.startsWith("${")&&!base.isBlank(),"Configured supplier unavailable");
        var sample=Path.of("target/photo-live-crop-007.png");assumeTrue(Files.exists(sample),"Public face-free fixture unavailable");
        var connection=new ChatCompletionsConnectionProperties();connection.setBaseUrl(base);connection.setApiKey(key);
        var properties=new AiProperties();properties.setVisionModel(model);properties.setVisionReasoningEffort(System.getenv().getOrDefault("AI_VISION_REASONING_EFFORT",local.getProperty("app.ai.vision-reasoning-effort","medium")));properties.setVisionMaxCompletionTokens(Integer.parseInt(System.getenv().getOrDefault("AI_VISION_MAX_COMPLETION_TOKENS",local.getProperty("app.ai.vision-max-completion-tokens","2048"))));properties.setVisionTimeout(java.time.Duration.ofSeconds(35));
        var json=new ObjectMapper();var images=new LocalImageAssetStore(directory);var gateway=spy(new ChatCompletionsVisionGateway(json,connection,properties));
        doAnswer(call->{try{return call.callRealMethod();}catch(AiGatewayException e){var diagnostics=json.createObjectNode().put("kind",e.kind().name()).put("cause",e.getCause()==null?"none":e.getCause().getClass().getSimpleName());json.writerWithDefaultPrettyPrinter().writeValue(Path.of("target/chat-photo-live-network-failure.json").toFile(),diagnostics);throw e;}}).when(gateway).inspectWithReferencesBounded(anyString(),anyList(),any());
        var inspection=spy(new ImageInspectionService(gateway,images));
        var analyzer=new TemporaryGarmentImageAnalyzer(images,inspection,json);analyzer.setDirectionEnabled(true);
        var image=images.saveIncoming("public-chat-photo-probe","public garment",Files.readAllBytes(sample),"image/png");
        var inventory=analyzer.analyze("public-chat-photo-probe","first","帮我搭配",image.assetId(),1);
        assertThat(inventory.status()).isEqualTo(TemporaryGarmentImageAnalyzer.Status.NEEDS_DIRECTION);
        var result=analyzer.resolveDirection("public-chat-photo-probe","next","帮我找裤子",inventory);
        var report=json.createObjectNode().put("inputScope","public face-free black/white printed shirt fixture");report.set("inventory",json.valueToTree(inventory));report.set("selectedResult",json.valueToTree(result));json.writerWithDefaultPrettyPrinter().writeValue(Path.of("target/chat-photo-live-probe.json").toFile(),report);
        assertThat(result.status()).isIn(TemporaryGarmentImageAnalyzer.Status.GARMENTS_FOUND,TemporaryGarmentImageAnalyzer.Status.NEEDS_CONFIRMATION);
        assertThat(result.garments()).allMatch(g->g.category().equals("TOP"));
        verify(inspection,times(1)).inspectGarmentInventory(any(),anyString(),anyString());
        verify(inspection,times(1)).inspectGarmentColorRegions(any(),anyString(),anyList(),anyString());
    }
}
