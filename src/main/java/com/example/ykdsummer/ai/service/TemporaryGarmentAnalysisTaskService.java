package com.example.ykdsummer.ai.service;

import com.example.ykdsummer.ai.service.LocalImageAssetStore.StoredImage;
import com.example.ykdsummer.ai.service.TemporaryGarmentImageAnalyzer.Result;
import com.example.ykdsummer.ai.service.TemporaryGarmentImageAnalyzer.Status;
import com.example.ykdsummer.common.security.OpaqueUserKey;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import jakarta.annotation.PreDestroy;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.stereotype.Service;

/** Runs temporary garment analysis independently from per-user reply workers. */
@Service
public class TemporaryGarmentAnalysisTaskService {
    private static final Duration FAILED_TASK_RETRY_DELAY = Duration.ofSeconds(15);
    private final TemporaryGarmentImageAnalyzer analyzer;
    private final TemporaryGarmentReferenceStore references;
    private PhotoRecognitionWorkflow recognition;
    @org.springframework.beans.factory.annotation.Autowired(required=false) public void setRecognition(PhotoRecognitionWorkflow value){recognition=value;}
    private final Cache<TaskKey, TaskRecord> tasks = Caffeine.newBuilder()
            .maximumSize(20_000)
            .expireAfterWrite(TemporaryGarmentReferenceStore.RETENTION)
            .build();
    private final ExecutorService executor;

    @org.springframework.beans.factory.annotation.Autowired
    public TemporaryGarmentAnalysisTaskService(
            TemporaryGarmentImageAnalyzer analyzer,
            TemporaryGarmentReferenceStore references
    ) {
        this(analyzer, references, newExecutor());
    }

    TemporaryGarmentAnalysisTaskService(
            TemporaryGarmentImageAnalyzer analyzer,
            TemporaryGarmentReferenceStore references,
            ExecutorService executor
    ) {
        this.analyzer = analyzer;
        this.references = references;
        this.executor = executor;
    }

    public TaskHandle submit(
            String userId, String eventId, String prompt, StoredImage image, LocalImageAssetStore imageStore
    ) {
        if (userId == null || userId.isBlank() || image == null
                || image.assetId() == null || image.assetId().isBlank() || image.version() < 1) {
            throw new IllegalArgumentException("user and versioned image are required");
        }
        String userScope = OpaqueUserKey.from(userId);
        TaskKey key = new TaskKey(userScope, image.assetId(), image.version());
        var completed = references.analysis(userId, image.assetId(), image.version(), imageStore).orElse(null);
        if(recognition!=null){
            String journey=PhotoRecognitionWorkflow.scopeFor(userId);
            if(!journey.isBlank()){
                var durable=recognition.latestResult(journey,userId,image.assetId(),image.version());
                if(durable!=null){recognition.source(userId,durable);completed=durable;references.rememberAnalysis(userId,durable);if(durable.status()==Status.GARMENTS_FOUND)references.remember(userId,durable);}
            }
        }
        if (completed != null) {if(recognition!=null)recognition.record(userId,prompt,completed);return TaskHandle.completed(taskId(key), completed);}
        if(recognition!=null)recognition.beginAnalyzing(userId,eventId,prompt,image);

        AtomicBoolean created = new AtomicBoolean();
        Instant now = Instant.now();
        TaskRecord record = tasks.asMap().compute(key, (ignored, current) -> {
            if (current != null && !(current.status == TaskStatus.FAILED
                    && current.updatedAt.plus(FAILED_TASK_RETRY_DELAY).isBefore(now))) {
                return current;
            }
            created.set(true);
            return new TaskRecord(taskId(key), now);
        });
        if (created.get()) {
            try {
                executor.execute(com.example.ykdsummer.fashion.application.RecommendationPreferenceContext.wrapRunnable(
                    com.example.ykdsummer.fashion.application.FashionPipelineProgress.wrap(() -> run(userId, eventId, prompt, image, key, record))));
            } catch (RuntimeException rejected) {
                record.fail(rejected);
            }
        }
        else if(recognition!=null&&record.status==TaskStatus.SUCCEEDED){var saved=record.future.getNow(null);if(saved!=null)recognition.record(userId,prompt,saved);}
        return new TaskHandle(record.id, record.status, record.startedAt, record.future);
    }

    public void invalidate(String user,String asset,int version){tasks.invalidate(new TaskKey(OpaqueUserKey.from(user),asset,version));analyzer.invalidateReview(user,asset,version);}

    public TaskSnapshot status(String userId, String assetId, int version) {
        if (userId == null || userId.isBlank() || assetId == null || assetId.isBlank() || version < 1) {
            return null;
        }
        TaskRecord record = tasks.getIfPresent(new TaskKey(OpaqueUserKey.from(userId), assetId, version));
        return record == null ? null
                : new TaskSnapshot(record.id, record.status, record.startedAt, record.updatedAt);
    }

    public boolean awaitCompletion(List<TaskHandle> handles, Duration timeout) {
        if (handles == null || handles.isEmpty()) return true;
        CompletableFuture<?>[] futures = handles.stream().map(TaskHandle::result)
                .toArray(CompletableFuture[]::new);
        return awaitCompletion(futures, timeout);
    }

    /**
     * Lets a user's next text turn wait for image facts already being analyzed for that user.
     * The wait is bounded and never cancels analysis; completed and failed tasks do not block.
     */
    public boolean awaitRecentPending(String userId, Duration timeout) {
        if (userId == null || userId.isBlank()) return true;
        String userScope = OpaqueUserKey.from(userId);
        CompletableFuture<?>[] futures = tasks.asMap().entrySet().stream()
                .filter(entry -> entry.getKey().userScope().equals(userScope))
                .filter(entry -> entry.getValue().isPending())
                .sorted(java.util.Comparator.<java.util.Map.Entry<TaskKey, TaskRecord>, Instant>comparing(
                        entry -> entry.getValue().startedAt).reversed())
                .limit(12)
                .map(entry -> entry.getValue().future)
                .toArray(CompletableFuture[]::new);
        return awaitCompletion(futures, timeout);
    }

    private static boolean awaitCompletion(CompletableFuture<?>[] futures, Duration timeout) {
        if (futures.length == 0) return true;
        try {
            CompletableFuture.allOf(futures).get(
                    Math.max(1L, timeout == null ? 1L : timeout.toMillis()), TimeUnit.MILLISECONDS);
            return true;
        } catch (java.util.concurrent.TimeoutException timeoutFailure) {
            return false;
        } catch (java.util.concurrent.ExecutionException completedWithFailures) {
            return true;
        } catch (InterruptedException interruption) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private void run(
            String userId, String eventId, String prompt, StoredImage image, TaskKey key, TaskRecord record
    ) {
        record.start();
        try {
            Result result = analyzer.analyze(
                    userId, eventId == null ? "" : eventId, prompt, image.assetId(), image.version());
            if(tasks.getIfPresent(key)!=record){record.fail(new IllegalStateException("Image analysis was superseded"));return;}
            if(recognition!=null&&!recognition.active(userId,image.assetId(),image.version())){record.fail(new IllegalStateException("Image analysis belongs to a superseded photo"));return;}
            if (isCacheable(result.status())) {
                references.rememberAnalysis(userId, result);
                if (result.status() == Status.GARMENTS_FOUND) references.remember(userId, result);
                record.succeed(result);
            } else {
                record.retryableFailure(result);
            }
        } catch (RuntimeException failure) {
            record.fail(failure);
        }
    }

    private static boolean isCacheable(Status status) {
        return status == Status.NEEDS_DIRECTION || status == Status.NEEDS_CONFIRMATION || status == Status.GARMENTS_FOUND || status == Status.NO_CLOTHING
                || status == Status.UNCERTAIN || status == Status.PARTIAL;
    }

    private static String taskId(TaskKey key) {
        String value = key.userScope() + "\n" + key.assetId() + "\n" + key.version();
        return "image-analysis-" + LocalImageAssetStore.sha256(
                value.getBytes(StandardCharsets.UTF_8)).substring(0, 20);
    }

    private static ExecutorService newExecutor() {
        return new ThreadPoolExecutor(2, 4, 30L, TimeUnit.SECONDS, new ArrayBlockingQueue<>(128), runnable -> {
            Thread thread = Thread.ofPlatform().daemon(true).name("temporary-garment-analysis").unstarted(runnable);
            return thread;
        }, new ThreadPoolExecutor.AbortPolicy());
    }

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }

    public enum TaskStatus { PENDING, RUNNING, SUCCEEDED, FAILED }

    public record TaskSnapshot(String taskId, TaskStatus status, Instant startedAt, Instant updatedAt) { }

    public record TaskHandle(
            String taskId, TaskStatus status, Instant startedAt, CompletableFuture<Result> result
    ) {
        private static TaskHandle completed(String id, Result result) {
            return new TaskHandle(id, TaskStatus.SUCCEEDED, Instant.now(),
                    CompletableFuture.completedFuture(result));
        }
    }

    private record TaskKey(String userScope, String assetId, int version) { }

    private static final class TaskRecord {
        private final String id;
        private final Instant startedAt;
        private final CompletableFuture<Result> future = new CompletableFuture<>();
        private volatile TaskStatus status = TaskStatus.PENDING;
        private volatile Instant updatedAt;

        private TaskRecord(String id, Instant now) {
            this.id = id;
            this.startedAt = now;
            this.updatedAt = now;
        }

        private void start() {
            status = TaskStatus.RUNNING;
            updatedAt = Instant.now();
        }

        private void succeed(Result result) {
            status = TaskStatus.SUCCEEDED;
            updatedAt = Instant.now();
            future.complete(result);
        }

        private void fail(RuntimeException failure) {
            status = TaskStatus.FAILED;
            updatedAt = Instant.now();
            future.completeExceptionally(failure);
        }

        private void retryableFailure(Result result) {
            status = TaskStatus.FAILED;
            updatedAt = Instant.now();
            future.complete(result);
        }

        private boolean isPending() {
            return status == TaskStatus.PENDING || status == TaskStatus.RUNNING;
        }
    }
}
