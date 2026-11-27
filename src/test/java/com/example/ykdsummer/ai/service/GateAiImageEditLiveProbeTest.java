package com.example.ykdsummer.ai.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.ykdsummer.ai.config.AiProperties;
import com.example.ykdsummer.ai.config.ImageOpenAiClientProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.Base64;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/** Opt-in live verification for gateai's OpenAI-compatible image-edit endpoint. */
@EnabledIfEnvironmentVariable(named = "GATEAI_IMAGE_EDIT_LIVE_TEST", matches = "true")
class GateAiImageEditLiveProbeTest {

    @Test
    @Timeout(180)
    void editsAReferenceImageThroughGateAi() throws Exception {
        ImageOpenAiClientProperties imageProperties = new ImageOpenAiClientProperties();
        imageProperties.setBaseUrl(environmentOrDefault("IMAGE_API_BASE_URL", "https://gateai.cc"));
        imageProperties.setApiKey(required("IMAGE_API_KEY"));

        AiProperties aiProperties = new AiProperties();
        aiProperties.setImageModel(environmentOrDefault("IMAGE_MODEL", "gpt-image-2"));
        aiProperties.setImageTimeout(java.time.Duration.ofSeconds(120));

        AsyncImageEditGateway.EditResult result = new OpenAiImageEditGateway(
                imageProperties, aiProperties, new ObjectMapper())
                .edit("保留构图，把蓝色方块改成红色方块，只修改颜色，不添加文字。", dataUrl(sourcePng()));

        assertThat(result.hasImage()).as(result.errorMessage()).isTrue();
        assertThat(ImageIO.read(new java.io.ByteArrayInputStream(result.imageBytes()))).isNotNull();
    }

    private static byte[] sourcePng() throws Exception {
        BufferedImage image = new BufferedImage(256, 256, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = image.createGraphics();
        try {
            graphics.setColor(Color.WHITE);
            graphics.fillRect(0, 0, 256, 256);
            graphics.setColor(new Color(20, 90, 210));
            graphics.fillRect(48, 48, 160, 160);
        } finally {
            graphics.dispose();
        }
        try (ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            ImageIO.write(image, "png", output);
            return output.toByteArray();
        }
    }

    private static String dataUrl(byte[] bytes) {
        return "data:image/png;base64," + Base64.getEncoder().encodeToString(bytes);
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
