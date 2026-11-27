package com.example.ykdsummer.ai.service;

import com.example.ykdsummer.ai.config.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Opt-in review of already generated, explicitly authorized local photos. Never calls an image generator. */
@EnabledIfEnvironmentVariable(named="IMAGE_REVIEW_REPLAY",matches="true")
class ImageCandidateReviewReplayLiveTest {
    @TempDir Path root;
    @Test void originalShoulderBagIsPreservedInLatestExistingCandidate()throws Exception {
        String user="authorized-local-review";var assets=new LocalImageAssetStore(root);
        Path fixtures=Path.of(System.getenv("IMAGE_REVIEW_FIXTURES"));
        var person=assets.saveIncoming(user,"original",Files.readAllBytes(fixtures.resolve("person.jpg")),"image/jpeg");
        var garment=assets.saveIncoming(user,"board",Files.readAllBytes(fixtures.resolve("latest-board.png")),"image/png");
        var output=assets.saveGeneratedDetached(user,"existing-result",Files.readAllBytes(fixtures.resolve("rejected-result.png")),null);
        var connection=new ChatCompletionsConnectionProperties();connection.setBaseUrl(System.getenv("REVIEW_VISION_BASE"));connection.setApiKey(System.getenv("REVIEW_VISION_KEY"));
        var properties=new AiProperties();properties.setVisionModel(System.getenv("REVIEW_VISION_MODEL"));
        properties.setVisionReasoningEffort(System.getenv("REVIEW_VISION_REASONING"));
        properties.setVisionMaxCompletionTokens(Integer.parseInt(System.getenv("REVIEW_VISION_MAX_TOKENS")));
        var inspection=spy(new ImageInspectionService(new ChatCompletionsVisionGateway(new ObjectMapper(),connection,properties),assets));
        // Reproduce the persisted first verdict, then run the new independent comparison against the real pixels.
        doReturn("FAIL\nSHOES_ACCESSORIES=DIFFERENT：声称新增包带；FACE_HAIR=MATCH：脸一致；POSE_PROPORTIONS=MATCH：姿势一致；BACKGROUND_LIGHTING=MATCH：背景一致")
            .doCallRealMethod().when(inspection).inspectAuditReferences(anyList(),anyString(),eq(ImageInspectionService.AuditScope.PERSON_SCENE));
        var review=new ImageCandidateReviewService(assets,inspection).review(user,
            new ImageRenderScope.References(user,person.assetId(),1,garment.assetId(),1,"OUTFIT_TOP_AND_BOTTOM"),output,Duration.ofSeconds(80));
        Path report=Path.of(System.getenv("IMAGE_REVIEW_REPORT"));
        Files.writeString(report,new ObjectMapper().writeValueAsString(Map.of("accepted",review.accepted(),"pending",review.pending(),"evidence",review.evidence(),"newImageSubmissions",0)));
        assertThat(review.accepted()).withFailMessage(review.evidence()).isTrue();
        verify(inspection,times(2)).inspectAuditReferences(anyList(),anyString(),eq(ImageInspectionService.AuditScope.PERSON_SCENE));
    }
}
