package com.example.ykdsummer.ai.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.ykdsummer.ai.config.AiProperties;
import com.example.ykdsummer.ai.config.ImageOpenAiClientProperties;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/** Opt-in live check for the configured Jundao OpenAI Images-compatible endpoint. */
@EnabledIfEnvironmentVariable(named = "JUNDAO_IMAGE_LIVE_TEST", matches = "true")
@SpringBootTest(
        properties = {
                "ilink.enabled=false",
                "app.persistence.enabled=false",
                "app.persistence.redis.enabled=false",
                "app.admin.enabled=false",
                "app.fashion.semantic.enabled=false",
                "app.fashion.reference.enabled=false"
        },
        webEnvironment = SpringBootTest.WebEnvironment.NONE
)
class JundaoImageGenerationLiveProbeTest {

    @Autowired
    private AiImageGenerationService imageService;

    @Autowired
    private ImageOpenAiClientProperties imageProperties;

    @Autowired
    private AiProperties aiProperties;

    @Test
    @Timeout(180)
    void runsConfiguredImageGenerationAndDecodesTheReturnedPng(@TempDir Path tempDirectory) throws Exception {
        assertThat(imageProperties.getBaseUrl()).contains("api.lk888.ai/v1");
        assertThat(imageProperties.getApiKey())
                .as("Jundao image API key must be configured outside Git")
                .isNotBlank()
                .isNotEqualTo("not-configured");

        AiImageGenerationService.Result result = imageService.generate(
                "jundao-live-tool-test",
                "白色背景上的极简浅灰色短袖上衣产品图，正面居中，柔和光线，服装轮廓清晰，不要人物，不要文字。"
        );

        assertThat(result.hasImage()).as(result.errorMessage()).isTrue();
        assertThat(result.imageBytes()).isNotEmpty();
        Path output = tempDirectory.resolve("jundao-live-probe.png");
        Files.write(output, result.imageBytes());
        BufferedImage decoded = ImageIO.read(new ByteArrayInputStream(result.imageBytes()));
        assertThat(decoded).isNotNull();
        assertThat(decoded.getWidth()).isPositive();
        assertThat(decoded.getHeight()).isPositive();
        System.err.printf(
                "[jundao-image] baseUrl=%s provider=%s model=%s bytes=%d size=%dx%d%n",
                imageProperties.getBaseUrl(), aiProperties.getImageProvider(), aiProperties.getImageModel(),
                result.imageBytes().length, decoded.getWidth(), decoded.getHeight());
    }
}
