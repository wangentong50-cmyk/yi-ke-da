package com.example.ykdsummer.ai.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.ykdsummer.ai.service.LocalImageAssetStore.StoredImage;
import com.example.ykdsummer.ai.service.TemporaryGarmentImageAnalyzer.Result;
import com.example.ykdsummer.ai.service.TemporaryGarmentImageAnalyzer.Status;
import com.example.ykdsummer.common.security.OpaqueUserKey;
import java.nio.file.Path;
import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TemporaryGarmentAnalysisTaskServiceTest {
    @TempDir
    Path tempDir;

    private TemporaryGarmentAnalysisTaskService tasks;

    @AfterEach
    void closeTasks() {
        if (tasks != null) tasks.shutdown();
    }

    @Test
    void reusesCompletedResultForExactUserAssetVersion() throws Exception {
        TemporaryGarmentImageAnalyzer analyzer = mock(TemporaryGarmentImageAnalyzer.class);
        TemporaryGarmentReferenceStore references = new TemporaryGarmentReferenceStore();
        LocalImageAssetStore images = new LocalImageAssetStore(tempDir);
        StoredImage image = images.saveIncoming("user-a", "upload", new byte[]{1, 2, 3}, "image/png");
        Result result = result("user-a", image);
        when(analyzer.analyze(eq("user-a"), anyString(), anyString(), eq(image.assetId()), eq(image.version())))
                .thenReturn(result);
        tasks = new TemporaryGarmentAnalysisTaskService(analyzer, references);

        var first = tasks.submit("user-a", "message-1", "看一下", image, images);
        assertThat(first.result().get(2, TimeUnit.SECONDS)).isEqualTo(result);
        var second = tasks.submit("user-a", "message-2", "再描述", image, images);

        assertThat(second.status()).isEqualTo(TemporaryGarmentAnalysisTaskService.TaskStatus.SUCCEEDED);
        assertThat(second.result().get()).isEqualTo(result);
        verify(analyzer).analyze(eq("user-a"), anyString(), anyString(), eq(image.assetId()), eq(image.version()));
    }

    @Test
    void concurrentRequestsShareOneInFlightAnalysis() throws Exception {
        TemporaryGarmentImageAnalyzer analyzer = mock(TemporaryGarmentImageAnalyzer.class);
        TemporaryGarmentReferenceStore references = new TemporaryGarmentReferenceStore();
        LocalImageAssetStore images = new LocalImageAssetStore(tempDir);
        StoredImage image = images.saveIncoming("user-a", "upload", new byte[]{4, 5, 6}, "image/png");
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Result result = result("user-a", image);
        when(analyzer.analyze(eq("user-a"), anyString(), anyString(), eq(image.assetId()), eq(image.version())))
                .thenAnswer(invocation -> {
                    entered.countDown();
                    if (!release.await(2, TimeUnit.SECONDS)) throw new IllegalStateException("test gate timed out");
                    return result;
                });
        tasks = new TemporaryGarmentAnalysisTaskService(analyzer, references, Executors.newSingleThreadExecutor());

        var first = tasks.submit("user-a", "message-1", "看一下", image, images);
        assertThat(entered.await(2, TimeUnit.SECONDS)).isTrue();
        assertThat(tasks.status("user-a", image.assetId(), image.version()).status())
                .isEqualTo(TemporaryGarmentAnalysisTaskService.TaskStatus.RUNNING);
        var second = tasks.submit("user-a", "message-2", "再描述", image, images);
        assertThat(first.result()).isSameAs(second.result());
        release.countDown();

        assertThat(first.taskId()).isEqualTo(second.taskId());
        assertThat(first.result().get(2, TimeUnit.SECONDS)).isEqualTo(result);
        assertThat(second.result().get(2, TimeUnit.SECONDS)).isEqualTo(result);
        verify(analyzer, timeout(1000).times(1))
                .analyze(eq("user-a"), anyString(), anyString(), eq(image.assetId()), eq(image.version()));
    }

    @Test
    void waitTimeoutLeavesTaskRunningAndAllowsLaterRequestToJoinIt() throws Exception {
        TemporaryGarmentImageAnalyzer analyzer = mock(TemporaryGarmentImageAnalyzer.class);
        TemporaryGarmentReferenceStore references = new TemporaryGarmentReferenceStore();
        LocalImageAssetStore images = new LocalImageAssetStore(tempDir);
        StoredImage image = images.saveIncoming("user-a", "upload", new byte[]{9, 1, 2}, "image/png");
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Result result = result("user-a", image);
        when(analyzer.analyze(eq("user-a"), anyString(), anyString(), eq(image.assetId()), eq(image.version())))
                .thenAnswer(invocation -> {
                    entered.countDown();
                    if (!release.await(2, TimeUnit.SECONDS)) throw new IllegalStateException("test gate timed out");
                    return result;
                });
        tasks = new TemporaryGarmentAnalysisTaskService(analyzer, references, Executors.newSingleThreadExecutor());

        var first = tasks.submit("user-a", "message-1", "看一下", image, images);
        assertThat(entered.await(2, TimeUnit.SECONDS)).isTrue();

        assertThat(tasks.awaitCompletion(java.util.List.of(first), java.time.Duration.ofMillis(10))).isFalse();
        assertThat(first.result().isCancelled()).isFalse();
        assertThat(tasks.status("user-a", image.assetId(), image.version()).status())
                .isEqualTo(TemporaryGarmentAnalysisTaskService.TaskStatus.RUNNING);

        var followUp = tasks.submit("user-a", "message-2", "帮我搭配", image, images);
        assertThat(followUp.result()).isSameAs(first.result());
        release.countDown();
        assertThat(tasks.awaitCompletion(java.util.List.of(followUp), java.time.Duration.ofSeconds(2))).isTrue();
        assertThat(followUp.result().get()).isEqualTo(result);
    }

    @Test
    void recentPendingWaitJoinsOnlyTheSameUsersImageTasksAndDoesNotCancelOnTimeout() throws Exception {
        TemporaryGarmentImageAnalyzer analyzer = mock(TemporaryGarmentImageAnalyzer.class);
        TemporaryGarmentReferenceStore references = new TemporaryGarmentReferenceStore();
        LocalImageAssetStore images = new LocalImageAssetStore(tempDir);
        StoredImage imageA = images.saveIncoming("user-a", "upload-a", new byte[]{2, 4, 6}, "image/png");
        StoredImage imageB = images.saveIncoming("user-b", "upload-b", new byte[]{3, 5, 7}, "image/png");
        CountDownLatch entered = new CountDownLatch(2);
        CountDownLatch release = new CountDownLatch(1);
        when(analyzer.analyze(anyString(), anyString(), anyString(), anyString(), eq(1)))
                .thenAnswer(invocation -> {
                    String userId = invocation.getArgument(0);
                    StoredImage image = userId.equals("user-a") ? imageA : imageB;
                    entered.countDown();
                    if (!release.await(2, TimeUnit.SECONDS)) throw new IllegalStateException("test gate timed out");
                    return result(userId, image);
                });
        tasks = new TemporaryGarmentAnalysisTaskService(analyzer, references, Executors.newFixedThreadPool(2));

        var taskA = tasks.submit("user-a", "message-a", "看一下", imageA, images);
        var taskB = tasks.submit("user-b", "message-b", "看一下", imageB, images);
        assertThat(entered.await(2, TimeUnit.SECONDS)).isTrue();

        assertThat(tasks.awaitRecentPending("user-a", java.time.Duration.ofMillis(10))).isFalse();
        assertThat(taskA.result().isCancelled()).isFalse();
        assertThat(tasks.awaitRecentPending("user-b", java.time.Duration.ofMillis(10))).isFalse();

        release.countDown();
        assertThat(tasks.awaitRecentPending("user-a", java.time.Duration.ofSeconds(2))).isTrue();
        assertThat(taskA.result().get(2, TimeUnit.SECONDS).userScope()).isEqualTo(OpaqueUserKey.from("user-a"));
        assertThat(taskB.result().get(2, TimeUnit.SECONDS).userScope()).isEqualTo(OpaqueUserKey.from("user-b"));
    }

    @Test
    void doesNotShareAnAnalysisAcrossUsers() throws Exception {
        TemporaryGarmentImageAnalyzer analyzer = mock(TemporaryGarmentImageAnalyzer.class);
        TemporaryGarmentReferenceStore references = new TemporaryGarmentReferenceStore();
        LocalImageAssetStore images = mock(LocalImageAssetStore.class);
        StoredImage image = new StoredImage("img_shared12345", 1, tempDir.resolve("shared.png"), "",
                "", Instant.now(), "image/png", "uploaded", "", "shared-hash");
        when(images.find(anyString(), eq(image.assetId()), eq(image.version())))
                .thenReturn(java.util.Optional.of(image));
        Result resultA = result("user-a", image);
        Result resultB = result("user-b", image);
        when(analyzer.analyze(eq("user-a"), anyString(), anyString(), eq(image.assetId()), eq(image.version())))
                .thenReturn(resultA);
        when(analyzer.analyze(eq("user-b"), anyString(), anyString(), eq(image.assetId()), eq(image.version())))
                .thenReturn(resultB);
        tasks = new TemporaryGarmentAnalysisTaskService(analyzer, references);

        var first = tasks.submit("user-a", "message-1", "看一下", image, images);
        var second = tasks.submit("user-b", "message-2", "看一下", image, images);

        assertThat(first.taskId()).isNotEqualTo(second.taskId());
        assertThat(first.result().get(2, TimeUnit.SECONDS).userScope()).isEqualTo(OpaqueUserKey.from("user-a"));
        assertThat(second.result().get(2, TimeUnit.SECONDS).userScope()).isEqualTo(OpaqueUserKey.from("user-b"));
        verify(analyzer).analyze(eq("user-a"), anyString(), anyString(), eq(image.assetId()), eq(image.version()));
        verify(analyzer).analyze(eq("user-b"), anyString(), anyString(), eq(image.assetId()), eq(image.version()));
    }

    @Test
    void unavailableVisionResultIsNotCachedAsSuccessfulAnalysis() throws Exception {
        TemporaryGarmentImageAnalyzer analyzer = mock(TemporaryGarmentImageAnalyzer.class);
        TemporaryGarmentReferenceStore references = new TemporaryGarmentReferenceStore();
        LocalImageAssetStore images = new LocalImageAssetStore(tempDir);
        StoredImage image = images.saveIncoming("user-a", "upload", new byte[]{7, 8, 9}, "image/png");
        Result unavailable = new Result(Status.UNAVAILABLE, TemporaryGarmentImageAnalyzer.SCHEMA_VERSION,
                OpaqueUserKey.from("user-a"), "binding", image.assetId(), image.version(),
                image.contentHash(), "视觉服务暂不可用", java.util.List.of());
        when(analyzer.analyze(eq("user-a"), anyString(), anyString(), eq(image.assetId()), eq(image.version())))
                .thenReturn(unavailable);
        tasks = new TemporaryGarmentAnalysisTaskService(analyzer, references);

        var task = tasks.submit("user-a", "message-1", "看一下", image, images);

        assertThat(task.result().get(2, TimeUnit.SECONDS).status()).isEqualTo(Status.UNAVAILABLE);
        assertThat(tasks.status("user-a", image.assetId(), image.version()).status())
                .isEqualTo(TemporaryGarmentAnalysisTaskService.TaskStatus.FAILED);
        assertThat(references.analysis("user-a", image.assetId(), image.version(), images)).isEmpty();
    }

    private static Result result(String userId, StoredImage image) {
        return new Result(Status.NO_CLOTHING, TemporaryGarmentImageAnalyzer.SCHEMA_VERSION,
                OpaqueUserKey.from(userId), "binding", image.assetId(), image.version(),
                image.contentHash(), "一个普通水杯", java.util.List.of());
    }
}
