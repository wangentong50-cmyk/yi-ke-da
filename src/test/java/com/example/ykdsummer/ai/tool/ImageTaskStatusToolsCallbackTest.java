package com.example.ykdsummer.ai.tool;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.example.ykdsummer.ai.service.AiImageGenerationService;
import com.example.ykdsummer.ai.service.AiTraceLogger;
import com.example.ykdsummer.ai.service.ImageInspectionService;
import com.example.ykdsummer.ai.service.ImageTaskStatusStore;
import com.example.ykdsummer.ai.service.ImageTaskStatusStore.Operation;
import com.example.ykdsummer.ai.service.ImageTaskStatusStore.Status;
import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import com.example.ykdsummer.fashion.application.FashionSelectedOutfitStore;
import com.example.ykdsummer.fashion.application.FashionSelectedOutfitTryOnService;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;

class ImageTaskStatusToolsCallbackTest {

    @Test
    void checksFailedTaskAndExplicitRetryCreatesANewDeliverableImageTask() throws Exception {
        ImageTaskStatusStore taskStore = new ImageTaskStatusStore();
        ToolArtifactCollector artifacts = new ToolArtifactCollector();
        artifacts.begin("task-user");
        AiImageGenerationService imageService = mock(AiImageGenerationService.class);
        when(imageService.generate(eq("task-user"), anyString()))
                .thenReturn(AiImageGenerationService.Result.image(new byte[]{1, 2, 3}));
        LocalImageAssetStore imageStore = new LocalImageAssetStore(Files.createTempDirectory("task-status-images"));
        ImageTools imageTools = new ImageTools(imageService, imageStore, artifacts,
                ImageInspectionService.unavailable(), taskStore, AiTraceLogger.disabled());
        ImageTaskStatusTools tools = new ImageTaskStatusTools(taskStore, imageTools, artifacts);
        var failed = taskStore.start("task-user", Operation.GENERATE, "一只戴蓝色围巾的小狗", "", 0);
        taskStore.fail("task-user", failed.taskId(), "图片服务暂时没有响应");

        String running = callback(tools, "get_running_tasks").call("{}");
        String checked = callback(tools, "check_image_task")
                .call("{\"taskId\":\"" + failed.taskId() + "\"}");
        String retried = callback(tools, "retry_last_image_task").call("{}");

        assertThat(running).contains("没有正在执行");
        assertThat(checked).contains(failed.taskId(), "失败", "图片服务暂时没有响应");
        assertThat(retried).contains("图片任务已提交后台", "任务编号", "执行中");
        assertThat(taskStore.recent("task-user", 8))
                .extracting(ImageTaskStatusStore.ImageTask::status)
                .containsExactly(Status.SUCCEEDED, Status.FAILED);
        assertThat(artifacts.finish()).isEmpty();
        verify(imageService).generate(eq("task-user"), eq("一只戴蓝色围巾的小狗"));
    }

    @Test
    void retriesFailedSelectedOutfitThroughTheFashionWorkflow() throws Exception {
        ImageTaskStatusStore taskStore = new ImageTaskStatusStore();
        ToolArtifactCollector artifacts = new ToolArtifactCollector();
        artifacts.begin("task-user");
        AiImageGenerationService imageService = mock(AiImageGenerationService.class);
        LocalImageAssetStore imageStore = new LocalImageAssetStore(Files.createTempDirectory("selected-retry-images"));
        ImageTools imageTools = new ImageTools(imageService, imageStore, artifacts,
                ImageInspectionService.unavailable(), taskStore, AiTraceLogger.disabled());
        ImageTaskStatusTools tools = new ImageTaskStatusTools(taskStore, imageTools, artifacts);
        FashionSelectedOutfitTryOnService selectedOutfitTryOn = mock(FashionSelectedOutfitTryOnService.class);
        tools.setSelectedOutfitTryOn(selectedOutfitTryOn);

        var failed = taskStore.start("task-user", Operation.REVISION,
                "selected-outfit-tryon:灰色短袖 + 黑色直筒裤", "board_asset", 1);
        taskStore.fail("task-user", failed.taskId(), "图片编辑请求超时，请稍后重试");
        var retry = taskStore.start("task-user", Operation.REVISION,
                "selected-outfit-tryon:灰色短袖 + 黑色直筒裤", "board_asset", 1);
        FashionSelectedOutfitStore.Option outfit = new FashionSelectedOutfitStore.Option(1, List.of(
                new FashionSelectedOutfitStore.Garment("PERSONAL_WARDROBE", 61, "", "灰色短袖", "TOP",
                        "T_SHIRT", "GRAY", "task-user", "top", 1),
                new FashionSelectedOutfitStore.Garment("PERSONAL_WARDROBE", 62, "", "黑色直筒裤", "BOTTOM",
                        "STRAIGHT_PANTS", "BLACK", "task-user", "bottom", 1)),
                "灰色短袖 + 黑色直筒裤", "PERSONAL_WARDROBE", List.of());
        when(selectedOutfitTryOn.retryFailedCurrentTask("task-user", failed.taskId()))
                .thenReturn(Optional.of(new FashionSelectedOutfitTryOnService.Submission(retry, outfit, false)));

        String result = callback(tools, "retry_last_image_task").call("{}");

        assertThat(result).contains("整套穿搭重新提交", "灰色短袖", retry.taskId());
        verify(selectedOutfitTryOn).retryFailedCurrentTask("task-user", failed.taskId());
        verifyNoInteractions(imageService);
    }

    private static ToolCallback callback(Object tools, String name) {
        return Arrays.stream(ToolCallbacks.from(tools))
                .filter(callback -> callback.getToolDefinition().name().equals(name))
                .findFirst()
                .orElseThrow();
    }
}
