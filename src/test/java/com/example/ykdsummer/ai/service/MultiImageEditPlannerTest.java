package com.example.ykdsummer.ai.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.ykdsummer.ai.service.LocalImageAssetStore.StoredImage;
import com.example.ykdsummer.fashion.application.FashionPersonTemplateService;
import com.example.ykdsummer.fashion.domain.FashionPersonTemplate;
import com.example.ykdsummer.fashion.domain.FashionPersonTemplateStatus;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import java.nio.file.Files;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MultiImageEditPlannerTest {
    private static final String READY_PLAN = """
            {"status":"READY","images":[
              {"index":1,"roles":["PERSON"],"personCount":1,"summary":"全身人物","confidence":0.98},
              {"index":2,"roles":["TOP"],"personCount":0,"summary":"蓝色衬衫","confidence":0.96}],
             "targetPersonIndex":1,"sourceImageIndices":[2],
             "preserve":["FACE","POSE","BACKGROUND"],
             "editInstruction":"将第2张衬衫换到第1张人物身上","clarificationQuestion":""}
            """;
    private ImageInspectionService inspection;
    private MultiImageEditPlanner planner;
    private List<StoredImage> images;

    @BeforeEach
    void setUp() {
        inspection = mock(ImageInspectionService.class);
        planner = new MultiImageEditPlanner(inspection, new ObjectMapper());
        images = List.of(
                image("img_person000001", "person"),
                image("img_top00000001", "top"),
                image("img_bottom000001", "bottom"));
    }

    @Test
    void choosesUniquePersonAndGarmentWithoutOrdinal() {
        when(inspection.inspectWithReferences(eq(images), any())).thenReturn("""
                {"status":"READY",
                 "images":[
                   {"index":1,"roles":["PERSON"],"personCount":1,"summary":"人物全身图","confidence":0.98},
                   {"index":2,"roles":["TOP"],"personCount":0,"summary":"白色衬衫","confidence":0.96},
                   {"index":3,"roles":["BOTTOM"],"personCount":0,"summary":"黑色长裤","confidence":0.95}],
                 "targetPersonIndex":1,"sourceImageIndices":[2,3],
                 "preserve":["FACE","HAIR","BODY","POSE","BACKGROUND"],
                 "editInstruction":"把第2张的上衣和第3张的裤子换到第1张人物身上",
                 "clarificationQuestion":""}
                """);

        MultiImageEditPlanner.Plan plan = planner.plan(
                "user-a", "把白色衬衫和黑色长裤换到刚才那个人身上", images);

        assertThat(plan.ready()).isTrue();
        assertThat(plan.targetAssetId()).isEqualTo(images.get(0).assetId());
        assertThat(plan.orderedAssetIds()).containsExactly(
                images.get(0).assetId(), images.get(1).assetId(), images.get(2).assetId());
        assertThat(plan.visualFacts())
                .extracting(MultiImageEditPlanner.AssetVisualFact::assetId,
                        MultiImageEditPlanner.AssetVisualFact::version,
                        MultiImageEditPlanner.AssetVisualFact::summary)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(images.get(0).assetId(), 1, "人物全身图"),
                        org.assertj.core.groups.Tuple.tuple(images.get(1).assetId(), 1, "白色衬衫"),
                        org.assertj.core.groups.Tuple.tuple(images.get(2).assetId(), 1, "黑色长裤"));
    }

    @Test
    void asksOneQuestionWhenTargetHasMultiplePeople() {
        when(inspection.inspectWithReferences(eq(images), any())).thenReturn("""
                {"status":"READY",
                 "images":[
                   {"index":1,"roles":["PERSON"],"personCount":2,"summary":"两个人","confidence":0.98},
                   {"index":2,"roles":["TOP"],"personCount":0,"summary":"衬衫","confidence":0.96}],
                 "targetPersonIndex":1,"sourceImageIndices":[2]}
                """);

        MultiImageEditPlanner.Plan plan = planner.plan("user-a", "把这件衬衫换到这个人身上", images.subList(0, 2));

        assertThat(plan.needsClarification()).isTrue();
        assertThat(plan.clarificationQuestion()).contains("哪一张");
    }

    @Test
    void invalidVisionJsonNeverBecomesReady() {
        when(inspection.inspectWithReferences(any(), any())).thenReturn("这不是结构化规划结果");

        MultiImageEditPlanner.Plan plan = planner.plan("user-a", "把这件衣服换到那个人身上", images);

        assertThat(plan.needsClarification()).isTrue();
        assertThat(plan.clarificationQuestion()).isNotBlank();
    }

    @Test
    void recentBatchIsIsolatedByUser() {
        planner.rememberBatch("user-a", images);

        assertThat(planner.recentBatch("user-a")).hasSize(3);
        assertThat(planner.recentBatch("user-b")).isEmpty();
    }

    @Test
    void latestCompletedEditBecomesBaseWhenANewGarmentArrives() {
        Instant editedAt = Instant.parse("2026-09-23T08:10:00Z");
        StoredImage editedPerson = image("img_person000001", "generated-revision", editedAt, 2);
        StoredImage newTop = image("img_top00000002", "uploaded", editedAt.plusSeconds(30), 1);

        planner.rememberBatch("user-a", images);
        planner.rememberCompletedEdit("user-a", editedPerson);
        planner.rememberBatch("user-a", List.of(newTop));

        assertThat(planner.recentBatch("user-a"))
                .containsExactly(editedPerson, newTop)
                .doesNotContain(images.get(1), images.get(2));
    }

    @Test
    void restoresLatestEditAnchorAndOnlyUploadsReceivedAfterIt() {
        Instant editedAt = Instant.parse("2026-09-23T08:10:00Z");
        StoredImage oldPersonUpload = image("img_person000001", "uploaded", editedAt.minusSeconds(120), 1);
        StoredImage oldTop = image("img_top00000001", "uploaded", editedAt.minusSeconds(110), 1);
        StoredImage editedPerson = image("img_person000001", "generated-revision", editedAt, 2);
        StoredImage newTop = image("img_top00000002", "uploaded", editedAt.plusSeconds(30), 1);

        List<StoredImage> restored = planner.restoreRecentBatch(
                "user-a", List.of(oldPersonUpload, oldTop, newTop), editedAt.plusSeconds(40), editedPerson);

        assertThat(restored).containsExactly(editedPerson, newTop);
    }

    @Test
    void restoresOriginalUploadsAcrossTheTemporaryWindowForAReferenceFollowUp() {
        Instant now = Instant.parse("2026-09-23T09:00:00Z");
        StoredImage person = image("img_person000001", "uploaded", now.minus(Duration.ofMinutes(20)), 1);
        StoredImage polo = image("img_blackpolo001", "uploaded", now.minus(Duration.ofMinutes(8)), 1);
        StoredImage generatedResult = image(
                "img_generated01", "generated-revision", now.minus(Duration.ofMinutes(2)), 2);
        planner.rememberCompletedEdit("user-a", generatedResult);

        List<StoredImage> restored = planner.restoreFollowUpBatch(
                "user-a", List.of(person, polo, generatedResult), now, generatedResult, false);

        assertThat(restored).containsExactly(person, polo);
        assertThat(planner.recentBatch("user-a")).containsExactly(person, polo);
    }

    @Test
    void collectsImagesSentInSeparateMessagesWithinTheCollectionWindow() {
        Instant firstSentAt = Instant.parse("2026-09-23T08:00:00Z");
        StoredImage person = image("img_person000001", "person", firstSentAt);
        StoredImage top = image("img_top00000001", "top", firstSentAt.plusSeconds(40));
        StoredImage bottom = image("img_bottom000001", "bottom", firstSentAt.plusSeconds(80));

        planner.rememberBatch("user-a", List.of(person));
        planner.rememberBatch("user-a", List.of(top));
        planner.rememberBatch("user-a", List.of(bottom));

        assertThat(planner.recentBatch("user-a"))
                .extracting(StoredImage::assetId)
                .containsExactly(person.assetId(), top.assetId(), bottom.assetId());
    }

    @Test
    void startsANewImageCollectionAfterTheCollectionWindowExpires() {
        Instant firstSentAt = Instant.parse("2026-09-23T08:00:00Z");
        StoredImage olderPerson = image("img_person000001", "person", firstSentAt);
        StoredImage newerTop = image("img_top00000001", "top",
                firstSentAt.plus(IMAGE_COLLECTION_WINDOW_FOR_TEST).plusSeconds(1));

        planner.rememberBatch("user-a", List.of(olderPerson));
        planner.rememberBatch("user-a", List.of(newerTop));

        assertThat(planner.recentBatch("user-a"))
                .extracting(StoredImage::assetId)
                .containsExactly(newerTop.assetId());
    }

    @Test
    void restoresLatestTemporaryUploadBatchAfterProcessRestart() {
        Instant now = Instant.parse("2026-09-23T09:00:00Z");
        StoredImage oldUpload = image("img_oldupload001", "old", now.minus(Duration.ofMinutes(20)));
        StoredImage person = image("img_person000001", "person", now.minusSeconds(80));
        StoredImage top = image("img_top00000001", "top", now.minusSeconds(40));
        StoredImage bottom = image("img_bottom000001", "bottom", now.minusSeconds(10));
        StoredImage generated = new StoredImage("img_generated01", 1, Path.of("generated.png"), "",
                "", now.minusSeconds(5), "image/png", "generated", "");

        List<StoredImage> restored = planner.restoreRecentBatch(
                "user-a", List.of(generated, bottom, oldUpload, top, person), now);

        assertThat(restored).extracting(StoredImage::assetId)
                .containsExactly(person.assetId(), top.assetId(), bottom.assetId());
        assertThat(planner.recentBatch("user-a")).isEqualTo(restored);
    }

    @Test
    void restoresThePersistedActiveTemplateWhenOnlyANewGarmentArrives(@TempDir Path root) {
        LocalImageAssetStore store = new LocalImageAssetStore(root);
        StoredImage person = store.saveIncoming("user-a", "已启用人物模板", new byte[]{1, 2}, "image/png");
        StoredImage top = store.saveIncoming("user-a", "新上衣", new byte[]{3, 4}, "image/png");
        FashionPersonTemplateService templates = mock(FashionPersonTemplateService.class);
        when(templates.active("user-a")).thenReturn(java.util.Optional.of(new FashionPersonTemplate(
                "template-1", 1L, "test", 1L, person.assetId(), person.version(),
                "默认模特", FashionPersonTemplateStatus.READY, "清晰", "",
                java.math.BigDecimal.ONE, true, person.createdAt(), person.createdAt())));
        planner.setImageStore(store);
        planner.setPersonTemplates(templates);

        List<StoredImage> restored = planner.restoreRecentBatch(
                "user-a", List.of(top), top.createdAt().plusSeconds(1));

        assertThat(restored).containsExactly(person, top);
    }

    @Test
    void textOnlyPlanningPairsASingleRecentUploadWithThePinnedTemplateAfterAnotherTask(@TempDir Path root) {
        LocalImageAssetStore store = new LocalImageAssetStore(root);
        StoredImage person = store.saveIncoming("user-a", "已启用人物模板", new byte[]{1, 2}, "image/png");
        StoredImage top = store.saveIncoming("user-a", "刚上传的上衣", new byte[]{3, 4}, "image/png");
        FashionPersonTemplateService templates = mock(FashionPersonTemplateService.class);
        when(templates.active("user-a")).thenReturn(java.util.Optional.of(new FashionPersonTemplate(
                "template-1", 1L, "test", 1L, person.assetId(), person.version(),
                "默认模特", FashionPersonTemplateStatus.READY, "清晰", "",
                java.math.BigDecimal.ONE, true, person.createdAt(), person.createdAt())));
        planner.setImageStore(store);
        planner.setPersonTemplates(templates);
        planner.rememberCompletedEdit("user-a", image(
                "img_previousresult", "generated-revision", top.createdAt().minusSeconds(5), 2));
        planner.rememberBatch("user-a", List.of(top));
        when(inspection.inspectWithReferences(eq(List.of(person,
                image("img_previousresult", "generated-revision", top.createdAt().minusSeconds(5), 2), top)), any()))
                .thenReturn("""
                        {"status":"READY","images":[
                          {"index":1,"roles":["PERSON"],"personCount":1,"summary":"当前启用的默认模特","confidence":0.99},
                          {"index":2,"roles":["PERSON"],"personCount":1,"summary":"另一轮换装结果中的男生","confidence":0.98},
                          {"index":3,"roles":["TOP"],"personCount":0,"summary":"刚上传的上衣","confidence":0.98}],
                         "targetPersonIndex":1,"sourceImageIndices":[3],
                         "preserve":["FACE","POSE","BACKGROUND"],
                         "editInstruction":"把新上衣换到当前启用的默认模特身上","clarificationQuestion":""}
                        """);

        MultiImageEditPlanner.Plan plan = planner.planRecent("user-a", "把这件上衣换到我的模特身上");

        assertThat(plan.ready())
                .as("status=%s, question=%s, candidates=%s",
                        plan.status(), plan.clarificationQuestion(), plan.orderedAssetIds())
                .isTrue();
        assertThat(plan.targetAssetId()).isEqualTo(person.assetId());
        assertThat(plan.orderedAssetIds()).containsExactly(person.assetId(), top.assetId());
    }

    @Test
    void doesNotRestoreExpiredOrFutureDatedUploads() {
        Instant now = Instant.parse("2026-09-23T09:00:00Z");
        StoredImage expired = image("img_expired0001", "expired", now.minus(Duration.ofHours(1)).minusSeconds(1));
        StoredImage future = image("img_future00001", "future", now.plusSeconds(1));

        assertThat(planner.restoreRecentBatch("user-a", List.of(expired, future), now)).isEmpty();
        assertThat(planner.recentBatch("user-a")).isEmpty();
    }

    @Test
    void reusesVersionBoundFactsForTextOnlyReplanningAndKeepsReadableTags(@TempDir Path root) throws Exception {
        LocalImageAssetStore store = new LocalImageAssetStore(root);
        ChatCompletionsVisionGateway vision = mock(ChatCompletionsVisionGateway.class);
        when(vision.visionModelName()).thenReturn("vision-test-v1");
        when(vision.inspectWithReferences(any(), any())).thenReturn(READY_PLAN);
        when(vision.inspectText(any())).thenReturn(READY_PLAN.replace(
                "将第2张衬衫换到第1张人物身上", "将衬衫款式作为参考，仅替换人物上衣"));
        ImageInspectionService realInspection = new ImageInspectionService(vision, store);
        MultiImageEditPlanner realPlanner = new MultiImageEditPlanner(realInspection, new ObjectMapper());
        StoredImage person = store.saveIncoming("user-a", "人物照", new byte[]{1, 2, 3}, "image/png");
        StoredImage shirt = store.saveIncoming("user-a", "蓝色衬衫", new byte[]{4, 5, 6}, "image/png");
        List<StoredImage> batch = List.of(person, shirt);

        MultiImageEditPlanner.Plan first = realPlanner.plan("user-a", "把第2张衬衫换到第1张", batch);
        MultiImageEditPlanner.Plan second = realPlanner.plan("user-a", "只替换上衣，其他保持不变", batch);

        assertThat(first.ready()).isTrue();
        assertThat(second.ready()).isTrue();
        assertThat(second.editInstruction()).contains("仅替换人物上衣");
        verify(vision, times(1)).inspectWithReferences(any(), any());
        verify(vision, times(1)).inspectText(any());
        assertThat(store.find("user-a", person.assetId(), person.version()).orElseThrow().tags())
                .contains("全身人物", "visual-facts-v1");
        assertThat(store.find("user-a", shirt.assetId(), shirt.version()).orElseThrow().tags())
                .contains("蓝色衬衫", "visual-facts-v1");
    }

    @Test
    void doesNotReuseCachedFactsAcrossUsersOrImageVersions(@TempDir Path root) throws Exception {
        LocalImageAssetStore store = new LocalImageAssetStore(root);
        ChatCompletionsVisionGateway vision = mock(ChatCompletionsVisionGateway.class);
        when(vision.visionModelName()).thenReturn("vision-test-v1");
        when(vision.inspectWithReferences(any(), any())).thenReturn(READY_PLAN);
        when(vision.inspectText(any())).thenReturn(READY_PLAN);
        MultiImageEditPlanner realPlanner = new MultiImageEditPlanner(
                new ImageInspectionService(vision, store), new ObjectMapper());
        StoredImage person = store.saveIncoming("user-a", "人物照", new byte[]{1, 2, 3}, "image/png");
        StoredImage shirt = store.saveIncoming("user-a", "蓝色衬衫", new byte[]{4, 5, 6}, "image/png");
        realPlanner.plan("user-a", "把衬衫换到人物身上", List.of(person, shirt));

        realPlanner.plan("user-b", "把衬衫换到人物身上", List.of(person, shirt));
        StoredImage revisedPerson = store.saveRevision(
                "user-a", person.assetId(), "换了新人物照", new byte[]{7, 8, 9}, null);
        realPlanner.plan("user-a", "把衬衫换到新人物身上", List.of(revisedPerson, shirt));

        verify(vision, times(3)).inspectWithReferences(any(), any());
        verify(vision, never()).inspectText(any());
    }

    private static StoredImage image(String id, String prompt) {
        return image(id, prompt, Instant.now());
    }

    private static StoredImage image(String id, String prompt, Instant createdAt) {
        return image(id, "uploaded", createdAt, 1);
    }

    private static StoredImage image(String id, String source, Instant createdAt, int version) {
        return new StoredImage(id, version, Path.of(id + "-v" + version + ".png"), "", "",
                createdAt, "image/png", source, "");
    }

    private static final Duration IMAGE_COLLECTION_WINDOW_FOR_TEST = Duration.ofMinutes(5);
}
