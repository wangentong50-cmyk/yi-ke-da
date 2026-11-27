package com.example.ykdsummer.ai.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.ykdsummer.ai.config.AiProperties;
import com.openai.client.okhttp.OpenAIOkHttpClient;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/** Opt-in live verification for gateai's OpenAI-compatible text-to-image endpoint. */
@EnabledIfEnvironmentVariable(named = "GATEAI_IMAGE_LIVE_TEST", matches = "true")
class GateAiImageGenerationLiveProbeTest {

    @Test
    @Timeout(180)
    void generatesDecodablePngThroughGateAi() throws Exception {
        AiProperties properties = new AiProperties();
        properties.setImageProvider("openai");
        properties.setImageModel(environmentOrDefault("IMAGE_MODEL", "gpt-image-2"));
        properties.setImageSize("1024x1024");
        properties.setImageQuality("high");

        var client = OpenAIOkHttpClient.builder()
                .baseUrl(normalizeBaseUrl(environmentOrDefault("IMAGE_API_BASE_URL", "https://gateai.cc")))
                .apiKey(required("IMAGE_API_KEY"))
                .build();
        try {
            AiImageGenerationService.Result result = new AiImageGenerationService(client, properties)
                    .generate("gateai-live-probe", "白色背景上的极简蓝色衬衫产品图，不要人物，不要文字");

            assertThat(result.hasImage()).as(result.errorMessage()).isTrue();
            BufferedImage image = ImageIO.read(new ByteArrayInputStream(result.imageBytes()));
            assertThat(image).isNotNull();
            assertThat(image.getWidth()).isPositive();
            assertThat(image.getHeight()).isPositive();
        } finally {
            client.close();
        }
    }

    private static String normalizeBaseUrl(String value) {
        String normalized = value.strip().replaceFirst("/+$", "");
        return normalized.endsWith("/v1") ? normalized : normalized + "/v1";
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Missing live test environment variable: " + name);
        }
        return value;
    }

    private static String environmentOrDefault(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }
}
