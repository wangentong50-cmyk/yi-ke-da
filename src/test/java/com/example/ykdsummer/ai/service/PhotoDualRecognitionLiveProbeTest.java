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

/** Explicit, bounded supplier probe with face-free crops of local-development garment photos. */
@EnabledIfEnvironmentVariable(named="PHOTO_DUAL_LIVE",matches="true")
class PhotoDualRecognitionLiveProbeTest {
    @Test void configuredVisionSupplierReturnsStructuredRegionsOrAnHonestRetake(@TempDir Path directory)throws Exception {
        var local=new Properties();var file=Path.of("src/main/resources/application-local.properties");if(Files.exists(file))try(var reader=Files.newBufferedReader(file)){local.load(reader);}
        String base=System.getenv("SPRING_AI_BASE_URL"),key=System.getenv("SPRING_AI_API_KEY"),model=System.getenv("AI_VISION_MODEL");
        if(base==null||base.isBlank())base=local.getProperty("spring.ai.openai.base-url","https://api.deepseek.com/v1");
        if(key==null||key.isBlank())key=System.getenv("DEEPSEEK_API_KEY");if(key==null||key.isBlank())key=local.getProperty("spring.ai.openai.api-key","");
        if(model==null||model.isBlank())model=local.getProperty("app.ai.vision-model","deepseek-flash");
        assumeTrue(!key.isBlank()&&!key.startsWith("${")&&!key.equals("not-configured"),"Configured supplier key unavailable");
        var connection=new ChatCompletionsConnectionProperties();connection.setBaseUrl(base);connection.setApiKey(key);var properties=new AiProperties();properties.setVisionModel(model);properties.setVisionReasoningEffort(local.getProperty("app.ai.vision-reasoning-effort","medium"));properties.setVisionMaxCompletionTokens(Integer.parseInt(local.getProperty("app.ai.vision-max-completion-tokens","2048")));properties.setVisionTimeout(java.time.Duration.ofSeconds(45));var json=new ObjectMapper();
        var gateway=new ChatCompletionsVisionGateway(json,connection,properties);var images=new LocalImageAssetStore(directory);var inspection=org.mockito.Mockito.spy(new ImageInspectionService(gateway,images));var sample=new java.util.concurrent.atomic.AtomicReference<String>();
        org.mockito.Mockito.doAnswer(invocation->{String value=(String)invocation.callRealMethod();Files.writeString(Path.of("target/photo-review-initial-"+sample.get()+".txt"),value);return value;}).when(inspection).inspect(org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.anyString());
        org.mockito.Mockito.doAnswer(invocation->{String value=(String)invocation.callRealMethod();Files.writeString(Path.of("target/photo-review-secondary-"+sample.get()+".txt"),value);return value;}).when(inspection).inspectGarmentColorRegions(org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyList(),org.mockito.ArgumentMatchers.anyString());
        var analyzer=new TemporaryGarmentImageAnalyzer(images,inspection,json);var report=json.createArrayNode();
        for(String name:List.of("003","005","007")){
            sample.set(name);
            var source=Path.of("target/photo-live-crop-"+name+".png");assumeTrue(Files.exists(source),"Face-free local photo crop unavailable");var stored=images.saveIncoming("supplier-photo-probe","服装照片",Files.readAllBytes(source),"image/png");
            var result=analyzer.analyze("supplier-photo-probe","probe-"+name,"识别上传衣物",stored.assetId(),stored.version());var row=report.addObject();row.put("sample",name).put("model",model).put("inputScope","face-free crop of real local-development photo");row.set("result",json.valueToTree(result));json.writerWithDefaultPrettyPrinter().writeValue(Path.of("target/photo-dual-supplier-probe.json").toFile(),report);
            assertThat(result.status()).isNotIn(TemporaryGarmentImageAnalyzer.Status.UNAVAILABLE,TemporaryGarmentImageAnalyzer.Status.INVALID_RESPONSE,TemporaryGarmentImageAnalyzer.Status.ASSET_CHANGED);
            for(var g:result.garments())assertThat(g.evidence()).isNotNull();
        }
    }
}
