package com.example.ykdsummer.bot.service;

import com.example.ykdsummer.ai.model.AiFile;
import com.example.ykdsummer.ai.model.AiArtifact;
import com.example.ykdsummer.ai.model.AiImage;
import com.example.ykdsummer.ai.service.AiChatService;
import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import com.example.ykdsummer.ai.service.LocalImageAssetStore.StoredImage;
import com.example.ykdsummer.ai.service.ImageInspectionService;
import com.example.ykdsummer.ai.service.MultiImageEditPlanner;
import com.example.ykdsummer.ai.service.ImageTaskStatusStore;
import com.example.ykdsummer.ai.service.TemporaryGarmentImageAnalyzer;
import com.example.ykdsummer.ai.service.TemporaryGarmentAnalysisTaskService;
import com.example.ykdsummer.ai.service.TemporaryGarmentReferenceStore;
import com.example.ykdsummer.ai.service.TemporaryImageBufferCleanupService;
import com.example.ykdsummer.ai.orchestration.CurrentAgentWorkflowIntent;
import com.example.ykdsummer.bot.audio.TtsVoiceSelectionService;
import com.example.ykdsummer.bot.config.LongTextOutputProperties;
import com.example.ykdsummer.bot.file.FileInstructionService;
import com.example.ykdsummer.bot.file.FileSessionService;
import com.example.ykdsummer.bot.runtime.ILinkRuntimeState;
import com.example.ykdsummer.bot.video.VideoAnalysisService;
import com.example.ykdsummer.fashion.application.FashionSentArtifactBindingService;
import com.example.ykdsummer.fashion.application.FashionQuoteReferenceStore;
import com.example.ykdsummer.fashion.domain.WardrobeItem;
import com.example.ykdsummer.fashion.runtime.FashionWardrobePreviewSelectionStore;
import com.example.ykdsummer.fashion.persistence.FashionSentArtifactBindingRepository.FashionSentArtifactBinding;
import io.github.morningwn.protocol.FileItem;
import io.github.morningwn.protocol.ImageItem;
import io.github.morningwn.protocol.MessageItem;
import io.github.morningwn.protocol.ProtocolValues;
import io.github.morningwn.protocol.RefMessage;
import io.github.morningwn.protocol.TextItem;
import io.github.morningwn.protocol.VoiceItem;
import io.github.morningwn.protocol.VideoItem;
import io.github.morningwn.protocol.WeixinMessage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ILinkReplyServiceTest {
    @Test void invalidStorefrontPhotoStructureStopsBeforeTheMainPlanner(){
        String user="storefront:guest:invalid-photo";var stored=imageAssets.saveIncoming(user,"photo",new byte[]{1},"image/png");var analyzer=mock(TemporaryGarmentImageAnalyzer.class);
        when(analyzer.analyze(eq(user),any(),any(),eq(stored.assetId()),eq(1))).thenReturn(new TemporaryGarmentImageAnalyzer.Result(TemporaryGarmentImageAnalyzer.Status.INVALID_RESPONSE,TemporaryGarmentImageAnalyzer.SCHEMA_VERSION,com.example.ykdsummer.common.security.OpaqueUserKey.from(user),"turn",stored.assetId(),1,"a".repeat(64),"无效结构",List.of()));
        replyService.setTemporaryGarmentImageAnalyzer(analyzer);replyService.setTemporaryGarmentReferences(new TemporaryGarmentReferenceStore());
        try(var scope=com.example.ykdsummer.fashion.application.RecommendationPreferenceContext.open(user,"journey")){
            var reply=replyService.createLocalReply(user,"帮我找裤子",List.of(new AiImage("image/png",new byte[]{1})),"invalid-photo");assertThat(textValue(reply)).contains("重新识别").doesNotContain("分歧","识别卡");
        }
        verify(aiChatService,never()).answerWithInternalPromptRich(any(),any(),any(),any(),any());
    }


    private AiChatService aiChatService;
    private ILinkMediaDownloader mediaDownloader;
    private ILinkFileDownloader fileDownloader;
    private ILinkReplyService replyService;
    private VideoAnalysisService videoAnalysisService;
    private TtsVoiceSelectionService voiceSelectionService;
    private FileSessionService fileSessions;
    private FileInstructionService fileInstructionService;
    private LocalImageAssetStore imageAssets;
    private FashionSentArtifactBindingService sentArtifactBindings;

    @Test
    void storefrontShortPhotoReplyDoesNotHydrateAKeywordChosenOldTemplate() {
        String user = "storefront:guest:guide-test";
        var image = new AiImage("image/png", new byte[]{7, 8, 9});
        var stored = new StoredImage("img_guidephoto", 1, java.nio.file.Path.of("person.png"),
                "", "", Instant.now(), "image/png", "uploaded", "", "hash-person");
        when(imageAssets.saveIncoming(any(), any(), any(), any())).thenReturn(stored);
        var planner = mock(MultiImageEditPlanner.class);
        replyService.setMultiImageEditPlanner(planner);
        when(aiChatService.answerWithInternalPromptRich(eq(user), eq("这个"), any(), eq(List.of(image)), eq(List.of())))
                .thenReturn(AiChatService.AssistantAnswer.text("我会结合刚才的问题继续。"));
        var reply = replyService.createLocalReply(user, "这个", List.of(image), "guide-photo");
        assertThat(textValue(reply)).contains("结合刚才的问题");
        org.mockito.Mockito.verifyNoInteractions(planner);
        verify(aiChatService).answerWithInternalPromptRich(eq(user), eq("这个"), any(), eq(List.of(image)), eq(List.of()));
    }

    @Test
    void storefrontHistoricalPhotoRequestReachesAgentInsteadOfKeywordReferenceShortcuts() {
        String user = "storefront:guest:guide-test";
        String prompt = "把刚才那套穿到我身上";
        var planner = mock(MultiImageEditPlanner.class);
        replyService.setMultiImageEditPlanner(planner);
        when(fileInstructionService.process(user, prompt, null))
                .thenReturn(FileInstructionService.Result.text("我来确认刚才这套搭配和你已上传的照片。"));
        var reply = replyService.createLocalReply(user, prompt, List.of(), "guide-request");
        assertThat(textValue(reply)).contains("刚才这套搭配");
        verify(fileInstructionService).process(user, prompt, null);
        org.mockito.Mockito.verifyNoInteractions(planner);
    }

    @Test
    void suppressesUnexecutedToolMarkupInsteadOfSendingItToWechat() {
        assertThat(ILinkReplyService.suppressUnexecutedToolMarkup(
                "我查一下。\n<invoke name=\"get_virtual_try_on_status\">"
                        + "<parameter name=\"taskId\">task-1</parameter></invoke>"))
                .isEqualTo(com.example.ykdsummer.ai.service.ToolCallTextGuard.INVALID_TOOL_OUTPUT_REPLY);
        assertThat(ILinkReplyService.suppressUnexecutedToolMarkup("这是正常的中文回复。"))
                .isEqualTo("这是正常的中文回复。");
    }

    @BeforeEach
    void setUp() {
        aiChatService = mock(AiChatService.class);
        mediaDownloader = mock(ILinkMediaDownloader.class);
        fileDownloader = mock(ILinkFileDownloader.class);
        videoAnalysisService = mock(VideoAnalysisService.class);
        voiceSelectionService = mock(TtsVoiceSelectionService.class);
        fileSessions = mock(FileSessionService.class);
        fileInstructionService = mock(FileInstructionService.class);
        imageAssets = mock(LocalImageAssetStore.class);
        sentArtifactBindings = mock(FashionSentArtifactBindingService.class);
        replyService = new ILinkReplyService(
                aiChatService, mediaDownloader, fileDownloader, videoAnalysisService,
                voiceSelectionService, fileSessions, fileInstructionService, imageAssets);
        replyService.setSentArtifactBindings(sentArtifactBindings);
        when(aiChatService.isEnabled()).thenReturn(true);
        when(aiChatService.model()).thenReturn("gpt-5.6");
        when(fileSessions.consume(any())).thenReturn(Optional.empty());
        when(imageAssets.saveIncoming(any(), any(), any(), any())).thenReturn(
                new LocalImageAssetStore.StoredImage(
                        "img_testimage1", 1, java.nio.file.Path.of("mock-image.png"), "", "",
                        Instant.EPOCH, "image/png", "uploaded", ""
                )
        );
        when(imageAssets.saveIncomingIdempotent(any(), any(), any(), any(), any()))
                .thenAnswer(invocation -> imageAssets.saveIncoming(
                        invocation.getArgument(0), invocation.getArgument(1), invocation.getArgument(2),
                        invocation.getArgument(3)));
        when(voiceSelectionService.current(any())).thenReturn(
                voice("龙安洋", "longanyang", "阳光大男孩"));
    }

    @Test
    void fixedCommandsDoNotCallTheModel() {
        assertThat(textValue(replyService.createReply(message("user-a"), List.of(text("帮助")), status())))
                .contains("支持的功能");
        assertThat(textValue(replyService.createReply(message("user-a"), List.of(text("状态")), status())))
                .contains("微信连接：CONNECTED", "模型：gpt-5.6");
        assertThat(textValue(replyService.createReply(message("user-a"), List.of(text("清空")), status())))
                .contains("已清空你的聊天记录", "临时会话缓存", "未删除");

        verify(aiChatService).clear("user-a");
        verify(fileSessions).clear("user-a");
        verify(imageAssets).clearCurrent("user-a");
        verify(fileInstructionService).clearCurrentDocumentPointer("user-a");
        verify(aiChatService, never()).answer(any(), any(), any());
        verify(mediaDownloader, never()).downloadImages(any());
    }

    @Test
    void joinsAllTextItemsAndSendsTheCompleteQuestion() {
        when(fileInstructionService.process("user", "第一段\n第二段", null))
                .thenReturn(FileInstructionService.Result.text("模型回答"));

        ILinkReply reply = replyService.createReply(
                message("user"),
                List.of(text("第一段"), text("第二段")),
                status()
        );

        assertThat(textValue(reply)).isEqualTo("模型回答");
        verify(fileInstructionService).process("user", "第一段\n第二段", null);
    }

    @Test
    void doesNotRouteTextWhileTheUsersRecentImageAnalysisIsStillPending() {
        TemporaryGarmentAnalysisTaskService tasks = mock(TemporaryGarmentAnalysisTaskService.class);
        when(tasks.awaitRecentPending("user", java.time.Duration.ofSeconds(180))).thenReturn(false);
        replyService.setTemporaryGarmentAnalysisTasks(tasks);

        ILinkReply reply = replyService.createReply(
                message("user"), List.of(text("帮我搭配")), status());

        assertThat(textValue(reply)).contains("图片识别还在进行", "当前文字尚未执行", "复用图片识别结果");
        verify(tasks).awaitRecentPending("user", java.time.Duration.ofSeconds(180));
        verify(fileInstructionService, never()).process(any(), any(), any());
    }

    @Test
    void continuesTheSameTextTurnAfterRecentImageAnalysisCompletes() {
        TemporaryGarmentAnalysisTaskService tasks = mock(TemporaryGarmentAnalysisTaskService.class);
        when(tasks.awaitRecentPending("user", java.time.Duration.ofSeconds(180))).thenReturn(true);
        replyService.setTemporaryGarmentAnalysisTasks(tasks);
        when(fileInstructionService.process("user", "给刚才图片里的上衣配条裤子", null))
                .thenReturn(FileInstructionService.Result.text("我来按刚才识别的上衣帮你找裤子。"));

        ILinkReply reply = replyService.createReply(
                message("user"), List.of(text("给刚才图片里的上衣配条裤子")), status());

        assertThat(textValue(reply)).contains("按刚才识别的上衣");
        verify(tasks).awaitRecentPending("user", java.time.Duration.ofSeconds(180));
        verify(fileInstructionService).process("user", "给刚才图片里的上衣配条裤子", null);
    }

    @Test
    void usesWechatVoiceTranscriptAndRejectsVoiceWithoutTranscript() {
        when(aiChatService.answerRich("user", "语音内容", List.of(), List.of()))
                .thenReturn(AiChatService.AssistantAnswer.text("语音回答"));

        assertThat(textValue(replyService.createReply(message("user"), List.of(voice("语音内容")), status())))
                .isEqualTo("语音回答");
        assertThat(textValue(replyService.createReply(message("user"), List.of(voice(null)), status())))
                .isEqualTo(ILinkReplyService.VOICE_WITHOUT_TEXT_REPLY);
    }

    @Test
    void incomingVoiceTranscriptNeverTriggersVoiceOrImageCommand() {
        when(aiChatService.answerRich("user", "语音：介绍一下 iLink", List.of(), List.of()))
                .thenReturn(AiChatService.AssistantAnswer.text("普通文字回答"));

        ILinkReply reply = replyService.createReply(
                message("user"), List.of(voice("语音：介绍一下 iLink")), status());

        assertThat(textValue(reply)).isEqualTo("普通文字回答");
        verify(fileInstructionService, never()).process(any(), any(), any());
    }

    @Test
    void voiceTranscriptPreservesAgentGeneratedImageAndFollowUpText() {
        byte[] outfitImage = new byte[]{4, 5, 6};
        when(aiChatService.answerRich("user", "给灰色Polo搭配裤子", List.of(), List.of()))
                .thenReturn(new AiChatService.AssistantAnswer(
                        "这套搭配适合夏天", List.of(AiArtifact.transientImage(outfitImage, "搭配图"))));

        ILinkReply reply = replyService.createReply(
                message("user"), List.of(voice("给灰色Polo搭配裤子")), status());

        assertThat(reply).isInstanceOf(ILinkReply.Image.class);
        ILinkReply.Image image = (ILinkReply.Image) reply;
        assertThat(image.bytes()).containsExactly(outfitImage);
        assertThat(image.followUpText()).isEqualTo("这套搭配适合夏天");
        verify(fileInstructionService, never()).process(any(), any(), any());
    }

    @Test
    void imageOnlyUsesDefaultPromptAndImageWithHelpTextIsNotACommand() {
        AiImage image = new AiImage("image/png", new byte[]{1, 2, 3});
        MessageItem imageItem = imageItem();
        when(mediaDownloader.downloadImages(any())).thenReturn(List.of(image));
        when(aiChatService.answerWithInternalPromptRich(eq("user"), eq(ILinkReplyService.DEFAULT_IMAGE_PROMPT),
                any(), eq(List.of(image)), eq(List.of())))
                .thenReturn(AiChatService.AssistantAnswer.text("图片说明"));
        when(aiChatService.answerWithInternalPromptRich(eq("user"), eq("帮助"), any(), eq(List.of(image)), eq(List.of())))
                .thenReturn(AiChatService.AssistantAnswer.text("图片问题回答"));

        assertThat(textValue(replyService.createReply(message("user"), List.of(imageItem), status())))
                .isEqualTo("图片说明");
        verify(aiChatService).answerWithInternalPromptRich(eq("user"), eq(ILinkReplyService.DEFAULT_IMAGE_PROMPT),
                any(), eq(List.of(image)), eq(List.of()));
        assertThat(textValue(replyService.createReply(message("user"), List.of(text("帮助"), imageItem), status())))
                .isEqualTo("图片问题回答");
    }

    @Test
    void imageOnlyAutomaticallyAnalyzesAndReturnsShortSceneDescription() {
        AiImage image = new AiImage("image/png", new byte[]{2, 4, 6});
        StoredImage stored = new StoredImage("img_watercup123", 1, java.nio.file.Path.of("water.png"),
                "", "", Instant.now(), "image/png", "uploaded", "", "hash-water");
        when(mediaDownloader.downloadImages(any())).thenReturn(List.of(image));
        when(imageAssets.saveIncoming(eq("user"), any(), any(), eq("image/png"))).thenReturn(stored);
        when(imageAssets.find("user", stored.assetId(), stored.version())).thenReturn(Optional.of(stored));
        TemporaryGarmentImageAnalyzer analyzer = mock(TemporaryGarmentImageAnalyzer.class);
        when(analyzer.analyze(eq("user"), any(), any(), eq(stored.assetId()), eq(stored.version())))
                .thenReturn(new TemporaryGarmentImageAnalyzer.Result(
                        TemporaryGarmentImageAnalyzer.Status.NO_CLOTHING,
                        TemporaryGarmentImageAnalyzer.SCHEMA_VERSION,
                        com.example.ykdsummer.common.security.OpaqueUserKey.from("user"),
                        "turn-water", stored.assetId(), stored.version(), stored.contentHash(),
                        "一个普通水杯", List.of()));
        TemporaryGarmentReferenceStore references = new TemporaryGarmentReferenceStore();
        replyService.setTemporaryGarmentImageAnalyzer(analyzer);
        replyService.setTemporaryGarmentReferences(references);

        ILinkReply reply = replyService.createReply(message("user"), List.of(imageItem()), status());

        assertThat(textValue(reply)).contains("一个普通水杯").doesNotContain("NO_CLOTHING", "imageReference", "assetId");
        assertThat(references.analysis("user", stored.assetId(), stored.version(), imageAssets)).isPresent();
        assertThat(references.analysis("other-user", stored.assetId(), stored.version(), imageAssets)).isEmpty();
        verify(analyzer).analyze(eq("user"), any(), any(), eq(stored.assetId()), eq(stored.version()));
        verify(aiChatService, never()).answerWithInternalPromptRich(any(), any(), any(), any(), any());
    }

    @Test
    void typedOwnPhotoEntryUsesOneVisionResultAndWaitsForDirectionWithoutPlannerToolLoop() {
        String user = "storefront:guest:direction-test";
        AiImage image = new AiImage("image/png", new byte[]{2, 4, 6});
        StoredImage stored = new StoredImage("img_direction123", 1, java.nio.file.Path.of("person.png"),
                "", "", Instant.now(), "image/png", "uploaded", "", "hash-direction");
        when(imageAssets.saveIncoming(eq(user), any(), any(), any())).thenReturn(stored);
        when(imageAssets.find(user, stored.assetId(), 1)).thenReturn(Optional.of(stored));
        TemporaryGarmentImageAnalyzer analyzer = mock(TemporaryGarmentImageAnalyzer.class);
        when(analyzer.analyze(eq(user), any(), any(), eq(stored.assetId()), eq(1)))
                .thenReturn(new TemporaryGarmentImageAnalyzer.Result(TemporaryGarmentImageAnalyzer.Status.GARMENTS_FOUND,
                        "v1", com.example.ykdsummer.common.security.OpaqueUserKey.from(user), "turn", stored.assetId(), 1,
                        stored.contentHash(), "一件上衣", List.of(new TemporaryGarmentImageAnalyzer.Garment("top", "TOP", "RED",
                        "SOLID", "红色上衣", "上半身", new java.math.BigDecimal(".95")))));
        var references = new TemporaryGarmentReferenceStore();
        replyService.setTemporaryGarmentImageAnalyzer(analyzer);
        replyService.setTemporaryGarmentReferences(references);
        try (var scope = com.example.ykdsummer.storefront.OwnPhotoRecognitionContext.open(true)) {
            assertThat(textValue(replyService.createLocalReply(user, "界面明确进入自己的衣服搭配", List.of(image), "photo-turn")))
                    .contains("搭配上装还是下装").doesNotContain("红色", "assetId");
        }
        verify(analyzer).analyze(eq(user), any(), any(), eq(stored.assetId()), eq(1));
        verify(aiChatService, never()).answerWithInternalPromptRich(any(), any(), any(), any(), any());
        assertThat(references.active(user, imageAssets)).hasSize(1);
        assertThat(com.example.ykdsummer.storefront.OwnPhotoRecognitionContext.awaitingDirection()).isFalse();
    }

    @Test
    void trustedStorefrontTryOnPhotoSkipsGarmentDescriptionAndEntersAgentWithCurrentWorkflow() {
        AiImage image = new AiImage("image/png", new byte[]{7, 8, 9});
        StoredImage stored = new StoredImage("img_tryonperson123", 1, java.nio.file.Path.of("person.png"),
                "", "", Instant.now(), "image/png", "uploaded", "", "hash-person");
        TemporaryGarmentImageAnalyzer analyzer = mock(TemporaryGarmentImageAnalyzer.class);
        replyService.setTemporaryGarmentImageAnalyzer(analyzer);
        replyService.setTemporaryGarmentReferences(new TemporaryGarmentReferenceStore());
        when(imageAssets.saveIncoming(any(), any(), any(), any())).thenReturn(stored);
        when(aiChatService.answerWithInternalPromptRich(eq("user"), eq(ILinkReplyService.DEFAULT_IMAGE_PROMPT),
                any(), eq(List.of(image)), eq(List.of())))
                .thenAnswer(invocation -> {
                    assertThat(CurrentAgentWorkflowIntent.isTryOnSelectedOutfit()).isTrue();
                    assertThat(CurrentAgentWorkflowIntent.sourceRequestId()).isEqualTo("board-request");
                    var visualTurn = com.example.ykdsummer.ai.orchestration.CurrentVisualTurn.current();
                    assertThat(visualTurn.userUpload()).isTrue();
                    assertThat(visualTurn.uploadedImages()).singleElement().satisfies(upload -> {
                        assertThat(upload.assetId()).isEqualTo(stored.assetId());
                        assertThat(upload.version()).isEqualTo(stored.version());
                    });
                    return AiChatService.AssistantAnswer.text("已提交当前搭配的试穿任务。");
                });

        ILinkReply reply;
        try (CurrentAgentWorkflowIntent.Scope ignored = CurrentAgentWorkflowIntent.open(
                CurrentAgentWorkflowIntent.TRY_ON_SELECTED_OUTFIT, "board-request")) {
            reply = replyService.createLocalReply("user", "", List.of(image), "photo-draft");
        }

        assertThat(textValue(reply)).contains("已提交当前搭配的试穿任务");
        assertThat(replyService.consumeAutomaticImageOnlyReply()).isFalse();
        verify(aiChatService).answerWithInternalPromptRich(eq("user"), eq(ILinkReplyService.DEFAULT_IMAGE_PROMPT),
                any(), eq(List.of(image)), eq(List.of()));
        verify(analyzer, never()).analyze(any(), any(), any(), any(), any());
    }

    @Test void trustedTryOnWithInternalSourcePrefixStillSkipsDirectionAndColorAnalysis() {
        AiImage image = new AiImage("image/png", new byte[]{7, 8, 9});
        StoredImage stored = new StoredImage("img_personprefix", 1, java.nio.file.Path.of("person.png"),
                "", "", Instant.now(), "image/png", "uploaded", "", "hash-person");
        var analyzer = mock(TemporaryGarmentImageAnalyzer.class);
        replyService.setTemporaryGarmentImageAnalyzer(analyzer);
        replyService.setTemporaryGarmentReferences(new TemporaryGarmentReferenceStore());
        when(imageAssets.saveIncoming(any(), any(), any(), any())).thenReturn(stored);
        String prefix = "[门店服饰库来源已明确：EXTERNAL_CANDIDATE。视觉属性仅颜色、版型、面料观感、风格。]";
        when(aiChatService.answerWithInternalPromptRich(eq("user"), eq(prefix), any(), eq(List.of(image)), eq(List.of())))
                .thenAnswer(call -> {
                    assertThat(CurrentAgentWorkflowIntent.isTryOnTemporaryOutfit()).isTrue();
                    return AiChatService.AssistantAnswer.text("试穿已提交");
                });
        try (var scope = CurrentAgentWorkflowIntent.open(CurrentAgentWorkflowIntent.TRY_ON_TEMPORARY_OUTFIT, "board")) {
            assertThat(textValue(replyService.createLocalReply("user", prefix, List.of(image), "retake"))).contains("试穿已提交");
        }
        verify(analyzer, never()).analyze(any(), any(), any(), any(), any());
    }

    @Test
    void registersUploadedImageForCleanupBeforePendingAnalysisReturns() {
        AiImage image = new AiImage("image/png", new byte[]{2, 4, 6});
        StoredImage stored = new StoredImage("img_pending1234", 1, java.nio.file.Path.of("pending.png"),
                "", "", Instant.now(), "image/png", "uploaded", "", "hash-pending");
        when(mediaDownloader.downloadImages(any())).thenReturn(List.of(image));
        when(imageAssets.saveIncoming(eq("user"), any(), any(), eq("image/png"))).thenReturn(stored);
        TemporaryImageBufferCleanupService cleanup = mock(TemporaryImageBufferCleanupService.class);
        replyService.setTemporaryImageBufferCleanup(cleanup);
        replyService.setTemporaryGarmentReferences(new TemporaryGarmentReferenceStore());
        TemporaryGarmentAnalysisTaskService tasks = mock(TemporaryGarmentAnalysisTaskService.class);
        var pending = new TemporaryGarmentAnalysisTaskService.TaskHandle(
                "task-pending", TemporaryGarmentAnalysisTaskService.TaskStatus.RUNNING,
                Instant.now(), new java.util.concurrent.CompletableFuture<>());
        when(tasks.submit(eq("user"), any(), any(), eq(stored), eq(imageAssets))).thenReturn(pending);
        when(tasks.awaitCompletion(any(), eq(java.time.Duration.ofSeconds(180)))).thenReturn(false);
        replyService.setTemporaryGarmentAnalysisTasks(tasks);

        ILinkReply reply = replyService.createReply(message("user"), List.of(imageItem()), status());

        assertThat(textValue(reply)).contains("识别还在进行中");
        assertThat(replyService.consumeImageAnalysisDeferral()).isTrue();
        verify(cleanup).register("user", stored, stored.createdAt().plus(java.time.Duration.ofHours(1)));
    }

    @Test
    void automaticGarmentFactsStayInternalAndDoNotReplaceExplicitImageRequest() {
        AiImage image = new AiImage("image/png", new byte[]{3, 5, 7});
        StoredImage stored = new StoredImage("img_shirt123456", 1, java.nio.file.Path.of("shirt.png"),
                "", "", Instant.now(), "image/png", "uploaded", "", "hash-shirt");
        when(mediaDownloader.downloadImages(any())).thenReturn(List.of(image));
        when(imageAssets.saveIncoming(eq("user"), any(), any(), eq("image/png"))).thenReturn(stored);
        when(imageAssets.find("user", stored.assetId(), stored.version())).thenReturn(Optional.of(stored));
        TemporaryGarmentImageAnalyzer analyzer = mock(TemporaryGarmentImageAnalyzer.class);
        var garment = new TemporaryGarmentImageAnalyzer.Garment(
                "garment-1", "TOP", "BLUE", "SOLID", "蓝色上衣", "上半身",
                new java.math.BigDecimal("0.91"));
        when(analyzer.analyze(eq("user"), any(), eq("帮我看看这件衣服"),
                eq(stored.assetId()), eq(stored.version())))
                .thenReturn(new TemporaryGarmentImageAnalyzer.Result(
                        TemporaryGarmentImageAnalyzer.Status.GARMENTS_FOUND,
                        TemporaryGarmentImageAnalyzer.SCHEMA_VERSION,
                        com.example.ykdsummer.common.security.OpaqueUserKey.from("user"),
                        "turn-shirt", stored.assetId(), stored.version(), stored.contentHash(),
                        "一件蓝色上衣", List.of(garment)));
        TemporaryGarmentReferenceStore references = new TemporaryGarmentReferenceStore();
        replyService.setTemporaryGarmentImageAnalyzer(analyzer);
        replyService.setTemporaryGarmentReferences(references);
        when(aiChatService.answerWithInternalPromptRich(
                eq("user"), eq("帮我看看这件衣服"), any(), eq(List.of(image)), eq(List.of())))
                .thenAnswer(invocation -> {
                    var turn = com.example.ykdsummer.ai.orchestration.CurrentVisualTurn.current();
                    assertThat(turn.userUpload()).isTrue();
                    assertThat(turn.garments()).singleElement().satisfies(current -> {
                        assertThat(current.category()).isEqualTo("TOP");
                        assertThat(current.assetId()).isEqualTo(stored.assetId());
                        assertThat(current.version()).isEqualTo(stored.version());
                    });
                    return AiChatService.AssistantAnswer.text("这是一件蓝色上衣。");
                });

        ILinkReply reply = replyService.createReply(
                message("user"), List.of(text("帮我看看这件衣服"), imageItem()), status());
        assertThat(textValue(reply)).isEqualTo("这是一件蓝色上衣。")
                .doesNotContain("imageReference=", "confidence=", "assetId=");

        org.mockito.ArgumentCaptor<String> internalPrompt = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(aiChatService).answerWithInternalPromptRich(
                eq("user"), eq("帮我看看这件衣服"), internalPrompt.capture(), eq(List.of(image)), eq(List.of()));
        assertThat(internalPrompt.getValue())
                .contains("内部自动图片识别事实", "imageReference=ti_", "BLUE", "confidence=0.91",
                        "不要向用户展示内部引用ID", "内部当前视觉锚点", "TEMPORARY_IMAGE", "temporaryReference=");
        assertThat(textValue(replyService.createReply(
                message("user"), List.of(text("帮助")), status())))
                .doesNotContain("imageReference=", "confidence=", "assetId=");
        assertThat(references.contextFor("user", imageAssets)).contains("蓝色上衣");
    }

    @Test
    void refusesToDescribeAMissingCurrentAttachmentInsteadOfGuessingFromHistory() {
        ILinkReply reply = replyService.createReply(
                message("user"), List.of(text("请描述这张图片")), status());

        assertThat(textValue(reply)).isEqualTo(com.example.ykdsummer.ai.service.VisualEvidencePolicy.MISSING_CURRENT_IMAGE_REPLY);
        verify(fileInstructionService, never()).process(any(), any(), any());
        verify(aiChatService, never()).answerRich(any(), any(), any(), any());
    }

    @Test
    void refusesWardrobeIntakeWhenVisualRequestArrivesWithoutAnImage() {
        ILinkReply reply = replyService.createReply(
                message("user"), List.of(text("请识别这张图片里的衣服，先生成入库预览，告诉我类别、颜色、版型、风格和适用场景。")), status());

        assertThat(textValue(reply)).isEqualTo(com.example.ykdsummer.ai.service.VisualEvidencePolicy.MISSING_CURRENT_IMAGE_REPLY);
        verify(aiChatService, never()).answerRich(any(), any(), any(), any());
        verify(aiChatService, never()).answerWithInternalPromptRich(any(), any(), any(), any());
    }

    @Test
    void refusesVisualVoiceTranscriptWithoutAnImage() {
        ILinkReply reply = replyService.createReply(
                message("user"), List.of(voice("请识别这张图片里的衣服")), status());

        assertThat(textValue(reply)).isEqualTo(com.example.ykdsummer.ai.service.VisualEvidencePolicy.MISSING_CURRENT_IMAGE_REPLY);
        verify(aiChatService, never()).answerRich(any(), any(), any(), any());
    }

    @Test
    void hydratesTheLatestImageForASecondTextOnlyInstruction() {
        String prompt = "请识别这张图片里的衣服，先生成入库预览";
        LocalImageAssetStore.StoredImage stored = new LocalImageAssetStore.StoredImage(
                "img_previous12", 1, java.nio.file.Path.of("previous.png"), "请描述这张图片", "",
                Instant.now(), "image/png", "uploaded", "米白色上衣");
        when(imageAssets.current("user")).thenReturn(Optional.of(stored));
        when(imageAssets.readBytes(stored)).thenReturn(new byte[]{9, 8, 7});
        when(aiChatService.answerWithInternalPromptRich(eq("user"), eq(prompt), any(), any(), eq(List.of())))
                .thenReturn(AiChatService.AssistantAnswer.text("已根据这张图片生成入库预览"));

        ILinkReply reply = replyService.createReply(message("user"), List.of(text(prompt)), status());

        assertThat(textValue(reply)).isEqualTo("已根据这张图片生成入库预览");
        verify(imageAssets).current("user");
        verify(imageAssets).readBytes(stored);
        verify(aiChatService).answerWithInternalPromptRich(
                eq("user"), eq(prompt), any(), argThat(value -> value != null && value.size() == 1), eq(List.of()));
        verify(fileInstructionService, never()).process(any(), any(), any());
    }

    @Test
    void reconnectsAnImageSentInThePreviousWechatMessageForTemporaryOutfitAnalysis() {
        byte[] imageBytes = new byte[]{9, 8, 7};
        AiImage incoming = new AiImage("image/png", imageBytes);
        LocalImageAssetStore.StoredImage stored = new LocalImageAssetStore.StoredImage(
                "img_testimage1", 1, java.nio.file.Path.of("mock-image.png"), "请描述这张图片", "",
                Instant.now(), "image/png", "uploaded", "");
        String prompt = "图片只作为本次临时参考，帮我用这件上衣搭配一下；先告诉我识别到了什么，不要搜索、保存或生成图片";
        when(mediaDownloader.downloadImages(any())).thenReturn(List.of(incoming));
        when(imageAssets.current("user")).thenReturn(Optional.of(stored));
        when(imageAssets.readBytes(stored)).thenReturn(imageBytes);
        when(aiChatService.answerWithInternalPromptRich(eq("user"), any(), any(), any(), eq(List.of())))
                .thenReturn(AiChatService.AssistantAnswer.text("识别到一件上衣"));

        ILinkReply firstReply = replyService.createReply(
                message("user"), List.of(imageItem()), status());
        ILinkReply secondReply = replyService.createReply(
                message("user"), List.of(text(prompt)), status());

        assertThat(textValue(firstReply)).isEqualTo("识别到一件上衣");
        assertThat(textValue(secondReply)).isEqualTo("识别到一件上衣");
        verify(imageAssets).current("user");
        verify(imageAssets).readBytes(stored);
        verify(aiChatService).answerWithInternalPromptRich(
                eq("user"), eq(prompt), any(),
                argThat(images -> images != null && images.size() == 1
                        && java.util.Arrays.equals(images.getFirst().bytes(), imageBytes)),
                eq(List.of()));
    }

    @Test
    void hydratesEveryReferencedImageInOriginalOrdinalOrder() {
        String prompt = "用第二张上衣换到第一张人物图上，裤子保持第三张，动作、脸和背景都不要改变";
        LocalImageAssetStore.StoredImage person = new LocalImageAssetStore.StoredImage(
                "img_person000001", 1, java.nio.file.Path.of("person.png"), "人物", "",
                Instant.ofEpochSecond(1), "image/png", "uploaded", "人物");
        LocalImageAssetStore.StoredImage top = new LocalImageAssetStore.StoredImage(
                "img_top00000001", 1, java.nio.file.Path.of("top.png"), "上衣", "",
                Instant.ofEpochSecond(2), "image/png", "uploaded", "上衣");
        LocalImageAssetStore.StoredImage bottom = new LocalImageAssetStore.StoredImage(
                "img_bottom00001", 1, java.nio.file.Path.of("bottom.png"), "裤子", "",
                Instant.ofEpochSecond(3), "image/png", "uploaded", "裤子");
        when(imageAssets.recent("user", 12)).thenReturn(List.of(person, top, bottom));
        when(imageAssets.readBytes(person)).thenReturn(new byte[]{1});
        when(imageAssets.readBytes(top)).thenReturn(new byte[]{2});
        when(imageAssets.readBytes(bottom)).thenReturn(new byte[]{3});
        when(aiChatService.answerWithInternalPromptRich(eq("user"), eq(prompt), any(), any(), eq(List.of()), eq(true)))
                .thenReturn(AiChatService.AssistantAnswer.text("已提交多图编辑"));

        ILinkReply reply = replyService.createReply(message("user"), List.of(text(prompt)), status());

        assertThat(textValue(reply)).isEqualTo("已提交多图编辑");
        org.mockito.ArgumentCaptor<List<AiImage>> images = org.mockito.ArgumentCaptor.forClass(List.class);
        org.mockito.ArgumentCaptor<String> internalPrompt = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(aiChatService).answerWithInternalPromptRich(
                eq("user"), eq(prompt), internalPrompt.capture(), images.capture(), eq(List.of()), eq(true));
        assertThat(images.getValue()).extracting(AiImage::bytes)
                .containsExactly(new byte[]{1}, new byte[]{2}, new byte[]{3});
        assertThat(internalPrompt.getValue())
                .contains("原始图片第1张", person.assetId(), "原始图片第2张", top.assetId(),
                        "原始图片第3张", bottom.assetId(), "稳定传入")
                .contains("不要根据图片序号猜测人物、上衣、裤子、鞋子");
    }

    @Test
    void restoresRecentTemporaryImageBatchForTextOnlyTryOnAfterPlannerRestart() {
        String prompt = "把前面那两件单品换到模特身上，表情动作保持不变";
        Instant base = Instant.now().minusSeconds(90);
        LocalImageAssetStore.StoredImage person = new LocalImageAssetStore.StoredImage(
                "img_person000001", 1, java.nio.file.Path.of("person.png"), "图片", "",
                base, "image/png", "uploaded", "");
        LocalImageAssetStore.StoredImage top = new LocalImageAssetStore.StoredImage(
                "img_top00000001", 1, java.nio.file.Path.of("top.png"), "图片", "",
                base.plusSeconds(30), "image/png", "uploaded", "");
        LocalImageAssetStore.StoredImage bottom = new LocalImageAssetStore.StoredImage(
                "img_bottom00001", 1, java.nio.file.Path.of("bottom.png"), "图片", "",
                base.plusSeconds(60), "image/png", "uploaded", "");
        when(imageAssets.recent("user", 500)).thenReturn(List.of(bottom, top, person));
        when(imageAssets.readBytes(person)).thenReturn(new byte[]{1});
        when(imageAssets.readBytes(top)).thenReturn(new byte[]{2});
        when(imageAssets.readBytes(bottom)).thenReturn(new byte[]{3});

        ImageInspectionService inspection = mock(ImageInspectionService.class);
        when(inspection.inspectWithReferences(any(), any())).thenReturn("""
                {"status":"READY",
                 "images":[
                   {"index":1,"roles":["PERSON"],"personCount":1,"summary":"人物","confidence":0.98},
                   {"index":2,"roles":["TOP"],"personCount":0,"summary":"上衣","confidence":0.96},
                   {"index":3,"roles":["BOTTOM"],"personCount":0,"summary":"裤子","confidence":0.95}],
                 "targetPersonIndex":1,"sourceImageIndices":[2,3],
                 "preserve":["FACE","POSE"],"editInstruction":"替换两件单品","clarificationQuestion":""}
                """);
        replyService.setMultiImageEditPlanner(
                new MultiImageEditPlanner(inspection, new com.fasterxml.jackson.databind.ObjectMapper()));
        when(aiChatService.answerWithInternalPromptRich(
                eq("user"), eq(prompt), any(), any(), eq(List.of()), eq(true)))
                .thenReturn(AiChatService.AssistantAnswer.text("已提交多图编辑"));

        ILinkReply reply = replyService.createReply(message("user"), List.of(text(prompt)), status());

        assertThat(textValue(reply)).isEqualTo("已提交多图编辑");
        org.mockito.ArgumentCaptor<List<AiImage>> hydrated = org.mockito.ArgumentCaptor.forClass(List.class);
        verify(aiChatService).answerWithInternalPromptRich(
                eq("user"), eq(prompt), any(), hydrated.capture(), eq(List.of()), eq(true));
        assertThat(hydrated.getValue()).extracting(AiImage::bytes)
                .containsExactly(new byte[]{1}, new byte[]{2}, new byte[]{3});
    }

    @Test
    void restoresOriginalPersonAndGarmentAfterSuccessfulEditReplacedPlannerBatch() {
        String prompt = "把刚才那件黑色POLO衫换到刚才那位模特身上，只换上衣，裤子保持不变";
        Instant now = Instant.now();
        LocalImageAssetStore.StoredImage person = new LocalImageAssetStore.StoredImage(
                "img_person000001", 1, java.nio.file.Path.of("person.png"), "人物照", "",
                now.minusSeconds(720), "image/png", "uploaded", "单人全身模特");
        LocalImageAssetStore.StoredImage polo = new LocalImageAssetStore.StoredImage(
                "img_blackpolo001", 1, java.nio.file.Path.of("polo.png"), "黑色POLO衫", "",
                now.minusSeconds(480), "image/png", "uploaded", "黑色短袖POLO上衣");
        LocalImageAssetStore.StoredImage generated = new LocalImageAssetStore.StoredImage(
                "img_generated01", 2, java.nio.file.Path.of("result.png"), "换装结果", "",
                now.minusSeconds(120), "image/png", "generated-revision", "换装结果");
        when(imageAssets.recent("user", 500)).thenReturn(List.of(person, polo, generated));
        when(imageAssets.readBytes(person)).thenReturn(new byte[]{1});
        when(imageAssets.readBytes(polo)).thenReturn(new byte[]{2});

        ImageInspectionService inspection = mock(ImageInspectionService.class);
        when(inspection.inspectWithReferences(any(), any())).thenReturn("""
                {"status":"READY",
                 "images":[
                   {"index":1,"roles":["PERSON"],"personCount":1,"summary":"单人全身模特","confidence":0.98},
                   {"index":2,"roles":["TOP"],"personCount":0,"summary":"黑色POLO衫","confidence":0.97}],
                 "targetPersonIndex":1,"sourceImageIndices":[2],
                 "preserve":["FACE","POSE","BOTTOM","BACKGROUND"],
                 "editInstruction":"只替换上衣，保留人物、裤子和背景","clarificationQuestion":""}
                """);
        MultiImageEditPlanner planner = new MultiImageEditPlanner(
                inspection, new com.fasterxml.jackson.databind.ObjectMapper());
        // A completed edit leaves only its generated result in planner memory.
        planner.rememberCompletedEdit("user", generated);
        replyService.setMultiImageEditPlanner(planner);
        when(aiChatService.answerWithInternalPromptRich(
                eq("user"), eq(prompt), any(), any(), eq(List.of()), eq(true)))
                .thenReturn(AiChatService.AssistantAnswer.text("已提交上衣替换"));

        ILinkReply reply = replyService.createReply(message("user"), List.of(text(prompt)), status());

        assertThat(textValue(reply)).isEqualTo("已提交上衣替换");
        org.mockito.ArgumentCaptor<List<AiImage>> hydrated = org.mockito.ArgumentCaptor.forClass(List.class);
        verify(aiChatService).answerWithInternalPromptRich(
                eq("user"), eq(prompt), any(), hydrated.capture(), eq(List.of()), eq(true));
        assertThat(hydrated.getValue()).extracting(AiImage::bytes)
                .containsExactly(new byte[]{1}, new byte[]{2});
    }

    @Test
    void textOnlyTryOnFollowUpHydratesPinnedTemplateInsteadOfStoppingOnLatestGeneratedResult() {
        String prompt = "给默认模特换上新的上衣";
        Instant created = Instant.now().minusSeconds(30);
        LocalImageAssetStore.StoredImage person = new LocalImageAssetStore.StoredImage(
                "img_pinnedperson1", 1, java.nio.file.Path.of("pinned-person.png"),
                "已启用人物模板", "", created, "image/png", "uploaded", "默认女生模特");
        LocalImageAssetStore.StoredImage latestGenerated = new LocalImageAssetStore.StoredImage(
                "img_latestresult1", 2, java.nio.file.Path.of("latest-result.png"),
                "上一轮生成结果", "", created.plusSeconds(5), "image/png",
                "generated-revision", "另一位人物的换装结果");
        when(imageAssets.find("user", person.assetId(), person.version())).thenReturn(Optional.of(person));
        when(imageAssets.readBytes(person)).thenReturn(new byte[]{4, 5, 6});

        com.example.ykdsummer.fashion.application.FashionPersonTemplateService templates =
                mock(com.example.ykdsummer.fashion.application.FashionPersonTemplateService.class);
        when(templates.active("user")).thenReturn(Optional.of(
                new com.example.ykdsummer.fashion.domain.FashionPersonTemplate(
                        "template-1", 1L, "test", 1L, person.assetId(), person.version(),
                        "默认模特", com.example.ykdsummer.fashion.domain.FashionPersonTemplateStatus.READY,
                        "清晰", "", java.math.BigDecimal.ONE, true, created, created)));
        MultiImageEditPlanner planner = new MultiImageEditPlanner(null, new com.fasterxml.jackson.databind.ObjectMapper());
        org.springframework.test.util.ReflectionTestUtils.setField(planner, "personTemplates", templates);
        org.springframework.test.util.ReflectionTestUtils.setField(planner, "imageStore", imageAssets);
        planner.rememberCompletedEdit("user", latestGenerated);
        replyService.setMultiImageEditPlanner(planner);
        when(aiChatService.answerWithInternalPromptRich(
                eq("user"), eq(prompt), any(), any(), eq(List.of()), eq(true)))
                .thenReturn(AiChatService.AssistantAnswer.text("请告诉我具体想换哪一件上衣"));

        ILinkReply reply = replyService.createReply(message("user"), List.of(text(prompt)), status());

        assertThat(textValue(reply)).isEqualTo("请告诉我具体想换哪一件上衣");
        org.mockito.ArgumentCaptor<String> internalPrompt = org.mockito.ArgumentCaptor.forClass(String.class);
        org.mockito.ArgumentCaptor<List<AiImage>> hydrated = org.mockito.ArgumentCaptor.forClass(List.class);
        verify(aiChatService).answerWithInternalPromptRich(
                eq("user"), eq(prompt), internalPrompt.capture(), hydrated.capture(), eq(List.of()), eq(true));
        assertThat(hydrated.getValue()).extracting(AiImage::bytes).containsExactly(new byte[]{4, 5, 6});
        assertThat(internalPrompt.getValue())
                .contains("当前启用的人物模板", person.assetId(), "版本 v1", "结合对话上下文")
                .contains("不能把最近一次其他人物的生成结果误当成默认模特");
    }

    @Test
    void shortImageFollowUpCarriesTheActivePersonTemplateAlongsideTheNewImage() {
        String prompt = "这个";
        AiImage uploadedBytes = new AiImage("image/png", new byte[]{9});
        when(mediaDownloader.downloadImages(any())).thenReturn(List.of(uploadedBytes));
        LocalImageAssetStore.StoredImage uploaded = new LocalImageAssetStore.StoredImage(
                "img_newgarment01", 1, java.nio.file.Path.of("garment.png"), prompt, "",
                Instant.now(), "image/png", "uploaded", "");
        LocalImageAssetStore.StoredImage person = new LocalImageAssetStore.StoredImage(
                "img_activeperson1", 2, java.nio.file.Path.of("person.png"), "已启用人物模板", "",
                Instant.now().minusSeconds(60), "image/png", "uploaded", "默认模特");
        when(imageAssets.saveIncoming(eq("user"), eq(prompt), any(), eq("image/png"))).thenReturn(uploaded);
        when(imageAssets.find("user", person.assetId(), person.version())).thenReturn(Optional.of(person));
        when(imageAssets.readBytes(person)).thenReturn(new byte[]{4, 5, 6});

        com.example.ykdsummer.fashion.application.FashionPersonTemplateService templates =
                mock(com.example.ykdsummer.fashion.application.FashionPersonTemplateService.class);
        Instant created = Instant.now().minusSeconds(60);
        when(templates.active("user")).thenReturn(Optional.of(
                new com.example.ykdsummer.fashion.domain.FashionPersonTemplate(
                        "template-1", 1L, "test", 1L, person.assetId(), person.version(),
                        "默认模特", com.example.ykdsummer.fashion.domain.FashionPersonTemplateStatus.READY,
                        "清晰", "", java.math.BigDecimal.ONE, true, created, created)));
        MultiImageEditPlanner planner =
                new MultiImageEditPlanner(null, new com.fasterxml.jackson.databind.ObjectMapper());
        org.springframework.test.util.ReflectionTestUtils.setField(planner, "personTemplates", templates);
        org.springframework.test.util.ReflectionTestUtils.setField(planner, "imageStore", imageAssets);
        replyService.setMultiImageEditPlanner(planner);
        when(aiChatService.answerWithInternalPromptRich(eq("user"), eq(prompt), any(), any(), eq(List.of())))
                .thenReturn(AiChatService.AssistantAnswer.text("继续处理"));

        ILinkReply reply = replyService.createReply(
                message("user"), List.of(text(prompt), imageItem()), status());

        assertThat(textValue(reply)).isEqualTo("继续处理");
        org.mockito.ArgumentCaptor<String> modelPrompt = org.mockito.ArgumentCaptor.forClass(String.class);
        org.mockito.ArgumentCaptor<List<AiImage>> modelImages = org.mockito.ArgumentCaptor.forClass(List.class);
        verify(aiChatService).answerWithInternalPromptRich(
                eq("user"), eq(prompt), modelPrompt.capture(), modelImages.capture(), eq(List.of()));
        assertThat(modelImages.getValue()).extracting(AiImage::bytes)
                .containsExactly(new byte[]{4, 5, 6}, new byte[]{9});
        assertThat(modelPrompt.getValue()).contains(
                person.assetId(), uploaded.assetId(), "人物模板作为候选");
    }

    @Test
    void oneNewGarmentImageIsPlannedTogetherWithTheLatestCompletedOutfitResult() {
        String prompt = "只换上衣，裤子保持不变";
        AiImage newTopBytes = new AiImage("image/png", new byte[]{9});
        when(mediaDownloader.downloadImages(any())).thenReturn(List.of(newTopBytes));
        LocalImageAssetStore.StoredImage uploadedTop = new LocalImageAssetStore.StoredImage(
                "img_newtop00001", 1, java.nio.file.Path.of("new-top.png"), prompt, "",
                Instant.now(), "image/png", "uploaded", "");
        when(imageAssets.saveIncoming(eq("user"), eq(prompt), any(), eq("image/png"))).thenReturn(uploadedTop);
        LocalImageAssetStore.StoredImage fullOutfit = new LocalImageAssetStore.StoredImage(
                "img_person000001", 2, java.nio.file.Path.of("outfit-v2.png"), "完整换装结果", "",
                Instant.now().minusSeconds(20), "image/png", "generated-revision", "保留的裤子");
        when(imageAssets.find("user", fullOutfit.assetId(), fullOutfit.version())).thenReturn(Optional.of(fullOutfit));
        when(imageAssets.readBytes(fullOutfit)).thenReturn(new byte[]{2});
        when(imageAssets.readBytes(uploadedTop)).thenReturn(new byte[]{9});

        ImageTaskStatusStore tasks = new ImageTaskStatusStore();
        ImageTaskStatusStore.ImageTask completed = tasks.start(
                "user", ImageTaskStatusStore.Operation.MULTI_REVISION, prompt,
                fullOutfit.assetId(), 1);
        tasks.succeed("user", completed.taskId(), fullOutfit.assetId(), fullOutfit.version());
        org.springframework.test.util.ReflectionTestUtils.setField(replyService, "imageTaskStatusStore", tasks);

        ImageInspectionService inspection = mock(ImageInspectionService.class);
        when(inspection.inspectWithReferences(any(), any())).thenReturn("""
                {"status":"READY","images":[
                  {"index":1,"roles":["PERSON"],"personCount":1,"summary":"上一张完整换装结果，裤子已确定","confidence":0.99},
                  {"index":2,"roles":["TOP"],"personCount":0,"summary":"新上衣","confidence":0.99}],
                 "targetPersonIndex":1,"sourceImageIndices":[2],
                 "preserve":["FACE","POSE","BACKGROUND","BOTTOM"],
                 "editInstruction":"只替换上衣，保持完整换装结果中的裤子"}
                """);
        replyService.setMultiImageEditPlanner(
                new MultiImageEditPlanner(inspection, new com.fasterxml.jackson.databind.ObjectMapper()));
        when(aiChatService.answerWithInternalPromptRich(eq("user"), eq(prompt), any(), any(), eq(List.of()), eq(true)))
                .thenReturn(AiChatService.AssistantAnswer.text("已提交换装"));

        ILinkReply reply = replyService.createReply(
                message("user"), List.of(text(prompt), imageItem()), status());

        assertThat(textValue(reply)).isEqualTo("已提交换装");
        org.mockito.ArgumentCaptor<List<AiImage>> hydrated = org.mockito.ArgumentCaptor.forClass(List.class);
        verify(aiChatService).answerWithInternalPromptRich(
                eq("user"), eq(prompt), any(), hydrated.capture(), eq(List.of()), eq(true));
        assertThat(hydrated.getValue()).extracting(AiImage::bytes)
                .containsExactly(new byte[]{2}, new byte[]{9});
        verify(inspection).inspectWithReferences(
                argThat(images -> images.size() == 2
                        && images.getFirst().version() == 2
                        && images.getFirst().assetId().equals(fullOutfit.assetId())), any());
    }

    @Test
    void selectedTemporaryOutfitAndNewPersonPhotoBypassLegacyMultiImageClarification() {
        String prompt = "把它穿到我的身上";
        AiImage photo = new AiImage("image/png", new byte[]{9});
        when(mediaDownloader.downloadImages(any())).thenReturn(List.of(photo));
        StoredImage uploaded = new StoredImage("img_newperson01", 1,
                java.nio.file.Path.of("person.png"), prompt, "", Instant.now(),
                "image/png", "uploaded", "");
        when(imageAssets.saveIncoming(eq("user"), eq(prompt), any(), eq("image/png")))
                .thenReturn(uploaded);
        TemporaryGarmentReferenceStore references = mock(TemporaryGarmentReferenceStore.class);
        var selected = new TemporaryGarmentReferenceStore.Reference(
                "tg_bottom", "img_originalbottom", 1, "", "", "灰色长裤",
                "BOTTOM", "灰色", "", java.math.BigDecimal.ONE, Instant.now());
        var candidate = new TemporaryGarmentReferenceStore.ExternalCandidate(
                "top-1", "浅蓝格纹衬衫", "TOP", "SHIRT", "img_top", 1,
                "COMPANION", "");
        when(references.selected("user", imageAssets)).thenReturn(Optional.of(selected));
        when(references.selectedExternalCandidate("user")).thenReturn(Optional.of(candidate));
        when(references.selectedExternalCandidateAnchor("user")).thenReturn(Optional.of("tg_bottom"));
        replyService.setTemporaryGarmentReferences(references);
        MultiImageEditPlanner planner = mock(MultiImageEditPlanner.class);
        replyService.setMultiImageEditPlanner(planner);
        when(aiChatService.answerWithInternalPromptRich(
                eq("user"), eq(prompt), any(), any(), eq(List.of())))
                .thenReturn(AiChatService.AssistantAnswer.text("已提交试穿"));

        ILinkReply reply = replyService.createReply(
                message("user"), List.of(text(prompt), imageItem()), status());

        assertThat(textValue(reply)).isEqualTo("已提交试穿");
        verify(planner, never()).planRecent(any(), any());
        org.mockito.ArgumentCaptor<String> modelPrompt = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(aiChatService).answerWithInternalPromptRich(
                eq("user"), eq(prompt), modelPrompt.capture(), any(), eq(List.of()));
        assertThat(modelPrompt.getValue()).contains("内部已锁定临时搭配", "tg_bottom", "浅蓝格纹衬衫");
    }

    @Test
    void quotedImageCountsAsMediaAndUsesTheImageAgentPath() {
        AiImage image = new AiImage("image/png", new byte[]{1, 2, 3});
        MessageItem referenced = imageItemWithId("image-vest");
        MessageItem quote = new MessageItem(
                ProtocolValues.ITEM_TYPE_TEXT, null, null, true, "quote-1",
                new RefMessage("牛仔马甲", referenced), new TextItem("给它搭配下装"),
                null, null, null, null
        );
        when(mediaDownloader.downloadImages(any())).thenReturn(List.of(image));
        when(sentArtifactBindings.resolve(eq("user"), any(byte[].class))).thenReturn(
                FashionSentArtifactBindingService.Resolution.unique(
                        "sha256", new FashionSentArtifactBinding(
                                "EXTERNAL_CANDIDATE", "DATASET-LOOK-1-1", "LOOK-1", 1L, 1,
                                "sha256", "asset-1", 1, 1, Instant.now(), Instant.now().plusSeconds(600))));
        when(aiChatService.answerWithInternalPromptRich(eq("user"), eq("给它搭配下装"), any(), any(), eq(List.of())))
                .thenReturn(AiChatService.AssistantAnswer.text("已收到引用图片"));

        ILinkReply reply = replyService.createReply(message("user"), List.of(quote), status());

        assertThat(textValue(reply)).isEqualTo("已收到引用图片");
        verify(mediaDownloader).downloadImages(List.of(quote));
        verify(sentArtifactBindings).resolve(eq("user"), any(byte[].class));
        assertThat(replyService.isMediaMessage(List.of(quote))).isTrue();
    }

    @Test
    void quotedContactSheetAddsDeterministicSlotsAndBlocksStaleGarmentAnchors() {
        byte[] pageBytes = {4, 3, 2, 1};
        FashionQuoteReferenceStore quoteReferences = new FashionQuoteReferenceStore();
        FashionWardrobePreviewSelectionStore previews = new FashionWardrobePreviewSelectionStore();
        previews.replace("user", List.of(
                wardrobeItem(11L), wardrobeItem(12L), wardrobeItem(13L), wardrobeItem(14L)));
        previews.recordPageArtifact("user", 1, pageBytes);
        replyService.setQuoteReferences(quoteReferences);
        replyService.setWardrobePreviews(previews);

        MessageItem malformedReferencedImage = new MessageItem(
                null, null, null, true, "wardrobe-sheet-message", null, null,
                new ImageItem(null, null, null, null, null, null, null, null, null),
                null, null, null);
        MessageItem quote = new MessageItem(
                ProtocolValues.ITEM_TYPE_TEXT, null, null, true, "quote-contact-sheet",
                new RefMessage("衣柜第一页", malformedReferencedImage),
                new TextItem("用右上裤子找几件外部上衣"), null, null, null, null);
        when(mediaDownloader.downloadImages(any())).thenReturn(
                List.of(new AiImage("image/png", pageBytes)));
        when(sentArtifactBindings.resolve("user", pageBytes)).thenReturn(
                FashionSentArtifactBindingService.Resolution.notFound(
                        FashionSentArtifactBindingService.sha256(pageBytes)));
        org.mockito.ArgumentCaptor<String> internalPrompt = org.mockito.ArgumentCaptor.forClass(String.class);
        when(aiChatService.answerWithInternalPromptRich(
                eq("user"), eq("用右上裤子找几件外部上衣"), internalPrompt.capture(), any(), eq(List.of())))
                .thenReturn(AiChatService.AssistantAnswer.text("请先锁定右上单品"));

        ILinkReply reply = replyService.createReply(message("user"), List.of(quote), status());

        assertThat(textValue(reply)).isEqualTo("请先锁定右上单品");
        assertThat(internalPrompt.getValue())
                .contains("sourceScope=PERSONAL_WARDROBE_CONTACT_SHEET", "page=1",
                        "右上=wardrobeItemId:12", "select_wardrobe_preview_item");
        assertThat(quoteReferences.isBlocked("user")).isTrue();
        assertThat(replyService.isMediaMessage(List.of(quote))).isTrue();
    }

    @Test
    void naturalLanguageImageRequestAlwaysUsesTheAgentPath() {
        when(fileInstructionService.process("user", "给我生成一张小花的图片", null))
                .thenReturn(FileInstructionService.Result.text("Agent 会决定是否调用生图工具"));

        ILinkReply reply = replyService.createReply(
                message("user"), List.of(text("给我生成一张小花的图片")), status());

        assertThat(textValue(reply)).isEqualTo("Agent 会决定是否调用生图工具");
    }

    @Test
    void agentImageResultBecomesAnILinkImageReply() {
        byte[] png = {5, 4, 3};
        when(fileInstructionService.process("user", "给我生成一张小狗图片", null))
                .thenReturn(FileInstructionService.Result.image("图片已生成", png));

        ILinkReply reply = replyService.createReply(
                message("user"), List.of(text("给我生成一张小狗图片")), status());

        assertThat(reply).isInstanceOf(ILinkReply.Image.class);
        ILinkReply.Image image = (ILinkReply.Image) reply;
        assertThat(image.bytes()).containsExactly(png);
        assertThat(image.followUpText()).isEqualTo("图片已生成");
    }

    @Test
    void multipleAgentImagesBecomeAnIndependentWechatImageBatch() {
        when(fileInstructionService.process("user", "展示衣橱", null))
                .thenReturn(com.example.ykdsummer.bot.file.FileInstructionService.Result.images(
                        "已发两页衣橱图", List.of(new byte[]{1}, new byte[]{2}),
                        List.of("候选一", "第2套衣服"), List.of(1, 2)));

        ILinkReply reply = replyService.createReply(message("user"), List.of(text("展示衣橱")), status());

        assertThat(reply).isInstanceOf(ILinkReply.ImageBatch.class);
        ILinkReply.ImageBatch batch = (ILinkReply.ImageBatch) reply;
        assertThat(batch.images()).containsExactly(new byte[]{1}, new byte[]{2});
        assertThat(batch.followUpText()).isEqualTo("已发两页衣橱图");
        assertThat(batch.imageDescriptions()).containsExactly("候选一", "第2套衣服");
        assertThat(batch.selectionRanks()).containsExactly(1, 2);
    }

    @Test
    void schedulerDoesNotGuessImageIntentBeforeTheAgentPlans() {
        assertThat(replyService.isImageGenerationMessage(List.of(text("生图：一只小猫")))).isFalse();
        assertThat(replyService.isImageGenerationMessage(List.of(text("你好")))).isFalse();
        assertThat(replyService.isImageGenerationMessage(List.of(text("给我生成图片")))).isFalse();
    }

    @Test
    void videoUsesIndependentAnalysisBranchAndCanCarryText() {
        MessageItem video = videoItem();
        List<MessageItem> items = List.of(text("视频里发生了什么"), video);
        when(videoAnalysisService.analyze("user", "视频里发生了什么", items)).thenReturn("视频分析结果");

        ILinkReply reply = replyService.createReply(message("user"), items, status());

        assertThat(textValue(reply)).isEqualTo("视频分析结果");
        assertThat(replyService.isVideoMessage(items)).isTrue();
        verify(videoAnalysisService).analyze("user", "视频里发生了什么", items);
        verify(aiChatService, never()).answer(any(), any(), any());
    }

    @Test
    void videoAndImageTogetherAreRejectedBeforeDownloading() {
        ILinkReply reply = replyService.createReply(
                message("user"), List.of(videoItem(), imageItem()), status());

        assertThat(textValue(reply)).isEqualTo(ILinkReplyService.MIXED_VIDEO_ATTACHMENT_REPLY);
        verify(videoAnalysisService, never()).analyze(any(), any(), any());
        verify(mediaDownloader, never()).downloadImages(any());
    }

    @Test
    void fileOnlyIsCachedForTheNextNaturalLanguageInstruction() {
        AiFile file = new AiFile("report.pdf", "application/pdf", new byte[]{1, 2, 3});
        MessageItem fileItem = fileItem();
        when(fileDownloader.downloadFiles(any())).thenReturn(List.of(file));

        ILinkReply reply = replyService.createReply(message("user"), List.of(fileItem), status());

        assertThat(textValue(reply)).isEqualTo("已收到文件，请告诉我怎么处理");
        verify(fileSessions).cache("user", file);
        verify(fileInstructionService, never()).process(any(), any(), any());
        verify(mediaDownloader, never()).downloadImages(any());
    }

    @Test
    void uploadedWordAndNaturalLanguageInstructionReturnPdf() {
        AiFile source = new AiFile("source.docx",
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document", new byte[]{1, 2});
        byte[] pdf = new byte[]{3, 4, 5};
        when(fileSessions.consume("user")).thenReturn(Optional.of(source));
        when(fileInstructionService.process("user", "帮我把这个变成 PDF", source))
                .thenReturn(FileInstructionService.Result.file("output.pdf", pdf));

        ILinkReply reply = replyService.createReply(
                message("user"), List.of(text("帮我把这个变成 PDF")), status());

        assertThat(reply).isInstanceOf(ILinkReply.DocumentFile.class);
        ILinkReply.DocumentFile file = (ILinkReply.DocumentFile) reply;
        assertThat(file.fileName()).isEqualTo("output.pdf");
        assertThat(file.bytes()).containsExactly(pdf);
        verify(fileSessions).consume("user");
        verify(fileInstructionService).process("user", "帮我把这个变成 PDF", source);
    }

    @Test
    void naturalLanguageCanGenerateWordWithoutUploadingAFile() {
        byte[] docx = new byte[]{6, 7, 8};
        when(fileInstructionService.process("user", "帮我写一份 Word 周报", null))
                .thenReturn(FileInstructionService.Result.file("output.docx", docx));

        ILinkReply reply = replyService.createReply(
                message("user"), List.of(text("帮我写一份 Word 周报")), status());

        assertThat(reply).isInstanceOf(ILinkReply.DocumentFile.class);
        ILinkReply.DocumentFile file = (ILinkReply.DocumentFile) reply;
        assertThat(file.fileName()).isEqualTo("output.docx");
        assertThat(file.bytes()).containsExactly(docx);
        verify(fileInstructionService).process("user", "帮我写一份 Word 周报", null);
    }

    @Test
    void asksBeforeSendingAnOversizedReplyAndSendsTxtAfterSelection() {
        LongTextOutputProperties properties = new LongTextOutputProperties();
        properties.setThresholdCharacters(200);
        replyService = new ILinkReplyService(
                aiChatService, mediaDownloader, fileDownloader, videoAnalysisService,
                voiceSelectionService, fileSessions, fileInstructionService, imageAssets,
                new LongTextOutputService(properties));
        String longText = "天气详情".repeat(200);
        when(fileInstructionService.process("user", "查询全部天气", null))
                .thenReturn(FileInstructionService.Result.text(longText));

        ILinkReply offer = replyService.createReply(message("user"), List.of(text("查询全部天气")), status());
        ILinkReply selected = replyService.createReply(message("user"), List.of(text("TXT")), status());

        assertThat(textValue(offer)).contains("回复“全文”", "回复“TXT”");
        assertThat(selected).isInstanceOf(ILinkReply.DocumentFile.class);
        ILinkReply.DocumentFile txt = (ILinkReply.DocumentFile) selected;
        assertThat(txt.fileName()).isEqualTo("查询结果.txt");
        assertThat(new String(txt.bytes(), java.nio.charset.StandardCharsets.UTF_8)).isEqualTo(longText);
        verify(fileInstructionService, never()).process("user", "TXT", null);
    }

    @Test
    void bareNumericSelectionReachesAgentWhenNoLongTextChoiceIsPending() {
        when(fileInstructionService.process("user", "1", null))
                .thenReturn(FileInstructionService.Result.text("已选择第一套"));

        ILinkReply reply = replyService.createReply(message("user"), List.of(text("1")), status());

        assertThat(textValue(reply)).isEqualTo("已选择第一套");
        verify(fileInstructionService).process("user", "1", null);
    }

    private static String textValue(ILinkReply reply) {
        return ((ILinkReply.Text) reply).value();
    }

    private static TtsVoiceSelectionService.VoiceOption voice(
            String displayName, String voiceId, String description
    ) {
        return new TtsVoiceSelectionService.VoiceOption(
                displayName, "cosyvoice-v3-flash", voiceId, description, List.of());
    }

    private static ILinkRuntimeState.Snapshot status() {
        return new ILinkRuntimeState.Snapshot(
                true, true, "CONNECTED", null, "account", 1, 1,
                "TEXT", Instant.now(), null
        );
    }

    private static WeixinMessage message(String userId) {
        return new WeixinMessage(
                1L, 1L, userId, "bot", "client", System.currentTimeMillis(), null, null,
                null, null, ProtocolValues.MESSAGE_TYPE_USER, ProtocolValues.MESSAGE_STATE_FINISH,
                List.of(), "context"
        );
    }

    private static MessageItem text(String value) {
        return new MessageItem(
                ProtocolValues.ITEM_TYPE_TEXT, null, null, true, null, null,
                new TextItem(value), null, null, null, null
        );
    }

    private static MessageItem voice(String transcript) {
        return new MessageItem(
                ProtocolValues.ITEM_TYPE_VOICE, null, null, true, null, null,
                null, null, new VoiceItem(null, null, null, null, 1000L, transcript), null, null
        );
    }

    private static MessageItem imageItem() {
        return imageItemWithId(null);
    }

    private static MessageItem imageItemWithId(String msgId) {
        return new MessageItem(
                ProtocolValues.ITEM_TYPE_IMAGE, null, null, true, msgId, null,
                null, new ImageItem(null, null, null, null, null, null, null, null, null),
                null, null, null
        );
    }

    private static MessageItem videoItem() {
        return new MessageItem(
                ProtocolValues.ITEM_TYPE_VIDEO, null, null, true, null, null,
                null, null, null, null,
                new VideoItem(null, null, null, null, null, null, null, null)
        );
    }

    private static MessageItem fileItem() {
        return new MessageItem(
                ProtocolValues.ITEM_TYPE_FILE, null, null, true, null, null,
                null, null, null, new FileItem(null, "report.pdf", null, "3"), null
        );
    }

    private static WardrobeItem wardrobeItem(long id) {
        return new WardrobeItem(
                id, 1L, "", "PANTS", "BLACK", List.of(), List.of(), "", "", List.of(),
                List.of(), "", "ACTIVE", "SUCCEEDED", 1, null,
                "USER_CONFIRMED", "", Instant.now(), Instant.now());
    }
}
