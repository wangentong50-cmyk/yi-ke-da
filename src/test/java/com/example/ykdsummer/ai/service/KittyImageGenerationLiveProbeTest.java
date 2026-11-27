package com.example.ykdsummer.ai.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.ykdsummer.ai.config.AiProperties;
import com.example.ykdsummer.ai.config.ImageOpenAiClientProperties;
import com.example.ykdsummer.ai.tool.ImageTaskRunner;
import com.example.ykdsummer.ai.tool.ImageTools;
import com.example.ykdsummer.ai.tool.ToolArtifactCollector;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.nio.file.Path;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/** Opt-in live check for the configured Kitty OpenAI Images-compatible endpoint. */
@EnabledIfEnvironmentVariable(named = "KITTY_IMAGE_LIVE_TEST", matches = "true")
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
class KittyImageGenerationLiveProbeTest {

    @Autowired
    private AiImageGenerationService imageService;

    @Autowired
    private ImageOpenAiClientProperties imageProperties;

    @Autowired
    private AiProperties aiProperties;

    @Test
    @Timeout(180)
    void runsUserImageToolThroughKittyAndPersistsDecodableImage(@TempDir Path tempDirectory) throws Exception {
        assertThat(imageProperties.getBaseUrl()).contains("kittyapi.xyz/v1");
        assertThat(imageProperties.getApiKey())
                .as("Kitty image API key must be configured outside Git")
                .isNotBlank()
                .isNotEqualTo("not-configured");

        String userId = "kitty-live-tool-test";
        ToolArtifactCollector artifacts = new ToolArtifactCollector();
        artifacts.begin(userId);
        ImageTaskStatusStore taskStore = new ImageTaskStatusStore();
        LocalImageAssetStore imageStore = new LocalImageAssetStore(tempDirectory);
        ImageTools imageTools = new ImageTools(
                imageService,
                imageStore,
                artifacts,
                ImageInspectionService.unavailable(),
                taskStore,
                ImageTaskRunner.inline(),
                AiTraceLogger.disabled());

        String response = imageTools.generateImage(
                "生成一张简洁的白色背景产品展示图：一件浅灰色短袖上衣，居中构图，柔和光线，不要文字。"
        );

        ImageTaskStatusStore.ImageTask task = taskStore.latest(userId).orElseThrow();
        assertThat(response).contains("图片任务已提交后台", task.taskId());
        assertThat(task.status()).isEqualTo(ImageTaskStatusStore.Status.SUCCEEDED);
        assertThat(task.resultAssetId()).startsWith("img_");

        LocalImageAssetStore.StoredImage stored = imageStore.current(userId).orElseThrow();
        assertThat(stored.assetId()).isEqualTo(task.resultAssetId());
        byte[] bytes = imageStore.readBytes(stored);
        assertThat(bytes).isNotEmpty();
        BufferedImage decoded = ImageIO.read(new ByteArrayInputStream(bytes));
        assertThat(decoded).isNotNull();
        assertThat(decoded.getWidth()).isPositive();
        assertThat(decoded.getHeight()).isPositive();
        System.err.printf(
                "[kitty-image] baseUrl=%s model=%s bytes=%d size=%dx%d%n",
                imageProperties.getBaseUrl(), aiProperties.getImageModel(), bytes.length,
                decoded.getWidth(), decoded.getHeight());
    }
}
