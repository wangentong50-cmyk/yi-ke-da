package com.example.ykdsummer.ai.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.ykdsummer.ai.config.AiProperties;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/** Explicitly enabled live probe; ordinary test runs never consume image quota. */
@EnabledIfEnvironmentVariable(named = "RUN_DASHSCOPE_IMAGE_LIVE_PROBE", matches = "true")
class DashScopeImageGenerationLiveProbeTest {

    @Test
    void generatesRealPngWithConfiguredDashScopeKey() throws Exception {
        AiProperties properties = new AiProperties();
        properties.setDashscopeImageApiKey(System.getenv("DASHSCOPE_IMAGE_API_KEY"));
        properties.setDashscopeImageModel("wanx2.1-t2i-turbo");
        properties.setImageSize("1024x1024");
        properties.setImageTimeout(Duration.ofMinutes(3));
        properties.setImagePollInterval(Duration.ofSeconds(2));

        DashScopeImageGenerationGateway.Result result = new DashScopeImageGenerationGateway(properties)
                .generate("一套适合杭州夏日通勤的简洁穿搭概念图，白色背景，服装细节清晰，不要文字");

        assertThat(result.hasImage()).as(result.errorMessage()).isTrue();
        byte[] image = result.imageBytes();
        assertThat(image).startsWith((byte) 0x89, (byte) 0x50, (byte) 0x4e, (byte) 0x47);
        Path output = Path.of("target", "dashscope-image-live-probe.png");
        Files.createDirectories(output.getParent());
        Files.write(output, image);
        assertThat(Files.size(output)).isGreaterThan(10_000L);
    }
}
