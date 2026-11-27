package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.ykdsummer.ai.service.ChatCompletionsVisionGateway;
import com.example.ykdsummer.ai.service.ImageInspectionService;
import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import com.example.ykdsummer.fashion.domain.ClothingCompletenessStatus;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/** Provider-backed 24-image intake gate over the frozen retrieval export. */
@SpringBootTest(properties = {
        "ilink.enabled=false",
        "app.persistence.enabled=false",
        "app.persistence.redis.enabled=false",
        "oss.image.enabled=false",
        "app.admin.enabled=false"
}, webEnvironment = SpringBootTest.WebEnvironment.NONE)
@EnabledIfEnvironmentVariable(named = "FASHION_VISION_LIVE_TEST", matches = "true")
class FashionVision24ImageLiveProbeTest {
    @Autowired private ChatCompletionsVisionGateway visionGateway;
    @Autowired private ObjectMapper objectMapper;

    @Test
    @Timeout(300)
    void analyzesTwentyFourFrozenGarmentImagesWithoutTruncatedOrEmptyPayloads() throws Exception {
        Path source = Path.of("target/fashion-recall-final/images");
        assertThat(Files.isDirectory(source)).as("frozen image export").isTrue();
        List<Path> images = Files.list(source)
                .filter(Files::isRegularFile)
                .filter(path -> path.toString().toLowerCase().endsWith(".png"))
                .sorted(Comparator.comparing(Path::toString))
                .limit(24)
                .toList();
        assertThat(images).hasSize(24);

        Path temp = Files.createTempDirectory("fashion-vision-24-");
        int nonEmpty = 0;
        int ready = 0;
        long started = System.nanoTime();
        try {
            LocalImageAssetStore store = new LocalImageAssetStore(temp);
            FashionVisionCandidateAnalyzer analyzer = new FashionVisionCandidateAnalyzer(
                    new ImageInspectionService(visionGateway, store), objectMapper);
            for (int index = 0; index < images.size(); index++) {
                byte[] bytes = Files.readAllBytes(images.get(index));
                var analysis = analyzer.analyze(store.saveIncoming(
                        "fashion-vision-24", "frozen garment " + (index + 1), bytes, "image/png"));
                if (!analysis.candidates().isEmpty()) nonEmpty++;
                if (analysis.candidates().stream()
                        .anyMatch(candidate -> candidate.completenessStatus() == ClothingCompletenessStatus.READY)) {
                    ready++;
                }
            }
        } finally {
            try (var paths = Files.walk(temp)) {
                paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                    try { Files.deleteIfExists(path); } catch (Exception ignored) { }
                });
            }
        }
        long durationMs = Duration.ofNanos(System.nanoTime() - started).toMillis();
        System.out.printf("FASHION_VISION_24_PROBE images=%d nonEmpty=%d ready=%d durationMs=%d%n",
                images.size(), nonEmpty, ready, durationMs);
        assertThat(nonEmpty).isGreaterThanOrEqualTo(22);
        assertThat(ready).isGreaterThanOrEqualTo(20);
    }
}
