package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.ai.service.ImageInspectionService;
import com.example.ykdsummer.ai.service.ImageTaskStatusStore;
import com.example.ykdsummer.ai.service.ImageTaskStatusStore.ImageTask;
import com.example.ykdsummer.ai.service.ImageTaskStatusStore.Operation;
import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import com.example.ykdsummer.ai.service.LocalImageAssetStore.StoredImage;
import com.example.ykdsummer.ai.service.OssImageAssetStore;
import com.example.ykdsummer.ai.service.OriginalGarmentAppearanceReview;
import com.example.ykdsummer.ai.tool.ImageTaskCompletionEvent;
import com.example.ykdsummer.ai.tool.ImageTaskCompletionPublisher;
import com.example.ykdsummer.ai.tool.ImageTaskRunner;
import com.example.ykdsummer.fashion.config.FashionTryOnProperties;
import com.example.ykdsummer.fashion.domain.FashionPersonTemplate;
import com.example.ykdsummer.persistence.ImageAssetMetadataStore;
import java.time.Duration;
import java.time.Instant;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.stereotype.Service;

/**
 * Background image-to-image try-on for an exact selected outfit.
 *
 * <p>The second provider reference is a deterministic board made from the
 * pinned top/bottom source images. This prevents the model from silently
 * replacing either garment with a text-only invention.</p>
 */
@Service
@ConditionalOnBean({
        FashionPersonTemplateService.class,
        VirtualTryOnService.class,
        FashionSelectedOutfitService.class
})
public class FashionSelectedOutfitTryOnService {
    private com.example.ykdsummer.storefront.StorefrontAsyncResultGuard resultGuard;
    @Autowired(required=false)
    void setResultGuard(com.example.ykdsummer.storefront.StorefrontAsyncResultGuard value){resultGuard=value;}
    private org.springframework.beans.factory.ObjectProvider<SessionRecommendationSignals> signals;
    @Autowired(required=false)
    void setSignals(org.springframework.beans.factory.ObjectProvider<SessionRecommendationSignals> value){signals=value;}
    private static final Logger log = LoggerFactory.getLogger(FashionSelectedOutfitTryOnService.class);
    private static final int MAX_AUDITED_ATTEMPTS = 2;

    private final FashionSelectedOutfitStore selections;
    private final FashionSelectedOutfitService outfits;
    private final FashionPersonTemplateService templates;
    private final VirtualTryOnService renderer;
    private final LocalImageAssetStore images;
    private final ImageInspectionService inspection;
    private final ImageTaskStatusStore tasks;
    private final ImageTaskRunner runners;
    private final ImageTaskCompletionPublisher completion;
    private final FashionTryOnProperties properties;
    private volatile ImageAssetMetadataStore assetMetadata = ImageAssetMetadataStore.disabled();

    public FashionSelectedOutfitTryOnService(
            FashionSelectedOutfitStore selections,
            FashionSelectedOutfitService outfits,
            FashionPersonTemplateService templates,
            VirtualTryOnService renderer,
            LocalImageAssetStore images,
            ImageInspectionService inspection,
            ImageTaskStatusStore tasks,
            ImageTaskRunner runners,
            ImageTaskCompletionPublisher completion,
            FashionTryOnProperties properties
    ) {
        this.selections = selections;
        this.outfits = outfits;
        this.templates = templates;
        this.renderer = renderer;
        this.images = images;
        this.inspection = inspection;
        this.tasks = tasks;
        this.runners = runners;
        this.completion = completion;
        this.properties = properties;
    }

    @Autowired(required = false)
    void setAssetMetadata(ImageAssetMetadataStore assetMetadata) {
        this.assetMetadata = assetMetadata == null ? ImageAssetMetadataStore.disabled() : assetMetadata;
    }

    private FashionTryOnContractService tryOnContracts;
    private OutfitImageProvenanceStore imageProvenance;
    @Autowired(required=false)
    void setImageProvenance(OutfitImageProvenanceStore value){imageProvenance=value;}
    @Autowired(required=false)
    void setTryOnContracts(FashionTryOnContractService value){tryOnContracts=value;}

    public Submission submit(String userId) {
        FashionSelectedOutfitStore.Recommendation current = selections.current(userId)
                .orElseThrow(() -> new IllegalStateException("还没有真实穿搭方案"));
        FashionSelectedOutfitStore.Option selected = selections.selected(userId)
                .orElseThrow(() -> new IllegalStateException("还没有选择第几套"));
        boolean hasBottom=selected.garments().stream().anyMatch(g->"BOTTOM".equals(g.role()));
        boolean hasUpper=selected.garments().stream().anyMatch(g->Set.of("TOP","OUTERWEAR").contains(g.role()));
        if(!hasBottom||!hasUpper)throw new IllegalStateException("整套试穿需要上衣或外套配下装。这套衣服的搭配部位不完整，请先重新搭配，或只试刚选的单件。");
        FashionPersonTemplate template = templates.active(userId)
                .orElseThrow(() -> new IllegalStateException("还没有启用的人物试衣模板"));
        String prompt = taskPrompt(current, selected, template);
        if (!current.tryOnTaskId().isBlank()) {
            Optional<ImageTask> existing = tasks.find(userId, current.tryOnTaskId());
            if (existing.isPresent()
                    && existing.orElseThrow().status() != ImageTaskStatusStore.Status.FAILED
                    && matchesPrompt(existing.orElseThrow(), current, selected, template)) {
                if(existing.orElseThrow().status()==ImageTaskStatusStore.Status.UNKNOWN)throw new IllegalStateException("上次换装结果尚未核实，不能重复生成，请先查询原任务回执");
                return new Submission(existing.orElseThrow(), selected, true);
            }
        }
        Optional<ImageTask> recovered = tasks.recent(userId, 500).stream()
                .filter(task -> task.operation() == Operation.REVISION)
                .filter(task -> task.status() != ImageTaskStatusStore.Status.FAILED)
                .filter(task -> matchesPrompt(task, current, selected, template))
                .findFirst();
        if (recovered.isPresent()) {
            ImageTask existing = recovered.orElseThrow();
            if(existing.status()==ImageTaskStatusStore.Status.UNKNOWN)throw new IllegalStateException("上次换装结果尚未核实，不能重复生成，请先查询原任务回执");
            selections.markTryOnTask(userId, current.recommendationId(), existing.taskId());
            return new Submission(existing, selected, true);
        }
        String recommendationId = current.recommendationId();
        long recommendationGeneration = current.generation();
        StoredImage person = outfits.personImage(userId, template.sourceAssetId(), template.sourceAssetVersion());
        FashionSelectedOutfitService.Board board = outfits.compose(userId, selected);
        var contract=tryOnContracts==null?com.example.ykdsummer.fashion.domain.FashionTryOnContract.empty():tryOnContracts.contract(userId,selected.garments());
        contract = contract.withOriginalAppearances(OriginalGarmentAppearanceReview.capture(userId, selected.garments(), images));
        final var frozenContract = contract;
        ImageTask task = tasks.start(userId, Operation.REVISION, prompt,
                board.image().assetId(), board.image().version());
        if(imageProvenance!=null)try{imageProvenance.capture(userId,task.taskId(),selected);}
        catch(RuntimeException failure){tasks.fail(userId,task.taskId(),"试穿来源暂时无法保存，任务未提交");throw failure;}
        if (!selections.markTryOnTask(userId, recommendationId, task.taskId())) {
            tasks.fail(userId, task.taskId(), "穿搭方案已经改变");
            throw new IllegalStateException("穿搭方案已经改变，请按当前方案重新提交");
        }
        if (!runners.submit(com.example.ykdsummer.ai.service.ImageWorkContext.wrap(userId,task.taskId(),() -> execute(userId, task.taskId(), recommendationId,
                recommendationGeneration, person, board.image(), selected, frozenContract)))) {
            tasks.fail(userId, task.taskId(), "试衣任务队列繁忙");
            throw new IllegalStateException("试衣任务队列繁忙");
        }
        try { var recorder=signals==null?null:signals.getIfAvailable();if(recorder!=null)
            recorder.tryOnStarted(userId,selected.garments().stream().map(FashionSelectedOutfitStore.Garment::candidateCode).toList()); }
        catch(RuntimeException unavailable){log.warn("Try-on learning unavailable, causeType={}",unavailable.getClass().getSimpleName());}
        return new Submission(task, selected, false);
    }

    public Optional<ImageTask> currentTask(String userId) {
        Optional<FashionSelectedOutfitStore.Recommendation> current = selections.current(userId);
        Optional<FashionSelectedOutfitStore.Option> selected = selections.selected(userId);
        Optional<FashionPersonTemplate> template = templates.active(userId);
        if (current.isEmpty() || selected.isEmpty() || template.isEmpty()) return Optional.empty();
        String taskId = current.orElseThrow().tryOnTaskId();
        if (!safe(taskId).isBlank()) {
            Optional<ImageTask> pinned = tasks.find(userId, taskId);
            if (pinned.isPresent() && matchesPrompt(
                    pinned.orElseThrow(), current.orElseThrow(), selected.orElseThrow(), template.orElseThrow())) {
                return pinned;
            }
        }
        return tasks.recent(userId, 500).stream()
                .filter(task -> task.operation() == Operation.REVISION)
                .filter(task -> matchesPrompt(task, current.orElseThrow(), selected.orElseThrow(), template.orElseThrow()))
                .findFirst();
    }

    private static boolean matchesPrompt(
            ImageTask task,
            FashionSelectedOutfitStore.Recommendation current,
            FashionSelectedOutfitStore.Option selected,
            FashionPersonTemplate template
    ) {
        String expected = taskPrompt(current, selected, template);
        if (expected.equals(safe(task.retryPrompt()))) return true;
        // Preserve lookup of already-running pre-binding tasks for ordinary
        // saved outfits. Temporary sessions must always use the exact binding.
        return !"TEMPORARY_MIXED".equalsIgnoreCase(current.mode())
                && selected.garments().stream().noneMatch(g -> "TEMPORARY_UPLOAD".equals(g.scope()))
                && ("selected-outfit-tryon:" + selected.summary()).equals(safe(task.retryPrompt()));
    }

    private static String taskPrompt(
            FashionSelectedOutfitStore.Recommendation current,
            FashionSelectedOutfitStore.Option selected,
            FashionPersonTemplate template
    ) {
        String garments = selected.garments().stream()
                .map(garment -> safe(garment.scope()) + ":" + safe(garment.assetOwner()) + ":"
                        + safe(garment.assetId()) + ":v" + garment.assetVersion())
                .sorted()
                .collect(java.util.stream.Collectors.joining("|"));
        String person = safe(template.id()) + ":" + safe(template.sourceAssetId())
                + ":v" + template.sourceAssetVersion();
        String binding = safe(current.recommendationId()) + "|" + garments + "|" + person
                + (selected.garments().stream().anyMatch(g -> "TEMPORARY_UPLOAD".equals(g.scope()))
                    ? "|" + OriginalGarmentAppearanceReview.POLICY : "");
        String digest = LocalImageAssetStore.sha256(binding.getBytes(StandardCharsets.UTF_8));
        return "selected-outfit-tryon:" + safe(current.recommendationId()) + ":" + digest;
    }

    /**
     * Retries the current selected-outfit task without falling back to the
     * generic image-revision pipeline. The selected outfit task is stored in
     * the common image-task ledger for status queries, so the task id must be
     * matched before retrying to avoid hijacking an unrelated failed edit.
     */
    public Optional<Submission> retryFailedCurrentTask(String userId, String failedTaskId) {
        Optional<ImageTask> current = currentTask(userId);
        if (current.isEmpty()) return Optional.empty();
        ImageTask task = current.orElseThrow();
        if (task.status() != ImageTaskStatusStore.Status.FAILED
                || !task.taskId().equals(safe(failedTaskId))) {
            return Optional.empty();
        }
        return Optional.of(submit(userId));
    }

    public Optional<StoredImage> output(String userId, ImageTask task) {
        if (task == null || task.status() != ImageTaskStatusStore.Status.SUCCEEDED
                || task.resultAssetId().isBlank() || task.resultVersion() < 1) {
            return Optional.empty();
        }
        return images.find(userId, task.resultAssetId(), task.resultVersion());
    }

    private void execute(
            String userId,
            String taskId,
            String expectedRecommendationId,
            long expectedGeneration,
            StoredImage person,
            StoredImage board,
            FashionSelectedOutfitStore.Option selected,
            com.example.ykdsummer.fashion.domain.FashionTryOnContract contract
    ) {
        String lastAudit = "";
        Instant submittedAt = tasks.find(userId, taskId)
                .map(ImageTask::startedAt)
                .orElse(Instant.now());
        Instant deadline = submittedAt.plus(properties.getWorkflowTimeout());
        try {
            if (deadlineExpired(deadline)) {
                failTimedOut(userId, taskId);
                return;
            }
            for (int attempt = 1; attempt <= MAX_AUDITED_ATTEMPTS; attempt++) {
                if (deadlineExpired(deadline)) {
                    failTimedOut(userId, taskId);
                    return;
                }
                if (!inFlight(userId,taskId,person,board)) {
                    discardStaleTask(userId, taskId);
                    return;
                }
                Duration providerTimeout = remainingProviderTimeout(deadline);
                if (providerTimeout.isZero()) {
                    failTimedOut(userId, taskId);
                    return;
                }
                VirtualTryOnService.TryOnResult result = renderWithinDeadline(
                        userId, person, board, selected.garments().stream().anyMatch(g->"OUTERWEAR".equals(g.categoryCode()))
                            ?"OUTFIT_OUTERWEAR_AND_BOTTOM":"OUTFIT_TOP_AND_BOTTOM", providerTimeout, auditCorrection(lastAudit), contract);
                if (!result.hasImage()) {
                    String failure = providerFailure(result.failureSummary());
                    // The image adapter already owns the single confirmed-failure fallback.
                    // A second workflow submission could duplicate an upstream job after a timeout.
                    if(result.pendingOutcome())tasks.unknown(userId,taskId,result.failureSummary());else tasks.fail(userId, taskId, failure);
                    completion.publish(result.pendingOutcome()?ImageTaskCompletionEvent.pending(userId,taskId,result.failureSummary()):new ImageTaskCompletionEvent(
                            userId, taskId, new byte[0], "", 0, failure));
                    log.warn("Selected outfit try-on image outcome, task={}, attempt={}, state={}, summary={}",
                            taskId, attempt, result.pendingOutcome()?"UNKNOWN":"FAILED", firstLine(result.failureSummary()));
                    return;
                }
                if (deadlineExpired(deadline)) {
                    failTimedOut(userId, taskId);
                    return;
                }
                Optional<AuditedAttempt> audited = tasks.withOwnedTask(
                        userId, taskId, () -> {
                            if(!inFlight(userId,taskId,person,board))return null;
                            StoredImage output = images.saveGeneratedDetached(userId,
                                    "selected-outfit-tryon:" + selected.summary(), result.imageBytes(), result.remoteUrl());
                            assetMetadata.record(userId, output,
                                    images instanceof OssImageAssetStore ? "oss" : "local");
                            String audit = !result.reviewEvidence().isBlank()?result.reviewEvidence():inspectWithinDeadline(
                                    () -> audit(userId, output, board, person, selected, contract), deadline,
                                    "FAIL\n换装审核超时");
                            if (!contract.originalAppearances().isEmpty() && !result.reviewEvidence().isBlank()
                                    && !result.reviewEvidence().contains("原照片外观一致")) {
                                String originalAudit = inspectWithinDeadline(() -> new OriginalGarmentAppearanceReview(images, inspection)
                                        .review(userId, output, contract.originalAppearances(), false), deadline, "FAIL\n原衣物外观核对超时");
                                if (!auditPassed(originalAudit)) audit = originalAudit;
                            }
                            images.annotate(userId, output.assetId(), "换装审核：" + audit);
                            boolean passed = !deadlineExpired(deadline) && auditPassed(audit);
                            if (passed) {
                                if(!inFlight(userId,taskId,person,board))return null;
                                if((resultGuard==null||resultGuard.allow(userId,taskId))
                                        &&templates.active(userId).filter(p->p.sourceAssetId().equals(person.assetId())&&p.sourceAssetVersion()==person.version()).isPresent())
                                    selections.withCurrentTryOnTask(userId,taskId,expectedRecommendationId,expectedGeneration,
                                        ()->images.selectCurrent(userId,output.assetId(),output.version()));
                                tasks.succeed(userId, taskId, output.assetId(), output.version());
                                publishCompletion(userId, taskId, result.imageBytes(), output);
                                log.info("Selected outfit try-on completed, task={}, rank={}, audit={}",
                                        taskId, selected.rank(), firstLine(audit));
                            }
                            return new AuditedAttempt(output, audit, passed);
                        });
                if (audited.isEmpty()) {
                    discardStaleTask(userId, taskId);
                    return;
                }
                AuditedAttempt attemptResult = audited.orElseThrow();
                String audit = attemptResult.audit();
                lastAudit = audit;
                if (attemptResult.completed()) return;
                log.warn("Selected outfit try-on audit rejected attempt, task={}, attempt={}, audit={}",
                        taskId, attempt, limit(audit, 220));
            }
            String failure = "换装结果未通过视觉一致性审核：" + limit(lastAudit, 160);
            tasks.fail(userId, taskId, failure);
            completion.publish(new ImageTaskCompletionEvent(
                    userId, taskId, new byte[0], "", 0, failure));
        } catch (RuntimeException failure) {
            String summary = "整套试衣生成或审核失败，请稍后重试";
            tasks.fail(userId, taskId, summary);
            completion.publish(new ImageTaskCompletionEvent(
                    userId, taskId, new byte[0], "", 0, summary));
            log.warn("Selected outfit try-on failed, task={}", taskId, failure);
        }
    }

    private boolean inFlight(String user,String task,StoredImage person,StoredImage board) {
        return (resultGuard==null||resultGuard.allowInFlight(user,task))
            &&images.find(user,person.assetId(),person.version()).isPresent()
            &&images.find(user,board.assetId(),board.version()).isPresent();
    }

    private Duration remainingProviderTimeout(Instant deadline) {
        Duration remaining = Duration.between(Instant.now(), deadline);
        if (remaining.isNegative() || remaining.isZero()) return Duration.ZERO;
        return remaining.compareTo(properties.getProviderTimeout()) < 0
                ? remaining : properties.getProviderTimeout();
    }

    private VirtualTryOnService.TryOnResult renderWithinDeadline(
            String userId, StoredImage person, StoredImage board, String category, Duration providerTimeout,
            String auditCorrection,
            com.example.ykdsummer.fashion.domain.FashionTryOnContract contract
    ) {
        CompletableFuture<VirtualTryOnService.TryOnResult> future = CompletableFuture.supplyAsync(
                RecommendationPreferenceContext.wrap(() -> contract.present() || !contract.originalAppearances().isEmpty()
                        ? renderer.render(userId,person,board,category,providerTimeout,auditCorrection,contract)
                        : auditCorrection.isBlank()
                        ? renderer.render(userId, person, board, category, providerTimeout)
                        : renderer.render(userId, person, board, category, providerTimeout, auditCorrection)));
        try {
            return future.get(Math.max(1L, providerTimeout.toMillis()), TimeUnit.MILLISECONDS);
        } catch (TimeoutException timeout) {
            future.cancel(true);
            return renderer.recoverableChannels()?VirtualTryOnService.TryOnResult.pending("图片仍在后台处理，照片和选款已保留，完成后会自动发回"):VirtualTryOnService.TryOnResult.failed("图片编辑请求超时，请稍后重试");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            future.cancel(true);
            return VirtualTryOnService.TryOnResult.failed("图片编辑请求被中断，请稍后重试");
        } catch (ExecutionException failure) {
            return VirtualTryOnService.TryOnResult.failed("图片服务暂时不可用，请稍后重试");
        }
    }

    private static String awaitWithinDeadline(
            CompletableFuture<String> future, Instant deadline, String fallback
    ) {
        long remaining = Duration.between(Instant.now(), deadline).toMillis();
        if (remaining <= 0) return fallback;
        try {
            return future.get(remaining, TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            future.cancel(true);
            return fallback;
        } catch (ExecutionException | TimeoutException failure) {
            future.cancel(true);
            return fallback;
        }
    }

    private static String inspectWithinDeadline(
            Supplier<String> inspection, Instant deadline, String fallback
    ) {
        long remaining = Duration.between(Instant.now(), deadline).toMillis();
        if (remaining <= 0) return fallback;
        CompletableFuture<String> future = CompletableFuture.supplyAsync(RecommendationPreferenceContext.wrap(inspection));
        return awaitWithinDeadline(future, deadline, fallback);
    }

    private static boolean deadlineExpired(Instant deadline) {
        return deadline == null || !Instant.now().isBefore(deadline);
    }

    private void failTimedOut(String userId, String taskId) {
        String summary = "换装任务超过" + properties.getWorkflowTimeout().toSeconds() + "秒截止时间，请稍后重试";
        tasks.fail(userId, taskId, summary);
        completion.publish(new ImageTaskCompletionEvent(userId, taskId, new byte[0], "", 0, summary));
    }

    private void discardStaleTask(String userId, String taskId) {
        String summary = "穿搭方案已更新，已丢弃旧试衣结果";
        tasks.fail(userId, taskId, summary);
        log.info("Discarded stale selected-outfit task {}, user={}", taskId, anonymize(userId));
    }

    private void publishCompletion(String userId, String taskId, byte[] bytes, StoredImage output) {
        try {
            completion.publish(new ImageTaskCompletionEvent(
                    userId, taskId, bytes, output.assetId(), output.version()));
        } catch (RuntimeException failure) {
            log.warn("Could not publish completed selected-outfit task {}, user={}", taskId, userId, failure);
        }
    }

    private record AuditedAttempt(StoredImage output, String audit, boolean completed) { }

    private static String anonymize(String userId) {
        return userId == null ? "unknown" : Integer.toHexString(userId.hashCode());
    }

    private String targetReview(List<StoredImage> images,String question,ImageInspectionService.AuditScope scope,com.example.ykdsummer.fashion.domain.FashionTryOnContract contract){
        return contract.present()?inspection.inspectAuditReferences(images,question,scope,contract):inspection.inspectAuditReferences(images,question,scope);
    }

    private static String safe(String value) {
        return value == null ? "" : value.replace('\u0000', ' ').strip();
    }

    private static String providerFailure(String value) {
        String safe = limit(value, 180);
        if (safe.isBlank()) return "图片服务暂时不可用，请稍后重试";
        return safe.startsWith("图片") ? safe : "图片服务暂时不可用：" + safe;
    }

    private String audit(
            String userId,
            StoredImage output,
            StoredImage board,
            StoredImage person,
            FashionSelectedOutfitStore.Option selected,
            com.example.ykdsummer.fashion.domain.FashionTryOnContract contract
    ) {
        String expected = selected.garments().stream()
                .map(garment -> garment.role() + "=" + garment.displayName()
                        + (garment.colorPrimary().isBlank() ? "" : "/" + garment.colorPrimary()))
                .reduce((left, right) -> left + "；" + right).orElse(selected.summary());
        // Keep competing visual truths out of the same request: the board owns clothing,
        // while the original photo owns only the person and scene. Both checks must pass.
        CompletableFuture<String> garments = CompletableFuture.supplyAsync(RecommendationPreferenceContext.wrap(() -> targetReview(
                List.of(output, board), """
                这里只审核整套换装的衣物。第1张是换装结果，第2张是用户选定的真实上衣/下装拼接板。
                第2张是上衣和下装的唯一视觉真值；本任务必须替换上衣和下装，不能要求保留人物以前穿的衣服。
                逐件比较第1张与第2张的类别、主要颜色、可见版型轮廓和关键图案/结构。
                允许穿在身上后的自然褶皱、姿态遮挡、透视和光照/白平衡造成的近似色差。
                关键图案缺失、类别/覆盖位置错误或明显换成另一件时判 FAIL。
                第1张应为单人穿衣效果，不能是拼贴板，也不能增加参考衣物没有的新图案、文字或水印；
                衣物原有图案、标识或文字可以保留。仅审核附图可见内容，不补全不可见的细节。
                目标衣物文字索引仅供辅助，不能覆盖图片证据：%s。
                %s
                """.formatted(expected,selected.garments().stream().anyMatch(g->"OUTERWEAR".equals(g.categoryCode()))
                    ?"本次上身目标是外套层；不要把外套内部的白底空白当白色内搭。":""),ImageInspectionService.AuditScope.TARGET_OUTFIT,contract)));
        CompletableFuture<String> personScene = CompletableFuture.supplyAsync(RecommendationPreferenceContext.wrap(() -> inspection.inspectAuditReferences(
                List.of(output, person, board), """
                这里只审核人物与场景保持。第1张是整套换装结果，第2张是换装前的人物模板。
                本任务明确要求替换上衣和下装：第2张原来的上衣和裤子不是衣物真值，
                不得因为上衣/下装颜色、款式、轮廓或图案改变而判 FAIL，也不要评价新衣物是否匹配。
                检查第1张仍是同一位单人全身人物，脸部可见特征、发型、姿势、身体比例、
                背景和相机角度基本保持第2张，允许衣物替换造成的遮挡或衣服轮廓变化。
                保持第2张原有鞋、帽子、眼镜、包和首饰，不应凭空新增人物、配饰、水印或背景文字。
                衣物上印花、标识和文字不属于本项审核内容；只根据附图实际可见内容判断。
                若目标换的是外套层，原人物可见的内搭未被选择替换时必须保留其颜色与形态；不能擅自换成白色内搭。
                """+ImageInspectionService.personAccessoryBoundary(),selected.garments().stream().anyMatch(g->"OUTERWEAR".equals(g.categoryCode()))
                    ?ImageInspectionService.AuditScope.PERSON_SCENE_KEEP_INNER:ImageInspectionService.AuditScope.PERSON_SCENE)));
        CompletableFuture<String> originalAppearance = CompletableFuture.supplyAsync(RecommendationPreferenceContext.wrap(() ->
                new OriginalGarmentAppearanceReview(images, inspection).review(userId, output,
                        contract.originalAppearances(), false)));
        String garmentAudit = garments.join();
        String personAudit = personScene.join();
        String originalAudit = originalAppearance.join();
        if (!auditPassed(originalAudit)) return originalAudit;
        boolean passed = auditPassed(garmentAudit) && auditPassed(personAudit);
        String clothing="衣物审核："+limit(garmentAudit,160),personEvidence="人物场景审核："+limit(personAudit,160);
        return (passed ? "PASS" : "FAIL") + "\n"+
                (!auditPassed(personAudit)&&auditPassed(garmentAudit)?personEvidence+"；"+clothing:clothing+"；"+personEvidence);
    }

    private static boolean auditPassed(String audit) {
        if (ImageInspectionService.isTemporaryUnavailableReply(audit)) return false;
        return firstLine(audit).equalsIgnoreCase("PASS");
    }

    private static String firstLine(String value) {
        String safe = value == null ? "" : value.strip();
        int newline = safe.indexOf('\n');
        return (newline < 0 ? safe : safe.substring(0, newline)).strip();
    }

    private static String auditCorrection(String audit) {
        if (!firstLine(audit).equalsIgnoreCase("FAIL")) return "";
        int newline = audit.indexOf('\n');
        return newline < 0 ? "" : limit(audit.substring(newline + 1), 240);
    }

    private static String limit(String value, int max) {
        String safe = value == null ? "" : value.replace('\u0000', ' ').replace('\n', ' ').strip();
        return safe.length() <= max ? safe : safe.substring(0, max);
    }

    public record Submission(
            ImageTask task,
            FashionSelectedOutfitStore.Option outfit,
            boolean reusedExisting
    ) { }
}
