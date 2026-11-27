package com.example.ykdsummer.ai.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import com.example.ykdsummer.ai.model.AiImage;
import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import com.example.ykdsummer.ai.service.OssImageAssetStore;
import com.example.ykdsummer.ai.service.TemporaryGarmentImageAnalyzer;
import com.example.ykdsummer.ai.service.TemporaryGarmentReferenceStore;
import com.example.ykdsummer.localchat.LocalChatCandidateActionService.QuickAction;
import com.example.ykdsummer.localchat.LocalChatIngressService;
import com.example.ykdsummer.testsupport.OssLiveTestConfiguration;
import com.example.ykdsummer.storefront.StorefrontOwnClothesService;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/** Explicit read-only replay. References and pending choices exist only in this test's memory. */
@EnabledIfEnvironmentVariable(named = "FASHION_RECOGNITION_BINDING_LIVE_TEST", matches = "true")
class StorefrontOwnClothesOssHistoryLiveTest {
    @Test
    @Timeout(120)
    void bindsTheExistingRealPhotoWithoutDependingOnOssHistoryListing() throws Exception {
        var mapper = new ObjectMapper().findAndRegisterModules();
        var audit = mapper.readTree(Path.of(System.getenv("FASHION_RECOGNITION_AUDIT")).toFile());
        String user = audit.path("identity").path("scoped_user_id").asText();
        var snapshot = mapper.readTree(audit.path("visual").path("snapshot_json").asText());
        var result = mapper.treeToValue(snapshot.path("analyses").get(0).path("result"), TemporaryGarmentImageAnalyzer.Result.class);
        var images = new OssImageAssetStore(OssLiveTestConfiguration.imageProperties());
        try {
            var image = images.find(user, result.assetId(), result.version()).orElseThrow();
            byte[] bytes = images.readBytes(image);
            assertThat(LocalImageAssetStore.sha256(bytes)).isEqualTo(result.contentHash());
            var references = new TemporaryGarmentReferenceStore(); // No database persistence configured.
            assertThat(references.remember(user, result)).isNotEmpty();
            var ingress = mock(LocalChatIngressService.class);
            var service = new StorefrontOwnClothesService(references, images, ingress);
            var choices = service.choices(user, List.of(new AiImage(image.mediaType(), bytes)));
            assertThat(choices).extracting(QuickAction::label)
                    .containsExactly("推荐上装（保留下装）", "推荐下装（保留上装）");
            assertThat(references.pendingChoice(user, images)).hasSize(2)
                    .allSatisfy(g -> assertThat(g.assetId()).isEqualTo(image.assetId()));
            verifyNoInteractions(ingress);
            var history = images.recent(user, 500);
            assertThat(history).anyMatch(g -> g.assetId().equals(image.assetId()));
            var evidence = Map.of("status", "PASS", "directions", choices.stream().map(QuickAction::label).toList(),
                    "exactAsset", image.assetId(), "version", image.version(), "hashVerified", true,
                    "historyCount", history.size(), "customerDatabaseModified", false, "modelInvoked", false);
            Files.writeString(Path.of("target/recognition-binding-live.json"), mapper.writerWithDefaultPrettyPrinter().writeValueAsString(evidence));
            System.out.println("RECOGNITION_BINDING_LIVE " + mapper.writeValueAsString(evidence));
        } finally {
            images.close();
        }
    }
}
