package com.example.ykdsummer.ai.tool;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.example.ykdsummer.ai.service.AiImageGenerationService;
import com.example.ykdsummer.ai.service.AiTraceLogger;
import com.example.ykdsummer.ai.service.ImageInspectionService;
import com.example.ykdsummer.ai.service.ImageTaskStatusStore;
import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import java.nio.file.Files;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class ImageToolsAsyncTaskTest {
    @Test
    void paraphrasingAnEditInOneRequestReturnsTheSameReceiptButANewRequestCanSubmitAgain() {
        var imageService=mock(AiImageGenerationService.class);var store=mock(LocalImageAssetStore.class);
        var base=new LocalImageAssetStore.StoredImage("source",1,null,"","",java.time.Instant.now(),"image/png","USER_UPLOAD","");
        when(store.latest("user","source")).thenReturn(java.util.Optional.of(base));
        when(store.imageEditReference(base)).thenReturn("https://example.test/reference");
        var artifacts=new ToolArtifactCollector();artifacts.begin("user");
        var tasks=new ImageTaskStatusStore();var runner=new QueuedRunner();
        var tools=new ImageTools(imageService,store,artifacts,ImageInspectionService.unavailable(),tasks,runner,event->{},AiTraceLogger.disabled());
        try {
            String first;
            try(var scope=com.example.ykdsummer.fashion.application.RecommendationPreferenceContext.open("user","journey","request")) {
                first=tools.createImageRevision("source","仅把上衣改蓝");
                assertThat(tools.createImageRevision("source","保留其他部分，将上衣换成蓝色")).isEqualTo(first);
                assertThat(runner.queued).hasSize(1);assertThat(tasks.recent("user",12)).hasSize(1);
                assertThat(artifacts.finishSnapshot().evidence()).anyMatch(com.example.ykdsummer.ai.model.ToolExecutionEvidence::provesTask);
                artifacts.begin("user");tools.createImageRevision("source","继续等刚才的改图");
                assertThat(artifacts.finishSnapshot().evidence()).anyMatch(com.example.ykdsummer.ai.model.ToolExecutionEvidence::provesTask);
                artifacts.begin("user");
            }
            try(var scope=com.example.ykdsummer.fashion.application.RecommendationPreferenceContext.open("user","journey","new-request")) {
                assertThat(tools.createImageRevision("source","改为绿色")).isNotEqualTo(first);
                assertThat(runner.queued).hasSize(2);
            }
        } finally {artifacts.discard();}
        verifyNoInteractions(imageService);
    }

    @Test
    void returnsImmediatelyThenPersistsAndPublishesTheCompletedImageWithoutAnArtifact() throws Exception {
        AiImageGenerationService imageService = mock(AiImageGenerationService.class);
        when(imageService.generate(eq("async-user"), anyString()))
                .thenReturn(AiImageGenerationService.Result.image(new byte[]{1, 2, 3}));
        ToolArtifactCollector artifacts = new ToolArtifactCollector();
        artifacts.begin("async-user");
        ImageTaskStatusStore taskStore = new ImageTaskStatusStore();
        QueuedRunner runner = new QueuedRunner();
        AtomicReference<ImageTaskCompletionEvent> completion = new AtomicReference<>();
        LocalImageAssetStore store = new LocalImageAssetStore(Files.createTempDirectory("async-image-task"));
        ImageTools tools = new ImageTools(imageService, store, artifacts, ImageInspectionService.unavailable(),
                taskStore, runner, completion::set, AiTraceLogger.disabled());

        String response = tools.generateImage("一只戴蓝色围巾的小狗");
        String taskId = taskStore.latest("async-user").orElseThrow().taskId();

        assertThat(response).contains("图片任务已提交后台", taskId, "执行中");
        assertThat(taskStore.find("async-user", taskId)).get()
                .extracting(ImageTaskStatusStore.ImageTask::status)
                .isEqualTo(ImageTaskStatusStore.Status.RUNNING);
        assertThat(artifacts.finish()).isEmpty();
        verifyNoInteractions(imageService);

        runner.runNext();

        assertThat(taskStore.find("async-user", taskId)).get()
                .extracting(task -> task.status(), task -> task.resultAssetId(), task -> task.resultVersion())
                .containsExactly(ImageTaskStatusStore.Status.SUCCEEDED,
                        store.current("async-user").orElseThrow().assetId(), 1);
        assertThat(completion.get()).isNotNull();
        assertThat(completion.get().userId()).isEqualTo("async-user");
        assertThat(completion.get().taskId()).isEqualTo(taskId);
        assertThat(completion.get().imageBytes()).containsExactly(1, 2, 3);
    }

    @Test
    void publishesFailureWhenBackgroundImageGenerationReturnsNoImage() throws Exception {
        AiImageGenerationService imageService = mock(AiImageGenerationService.class);
        when(imageService.generate(eq("async-failure-user"), anyString()))
                .thenReturn(AiImageGenerationService.Result.error("图片生成暂时没有响应，请稍后重试"));
        ToolArtifactCollector artifacts = new ToolArtifactCollector();
        artifacts.begin("async-failure-user");
        ImageTaskStatusStore taskStore = new ImageTaskStatusStore();
        QueuedRunner runner = new QueuedRunner();
        AtomicReference<ImageTaskCompletionEvent> completion = new AtomicReference<>();
        LocalImageAssetStore store = new LocalImageAssetStore(
                Files.createTempDirectory("async-image-task-failure"));
        ImageTools tools = new ImageTools(imageService, store, artifacts, ImageInspectionService.unavailable(),
                taskStore, runner, completion::set, AiTraceLogger.disabled());

        tools.generateImage("生成图片");
        String taskId = taskStore.latest("async-failure-user").orElseThrow().taskId();
        runner.runNext();

        assertThat(taskStore.find("async-failure-user", taskId)).get()
                .satisfies(task -> {
                    assertThat(task.status()).isEqualTo(ImageTaskStatusStore.Status.FAILED);
                    assertThat(task.failureSummary()).contains("暂时没有响应");
                });
        assertThat(completion.get()).isNotNull();
        assertThat(completion.get().taskId()).isEqualTo(taskId);
        assertThat(completion.get().failed()).isTrue();
        assertThat(completion.get().failureSummary()).contains("暂时没有响应");
    }

    @Test
    void dropsAnOlderGenerationWhenTwoImageTasksFinishOutOfOrder() throws Exception {
        AiImageGenerationService imageService = mock(AiImageGenerationService.class);
        when(imageService.generate(eq("generation-user"), anyString()))
                .thenReturn(AiImageGenerationService.Result.image(new byte[]{1, 1, 1}))
                .thenReturn(AiImageGenerationService.Result.image(new byte[]{2, 2, 2}));
        ToolArtifactCollector artifacts = new ToolArtifactCollector();
        artifacts.begin("generation-user");
        ImageTaskStatusStore taskStore = new ImageTaskStatusStore();
        QueuedRunner runner = new QueuedRunner();
        AtomicReference<ImageTaskCompletionEvent> completion = new AtomicReference<>();
        LocalImageAssetStore store = new LocalImageAssetStore(
                Files.createTempDirectory("generation-image-task"));
        ImageTools tools = new ImageTools(imageService, store, artifacts, ImageInspectionService.unavailable(),
                taskStore, runner, completion::set, AiTraceLogger.disabled());

        tools.generateImage("第一张图");
        String firstTaskId = taskStore.latest("generation-user").orElseThrow().taskId();
        tools.generateImage("第二张图");
        String secondTaskId = taskStore.latest("generation-user").orElseThrow().taskId();

        runner.runNext();

        assertThat(taskStore.find("generation-user", firstTaskId)).get().satisfies(task -> {
            assertThat(task.status()).isEqualTo(ImageTaskStatusStore.Status.FAILED);
            assertThat(task.failureSummary()).contains("已过期");
            assertThat(task.generation()).isLessThan(
                    taskStore.find("generation-user", secondTaskId).orElseThrow().generation());
        });
        assertThat(store.current("generation-user")).isEmpty();
        assertThat(completion.get()).isNull();

        runner.runNext();

        assertThat(taskStore.find("generation-user", secondTaskId)).get()
                .extracting(ImageTaskStatusStore.ImageTask::status)
                .isEqualTo(ImageTaskStatusStore.Status.SUCCEEDED);
        assertThat(store.readBytes(store.current("generation-user").orElseThrow()))
                .containsExactly(2, 2, 2);
        assertThat(completion.get()).isNotNull();
        assertThat(completion.get().taskId()).isEqualTo(secondTaskId);
    }

    private static final class QueuedRunner implements ImageTaskRunner {
        private final Deque<Runnable> queued = new ArrayDeque<>();

        @Override
        public boolean submit(Runnable task) {
            queued.addLast(task);
            return true;
        }

        void runNext() {
            queued.removeFirst().run();
        }
    }
}
