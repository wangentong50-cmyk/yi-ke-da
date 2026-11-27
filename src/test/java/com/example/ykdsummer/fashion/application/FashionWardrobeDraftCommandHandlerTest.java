package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.ykdsummer.fashion.domain.ClothingCandidate;
import com.example.ykdsummer.fashion.domain.ClothingCandidateStatus;
import com.example.ykdsummer.fashion.domain.ClothingCompletenessStatus;
import com.example.ykdsummer.fashion.domain.FashionImageAsset;
import com.example.ykdsummer.fashion.domain.GarmentCutoutTask;
import com.example.ykdsummer.fashion.domain.GarmentCutoutTaskStatus;
import com.example.ykdsummer.fashion.domain.GarmentDraftVersion;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class FashionWardrobeDraftCommandHandlerTest {

    @Test
    void treatsRecoveredImageConfirmationAndWindowSynonymAsDeterministicFollowUps() {
        assertThat(FashionWardrobeDraftCommandHandler.isDeterministicFollowUp(
                "确认把刚才识别出的衣服加入橱窗")).isTrue();
        assertThat(FashionWardrobeDraftCommandHandler.isDeterministicFollowUp("查看处理进度")).isTrue();
        assertThat(FashionWardrobeDraftCommandHandler.isDeterministicFollowUp(
                "请描述这张图片里的衣服")).isFalse();
    }

    @Test
    void submitsDurableRevisionForAnExplicitLengthChangeToTheOnlyPendingDraft() {
        FashionWardrobeIngestionService ingestion = mock(FashionWardrobeIngestionService.class);
        when(ingestion.awaitingFinalConfirmationCandidates("wechat-user")).thenReturn(List.of(candidate("candidate-1")));
        when(ingestion.draftVersions("wechat-user", "candidate-1")).thenReturn(List.of(version(1, true)));
        FashionWardrobeDraftCommandHandler handler = new FashionWardrobeDraftCommandHandler(ingestion);

        String reply = handler.handle("wechat-user", "把这一版加长一点吧").orElseThrow();

        assertThat(reply).contains("已提交", "第1版", "第2版", "自动");
        verify(ingestion).reviseDraft(eq("wechat-user"), eq("candidate-1"), eq(1), eq("把这一版加长一点吧"));
    }

    @Test
    void routesExplicitOriginalPhotoLanguageToRecut() {
        FashionWardrobeIngestionService ingestion = mock(FashionWardrobeIngestionService.class);
        when(ingestion.awaitingFinalConfirmationCandidates("wechat-user")).thenReturn(List.of(candidate("candidate-1")));
        when(ingestion.draftVersions("wechat-user", "candidate-1")).thenReturn(List.of(version(1, true)));
        FashionWardrobeDraftCommandHandler handler = new FashionWardrobeDraftCommandHandler(ingestion);

        String reply = handler.handle("wechat-user", "基于原图重新提取，整体变窄一点").orElseThrow();

        assertThat(reply).contains("原始上传照片", "第2版");
        verify(ingestion).retryCutout("wechat-user", "candidate-1", "基于原图重新提取，整体变窄一点");
        verify(ingestion, never()).reviseDraft(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void routesPreviousDraftLanguageToTheVersionBeforeCurrent() {
        FashionWardrobeIngestionService ingestion = mock(FashionWardrobeIngestionService.class);
        when(ingestion.awaitingFinalConfirmationCandidates("wechat-user")).thenReturn(List.of(candidate("candidate-1")));
        when(ingestion.draftVersions("wechat-user", "candidate-1"))
                .thenReturn(List.of(version(1, false), version(2, true)));
        FashionWardrobeDraftCommandHandler handler = new FashionWardrobeDraftCommandHandler(ingestion);

        String reply = handler.handle("wechat-user", "基于上一版改短一点").orElseThrow();

        assertThat(reply).contains("第1版草稿", "已提交");
        verify(ingestion).reviseDraft("wechat-user", "candidate-1", 1, "基于上一版改短一点");
    }

    @Test
    void routesNumberedDraftLanguageToTheRequestedSingleVersion() {
        FashionWardrobeIngestionService ingestion = mock(FashionWardrobeIngestionService.class);
        when(ingestion.awaitingFinalConfirmationCandidates("wechat-user")).thenReturn(List.of(candidate("candidate-1")));
        when(ingestion.draftVersions("wechat-user", "candidate-1")).thenReturn(List.of(version(1, true)));
        FashionWardrobeDraftCommandHandler handler = new FashionWardrobeDraftCommandHandler(ingestion);

        String reply = handler.handle("wechat-user", "基于第一版改短一点").orElseThrow();

        assertThat(reply).contains("已提交", "第1版草稿", "第2版");
        verify(ingestion).reviseDraft("wechat-user", "candidate-1", 1, "基于第一版改短一点");
    }

    @Test
    void asksForTheSourceWhenOriginalVersionLanguageIsAmbiguous() {
        FashionWardrobeIngestionService ingestion = mock(FashionWardrobeIngestionService.class);
        when(ingestion.awaitingFinalConfirmationCandidates("wechat-user")).thenReturn(List.of(candidate("candidate-1")));
        when(ingestion.draftVersions("wechat-user", "candidate-1")).thenReturn(List.of(version(1, true)));
        FashionWardrobeDraftCommandHandler handler = new FashionWardrobeDraftCommandHandler(ingestion);

        String reply = handler.handle("wechat-user", "第一版太差了，基于原版改瘦一点").orElseThrow();

        assertThat(reply).contains("原始上传照片", "当前", "第一版");
        verify(ingestion, never()).retryCutout(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any());
        verify(ingestion, never()).reviseDraft(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void asksForTheSourceWhenAVisualEditHasNoReferenceCue() {
        FashionWardrobeIngestionService ingestion = mock(FashionWardrobeIngestionService.class);
        when(ingestion.awaitingFinalConfirmationCandidates("wechat-user")).thenReturn(List.of(candidate("candidate-1")));
        FashionWardrobeDraftCommandHandler handler = new FashionWardrobeDraftCommandHandler(ingestion);

        String reply = handler.handle("wechat-user", "衣服变瘦变短一点").orElseThrow();

        assertThat(reply).contains("原始上传照片", "继续修改");
        verify(ingestion, never()).retryCutout(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any());
        verify(ingestion, never()).reviseDraft(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void leavesAmbiguousOrUnrelatedMessagesToTheAgent() {
        FashionWardrobeIngestionService ingestion = mock(FashionWardrobeIngestionService.class);
        when(ingestion.awaitingFinalConfirmationCandidates("wechat-user"))
                .thenReturn(List.of(candidate("candidate-1"), candidate("candidate-2")));
        FashionWardrobeDraftCommandHandler handler = new FashionWardrobeDraftCommandHandler(ingestion);

        assertThat(handler.handle("wechat-user", "把这一版加长一点吧")).isEmpty();
        assertThat(handler.handle("wechat-user", "今天武汉天气怎么样")).isEmpty();
        verify(ingestion, never()).reviseDraft(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void leavesGarmentAttributeQuestionsToTheAgentInsteadOfTreatingThemAsEdits() {
        FashionWardrobeIngestionService ingestion = mock(FashionWardrobeIngestionService.class);
        FashionWardrobeDraftCommandHandler handler = new FashionWardrobeDraftCommandHandler(ingestion);

        assertThat(handler.handleExplicitRevision("wechat-user", "这件衣服是什么版型？")).isEmpty();
        assertThat(handler.handleExplicitRevision("wechat-user", "这条裤子的裤长是多少？")).isEmpty();
        verify(ingestion, never()).awaitingFinalConfirmationCandidates(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void submitsTheOnlyPendingCandidateWhenUserConfirmsWithShortAffirmativeReply() {
        FashionWardrobeIngestionService ingestion = mock(FashionWardrobeIngestionService.class);
        when(ingestion.awaitingFinalConfirmationCandidates("wechat-user")).thenReturn(List.of());
        when(ingestion.pendingSelectionCandidates("wechat-user")).thenReturn(List.of(candidate(
                "candidate-1", ClothingCandidateStatus.PENDING_SELECTION, null)));
        FashionWardrobeDraftCommandHandler handler = new FashionWardrobeDraftCommandHandler(ingestion);

        String reply = handler.handle("wechat-user", "OK！").orElseThrow();

        assertThat(reply).contains("已提交", "抠图");
        verify(ingestion).selectCandidatesForCutout("wechat-user", List.of("candidate-1"));
    }

    @Test
    void selectsOnlyTheBottomCandidateFromNaturalOrderExtractionLanguage() {
        FashionWardrobeIngestionService ingestion = mock(FashionWardrobeIngestionService.class);
        ClothingCandidate top = candidateWithCategory("candidate-top", "灰色Polo衫", "T_SHIRT", 0);
        ClothingCandidate pants = candidateWithCategory("candidate-pants", "灰色牛仔裤", "JEANS", 1);
        ClothingCandidate shoes = candidateWithCategory("candidate-shoes", "灰色帆布鞋", "SHOES", 2);
        when(ingestion.latestPendingSelectionBatch("wechat-user")).thenReturn(List.of(top, pants, shoes));
        FashionWardrobeDraftCommandHandler handler = new FashionWardrobeDraftCommandHandler(ingestion);

        String reply = handler.handle("wechat-user", "把这个裤子提取出来").orElseThrow();

        assertThat(reply).contains("灰色牛仔裤", "任务已写入数据库");
        verify(ingestion).selectCandidatesForCutout("wechat-user", List.of("candidate-pants"));
    }

    @Test
    void confirmsOnlyTheNamedColorCandidateFromTheOriginalRecognitionBatch() {
        FashionWardrobeIngestionService ingestion = mock(FashionWardrobeIngestionService.class);
        ClothingCandidate top = candidateWithCategoryAndColor("candidate-top", "白色上衣", "T_SHIRT", "WHITE", 0,
                ClothingCandidateStatus.AWAITING_FINAL_CONFIRMATION);
        ClothingCandidate pants = candidateWithCategoryAndColor("candidate-pants", "白色长裤", "STRAIGHT_PANTS", "WHITE", 1,
                ClothingCandidateStatus.AWAITING_FINAL_CONFIRMATION);
        ClothingCandidate shoes = candidateWithCategoryAndColor("candidate-shoes", "白色鞋子", "SHOES", "WHITE", 2,
                ClothingCandidateStatus.AWAITING_FINAL_CONFIRMATION);
        when(ingestion.awaitingFinalConfirmationCandidates("wechat-user"))
                .thenReturn(List.of(top, pants, shoes));
        when(ingestion.draftVersions("wechat-user", "candidate-shoes"))
                .thenReturn(List.of(version(1, true)));
        FashionWardrobeDraftCommandHandler handler = new FashionWardrobeDraftCommandHandler(ingestion);

        String reply = handler.handle("wechat-user", "确认白色鞋子加入衣橱").orElseThrow();

        assertThat(reply).contains("白色鞋子", "已加入");
        verify(ingestion).confirmCandidate("wechat-user", "candidate-shoes");
        verify(ingestion, never()).confirmCandidate("wechat-user", "candidate-top");
        verify(ingestion, never()).confirmCandidate("wechat-user", "candidate-pants");
    }

    @Test
    void submitsOnlyTheNamedPendingCandidateWithoutReadingTheCurrentGeneratedImage() {
        FashionWardrobeIngestionService ingestion = mock(FashionWardrobeIngestionService.class);
        ClothingCandidate top = candidateWithCategoryAndColor("candidate-top", "白色上衣", "T_SHIRT", "WHITE", 0,
                ClothingCandidateStatus.PENDING_SELECTION);
        ClothingCandidate shoes = candidateWithCategoryAndColor("candidate-shoes", "白色鞋子", "SHOES", "WHITE", 2,
                ClothingCandidateStatus.PENDING_SELECTION);
        when(ingestion.awaitingFinalConfirmationCandidates("wechat-user")).thenReturn(List.of());
        when(ingestion.latestPendingSelectionBatch("wechat-user")).thenReturn(List.of(top, shoes));
        FashionWardrobeDraftCommandHandler handler = new FashionWardrobeDraftCommandHandler(ingestion);

        String reply = handler.handle("wechat-user", "把白色鞋子加入衣橱").orElseThrow();

        assertThat(reply).contains("白色鞋子", "抠图任务");
        verify(ingestion).selectCandidatesForCutout("wechat-user", List.of("candidate-shoes"));
        verify(ingestion, never()).selectCandidatesForCutout("wechat-user", List.of("candidate-top"));
    }

    @Test
    void asksForAClothingPhotoInsteadOfReanalyzingAStaleGeneratedCutoutWhenNoCandidateMatches() {
        FashionWardrobeIngestionService ingestion = mock(FashionWardrobeIngestionService.class);
        when(ingestion.awaitingFinalConfirmationCandidates("wechat-user")).thenReturn(List.of());
        when(ingestion.latestPendingSelectionBatch("wechat-user")).thenReturn(List.of());
        FashionWardrobeDraftCommandHandler handler = new FashionWardrobeDraftCommandHandler(ingestion);

        String reply = handler.handle("wechat-user", "把鞋子加入衣橱").orElseThrow();

        assertThat(reply).contains("重新发送原始服装图片", "鞋子");
        verify(ingestion, never()).activeWorkflowCandidates(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void asksForDisambiguationWhenSeveralBottomCandidatesExist() {
        FashionWardrobeIngestionService ingestion = mock(FashionWardrobeIngestionService.class);
        when(ingestion.latestPendingSelectionBatch("wechat-user")).thenReturn(List.of(
                candidateWithCategory("pants-1", "黑色长裤", "STRAIGHT_PANTS", 0),
                candidateWithCategory("pants-2", "蓝色牛仔裤", "JEANS", 1)));
        FashionWardrobeDraftCommandHandler handler = new FashionWardrobeDraftCommandHandler(ingestion);

        String reply = handler.handle("wechat-user", "裤子提取一下").orElseThrow();

        assertThat(reply).contains("多个", "灰色长裤", "灰色牛仔裤", "不会替你猜");
        verify(ingestion, never()).selectCandidatesForCutout(
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void doesNotTreatNegativeReplyAsConfirmation() {
        FashionWardrobeIngestionService ingestion = mock(FashionWardrobeIngestionService.class);
        when(ingestion.awaitingFinalConfirmationCandidates("wechat-user")).thenReturn(List.of());
        when(ingestion.pendingSelectionCandidates("wechat-user")).thenReturn(List.of(candidate(
                "candidate-1", ClothingCandidateStatus.PENDING_SELECTION, null)));
        FashionWardrobeDraftCommandHandler handler = new FashionWardrobeDraftCommandHandler(ingestion);

        assertThat(handler.handle("wechat-user", "先不要")).isEmpty();
        verify(ingestion, never()).selectCandidatesForCutout(org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any());
    }

    @Test
    void confirmsTheOnlyCompletedCandidateWhenUserUsesShortAffirmativeReply() {
        FashionWardrobeIngestionService ingestion = mock(FashionWardrobeIngestionService.class);
        when(ingestion.awaitingFinalConfirmationCandidates("wechat-user")).thenReturn(List.of(candidate("candidate-1")));
        when(ingestion.pendingSelectionCandidates("wechat-user")).thenReturn(List.of());
        when(ingestion.draftVersions("wechat-user", "candidate-1")).thenReturn(List.of(version(1, true)));
        FashionWardrobeDraftCommandHandler handler = new FashionWardrobeDraftCommandHandler(ingestion);

        String reply = handler.handle("wechat-user", "确认").orElseThrow();

        assertThat(reply).contains("已加入", "衣橱");
        verify(ingestion).confirmCandidate("wechat-user", "candidate-1");
    }

    @Test
    void doesNotTreatAnUnrelatedRecentReceiptAsTheCurrentConfirmation() {
        FashionWardrobeIngestionService ingestion = mock(FashionWardrobeIngestionService.class);
        when(ingestion.awaitingFinalConfirmationCandidates("wechat-user")).thenReturn(List.of());
        when(ingestion.pendingSelectionCandidates("wechat-user")).thenReturn(List.of());
        FashionWardrobeDraftCommandHandler handler = new FashionWardrobeDraftCommandHandler(ingestion);

        Optional<String> reply = handler.handle("wechat-user", "确认");

        assertThat(reply).isEmpty();
        verify(ingestion, never()).confirmCandidate(any(), any());
    }

    @Test
    void asksWhichVersionToConfirmWhenSeveralCompletedDraftsExist() {
        FashionWardrobeIngestionService ingestion = mock(FashionWardrobeIngestionService.class);
        when(ingestion.awaitingFinalConfirmationCandidates("wechat-user")).thenReturn(List.of(candidate("candidate-1")));
        when(ingestion.pendingSelectionCandidates("wechat-user")).thenReturn(List.of());
        when(ingestion.draftVersions("wechat-user", "candidate-1"))
                .thenReturn(List.of(version(1, false), version(2, true)));
        FashionWardrobeDraftCommandHandler handler = new FashionWardrobeDraftCommandHandler(ingestion);

        String reply = handler.handle("wechat-user", "确认").orElseThrow();

        assertThat(reply).contains("多个草稿版本", "第1版", "第2版");
        verify(ingestion, never()).confirmCandidate(org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any());
    }

    @Test
    void confirmsTheExplicitlyRequestedVersionWhenSeveralDraftsExist() {
        FashionWardrobeIngestionService ingestion = mock(FashionWardrobeIngestionService.class);
        when(ingestion.awaitingFinalConfirmationCandidates("wechat-user")).thenReturn(List.of(candidate("candidate-1")));
        when(ingestion.pendingSelectionCandidates("wechat-user")).thenReturn(List.of());
        when(ingestion.draftVersions("wechat-user", "candidate-1"))
                .thenReturn(List.of(version(1, false), version(2, true)));
        FashionWardrobeDraftCommandHandler handler = new FashionWardrobeDraftCommandHandler(ingestion);

        String reply = handler.handle("wechat-user", "确认第二版加入衣橱").orElseThrow();

        assertThat(reply).contains("第2版", "已加入");
        verify(ingestion).confirmCandidate("wechat-user", "candidate-1", 2);
    }

    @Test
    void treatsOriginalVersionAsTheFirstDraftDuringConfirmation() {
        FashionWardrobeIngestionService ingestion = mock(FashionWardrobeIngestionService.class);
        when(ingestion.awaitingFinalConfirmationCandidates("wechat-user")).thenReturn(List.of(candidate("candidate-1")));
        when(ingestion.pendingSelectionCandidates("wechat-user")).thenReturn(List.of());
        when(ingestion.draftVersions("wechat-user", "candidate-1"))
                .thenReturn(List.of(version(1, false), version(2, true)));
        FashionWardrobeDraftCommandHandler handler = new FashionWardrobeDraftCommandHandler(ingestion);

        String reply = handler.handle("wechat-user", "确认原版加入衣橱").orElseThrow();

        assertThat(reply).contains("第1版", "已加入");
        verify(ingestion).confirmCandidate("wechat-user", "candidate-1", 1);
    }

    @Test
    void submitsEveryCandidateFromTheLatestPhotoWhenUserSaysAllOfThem() {
        FashionWardrobeIngestionService ingestion = mock(FashionWardrobeIngestionService.class);
        ClothingCandidate first = candidate(
                "candidate-1", ClothingCandidateStatus.PENDING_SELECTION, null, 10L, 0,
                Instant.parse("2026-07-29T00:00:00Z"));
        ClothingCandidate second = candidate(
                "candidate-2", ClothingCandidateStatus.PENDING_SELECTION, null, 10L, 1,
                Instant.parse("2026-07-29T00:00:01Z"));
        ClothingCandidate older = candidate(
                "candidate-old", ClothingCandidateStatus.PENDING_SELECTION, null, 9L, 0,
                Instant.parse("2026-07-28T00:00:00Z"));
        when(ingestion.latestPendingSelectionBatch("wechat-user")).thenReturn(List.of(first, second));
        when(ingestion.awaitingFinalConfirmationCandidates("wechat-user")).thenReturn(List.of());
        when(ingestion.selectCandidatesForCutout("wechat-user", List.of("candidate-1", "candidate-2")))
                .thenReturn(List.of(task("task-1", "candidate-1", GarmentCutoutTaskStatus.PENDING),
                        task("task-2", "candidate-2", GarmentCutoutTaskStatus.PENDING)));
        FashionWardrobeDraftCommandHandler handler = new FashionWardrobeDraftCommandHandler(ingestion);

        String reply = handler.handle("wechat-user", "都要").orElseThrow();

        assertThat(reply).contains("已真实提交 2 件", "写入数据库");
        verify(ingestion).selectCandidatesForCutout("wechat-user", List.of("candidate-1", "candidate-2"));
    }

    @Test
    void readsActualTaskStatusesWhenUserAsksWhetherTheBatchIsReady() {
        FashionWardrobeIngestionService ingestion = mock(FashionWardrobeIngestionService.class);
        ClothingCandidate first = candidate(
                "candidate-1", ClothingCandidateStatus.CUTOUT_SUBMITTED, null, 10L, 0,
                Instant.parse("2026-07-29T00:00:00Z"));
        ClothingCandidate second = candidate(
                "candidate-2", ClothingCandidateStatus.CUTOUT_SUBMITTED, null, 10L, 1,
                Instant.parse("2026-07-29T00:00:01Z"));
        when(ingestion.latestActiveWorkflowBatch("wechat-user")).thenReturn(List.of(first, second));
        when(ingestion.latestCutoutTask("wechat-user", "candidate-1"))
                .thenReturn(java.util.Optional.of(task("task-1", "candidate-1", GarmentCutoutTaskStatus.PROCESSING)));
        when(ingestion.latestCutoutTask("wechat-user", "candidate-2"))
                .thenReturn(java.util.Optional.of(task("task-2", "candidate-2", GarmentCutoutTaskStatus.PENDING)));
        FashionWardrobeDraftCommandHandler handler = new FashionWardrobeDraftCommandHandler(ingestion);

        String reply = handler.handle("wechat-user", "好了嘛").orElseThrow();

        assertThat(reply).contains("查询了数据库", "正在生成图片", "正在排队");
        verify(ingestion).latestCutoutTask("wechat-user", "candidate-1");
        verify(ingestion).latestCutoutTask("wechat-user", "candidate-2");
    }

    @Test
    void reportsThatNoTaskWasSubmittedInsteadOfInventingBackgroundWork() {
        FashionWardrobeIngestionService ingestion = mock(FashionWardrobeIngestionService.class);
        ClothingCandidate pending = candidate(
                "candidate-1", ClothingCandidateStatus.PENDING_SELECTION, null, 10L, 0,
                Instant.parse("2026-07-29T00:00:00Z"));
        when(ingestion.latestActiveWorkflowBatch("wechat-user")).thenReturn(List.of(pending));
        when(ingestion.latestCutoutTask("wechat-user", "candidate-1")).thenReturn(java.util.Optional.empty());
        FashionWardrobeDraftCommandHandler handler = new FashionWardrobeDraftCommandHandler(ingestion);

        String reply = handler.handle("wechat-user", "处理好了吗").orElseThrow();

        assertThat(reply).contains("尚未提交抠图任务").doesNotContain("后台处理中");
    }

    private static ClothingCandidate candidate(String id) {
        return candidate(id, ClothingCandidateStatus.AWAITING_FINAL_CONFIRMATION, 3L);
    }

    private static ClothingCandidate candidate(String id, ClothingCandidateStatus status, Long currentCutoutAssetVersionId) {
        return candidate(id, status, currentCutoutAssetVersionId, 2L, 0,
                Instant.parse("2026-07-29T00:00:00Z"));
    }

    private static ClothingCandidate candidate(
            String id,
            ClothingCandidateStatus status,
            Long currentCutoutAssetVersionId,
            long sourceAssetVersionId,
            int candidateIndex,
            Instant createdAt
    ) {
        Instant now = Instant.parse("2026-07-29T00:00:00Z");
        return new ClothingCandidate(id, 1L, "instance", sourceAssetVersionId, candidateIndex, "灰色上衣", "T_SHIRT", "GRAY",
                List.of(), List.of("CASUAL"), "REGULAR", List.of("SUMMER"), "{}", BigDecimal.ONE, BigDecimal.ONE,
                ClothingCompletenessStatus.READY, "", status, currentCutoutAssetVersionId, null,
                "test", "test", "v1", now.plusSeconds(1800), createdAt, createdAt);
    }

    private static ClothingCandidate candidateWithCategory(
            String id, String displayName, String categoryCode, int candidateIndex
    ) {
        return candidateWithCategoryAndColor(id, displayName, categoryCode, "GRAY", candidateIndex,
                ClothingCandidateStatus.PENDING_SELECTION);
    }

    private static ClothingCandidate candidateWithCategoryAndColor(
            String id,
            String displayName,
            String categoryCode,
            String color,
            int candidateIndex,
            ClothingCandidateStatus status
    ) {
        Instant now = Instant.parse("2026-07-29T00:00:00Z");
        return new ClothingCandidate(id, 1L, "instance", 10L, candidateIndex, displayName, categoryCode, color,
                List.of(), List.of("CASUAL"), "REGULAR", List.of("SUMMER"), "{}", BigDecimal.ONE, BigDecimal.ONE,
                ClothingCompletenessStatus.READY, "", status, null, null,
                "test", "test", "v1", now.plusSeconds(1800), now, now);
    }

    private static GarmentCutoutTask task(String id, String candidateId, GarmentCutoutTaskStatus status) {
        Instant now = Instant.parse("2026-07-29T00:00:00Z");
        return new GarmentCutoutTask(id, candidateId, 1L, "instance", 2L, 1, "", status,
                null, "", null, null, now.plusSeconds(1800), now, now);
    }

    private static GarmentDraftVersion version(int number, boolean current) {
        Instant now = Instant.parse("2026-07-29T00:00:00Z");
        return new GarmentDraftVersion(number, "task-" + number, "", new FashionImageAsset(
                (long) number, "img-" + number, 1, "image/png"), now, current);
    }
}
