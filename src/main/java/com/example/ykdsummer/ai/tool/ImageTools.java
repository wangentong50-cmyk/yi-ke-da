package com.example.ykdsummer.ai.tool;

import com.example.ykdsummer.ai.model.AiArtifact;
import com.example.ykdsummer.ai.model.ToolExecutionEvidence;
import com.example.ykdsummer.ai.orchestration.AgentSessionContext;
import com.example.ykdsummer.ai.service.AiImageGenerationService;
import com.example.ykdsummer.ai.service.AiTraceLogger;
import com.example.ykdsummer.ai.service.ImageTaskStatusStore;
import com.example.ykdsummer.ai.service.ImageTaskStatusStore.ImageTask;
import com.example.ykdsummer.ai.service.ImageEditReferencePlanner;
import com.example.ykdsummer.ai.service.ImageTaskStatusStore.Operation;
import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import com.example.ykdsummer.ai.service.LocalImageAssetStore.StoredImage;
import com.example.ykdsummer.ai.service.MultiImageEditPlanner;
import com.example.ykdsummer.ai.service.OssImageAssetStore;
import com.example.ykdsummer.ai.service.ImageInspectionService;
import com.example.ykdsummer.ai.service.TemporaryGarmentImageAnalyzer;
import com.example.ykdsummer.ai.service.TemporaryGarmentReferenceStore;
import com.example.ykdsummer.fashion.application.FashionImageGenerationGate;
import com.example.ykdsummer.fashion.application.FashionQuoteReferenceStore;
import com.example.ykdsummer.persistence.ImageAssetMetadataStore;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.Optional;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.beans.factory.annotation.Autowired;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** 给 Spring AI 暴露的生图能力；由模型在确实需要生成图片时自行选择调用。 */
@Component
public class ImageTools {
    private static final Logger log = LoggerFactory.getLogger(ImageTools.class);
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String MULTI_RETRY_PREFIX = "__ykd_multi_refs__:";
    private final Cache<InspectionKey, String> inspectionCache = Caffeine.newBuilder()
            .maximumSize(2_000)
            .expireAfterWrite(Duration.ofHours(1))
            .build();
    private final Cache<RevisionSubmission, RevisionReceipt> revisionSubmissions = Caffeine.newBuilder()
            .maximumSize(10_000).expireAfterWrite(Duration.ofHours(2)).build();
    private record RevisionSubmission(String user,String journey,String request,String asset,int version) { }
    private record RevisionReceipt(String response,String taskId) { }

    private final AiImageGenerationService imageService;
    private final LocalImageAssetStore imageStore;
    private final ToolArtifactCollector artifacts;
    private final ImageInspectionService inspectionService;
    private final ImageTaskStatusStore taskStore;
    private final ImageTaskRunner taskRunner;
    private final ImageTaskCompletionPublisher completionPublisher;
    private final AiTraceLogger trace;
    private final FashionImageGenerationGate imageGenerationGate;
    private volatile ImageAssetMetadataStore assetMetadata = ImageAssetMetadataStore.disabled();
    private volatile MultiImageEditPlanner multiImageEditPlanner;
    private volatile TemporaryGarmentImageAnalyzer temporaryGarmentImageAnalyzer;
    private volatile TemporaryGarmentReferenceStore temporaryGarmentReferences;
    private volatile FashionQuoteReferenceStore quoteReferences;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.example.ykdsummer.ai.service.LlmToolRoutePlanner quotedAuthorizationPlanner;
    private String quotedPaidProblem(String operation){
        try{com.example.ykdsummer.ai.orchestration.QuotedImagePaidAuthorization.require(quotedAuthorizationPlanner,operation);return "";}
        catch(IllegalArgumentException denied){return com.example.ykdsummer.ai.orchestration.AgentRecovery.error("QUOTED_PAID_ACTION_NOT_AUTHORIZED","originalRequest",denied.getMessage(),"仅在顾客本轮明确要求试穿或修改生成图片后执行；普通搭配用compose_quoted_outfit");}
    }

    public ImageTools(AiImageGenerationService imageService,
                      LocalImageAssetStore imageStore,
                      ToolArtifactCollector artifacts) {
        this(imageService, imageStore, artifacts, ImageInspectionService.unavailable(),
                new ImageTaskStatusStore(), ImageTaskRunner.inline(), ImageTaskCompletionPublisher.noOp(),
                AiTraceLogger.disabled(), FashionImageGenerationGate.disabled());
    }

    public ImageTools(AiImageGenerationService imageService,
                      LocalImageAssetStore imageStore,
                      ToolArtifactCollector artifacts,
                      ImageInspectionService inspectionService) {
        this(imageService, imageStore, artifacts, inspectionService, new ImageTaskStatusStore(),
                ImageTaskRunner.inline(), ImageTaskCompletionPublisher.noOp(), AiTraceLogger.disabled(),
                FashionImageGenerationGate.disabled());
    }

    public ImageTools(AiImageGenerationService imageService,
                      LocalImageAssetStore imageStore,
                      ToolArtifactCollector artifacts,
                      ImageInspectionService inspectionService,
                      AiTraceLogger trace) {
        this(imageService, imageStore, artifacts, inspectionService, new ImageTaskStatusStore(),
                ImageTaskRunner.inline(), ImageTaskCompletionPublisher.noOp(), trace,
                FashionImageGenerationGate.disabled());
    }

    public ImageTools(AiImageGenerationService imageService,
                      LocalImageAssetStore imageStore,
                      ToolArtifactCollector artifacts,
                      ImageInspectionService inspectionService,
                      ImageTaskStatusStore taskStore,
                      AiTraceLogger trace) {
        this(imageService, imageStore, artifacts, inspectionService, taskStore, ImageTaskRunner.inline(), trace);
    }

    public ImageTools(AiImageGenerationService imageService,
                      LocalImageAssetStore imageStore,
                      ToolArtifactCollector artifacts,
                      ImageInspectionService inspectionService,
                      ImageTaskStatusStore taskStore,
                      ImageTaskRunner taskRunner,
                      AiTraceLogger trace) {
        this(imageService, imageStore, artifacts, inspectionService, taskStore, taskRunner,
                ImageTaskCompletionPublisher.noOp(), trace, FashionImageGenerationGate.disabled());
    }

    public ImageTools(AiImageGenerationService imageService,
                      LocalImageAssetStore imageStore,
                      ToolArtifactCollector artifacts,
                      ImageInspectionService inspectionService,
                      ImageTaskStatusStore taskStore,
                      ImageTaskRunner taskRunner,
                      ImageTaskCompletionPublisher completionPublisher,
                      AiTraceLogger trace) {
        this(imageService, imageStore, artifacts, inspectionService, taskStore, taskRunner, completionPublisher,
                trace, FashionImageGenerationGate.disabled());
    }

    @Autowired
    public ImageTools(AiImageGenerationService imageService,
                      LocalImageAssetStore imageStore,
                      ToolArtifactCollector artifacts,
                      ImageInspectionService inspectionService,
                      ImageTaskStatusStore taskStore,
                      ImageTaskRunner taskRunner,
                      ImageTaskCompletionPublisher completionPublisher,
                      AiTraceLogger trace,
                      FashionImageGenerationGate imageGenerationGate) {
        this.imageService = imageService;
        this.imageStore = imageStore;
        this.artifacts = artifacts;
        this.inspectionService = inspectionService;
        this.taskStore = taskStore;
        this.taskRunner = taskRunner;
        this.completionPublisher = completionPublisher;
        this.trace = trace;
        this.imageGenerationGate = imageGenerationGate == null
                ? FashionImageGenerationGate.disabled() : imageGenerationGate;
    }

    @Autowired(required = false)
    void setAssetMetadata(ImageAssetMetadataStore assetMetadata) {
        this.assetMetadata = assetMetadata == null ? ImageAssetMetadataStore.disabled() : assetMetadata;
    }

    @Autowired(required = false)
    void setMultiImageEditPlanner(MultiImageEditPlanner multiImageEditPlanner) {
        this.multiImageEditPlanner = multiImageEditPlanner;
    }

    @Autowired(required = false)
    void setTemporaryGarmentImageAnalyzer(TemporaryGarmentImageAnalyzer analyzer) {
        this.temporaryGarmentImageAnalyzer = analyzer;
    }

    @Autowired(required = false)
    void setTemporaryGarmentReferences(TemporaryGarmentReferenceStore references) {
        this.temporaryGarmentReferences = references;
    }

    @Autowired(required = false)
    void setQuoteReferences(FashionQuoteReferenceStore quoteReferences) {
        this.quoteReferences = quoteReferences;
    }

    @Tool(name = "generate_image", description = "当用户明确要求生成、画出、制作一张全新图片时调用。"
            + "prompt 要写成完整中文画面描述，包含主体、动作、风格、构图和限制；普通解释、分析或只讨论图片时不要调用。"
            + "如果内容涉及服装、穿搭、衣柜、外部候选或试穿，必须先完成真实单品检索；未完成检索时服务端会拒绝本调用。"
            + "该任务会在后台执行并立即返回任务编号；完成后会自动把图片推送给用户。")
    public String generateImage(
            @ToolParam(required = true, description = "完整中文画面描述，必须包含用户想要的主体和关键视觉细节。") String prompt
    ) {
        String denied=quotedPaidProblem("GENERATE_IMAGE");if(!denied.isBlank())return denied;
        String userId = artifacts.userId();
        FashionImageGenerationGate.Decision decision = imageGenerationGate.check(
                userId, AgentSessionContext.currentRoutePlan());
        if (!decision.allowed()) {
            trace.toolResult("generate_image", decision.message());
            return decision.message();
        }
        trace.toolCall("generate_image", "promptLength=" + safeLength(prompt));
        ImageTask task = taskStore.start(userId, Operation.GENERATE, prompt, "", 0);
        if (!taskRunner.submit(com.example.ykdsummer.ai.service.ImageWorkContext.wrap(userId,task.taskId(),() -> generateInBackground(userId, prompt, task.taskId())))) {
            taskStore.fail(userId, task.taskId(), "图片任务队列繁忙");
            String result = withTask("图片任务队列繁忙，请稍后重试", task.taskId(), "失败");
            trace.toolResult("generate_image", result);
            return result;
        }
        String result = withTask("图片任务已提交后台执行。完成后会自动把图片发送给用户",
                task.taskId(), "执行中");
        artifacts.recordEvidence(ToolExecutionEvidence.taskCreated("generate_image", "PENDING", 1));
        trace.toolResult("generate_image", result);
        return result;
    }

    @Tool(name = "get_current_image", description = "当用户提到刚才、上一张、当前图片，或者准备修改、比较、回退图片前调用。"
            + "返回当前图片的 image assetId、版本、保存时的画面描述和来源。没有图片时应先请用户发送或生成。")
    public String getCurrentImage() {
        var quote=com.example.ykdsummer.ai.orchestration.QuotedImageContext.current();
        if(quote!=null&&com.example.ykdsummer.ai.orchestration.QuotedImageContext.images().size()>1)return com.example.ykdsummer.ai.orchestration.QuotedImageContext.images().stream().map(q->"明确引用的图片 assetId="+q.assetId()+"，version="+q.version()+"，source="+q.kind()).collect(java.util.stream.Collectors.joining("\n"));
        if(quote!=null)return imageStore.find(artifacts.userId(),quote.assetId(),quote.version()).map(value->describe("明确引用的图片",value)).orElse("引用图片已失效，请重新引用");
        return imageStore.current(artifacts.userId())
                .map(value -> describe("当前图片", value) + "；保存时描述：" + value.prompt()
                        + optionalTags(value))
                .orElse("当前用户没有可操作的图片资源。请先让用户发送或生成图片。");
    }

    @Tool(name = "list_recent_images", description = "当用户说多个图片、那只猫、那个人、上一张以外的图片且指代不明确时调用。"
            + "列出当前用户最近图片的 assetId、版本、来源和保存时描述，模型据此先澄清或选择正确资源。")
    public String listRecentImages() {
        List<StoredImage> images = imageStore.recent(artifacts.userId(), 8);
        if (images.isEmpty()) {
            return "当前用户没有可用图片资源。";
        }
        return images.stream().map(value -> describe("图片", value) + "；描述：" + value.prompt()
                        + optionalTags(value))
                .reduce((left, right) -> left + "\n" + right).orElse("当前用户没有可用图片资源。");
    }

    @Tool(name = "inspect_image", description = "当用户的问题依赖某张已保存图片的真实视觉内容时调用，例如“图里的人穿什么”“把那只猫改成白色”。"
            + "用户明确说当前、刚才或上一张图片时，assetId 可以留空或传 current；其他情况先用 list_recent_images 确定真实 image assetId。"
            + "对同一图片和问题只调用一次；收到识别结果后直接使用，不要重复识图。此工具会将原图通过视觉通道读取并只返回视觉描述，"
            + "不要根据编号或保存提示词猜测画面细节。")
    public String inspectImage(
            @ToolParam(required = false, description = "要查看的 image assetId；空白、current 或 img_current 表示当前用户最近一张图片。") String assetId,
            @ToolParam(required = false, description = "希望识别的具体问题；空白时返回完整画面摘要。") String question
    ) {
        trace.toolCall("inspect_image", "asset=" + safe(assetId) + ", questionLength=" + safeLength(question));
        var quote=com.example.ykdsummer.ai.orchestration.QuotedImageContext.current();
        var quotedImage=quote==null?null:isCurrentAlias(assetId)&&com.example.ykdsummer.ai.orchestration.QuotedImageContext.images().size()==1?quote:com.example.ykdsummer.ai.orchestration.QuotedImageContext.uniqueImage(assetId).orElse(null);
        if(quote!=null&&quotedImage==null)return com.example.ykdsummer.ai.orchestration.AgentRecovery.error("QUOTED_IMAGE_MISMATCH","assetId","请指定本轮引用图片中唯一的assetId，不能隐式选择第一张或最新版本","REPAIR_ARGUMENTS");
        Optional<StoredImage> image = quote!=null?imageStore.find(artifacts.userId(),quotedImage.assetId(),quotedImage.version()):isCurrentAlias(assetId)
                ? imageStore.current(artifacts.userId())
                : imageStore.latest(artifacts.userId(), assetId);
        if (image.isEmpty()) {
            String toolResult = "没有找到可查看的图片。请确认图片仍在当前会话的临时保留时间内，或重新发送图片。";
            trace.toolResult("inspect_image", toolResult);
            return toolResult;
        }
        try {
            StoredImage target = image.get();
            String normalizedQuestion = question == null ? "" : question.strip();
            InspectionKey key = new InspectionKey(
                    artifacts.userId(), target.assetId(), target.version(), normalizedQuestion);
            AtomicBoolean inspectedNow = new AtomicBoolean();
            String visualSummary = inspectionCache.get(key, ignored -> {
                inspectedNow.set(true);
                return inspectionService.inspect(target, normalizedQuestion);
            });
            if (ImageInspectionService.isTemporaryUnavailableReply(visualSummary)) {
                inspectionCache.invalidate(key);
            } else if (inspectedNow.get()) {
                imageStore.annotate(artifacts.userId(), target.assetId(), target.version(), visualSummary);
            }
            artifacts.recordEvidence(ToolExecutionEvidence.imageInspected("inspect_image"));
            String toolResult = inspectedNow.get()
                    ? "图片内容识别结果：" + visualSummary
                    : "图片内容识别结果（本轮已缓存）：" + visualSummary;
            trace.toolResult("inspect_image", toolResult);
            return toolResult;
        } catch (RuntimeException failure) {
            trace.toolFailure("inspect_image", failure);
            throw failure;
        }
    }

    @Tool(name = "analyze_image_garments", description = "只读识别用户上传图片中的服装单品，供当前搭配请求临时引用；不会加入衣橱、保存候选或修改图片标签。"
            + "图片中也可能是零食、风景等非服装内容，此时必须如实返回未识别到服装。"
            + "若用户当前只发了一张图且参数缺省，可分析当前上传图；多张图时必须先从本轮图片资源映射确认目标图片的真实 assetId 和版本。"
            + "assetId 与 version 必须同时提供或同时留空。每件衣物单独返回类别、颜色、图案、可见描述和置信度；未知属性保持 UNKNOWN。")
    public String analyzeImageGarments(
            @ToolParam(required = false, description = "目标用户上传图片的真实 assetId；仅单张当前上传图时可留空。") String assetId,
            @ToolParam(required = false, description = "assetId 对应的精确图片版本号；留空时仅解析当前上传图。") Integer version
    ) {
        TemporaryGarmentImageAnalyzer analyzer = temporaryGarmentImageAnalyzer;
        var quote=com.example.ykdsummer.ai.orchestration.QuotedImageContext.current();
        if(quote!=null&&(version==null||!com.example.ykdsummer.ai.orchestration.QuotedImageContext.ownSource(assetId,version)))
            return com.example.ykdsummer.ai.orchestration.AgentRecovery.error("QUOTED_IMAGE_MISMATCH","assetId/version","只有引用的本人原照片可作为本人衣物识别，且须使用精确版本","REPAIR_ARGUMENTS");
        if (analyzer == null) return "临时服装识别暂时不可用。";
        String request = AgentSessionContext.originalUserRequest();
        if (request.isBlank()) request = AgentSessionContext.currentRequest();
        String analysisRequest = request;
        if ((assetId == null || assetId.isBlank()) && version == null
                && currentTurnImageReferenceCount(request) > 1) {
            return "本轮有多张图片。请先确认要临时识别哪一张，并同时提供它的 assetId 和版本号；我不会自行猜选。";
        }
        try {
            TemporaryGarmentReferenceStore referenceStore = temporaryGarmentReferences;
            Optional<StoredImage> target = assetId == null && version == null
                    ? imageStore.current(artifacts.userId())
                    : assetId != null && !assetId.isBlank() && version != null
                    ? imageStore.find(artifacts.userId(), assetId, version)
                    : Optional.empty();
            var result = target.flatMap(image -> referenceStore == null ? Optional.empty()
                            : referenceStore.analysis(artifacts.userId(), image.assetId(), image.version(), imageStore))
                    .orElseGet(() -> analyzer.analyze(artifacts.userId(), AgentSessionContext.currentSessionId(),
                            analysisRequest, assetId, version));
            if (result.status() == TemporaryGarmentImageAnalyzer.Status.GARMENTS_FOUND
                    || result.status() == TemporaryGarmentImageAnalyzer.Status.NO_CLOTHING
                    || result.status() == TemporaryGarmentImageAnalyzer.Status.UNCERTAIN
                    || result.status() == TemporaryGarmentImageAnalyzer.Status.PARTIAL
                    || result.status() == TemporaryGarmentImageAnalyzer.Status.NEEDS_CONFIRMATION) {
                artifacts.recordEvidence(ToolExecutionEvidence.imageInspected("analyze_image_garments"));
            }
            if (referenceStore != null) {
                referenceStore.rememberAnalysis(artifacts.userId(), result);
                if (result.status() == TemporaryGarmentImageAnalyzer.Status.GARMENTS_FOUND) {
                    referenceStore.remember(artifacts.userId(), result);
                }
            }
            String rendered = renderTemporaryGarmentResult(result);
            trace.toolResult("analyze_image_garments", "status=" + result.status()
                    + ", garments=" + result.garments().size() + ", version=" + result.version());
            return rendered;
        } catch (IllegalArgumentException invalidReference) {
            String message = "图片引用无效：" + invalidReference.getMessage();
            trace.toolResult("analyze_image_garments", message);
            return message;
        } catch (RuntimeException failure) {
            trace.toolFailure("analyze_image_garments", failure);
            throw failure;
        }
    }

    @Tool(name = "show_temporary_garment_candidates", description = "当短期临时识图上下文中有多件可能匹配用户指代的衣物时调用。"
            + "仅发送上下文给出的2到3个临时引用对应的原始上传图片，按参数顺序标注候选1、2、3；"
            + "不得搜索衣橱/商品、生成图片或使用其他图片。")
    public String showTemporaryGarmentCandidates(
            @ToolParam(required = true, description = "内部临时衣物引用 ID 列表，逗号分隔，最多3个。")
            String referenceIds
    ) {
        TemporaryGarmentReferenceStore store = temporaryGarmentReferences;
        String userId = artifacts.userId();
        if (store == null) return "这次对话里的图片暂时无法调取，请重新发送要使用的图片。";
        List<String> ids = parseAssetIds(safe(referenceIds)).stream().limit(3).toList();
        if (ids.size() < 2) return "需要至少两张可能的图片才能发送候选供你确认。";
        List<TemporaryGarmentReferenceStore.Reference> choices = ids.stream()
                .map(id -> store.find(userId, id, imageStore))
                .flatMap(Optional::stream)
                .toList();
        if (choices.size() != ids.size()) return "部分临时图片已过期或无法读取，请重新发送要使用的图片。";

        List<AiArtifact> candidateArtifacts = new ArrayList<>();
        LinkedHashSet<String> distinctImages = new LinkedHashSet<>();
        for (int i = 0; i < choices.size(); i++) {
            TemporaryGarmentReferenceStore.Reference choice = choices.get(i);
            String imageKey = choice.assetId() + "#" + choice.version();
            if (!distinctImages.add(imageKey)) {
                return "这些候选来自同一张图片。请直接告诉我图里要用哪件衣物，我不会把同一张图重复发给你。";
            }
            var image = imageStore.find(userId, choice.assetId(), choice.version());
            if (image.isEmpty() || !"uploaded".equalsIgnoreCase(image.get().source())) {
                return "候选图片已失效，请重新发送要使用的图片。";
            }
            try {
                byte[] bytes = imageStore.readBytes(image.get());
                if (candidateArtifacts.stream().anyMatch(candidate ->
                        java.util.Arrays.equals(candidate.bytes(), bytes))) {
                    return "这些候选图片内容相同。请直接告诉我图里要用哪件衣物，我不会重复发送同一张图。";
                }
                candidateArtifacts.add(AiArtifact.selectableImage(bytes,
                        "候选图片" + (i + 1) + "：" + choice.description(), choice.assetId(), choice.version(), i + 1));
            } catch (RuntimeException unavailable) {
                return "候选图片暂时无法发送，请重新发送要使用的图片。";
            }
        }
        List<String> sentIds = choices.stream().map(TemporaryGarmentReferenceStore.Reference::id).toList();
        if (!store.rememberPendingChoice(userId, sentIds)) {
            return "候选图片暂时无法建立选择状态，请重新让我展示候选图片。";
        }
        String selectionSessionId = store.currentSessionId(userId).orElse("");
        if (selectionSessionId.isBlank()) {
            return "候选图片暂时无法建立可恢复的选择状态，请重新让我展示候选图片。";
        }
        List<AiArtifact> selectableArtifacts = new ArrayList<>(candidateArtifacts.size());
        for (int index = 0; index < candidateArtifacts.size(); index++) {
            AiArtifact candidate = candidateArtifacts.get(index);
            selectableArtifacts.add(AiArtifact.selectableImage(candidate.bytes(), candidate.description(),
                    candidate.assetId(), candidate.version(), index + 1,
                    AiArtifact.SelectionAction.temporaryImageCandidate(
                            selectionSessionId, choices.get(index).id(), index + 1)));
        }
        selectableArtifacts.forEach(artifacts::add);
        return "我把几张可能相关的图片发给你了，请告诉我选第几张。";
    }

    @Tool(name = "select_temporary_garment_candidate", description = "当用户在上一轮已发送的临时衣物候选图片中明确选择序号时调用。"
            + "只选择仍有效且属于当前用户的精确图片版本；selectionSessionId 必须来自内部上下文，"
            + "序号必须对应该会话上一轮实际发送的候选顺序。")
    public String selectTemporaryGarmentCandidate(
            @ToolParam(required = true, description = "用户选择的候选序号，例如 1、2 或 3。") String choice,
            @ToolParam(required = true, description = "从内部上下文逐字传入 selectionSessionId，不向用户展示。")
            String selectionSessionId
    ) {
        TemporaryGarmentReferenceStore store = temporaryGarmentReferences;
        if (store == null) return "这次对话里的图片选择状态已失效，请重新发送要使用的图片。";
        int ordinal = parseChoiceOrdinal(choice);
        if (ordinal < 1) return "请告诉我你选候选图片里的第几张。";
        if (selectionSessionId == null || selectionSessionId.isBlank()) {
            return "候选选择会话已失效，请让我重新展示当前候选图片后再选择。";
        }
        Optional<String> selected = store.selectPending(artifacts.userId(), ordinal, imageStore, selectionSessionId)
                .map(reference -> "已记住你选的" + reference.description() + "，接下来会按这件继续处理。");
        if (selected.isPresent()) {
            if (quoteReferences != null) quoteReferences.clear(artifacts.userId());
            artifacts.recordEvidence(ToolExecutionEvidence.stateChanged(
                    "select_temporary_garment_candidate", "SELECTED", 1));
            return selected.get();
        }
        var external = store.selectExternalCandidate(
                artifacts.userId(), ordinal, imageStore, selectionSessionId);
        if (external.isPresent()) {
            if (quoteReferences != null) quoteReferences.clear(artifacts.userId());
            artifacts.recordEvidence(ToolExecutionEvidence.stateChanged(
                    "select_temporary_garment_candidate", "SELECTED", 1));
            return "已记住你选的" + external.get().displayName()
                    + "，接下来会按这张外部候选图继续处理。";
        }
        return "这个候选已过期或序号无效，请重新发送图片或让我重新展示候选。";
    }

    /** Source-compatible helper for unit tests and non-LLM callers; live tool calls carry the exact session ID. */
    public String selectTemporaryGarmentCandidate(String choice) {
        TemporaryGarmentReferenceStore store = temporaryGarmentReferences;
        return selectTemporaryGarmentCandidate(choice,
                store == null ? "" : store.currentSessionId(artifacts.userId()).orElse(""));
    }

    private static String renderTemporaryGarmentResult(TemporaryGarmentImageAnalyzer.Result result) {
        if (result.status() == TemporaryGarmentImageAnalyzer.Status.NO_CLOTHING) {
            return "图片识别完成：这张图片里没有看到衣物。";
        }
        if(result.status()==TemporaryGarmentImageAnalyzer.Status.NEEDS_DIRECTION)return com.example.ykdsummer.ai.service.PhotoMatchingIntent.QUESTION;
        if(result.status()==TemporaryGarmentImageAnalyzer.Status.NEEDS_CONFIRMATION)return "照片衣物属性需要用户确认，请查看照片识别卡、确认颜色和品类或补拍。不能将这些未确认结果作为检索锚点。";
        if (result.status() == TemporaryGarmentImageAnalyzer.Status.UNCERTAIN) {
            return "这张图片有些模糊、遮挡或不完整，我暂时不能确定里面是否有衣物。请发一张更清晰、衣物更完整的图片。";
        }
        if (result.status() == TemporaryGarmentImageAnalyzer.Status.PARTIAL) {
            return "看起来有衣物，但图片不完整，我先只保留简单描述，不提取详细衣物参数。";
        }
        if (result.status() != TemporaryGarmentImageAnalyzer.Status.GARMENTS_FOUND) {
            return result.summary().isBlank()
                    ? "这张图片暂时无法完成临时服装识别。"
                    : "这张图片暂时无法完成临时服装识别：" + result.summary();
        }
        List<String> items = result.garments().stream().map(garment -> {
            String color = garmentColorLabel(garment.color());
            String category = garmentCategoryLabel(garment.category());
            return color.equals("不确定") ? category : color + category;
        }).toList();
        String description = items.size() == 1 ? "我看到图片里有一件" + items.getFirst()
                : "我看到图片里有" + String.join("、", items) + "等衣物";
        return description + "，先作为这次对话的临时参考。";
    }

    private static int parseChoiceOrdinal(String input) {
        String value = safe(input);
        Matcher numeric = Pattern.compile("(?:第\\s*)?(\\d+)").matcher(value);
        if (numeric.find()) {
            try { return Integer.parseInt(numeric.group(1)); }
            catch (NumberFormatException ignored) { return -1; }
        }
        if (value.contains("第一") || value.contains("一张")) return 1;
        if (value.contains("第二") || value.contains("两张")) return 2;
        if (value.contains("第三")) return 3;
        return -1;
    }

    private static String garmentCategoryLabel(String category) {
        return switch (category) {
            case "TOP" -> "上衣";
            case "BOTTOM" -> "下装";
            case "ONE_PIECE" -> "连体衣";
            case "OUTERWEAR" -> "外套";
            case "SHOES" -> "鞋";
            case "BAG" -> "包";
            case "ACCESSORY" -> "配饰";
            default -> "类别不确定";
        };
    }

    private static String garmentColorLabel(String color) {
        if(com.example.ykdsummer.fashion.domain.FashionColorTaxonomy.recognized(color))return com.example.ykdsummer.fashion.domain.FashionColorTaxonomy.label(color);
        return switch (color) {
            case "BLACK" -> "黑色";
            case "WHITE" -> "白色";
            case "OFF_WHITE" -> "米白色";
            case "GRAY" -> "灰色";
            case "BLUE" -> "蓝色";
            case "NAVY" -> "藏青色";
            case "BROWN" -> "棕色";
            case "KHAKI" -> "卡其色";
            case "RED" -> "红色";
            case "ORANGE" -> "橙色";
            case "YELLOW" -> "黄色";
            case "GREEN" -> "绿色";
            case "PURPLE" -> "紫色";
            case "PINK" -> "粉色";
            case "MULTICOLOR" -> "多色";
            default -> com.example.ykdsummer.fashion.domain.FashionColorTaxonomy.recognized(color)?com.example.ykdsummer.fashion.domain.FashionColorTaxonomy.label(color):"不确定";
        };
    }

    private static String garmentPatternLabel(String pattern) {
        return switch (pattern) {
            case "SOLID" -> "纯色";
            case "STRIPED" -> "条纹";
            case "CHECKED", "PLAID" -> "格纹";
            case "PRINTED" -> "印花";
            default -> "不确定";
        };
    }

    private static int currentTurnImageReferenceCount(String request) {
        Matcher matcher = Pattern.compile("assetId=(img_[a-zA-Z0-9]{12})").matcher(safe(request));
        int count = 0;
        while (matcher.find()) count++;
        return count;
    }

    private static boolean isCurrentAlias(String assetId) {
        String value = safe(assetId).toLowerCase(java.util.Locale.ROOT);
        return value.isBlank() || value.equals("current") || value.equals("img_current")
                || value.equals("current_image") || value.equals("当前图片") || value.equals("刚才的图片");
    }

    @Tool(name = "create_image_revision", description = "当用户要求把某张已保存图片改成另一种颜色、风格、人物状态或构图时调用。"
            + "必须先 get_current_image 或 list_recent_images 选择 image assetId。该工具会把上一版原图以私有 OSS 的短时参考地址送入图生图接口；"
            + "如果新要求依赖原图中具体人物、物体或颜色，必须先调用 inspect_image 获取视觉描述。"
            + "改图在后台完成后会自动推送，必须返回任务编号供后续查询。")
    public String createImageRevision(
            @ToolParam(required = true, description = "要修改的 image assetId，必须来自图片查询工具。") String assetId,
            @ToolParam(required = true, description = "新的完整画面描述，需包含保留什么、改变什么以及最终风格。") String prompt
    ) {
        String denied=quotedPaidProblem("EDIT_IMAGE");if(!denied.isBlank())return denied;
        var quote=com.example.ykdsummer.ai.orchestration.QuotedImageContext.current();
        var quotedImage=quote==null?null:com.example.ykdsummer.ai.orchestration.QuotedImageContext.uniqueImage(assetId).orElse(null);
        if(quote!=null&&quotedImage==null)return com.example.ykdsummer.ai.orchestration.AgentRecovery.error("QUOTED_IMAGE_MISMATCH","assetId","只能修改本轮明确引用的唯一图片版本","REPAIR_ARGUMENTS");
        int version=quote==null?0:quotedImage.version();
        var scope=com.example.ykdsummer.fashion.application.RecommendationPreferenceContext.current();
        if(scope==null||scope.requestId().isBlank()||scope.journeyId().isBlank()||!scope.userId().equals(artifacts.userId()))
            return createImageRevision(assetId,version,prompt);
        // A model can paraphrase the same edit in successive tool rounds. Within one customer
        // request that must return the same receipt, rather than supersede a paid task in flight.
        var receipt=revisionSubmissions.get(new RevisionSubmission(scope.userId(),scope.journeyId(),scope.requestId(),assetId,version),key->{
            var taskId=new java.util.concurrent.atomic.AtomicReference<>("");
            String response=createImageRevision(assetId,version,prompt,taskId::set);
            return new RevisionReceipt(response,taskId.get());
        });
        if(!receipt.taskId().isBlank())artifacts.recordEvidence(ToolExecutionEvidence.taskCreated("create_image_revision","PENDING",1));
        return receipt.response();
    }

    /** 重试失败改图时保留原始版本，避免重试意外改用后来产生的新版本。 */
    private String createImageRevision(String assetId, int sourceVersion, String prompt) {
        return createImageRevision(assetId,sourceVersion,prompt,id->artifacts.recordEvidence(ToolExecutionEvidence.taskCreated("create_image_revision","PENDING",1)));
    }
    private String createImageRevision(String assetId,int sourceVersion,String prompt,java.util.function.Consumer<String> submitted) {
        String userId = artifacts.userId();
        trace.toolCall("create_image_revision", "asset=" + safe(assetId) + ", promptLength=" + safeLength(prompt));
        Optional<StoredImage> base = sourceVersion > 0
                ? imageStore.find(userId, assetId, sourceVersion)
                : imageStore.latest(userId, assetId);
        if (base.isEmpty()) {
            String toolResult = "找不到图片资源：" + assetId + "。请先查询当前或最近图片。";
            trace.toolResult("create_image_revision", toolResult);
            return toolResult;
        }
        String completePrompt = "保留原图中未被用户要求修改的主体、构图与细节。上一版保存描述：" + base.get().prompt()
                + optionalTags(base.get()) + "。新的修改要求：" + prompt;
        ImageTask task = taskStore.start(userId, Operation.REVISION, prompt, assetId, base.get().version());
        String referenceUrl;
        try {
            referenceUrl = imageStore.imageEditReference(base.get());
        } catch (RuntimeException exception) {
            taskStore.fail(userId, task.taskId(), "无法取得原图参考地址");
            trace.toolFailure("create_image_revision", exception);
            return withTask("图片新版本生成失败：无法取得原图参考地址", task.taskId(), "失败");
        }
        if (!taskRunner.submit(com.example.ykdsummer.ai.service.ImageWorkContext.wrap(userId,task.taskId(),() -> reviseInBackground(userId, assetId, completePrompt, referenceUrl, task.taskId())))) {
            taskStore.fail(userId, task.taskId(), "图片任务队列繁忙");
            String result = withTask("图片任务队列繁忙，请稍后重试", task.taskId(), "失败");
            trace.toolResult("create_image_revision", result);
            return result;
        }
        String result = withTask("图片修改任务已提交后台执行。完成后会自动把图片发送给用户",
                task.taskId(), "执行中");
        submitted.accept(task.taskId());
        trace.toolResult("create_image_revision", result);
        return result;
    }

    @Tool(name = "create_multi_image_revision", description = "当用户要求基于两张或更多已保存图片执行换装、合成、替换或其他图片编辑时调用。"
            + "imageAssetIds 可以是 JSON 数组或逗号分隔的 assetId；顺序必须按照本轮多图片资源映射的稳定传入顺序，含第N张引用时通常为原始第1张到第N张，不要按用户提及先后重新排序。"
            + "prompt 必须保留用户没有要求修改的内容，并完整描述要改变的内容。不要把图片序号写死为人物、上衣、裤子或任何固定业务角色；角色关系以用户自然语言为准。"
            + "所有图片必须属于当前用户，供应商会收到全部参考图；任务在后台执行，完成后自动把结果推送给用户。")
    public String createMultiImageRevision(
            @ToolParam(required = true, description = "多个真实图片 assetId，接受 JSON 数组或逗号分隔字符串；顺序必须与本轮多图片资源映射的稳定传入顺序一致。") String imageAssetIds,
            @ToolParam(required = true, description = "完整自然语言编辑要求，说明保留内容、修改内容和限制。") String prompt
    ) {
        String denied=quotedPaidProblem("EDIT_IMAGE");if(!denied.isBlank())return denied;
        return createMultiImageRevision(imageAssetIds, prompt, 0, true);
    }

    private String createMultiImageRevision(String imageAssetIds, String prompt,
                                            int pinnedPrimaryVersion, boolean useVisualPlan) {
        String userId = artifacts.userId();
        List<AssetReference> pinnedReferences = useVisualPlan ? List.of() : parseAssetReferences(imageAssetIds);
        List<String> assetIds = pinnedReferences.isEmpty()
                ? parseAssetIds(imageAssetIds)
                : pinnedReferences.stream().map(AssetReference::assetId).toList();
        boolean quoted=com.example.ykdsummer.ai.orchestration.QuotedImageContext.current()!=null;
        if(quoted){
            var ordered=com.example.ykdsummer.ai.orchestration.QuotedImageContext.images().stream().map(com.example.ykdsummer.ai.orchestration.QuotedImageContext.Image::assetId).distinct().toList();
            if(!new java.util.HashSet<>(assetIds).equals(new java.util.HashSet<>(ordered)))return com.example.ykdsummer.ai.orchestration.AgentRecovery.error("QUOTED_IMAGE_MISMATCH","imageAssetIds","多图编辑须包含本轮全部引用图片，按图1至图N原序执行，不能删掉图片后让序号指向另一张","REPAIR_ARGUMENTS");
            assetIds=ordered;
            var pinned=new ArrayList<AssetReference>();
            for(String assetId:assetIds){var source=com.example.ykdsummer.ai.orchestration.QuotedImageContext.uniqueImage(assetId).orElse(null);
                if(source==null)return com.example.ykdsummer.ai.orchestration.AgentRecovery.error("QUOTED_IMAGE_MISMATCH","imageAssetIds","只能使用本轮明确引用且版本唯一的图片","REPAIR_ARGUMENTS");
                pinned.add(new AssetReference(source.assetId(),source.version()));
            }
            pinnedReferences=List.copyOf(pinned);
        }
        if (assetIds.size() < 2) {
            String result = "多图片编辑至少需要两张属于当前用户的图片，请先确认图片编号。";
            trace.toolResult("create_multi_image_revision", result);
            return result;
        }

        List<StoredImage> bases = new ArrayList<>();
        List<String> referenceUrls = new ArrayList<>();
        String normalizedPrompt = safe(prompt);
        MultiImageEditPlanner.Plan visualPlan = quoted || !useVisualPlan || multiImageEditPlanner == null
                ? null
                : multiImageEditPlanner.decision(
                        userId, com.example.ykdsummer.ai.orchestration.AgentSessionContext.originalUserRequest())
                .orElse(null);
        if (visualPlan != null && visualPlan.needsClarification()) {
            String result = visualPlan.clarificationQuestion();
            trace.toolResult("create_multi_image_revision", result);
            return result;
        }
        if (visualPlan != null && visualPlan.ready()) {
            assetIds = visualPlan.orderedAssetIds();
            normalizedPrompt = visualPlan.editInstruction() + "；补充限制：" + normalizedPrompt;
        }
        ImageEditReferencePlanner.Plan plan = ImageEditReferencePlanner.plan(
                assetIds, visualPlan != null && visualPlan.ready() || !useVisualPlan ? "" : normalizedPrompt);
        List<StoredImage> plannedImages = visualPlan == null ? List.of() : visualPlan.images();
        for (String assetId : plan.providerAssetIds()) {
            int pinnedVersion = pinnedReferences.stream()
                    .filter(reference -> reference.assetId().equals(assetId))
                    .mapToInt(AssetReference::version)
                    .filter(version -> version > 0)
                    .findFirst().orElse(0);
            Optional<StoredImage> planned = plannedImages.stream()
                    .filter(image -> image.assetId().equals(assetId))
                    .findFirst();
            Optional<StoredImage> base = pinnedVersion > 0
                    ? imageStore.find(userId, assetId, pinnedVersion)
                    : planned.filter(image -> pinnedPrimaryVersion < 1
                            || !assetId.equals(plan.primaryAssetId())
                            || image.version() == pinnedPrimaryVersion)
                    .or(() -> assetId.equals(plan.primaryAssetId()) && pinnedPrimaryVersion > 0
                            ? imageStore.find(userId, assetId, pinnedPrimaryVersion)
                            : imageStore.latest(userId, assetId));
            if (base.isEmpty()) {
                String result = "找不到当前用户的图片资源：" + assetId + "。多图片编辑未提交。";
                trace.toolResult("create_multi_image_revision", result);
                return result;
            }
            bases.add(base.get());
            try {
                referenceUrls.add(imageStore.imageEditReference(base.get()));
            } catch (RuntimeException exception) {
                String result = "无法取得图片参考地址：" + assetId + "。多图片编辑未提交。";
                trace.toolFailure("create_multi_image_revision", exception);
                return result;
            }
        }

        String sourceAssets = String.join("|", assetIds);
        String retryPrompt = encodeRetryPrompt(
                bases, normalizedPrompt, visualPlan != null && visualPlan.ready()
                        ? visualPlan.targetAssetId() : "");
        String completePrompt = "用户提供了多张参考图，参考图与 imageAssetIds 已按本轮多图片资源映射的稳定顺序传入；不要把用户文字的提及先后当成新的图片编号。"
                + plan.manifest()
                + "第一张供应商参考图是主体基准；如果它是人物图，必须优先保持该图的人脸、身份、发型、体型、姿势、比例、背景、镜头角度和光线，不得用其他服装参考图中的人物替换主体。"
                + "不要根据原始图片位置猜测业务角色；按用户自然语言和图片内容理解人物、衣物、背景及保留/修改关系。"
                + "用户的完整编辑要求：" + normalizedPrompt
                + (visualPlan == null ? "" : visualPlan.modelContext());
        int primaryVersion = bases.stream()
                .filter(image -> image.assetId().equals(plan.primaryAssetId()))
                .mapToInt(StoredImage::version)
                .findFirst().orElse(0);
        ImageTask task = taskStore.start(
                userId, Operation.MULTI_REVISION, retryPrompt, sourceAssets, primaryVersion);
        List<String> immutableAssetIds = List.copyOf(plan.providerAssetIds());
        List<String> immutableReferenceUrls = List.copyOf(referenceUrls);
        if (!taskRunner.submit(com.example.ykdsummer.ai.service.ImageWorkContext.wrap(userId,task.taskId(),() -> reviseManyInBackground(
                userId, immutableAssetIds, plan.primaryAssetId(), completePrompt, immutableReferenceUrls, task.taskId())))) {
            taskStore.fail(userId, task.taskId(), "图片任务队列繁忙");
            String result = withTask("多图片编辑任务队列繁忙，请稍后重试", task.taskId(), "失败");
            trace.toolResult("create_multi_image_revision", result);
            return result;
        }
        String result = withTask("多图片编辑任务已提交后台执行。完成后会自动把图片发送给用户",
                task.taskId(), "执行中");
        artifacts.recordEvidence(ToolExecutionEvidence.taskCreated(
                "create_multi_image_revision", "PENDING", assetIds.size()));
        trace.toolResult("create_multi_image_revision", result);
        return result;
    }

    /** 被任务状态 Tool 调用；只允许重试已记录的失败任务。 */
    public String retryFailedTask(ImageTask failedTask) {
        String denied=quotedPaidProblem("RETRY_IMAGE");if(!denied.isBlank())return denied;
        if (failedTask == null || failedTask.status() != ImageTaskStatusStore.Status.FAILED) {
            return "该图片任务不是可重试的失败任务。";
        }
        if (failedTask.operation() == Operation.GENERATE) return generateImage(failedTask.retryPrompt());
        if (failedTask.operation() == Operation.MULTI_REVISION) {
            RetryPayload payload = decodeRetryPrompt(failedTask.retryPrompt());
            return createMultiImageRevision(
                    payload.references().isBlank()
                            ? failedTask.sourceAssetId().replace('|', ',')
                            : payload.references(),
                    payload.prompt().isBlank() ? failedTask.retryPrompt() : payload.prompt(),
                    failedTask.sourceVersion(), false);
        }
        return createImageRevision(failedTask.sourceAssetId(), failedTask.sourceVersion(), failedTask.retryPrompt());
    }

    @Tool(name = "restore_image_version", description = "仅当用户明确要求回到某个历史图片版本、撤销最近一次图片修改时调用。"
            + "先使用 get_current_image 或 list_recent_images 取得 assetId；恢复会把历史版本复制成一个新的当前版本，不删除历史版本。")
    public String restoreImageVersion(
            @ToolParam(required = true, description = "目标 image assetId。") String assetId,
            @ToolParam(required = true, description = "要恢复的历史版本号，例如 1。") int targetVersion
    ) {
        trace.toolCall("restore_image_version", "asset=" + safe(assetId) + ", targetVersion=" + targetVersion);
        try {
            StoredImage stored = imageStore.restore(artifacts.userId(), assetId, targetVersion);
            recordAsset(artifacts.userId(), stored);
            byte[] bytes = imageStore.readBytes(stored);
            artifacts.add(AiArtifact.image(bytes, "恢复后的图片", stored.assetId(), stored.version()));
            String toolResult = describe("已恢复并会作为新版本发送给用户", stored) + "（内容来自历史 v" + targetVersion + "）";
            trace.toolResult("restore_image_version", toolResult);
            return toolResult;
        } catch (RuntimeException exception) {
            trace.toolFailure("restore_image_version", exception);
            return "图片恢复失败：" + (exception.getMessage() == null ? "请先查询图片版本" : exception.getMessage());
        }
    }

    private static String describe(String action, StoredImage stored) {
        return action + "：图片编号 " + stored.assetId() + "，版本 v" + stored.version()
                + "，来源 " + stored.source() + "。";
    }

    private static String optionalTags(StoredImage stored) {
        return stored.tags() == null || stored.tags().isBlank() ? "" : "；视觉摘要：" + stored.tags();
    }

    private static String safe(String value) {
        return value == null ? "" : value.replace('\u0000', ' ').strip();
    }

    private static int safeLength(String value) {
        return safe(value).length();
    }

    private static String withTask(String result, String taskId, String status) {
        return result + "（任务编号 " + taskId + "，状态：" + status + "）";
    }

    private void generateInBackground(String userId, String prompt, String taskId) {
        try {
            AiImageGenerationService.Result result = imageService.generate(userId, prompt);
            if (!result.hasImage()) {
                if(result.pendingOutcome()){taskStore.unknown(userId,taskId,result.errorMessage());completionPublisher.publish(ImageTaskCompletionEvent.pending(userId,taskId,result.errorMessage()));return;}
                failAndPublish(userId, taskId, result.errorMessage());
                return;
            }
            Optional<StoredImage> completed = taskStore.withCurrentTask(userId, taskId, () -> {
                StoredImage stored = imageStore.saveGenerated(userId, prompt, result.imageBytes(), result.remoteUrl());
                recordAsset(userId, stored);
                taskStore.succeed(userId, taskId, stored.assetId(), stored.version());
                publishCompletion(userId, taskId, result.imageBytes(), stored);
                return stored;
            });
            if (completed.isEmpty()) {
                taskStore.fail(userId, taskId, "图片生成结果已过期，未覆盖当前图片");
                log.info("Discarded stale image generation task {}, user={}", taskId, anonymize(userId));
            }
        } catch (RuntimeException exception) {
            failAndPublish(userId, taskId, "图片生成服务请求失败");
            log.warn("Background image generation failed, user={}, task={}", anonymize(userId), taskId,
                    exception);
        }
    }

    private void reviseInBackground(String userId, String assetId, String prompt, String referenceUrl, String taskId) {
        try {
            AiImageGenerationService.Result result = imageService.revise(userId, prompt, referenceUrl);
            if (!result.hasImage()) {
                if(result.pendingOutcome()){taskStore.unknown(userId,taskId,result.errorMessage());completionPublisher.publish(ImageTaskCompletionEvent.pending(userId,taskId,result.errorMessage()));return;}
                failAndPublish(userId, taskId, result.errorMessage());
                return;
            }
            Optional<StoredImage> completed = taskStore.withCurrentTask(userId, taskId, () -> {
                StoredImage stored = imageStore.saveRevision(userId, assetId, prompt,
                        result.imageBytes(), result.remoteUrl());
                recordAsset(userId, stored);
                taskStore.succeed(userId, taskId, stored.assetId(), stored.version());
                publishCompletion(userId, taskId, result.imageBytes(), stored);
                return stored;
            });
            if (completed.isEmpty()) {
                taskStore.fail(userId, taskId, "图片修改结果已过期，未覆盖当前图片");
                log.info("Discarded stale image revision task {}, user={}", taskId, anonymize(userId));
            }
        } catch (RuntimeException exception) {
            failAndPublish(userId, taskId, "图片修改服务请求失败");
            log.warn("Background image revision failed, user={}, task={}", anonymize(userId), taskId,
                    exception);
        }
    }

    private void reviseManyInBackground(String userId, List<String> assetIds, String primaryAssetId,
                                        String prompt, List<String> referenceUrls, String taskId) {
        try {
            AiImageGenerationService.Result result = imageService.revise(userId, prompt, referenceUrls);
            if (!result.hasImage()) {
                if(result.pendingOutcome()){taskStore.unknown(userId,taskId,result.errorMessage());completionPublisher.publish(ImageTaskCompletionEvent.pending(userId,taskId,result.errorMessage()));return;}
                failAndPublish(userId, taskId, result.errorMessage());
                return;
            }
            Optional<StoredImage> completed = taskStore.withCurrentTask(userId, taskId, () -> {
                StoredImage stored = imageStore.saveRevision(userId, primaryAssetId, prompt,
                        result.imageBytes(), result.remoteUrl());
                recordAsset(userId, stored);
                MultiImageEditPlanner planner = multiImageEditPlanner;
                if (planner != null) planner.rememberCompletedEdit(userId, stored);
                taskStore.succeed(userId, taskId, stored.assetId(), stored.version());
                publishCompletion(userId, taskId, result.imageBytes(), stored);
                return stored;
            });
            if (completed.isEmpty()) {
                taskStore.fail(userId, taskId, "多图片编辑结果已过期，未覆盖当前图片");
                log.info("Discarded stale multi-image revision task {}, user={}", taskId, anonymize(userId));
            }
        } catch (RuntimeException exception) {
            failAndPublish(userId, taskId, "多图片编辑服务请求失败");
            log.warn("Background multi-image revision failed, user={}, task={}", anonymize(userId), taskId,
                    exception);
        }
    }

    private static List<String> parseAssetIds(String raw) {
        LinkedHashSet<String> ids = new LinkedHashSet<>();
        collectAssetIds(safe(raw), ids, 0);
        return List.copyOf(ids);
    }

    private static void collectAssetIds(String value, LinkedHashSet<String> ids, int depth) {
        if (value == null || value.isBlank()) return;
        if (depth < 3) {
            try {
                JsonNode node = JSON.readTree(value);
                if (node != null && node.isArray()) {
                    node.forEach(item -> addAssetId(item.isTextual() ? item.textValue() : item.asText(), ids));
                    return;
                }
                if (node != null && node.isTextual() && !node.textValue().equals(value)) {
                    collectAssetIds(node.textValue(), ids, depth + 1);
                    return;
                }
            } catch (Exception ignored) {
                // Fall through for the documented comma-separated form.
            }
        }

        String unwrapped = value.strip();
        if (unwrapped.startsWith("[") && unwrapped.endsWith("]")) {
            unwrapped = unwrapped.substring(1, unwrapped.length() - 1);
        }
        for (String token : unwrapped.split("[,，]")) addAssetId(token, ids);
    }

    private static List<AssetReference> parseAssetReferences(String raw) {
        List<String> ids = parseAssetIds(safe(raw).replace('|', ','));
        List<AssetReference> result = new ArrayList<>();
        for (String value : ids) {
            int separator = value.lastIndexOf('#');
            if (separator > 0 && separator < value.length() - 1) {
                try {
                    int version = Integer.parseInt(value.substring(separator + 1));
                    if (version > 0) {
                        result.add(new AssetReference(value.substring(0, separator), version));
                        continue;
                    }
                } catch (NumberFormatException ignored) {
                    // Older tasks contain plain asset IDs; those continue through latest-version fallback.
                }
            }
            result.add(new AssetReference(value, 0));
        }
        return List.copyOf(result);
    }

    private static String encodeRetryPrompt(List<StoredImage> images, String prompt, String plannedPersonAssetId) {
        String references = images.stream()
                .map(image -> image.assetId() + "#" + image.version())
                .collect(java.util.stream.Collectors.joining("|"));
        StoredImage plannedPerson = images.stream()
                .filter(image -> image.assetId().equals(safe(plannedPersonAssetId)))
                .findFirst().orElse(null);
        String lineage = plannedPerson == null ? ""
                : "[[ykd_visual_plan_person=" + plannedPerson.assetId() + "#" + plannedPerson.version() + "]]\n";
        return MULTI_RETRY_PREFIX + references + "\n" + lineage + safe(prompt);
    }

    private static RetryPayload decodeRetryPrompt(String raw) {
        String value = safe(raw);
        if (!value.startsWith(MULTI_RETRY_PREFIX)) return new RetryPayload("", value);
        String body = value.substring(MULTI_RETRY_PREFIX.length());
        int newline = body.indexOf('\n');
        if (newline < 0) return new RetryPayload(body, "");
        String prompt = body.substring(newline + 1);
        Matcher matcher = PLANNED_PERSON_LINEAGE.matcher(prompt);
        if (matcher.find()) prompt = matcher.replaceFirst("");
        return new RetryPayload(body.substring(0, newline), prompt);
    }

    private static final Pattern PLANNED_PERSON_LINEAGE =
            Pattern.compile("\\[\\[ykd_visual_plan_person=(img_[a-zA-Z0-9]{12})#(\\d+)]]\\R?");

    /**
     * Returns the original person photo selected by the multi-image edit.
     *
     * <p>New tasks carry an explicit visual-plan lineage marker. Older tasks do not
     * have that marker, but the task record still pins the planner's primary
     * reference asset and exact source version. That primary asset is the semantic
     * subject chosen by the planner, not a hard-coded "first image means person"
     * business rule, so it is safe to use as a backwards-compatible recovery path.</p>
     */
    public static Optional<TaskPersonReference> plannedPersonReference(ImageTask task) {
        if (task == null || task.operation() != Operation.MULTI_REVISION) return Optional.empty();
        Matcher matcher = PLANNED_PERSON_LINEAGE.matcher(safe(task.retryPrompt()));
        if (!matcher.find()) return Optional.empty();
        try {
            int version = Integer.parseInt(matcher.group(2));
            if (version < 1) return Optional.empty();
            return Optional.of(new TaskPersonReference(matcher.group(1), version));
        } catch (NumberFormatException ignored) {
            return legacyPrimaryPersonReference(task);
        }
    }

    /**
     * Resolve the planner-pinned primary reference for tasks created before the
     * visual-plan lineage marker was introduced.
     */
    public static Optional<TaskPersonReference> personReference(ImageTask task) {
        if (task == null || task.operation() != Operation.MULTI_REVISION) return Optional.empty();
        Matcher matcher = PLANNED_PERSON_LINEAGE.matcher(safe(task.retryPrompt()));
        if (matcher.find()) {
            try {
                int version = Integer.parseInt(matcher.group(2));
                if (version > 0) {
                    return Optional.of(new TaskPersonReference(matcher.group(1), version));
                }
            } catch (NumberFormatException ignored) {
                // Fall through to the legacy task fields.
            }
        }
        return legacyPrimaryPersonReference(task);
    }

    private static Optional<TaskPersonReference> legacyPrimaryPersonReference(ImageTask task) {
        int version = task.sourceVersion();
        if (version < 1) return Optional.empty();
        String source = safe(task.sourceAssetId());
        if (source.isBlank()) return Optional.empty();
        String primary = source.split("\\|", -1)[0].strip();
        if (!primary.matches("img_[a-zA-Z0-9]{12}")) return Optional.empty();
        return Optional.of(new TaskPersonReference(primary, version));
    }

    private static void addAssetId(String rawId, LinkedHashSet<String> ids) {
        String id = safe(rawId).replace("\\\"", "\"");
        while (id.length() >= 2
                && ((id.startsWith("\"") && id.endsWith("\""))
                || (id.startsWith("'") && id.endsWith("'")))) {
            id = id.substring(1, id.length() - 1).strip();
        }
        if (!id.isBlank()) ids.add(id);
    }

    private static String anonymize(String userId) {
        return userId == null ? "unknown" : Integer.toHexString(userId.hashCode());
    }

    private record AssetReference(String assetId, int version) { }
    private record RetryPayload(String references, String prompt) { }
    private record InspectionKey(String userId, String assetId, int version, String question) { }
    public record TaskPersonReference(String assetId, int version) { }

    private void publishCompletion(String userId, String taskId, byte[] imageBytes, StoredImage stored) {
        try {
            completionPublisher.publish(new ImageTaskCompletionEvent(
                    userId, taskId, imageBytes, stored.assetId(), stored.version()));
        } catch (RuntimeException exception) {
            // 图片已保存并可通过资产管理工具重发，推送失败不能把任务改成生成失败。
            log.warn("Could not publish completed image task {}, user={}", taskId, anonymize(userId), exception);
        }
    }

    private void failAndPublish(String userId, String taskId, String failureSummary) {
        String summary = safe(failureSummary);
        taskStore.fail(userId, taskId, summary);
        try {
            completionPublisher.publish(new ImageTaskCompletionEvent(
                    userId, taskId, new byte[0], "", 0, summary));
        } catch (RuntimeException exception) {
            log.warn("Could not publish failed image task {}, user={}", taskId, anonymize(userId), exception);
        }
    }

    private void recordAsset(String userId, StoredImage stored) {
        assetMetadata.record(userId, stored, imageStore instanceof OssImageAssetStore ? "oss" : "local");
    }
}
