package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.example.ykdsummer.ai.config.AiProperties;
import com.example.ykdsummer.ai.config.ChatCompletionsConnectionProperties;
import com.example.ykdsummer.ai.config.ImageOpenAiClientProperties;
import com.example.ykdsummer.ai.service.*;
import com.example.ykdsummer.ai.tool.ImageTaskCompletionEvent;
import com.example.ykdsummer.ai.tool.ImageTaskRunner;
import com.example.ykdsummer.fashion.config.FashionTryOnProperties;
import com.example.ykdsummer.fashion.domain.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/** Bounded real provider/audit isolation; only pre-existing public fixtures, no customer/OSS/DB writes. */
@EnabledIfEnvironmentVariable(named = "SELECTED_OUTFIT_AUDIT_LIVE_TEST", matches = "true")
class FashionSelectedOutfitAuditLiveProbeTest {
    @Test @Timeout(510)
    void rendersAndAuditsPublicReferencesWithoutTheBrowserOrCloudAssetTransport() throws Exception {
        try (var config = new SpringApplicationBuilder(ProbeConfiguration.class)
                .web(WebApplicationType.NONE).profiles("local").logStartupInfo(false)
                .run("--spring.config.additional-location=file:src/main/resources/", "--spring.main.banner-mode=off")) {
            var ai = config.getBean(AiProperties.class);
            var edit = new OpenAiImageEditGateway(config.getBean(ImageOpenAiClientProperties.class), ai, new ObjectMapper());
            var vision = new ChatCompletionsVisionGateway(new ObjectMapper(), config.getBean(ChatCompletionsConnectionProperties.class), ai);
            String user = "public-audit-probe-" + UUID.randomUUID();
            var images = new LocalImageAssetStore(Path.of("target", "public-audit-probe-assets"));
            var person = images.saveIncoming(user, "public Pexels person", Files.readAllBytes(Path.of("target/kiosk-public-person.jpg")), "image/jpeg");
            var board = images.saveIncoming(user, "public preverified garment board", Files.readAllBytes(Path.of("target/cutout-reuse-board-2.png")), "image/png");
            var selected = new FashionSelectedOutfitStore.Option(1, List.of(
                    new FashionSelectedOutfitStore.Garment("TEMPORARY_UPLOAD", 0, "", "橙色外套", "OUTERWEAR", "JACKET", "ORANGE", user, board.assetId(), 1),
                    new FashionSelectedOutfitStore.Garment("EXTERNAL_CANDIDATE", 0, "public-pants", "橄榄绿色长裤", "BOTTOM", "PANTS", "OLIVE", user, board.assetId(), 1)
            ), "橙色外套与橄榄绿色长裤", "PUBLIC_FIXTURE", List.of());
            var selections = new FashionSelectedOutfitStore();
            selections.open(user, "public-outfit", "TEMPORARY_MIXED", List.of(selected));
            selections.select(user, 1);
            var outfits = mock(FashionSelectedOutfitService.class);
            when(outfits.personImage(user, person.assetId(), person.version())).thenReturn(person);
            when(outfits.compose(user, selected)).thenReturn(new FashionSelectedOutfitService.Board(board, images.readBytes(board)));
            var templates = mock(FashionPersonTemplateService.class);
            var now = Instant.now();
            when(templates.active(user)).thenReturn(Optional.of(new FashionPersonTemplate("public-template", 1, "", 1,
                    person.assetId(), person.version(), "公共全身人物照", FashionPersonTemplateStatus.READY, "可用", "", BigDecimal.ONE, true, now, now)));
            var renderer = new ReferenceImageVirtualTryOnService(new AiImageGenerationService(null, ai, edit), images);
            var tasks = new ImageTaskStatusStore();
            var published = new AtomicReference<ImageTaskCompletionEvent>();
            var service = new FashionSelectedOutfitTryOnService(selections, outfits, templates, renderer, images,
                    new ImageInspectionService(vision, images), tasks, ImageTaskRunner.inline(), published::set, new FashionTryOnProperties());
            long started = System.nanoTime();
            var submitted = service.submit(user);
            var task = tasks.find(user, submitted.task().taskId()).orElseThrow();
            var result = Map.of("status", task.status().name(), "failure", task.failureSummary(),
                    "seconds", (System.nanoTime() - started) / 1_000_000_000.0,
                    "published", published.get() != null && !published.get().failed());
            Files.writeString(Path.of("target/tryon-audit-component-report.json"), new ObjectMapper().writerWithDefaultPrettyPrinter().writeValueAsString(result));
            System.out.println("PUBLIC_AUDIT_COMPONENT " + new ObjectMapper().writeValueAsString(result));
            if (task.status() == ImageTaskStatusStore.Status.SUCCEEDED) {
                var output = service.output(user, task).orElseThrow();
                Files.write(Path.of("target/tryon-audit-component-result.png"), images.readBytes(output));
                Files.writeString(Path.of("target/tryon-audit-component-reviews.txt"), output.tags());
            }
            assertThat(task.status()).as(task.failureSummary()).isEqualTo(ImageTaskStatusStore.Status.SUCCEEDED);
            assertThat(published.get()).isNotNull();
            assertThat(published.get().failed()).isFalse();
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties({AiProperties.class, ImageOpenAiClientProperties.class, ChatCompletionsConnectionProperties.class})
    static class ProbeConfiguration { }
}
