package com.example.ykdsummer.ai.service;

import com.example.ykdsummer.ai.config.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.openai.client.OpenAIClient;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

/** One public image edit through the real fallback adapter; no live primary image submission. */
@EnabledIfEnvironmentVariable(named="TT_FALLBACK_LIVE",matches="true")
class ImageFallbackLiveProbeTest {
    @Test void definitePrimaryRejectionRunsOnePublicCutoutThroughRealFallback()throws Exception{
        var json=new ObjectMapper();var ai=new AiProperties();ai.setImageTimeout(Duration.ofSeconds(150));ai.setImageSize("1024x1024");
        var settings=new ImageFallbackProperties();settings.setEnabled(true);settings.setApiKey(System.getenv("TT_FALLBACK_KEY"));
        var primary=mock(AsyncImageEditGateway.class);when(primary.edit(anyString(),anyList(),any())).thenReturn(AsyncImageEditGateway.EditResult.rejected("fixture primary HTTP402"));
        var service=new AiImageGenerationService(mock(OpenAIClient.class),ai,primary);var connection=new ImageOpenAiClientProperties();connection.setBaseUrl("https://kittyapi.xyz/v1");service.setFallback(new ImageFallbackService(settings,ai,json),connection);
        var bytes=Files.readAllBytes(Path.of("target/photo-live-crop-007.png"));var refs=List.of("data:image/png;base64,"+Base64.getEncoder().encodeToString(bytes));long started=System.nanoTime();
        var result=service.revise("public-fallback-probe","Extract only the black and white upper garment from this public reference, keep the complete original garment, pattern and all visible details. Present it centered on a plain white background without person, skin, hanger, or added text. Do not recolor the clothing.",refs,Duration.ofSeconds(150));
        var report=new LinkedHashMap<String,Object>();report.put("inputScope","public face-free fixture; primary rejection mocked; real TT fallback edit");report.put("model","tt-image-2");report.put("fallbackSubmissions",1);report.put("elapsedMs",(System.nanoTime()-started)/1_000_000);report.put("hasImage",result.hasImage());
        if(result.hasImage()){report.put("quality",PhotoImageQuality.inspect(result.imageBytes()));Files.write(Path.of("target/tt-fallback-public-cutout.png"),result.imageBytes());}
        json.writerWithDefaultPrettyPrinter().writeValue(Path.of("target/tt-fallback-live-probe.json").toFile(),report);
        assertThat(result.hasImage()).isTrue();assertThat(PhotoImageQuality.inspect(result.imageBytes()).get("usable")).isEqualTo(true);verify(primary,times(1)).edit(anyString(),eq(refs),any());
    }
}
