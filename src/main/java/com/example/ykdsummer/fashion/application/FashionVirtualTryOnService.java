package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import com.example.ykdsummer.ai.service.LocalImageAssetStore.StoredImage;
import com.example.ykdsummer.ai.service.OssImageAssetStore;
import com.example.ykdsummer.fashion.config.FashionTryOnProperties;
import com.example.ykdsummer.fashion.domain.FashionTryOnTask;
import com.example.ykdsummer.fashion.domain.FashionTryOnWork;
import com.example.ykdsummer.fashion.persistence.FashionTryOnRepository;
import com.example.ykdsummer.fashion.runtime.FashionTryOnCompletedEvent;
import com.example.ykdsummer.persistence.ImageAssetMetadataStore;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;

/** Coordinates durable task submission, two-image rendering, asset persistence, and completion publication. */
@Service
@ConditionalOnProperty(prefix = "app.persistence", name = "enabled", havingValue = "true")
public class FashionVirtualTryOnService {
    private static final Logger log = LoggerFactory.getLogger(FashionVirtualTryOnService.class);
    private final FashionTryOnRepository tasks;
    private final VirtualTryOnService renderer;
    private final LocalImageAssetStore imageStore;
    private final FashionTryOnProperties properties;
    private volatile ImageAssetMetadataStore assetMetadata = ImageAssetMetadataStore.disabled();
    private volatile ApplicationEventPublisher completionPublisher = event -> { };
    private DurableProviderTaskScope costScopes;

    @Autowired(required=false)
    void setCostScopes(DurableProviderTaskScope value) { costScopes=value; }

    public FashionVirtualTryOnService(FashionTryOnRepository tasks, VirtualTryOnService renderer,
                                      LocalImageAssetStore imageStore, FashionTryOnProperties properties) {
        this.tasks = tasks;
        this.renderer = renderer;
        this.imageStore = imageStore;
        this.properties = properties;
    }

    @Autowired(required = false)
    void setAssetMetadata(ImageAssetMetadataStore assetMetadata) {
        this.assetMetadata = assetMetadata == null ? ImageAssetMetadataStore.disabled() : assetMetadata;
    }

    @Autowired(required = false)
    void setCompletionPublisher(ApplicationEventPublisher completionPublisher) {
        this.completionPublisher = completionPublisher == null ? event -> { } : completionPublisher;
    }

    /** The request thread only writes durable state; rendering happens in the bounded background worker. */
    public FashionTryOnTask submit(String externalUserId, long wardrobeItemId) {
        return costScopes==null?tasks.submit(externalUserId,wardrobeItemId):costScopes.submit(
                externalUserId,"WARDROBE_TRYON",()->tasks.submit(externalUserId,wardrobeItemId),t->List.of(t.id()));
    }

    public List<String> pendingTaskIds(int limit) { return tasks.pendingTaskIds(limit); }
    public Optional<FashionTryOnTask> latest(String externalUserId) { return tasks.latest(externalUserId); }
    public int recoverInterruptedTasks() { return tasks.recoverInterruptedTasks(); }

    /** Claiming is atomic, so duplicate scheduler ticks and queue retries cannot render the same open task twice. */
    public void execute(String taskId) {
        Optional<FashionTryOnWork> claimed = tasks.claim(taskId, Instant.now());
        if (claimed.isEmpty()) return;
        FashionTryOnWork work = claimed.orElseThrow();
        Instant submittedAt = work.task().createdAt() == null ? Instant.now() : work.task().createdAt();
        Instant deadline = submittedAt.plus(properties.getWorkflowTimeout());
        try (var scope=costScopes==null?null:costScopes.restore(work.externalUserId(),"WARDROBE_TRYON",taskId)) {
            StoredImage person = find(work.externalUserId(), work.personImage());
            StoredImage garment = find(work.externalUserId(), work.garmentImage());
            Duration timeout = remainingProviderTimeout(deadline);
            if (timeout.isZero()) {
                tasks.fail(work.task().id(), "试衣任务超过" + properties.getWorkflowTimeout().toSeconds()
                        + "秒截止时间，请稍后重试", Instant.now());
                return;
            }
            VirtualTryOnService.TryOnResult result = renderWithinDeadline(work.externalUserId(), person, garment,
                    work.garmentCategoryCode(), deadline, timeout);
            if (result == null || !result.hasImage()) {
                tasks.fail(work.task().id(), result == null ? "图片服务暂时不可用，请稍后重试" : result.failureSummary(), Instant.now());
                return;
            }
            if (Instant.now().isAfter(deadline)) {
                tasks.fail(work.task().id(), "试衣任务超过" + properties.getWorkflowTimeout().toSeconds()
                        + "秒截止时间，请稍后重试", Instant.now());
                return;
            }
            StoredImage output = imageStore.saveGenerated(work.externalUserId(), "fashion-tryon:" + work.task().id(),
                    result.imageBytes(), result.remoteUrl());
            assetMetadata.record(work.externalUserId(), output, imageStore instanceof OssImageAssetStore ? "oss" : "local");
            tasks.succeed(work.task().id(), output.assetId(), output.version(), Instant.now());
            publish(work, output, result.imageBytes());
            log.info("Fashion virtual try-on completed, task={}, wardrobeItem={}", work.task().id(), work.task().wardrobeItemId());
        } catch (RuntimeException exception) {
            try {
                tasks.fail(work.task().id(), "试衣生成或图片存储失败，请稍后重试", Instant.now());
            } catch (RuntimeException ignored) {
                // Preserve the original exception as the useful diagnostic signal.
            }
            log.warn("Fashion virtual try-on failed, task={}", work.task().id(), exception);
        }
    }

    private Duration remainingProviderTimeout(Instant deadline) {
        Duration remaining = Duration.between(Instant.now(), deadline);
        if (remaining.isNegative() || remaining.isZero()) return Duration.ZERO;
        return remaining.compareTo(properties.getProviderTimeout()) < 0
                ? remaining : properties.getProviderTimeout();
    }

    private VirtualTryOnService.TryOnResult renderWithinDeadline(
            String userId, StoredImage person, StoredImage garment, String category,
            Instant deadline, Duration providerTimeout
    ) {
        CompletableFuture<VirtualTryOnService.TryOnResult> future = CompletableFuture.supplyAsync(
                RecommendationPreferenceContext.wrap(() -> renderer.render(userId, person, garment, category, providerTimeout)));
        try {
            return future.get(Math.max(1L, providerTimeout.toMillis()), TimeUnit.MILLISECONDS);
        } catch (TimeoutException timeout) {
            future.cancel(true);
            return VirtualTryOnService.TryOnResult.failed("图片编辑请求超时，请稍后重试");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            future.cancel(true);
            return VirtualTryOnService.TryOnResult.failed("图片编辑请求被中断，请稍后重试");
        } catch (ExecutionException failure) {
            return VirtualTryOnService.TryOnResult.failed("图片服务暂时不可用，请稍后重试");
        }
    }

    private StoredImage find(String externalUserId, com.example.ykdsummer.fashion.domain.FashionImageAsset asset) {
        return imageStore.find(externalUserId, asset.assetId(), asset.version())
                .orElseThrow(() -> new IllegalStateException("试衣素材图片已不可用"));
    }

    private void publish(FashionTryOnWork work, StoredImage output, byte[] imageBytes) {
        try {
            completionPublisher.publishEvent(new FashionTryOnCompletedEvent(work.externalUserId(), work.task().id(),
                    work.task().wardrobeItemId(), imageBytes, output.assetId(), output.version()));
        } catch (RuntimeException exception) {
            // Output and task are already durable; reply-context recovery can still deliver a later resend request.
            log.warn("Could not publish fashion virtual try-on completion, task={}", work.task().id(), exception);
        }
    }
}
