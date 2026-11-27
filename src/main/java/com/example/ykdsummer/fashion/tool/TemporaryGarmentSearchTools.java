package com.example.ykdsummer.fashion.tool;

import com.example.ykdsummer.ai.model.AiArtifact;
import com.example.ykdsummer.ai.model.ToolExecutionEvidence;
import com.example.ykdsummer.ai.orchestration.AgentSessionContext;
import com.example.ykdsummer.ai.service.AiTraceLogger;
import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import com.example.ykdsummer.ai.service.TemporaryGarmentImageAnalyzer;
import com.example.ykdsummer.ai.service.TemporaryGarmentReferenceStore;
import com.example.ykdsummer.ai.orchestration.AgentTurnContextHolder;
import com.example.ykdsummer.ai.tool.AiTool;
import com.example.ykdsummer.ai.tool.ToolArtifactCollector;
import com.example.ykdsummer.fashion.application.FashionDatasetCandidateService;
import com.example.ykdsummer.fashion.application.FashionDatasetSearchResult;
import com.example.ykdsummer.fashion.application.FashionCoreService;
import com.example.ykdsummer.fashion.application.TemporaryGarmentCutoutPreparationService;
import com.example.ykdsummer.fashion.domain.FashionExternalCandidate;
import com.example.ykdsummer.fashion.domain.FashionAttributeNormalizer;
import com.example.ykdsummer.fashion.domain.FashionProductSearch;
import com.example.ykdsummer.fashion.domain.FashionSearchExclusions;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.time.Instant;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.stereotype.Component;

/** Searches imported visual candidates using a validated, short-lived uploaded-garment reference. */
@Component
@ConditionalOnBean({FashionDatasetCandidateService.class, LocalImageAssetStore.class})
public class TemporaryGarmentSearchTools implements AiTool {
    private com.example.ykdsummer.fashion.application.FashionRecommendationPreferences preferenceInputs;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setPreferenceInputs(com.example.ykdsummer.fashion.application.FashionRecommendationPreferences value) {
        preferenceInputs = value;
    }
    private static final Logger log = LoggerFactory.getLogger(TemporaryGarmentSearchTools.class);
    static final BigDecimal HARD_FACT_CONFIDENCE = new BigDecimal("0.85");

    private final TemporaryGarmentReferenceStore references;
    private final LocalImageAssetStore images;
    private final FashionDatasetCandidateService candidates;
    private final ToolArtifactCollector artifacts;
    private final AiTraceLogger trace;
    private volatile TemporaryGarmentCutoutPreparationService preparation;
    private volatile FashionCoreService fashionCore;
    private com.example.ykdsummer.fashion.application.StylingRecommendationService stylingRecommendations;
    @Autowired(required=false)
    void setStylingRecommendations(com.example.ykdsummer.fashion.application.StylingRecommendationService value) {
        stylingRecommendations=value;
    }
    private final Cache<String, String> completedTurnSearches = Caffeine.newBuilder()
            .maximumSize(10_000).expireAfterWrite(Duration.ofMinutes(5)).build();

    @Autowired
    public TemporaryGarmentSearchTools(
            TemporaryGarmentReferenceStore references,
            LocalImageAssetStore images,
            ObjectProvider<FashionDatasetCandidateService> candidates,
            ToolArtifactCollector artifacts,
            AiTraceLogger trace
    ) {
        this(references, images, candidates.getIfAvailable(), artifacts, trace);
    }

    public TemporaryGarmentSearchTools(
            TemporaryGarmentReferenceStore references,
            LocalImageAssetStore images,
            FashionDatasetCandidateService candidates,
            ToolArtifactCollector artifacts,
            AiTraceLogger trace
    ) {
        this.references = references;
        this.images = images;
        this.candidates = candidates;
        this.artifacts = artifacts;
        this.trace = trace;
    }

    @Autowired(required = false)
    void setPreparation(TemporaryGarmentCutoutPreparationService preparation) {
        this.preparation = preparation;
    }

    @Autowired(required = false)
    void setFashionCore(FashionCoreService fashionCore) {
        this.fashionCore = fashionCore;
    }

    @Tool(name = "search_temporary_garment_candidates", description = "使用当前用户一小时内有效的临时图片衣物识别结果，"
            + "从平台已导入的真实服装图片数据集查找候选。必须提供内部上下文中对应的 temporaryReference ID；"
            + "不得编造 ID。searchMode=SIMILAR 表示找同类/类似单品，类别和高置信颜色来自图片锚点；"
            + "searchMode=COMPANION 表示以图片衣物为搭配锚点找另一类别，必须提供目标类别，不能把锚点颜色当作目标单品颜色过滤。"
            + "只把用户明确提出的颜色等条件传入正向过滤；明确的不要条件传入排除参数。图片识别的未知字段不得推断。"
            + "只返回已导入数据集里确有图片的候选，不查商品目录，不承诺价格/库存/购买链接，不生成图片。"
            + "候选名称、类目、子类目和颜色来自导入数据；向用户介绍时应引用工具返回的名称和属性，不要仅凭图片印象改写长度、版型或颜色。"
            + "如果数据名称/属性和图片明显矛盾，应说明目录标签需要核对，不得把矛盾属性说成确定事实。")
    public String searchTemporaryGarmentCandidates(
            @ToolParam(required = true, description = "内部上下文里与用户所指图片衣物对应的 temporaryReference ID。") String referenceId,
            @ToolParam(required = true, description = "SIMILAR=找同类或类似单品；COMPANION=以它为锚点找另一类搭配单品。") String searchMode,
            @ToolParam(required = false, description = "搭配检索的目标类目，例如 TOP、BOTTOM、上衣、下装、裤子；SIMILAR 时忽略。") String targetCategory,
            @ToolParam(required = false, description = "用户明确指定的标准色码；浅色/深色不是色码，应留空，由后台已确认的TONE颜色合同执行；不得复制搭配锚点颜色。") String color,
            @ToolParam(required = false, description = "用户原始检索描述及明确的软性条件，可用于语义排序；不要添加用户未说的条件。") String query,
            @ToolParam(required = false, description = "明确排除的颜色，例如 [白色, 红色]。") List<String> excludedColors,
            @ToolParam(required = false, description = "明确排除的服装类别，例如 [短裤]。") List<String> excludedCategories,
            @ToolParam(required = false, description = "明确排除的图案，例如 [格纹]。") List<String> excludedPatterns,
            @ToolParam(required = false, description = "最多返回多少个带真实图片的候选，1 到 8；默认 6。") Integer limit
    ) {
        String userId = currentUser();
        if (userId.isBlank() || "anonymous".equalsIgnoreCase(userId) || "unknown".equalsIgnoreCase(userId)) {
            return "当前会话身份不可用，无法安全读取这张临时图片。请重新发送图片后再试。";
        }
        String id = safe(referenceId);
        var reference = references.find(userId, id, images);
        if (reference.isEmpty()) {
            return "这张临时图片引用已失效、版本不匹配或不属于当前会话。请重新发送图片，再告诉我想找类似款还是搭配单品。";
        }
        if (candidates == null) return "当前没有可用的已导入服装图片数据集，暂时无法检索。";

        TemporaryGarmentReferenceStore.Reference anchor = reference.get();
        var routePlan = AgentSessionContext.currentRoutePlan();
        if (routePlan != null && routePlan.selectedTools().contains("search_temporary_garment_candidates")
                && (routePlan.references().stream().noneMatch(selected ->
                        "TEMPORARY_GARMENT".equals(selected.type())
                                && id.equals(selected.id())
                                && anchor.assetId().equals(selected.assetId())
                                && anchor.version() == selected.version()))) {
            return "路由计划与临时衣物引用不一致，无法安全检索；请重新确认图片中的目标衣物。";
        }
        Set<String> currentImageHashes = AgentSessionContext.currentImageHashes();
        if (!currentImageHashes.isEmpty() && !currentImageHashes.contains(anchor.contentHash())) {
            return "本轮新上传照片与所选临时衣物引用不是同一张图；请重新识别当前照片里的上衣后再检索。";
        }
        String mode = safe(searchMode).toUpperCase(Locale.ROOT);
        if (!mode.equals("SIMILAR") && !mode.equals("COMPANION")) {
            return "暂时无法确定是查找类似单品还是搭配单品，请先明确其中一种。";
        }
        String category;
        String anchorDescription = anchor.description();
        if (mode.equals("SIMILAR")) {
            category = normalizedAnchorCategory(anchor.category());
            if (category.isBlank() || anchor.confidence() == null
                    || anchor.confidence().compareTo(HARD_FACT_CONFIDENCE) < 0) {
                return "图片里的衣物类别不够明确，暂时不能可靠地找同类。请补充说明要找上衣、下装还是其他类别。";
            }
        } else {
            category = normalizedTargetCategory(targetCategory);
            if (category.isBlank()) {
                return "请先明确想为图片里的单品搭配哪一类，例如上衣或下装。";
            }
            if ((Set.of("BOTTOM", "PANTS", "SHORTS", "JEANS").contains(category)
                    && "BOTTOM".equalsIgnoreCase(anchor.category()))
                    || ("TOP".equals(category) && "TOP".equalsIgnoreCase(anchor.category()))) {
                return "搭配锚点和目标衣物属于同一部位；请改用当前照片里需要搭配的那件上衣或下装。";
            }
        }

        String trustedAnchorColor = mode.equals("SIMILAR")
                && anchor.confidence() != null
                && anchor.confidence().compareTo(HARD_FACT_CONFIDENCE) >= 0
                ? colorCode(anchor.color()) : "";
        if (!trustedAnchorColor.isBlank()
                && !java.util.Collections.disjoint(
                        FashionAttributeNormalizer.colorVariants(trustedAnchorColor),
                        FashionAttributeNormalizer.tokens(excludedColors))) {
            trustedAnchorColor = "";
        }
        String effectiveColor = safe(color);
        if (effectiveColor.isBlank()) effectiveColor = trustedAnchorColor;
        var sharedFacts=com.example.ykdsummer.fashion.application.VisualRecommendationContext.facts();
        var persistedTarget=new com.example.ykdsummer.fashion.domain.VisualTargetConditions(
            com.example.ykdsummer.fashion.application.EffectiveColorContext.current().projectLegacyQuery(sharedFacts.query()));
        // Target fields are never copied from the retained garment. Opposite-slot requests cannot reuse old constraints.
        boolean targetConditionsApply=persistedTarget.appliesTo(category);
        if(targetConditionsApply&&!persistedTarget.value("unverifiable").isBlank())
            return "这个要求无法从图片目录核实。你愿意按可见的颜色、版型或面料观感找替代款吗？原来的衣物和照片会保留。";
        if(targetConditionsApply&&(mode.equals("COMPANION")||!persistedTarget.value("color").isBlank()))effectiveColor=persistedTarget.value("color");
        else if(targetConditionsApply&&!persistedTarget.value("palette").isBlank())effectiveColor="";
        // Validate requirements before starting cutout, then overlap preparation with retrieval.
        TemporaryGarmentCutoutPreparationService preparationService = preparation;
        if (preparationService != null) preparationService.prepare(userId, anchor);

        var originalColorExclusions=clean(excludedColors);
        String exclusionCategory=targetConditionsApply&&!persistedTarget.value("category").isBlank()?persistedTarget.value("category"):category;
        LinkedHashSet<String> exclusions = new LinkedHashSet<>(com.example.ykdsummer.fashion.application.EffectiveColorContext.current()
            .remainingLegacyExclusions(exclusionCategory,originalColorExclusions));
        if(!exclusions.equals(originalColorExclusions))com.example.ykdsummer.ai.orchestration.PipelineDiagnostics.record("COLOR_FILTER_DELEGATED",Map.of(
            "source","TEMPORARY_GARMENT_SEARCH","category",category,"legacyColors",originalColorExclusions,"remaining",exclusions,
            "authority","effectiveColorPolicy","constraints",com.example.ykdsummer.fashion.application.EffectiveColorContext.current().constraints()));
        LinkedHashSet<String> excludedCategoryCodes = clean(excludedCategories);
        LinkedHashSet<String> excludedPatternCodes = clean(excludedPatterns);
        FashionSearchExclusions negative = new FashionSearchExclusions(
                excludedCategoryCodes, exclusions, Set.of(), excludedPatternCodes,
                Set.of(), Set.of(), Set.of(), Set.of());
        String semanticQuery = buildSemanticQuery(mode, anchorDescription, query)
            +(com.example.ykdsummer.fashion.application.VisualRecommendationContext.occasion().isBlank()?"":"；场景要求："+com.example.ykdsummer.fashion.application.VisualRecommendationContext.occasion())
            +(targetConditionsApply?"；目标条件："+sharedFacts.query():"");
        String turnKey = AgentTurnContextHolder.current()
                .map(turn -> turn.batchId() + ":" + turn.generation() + ":" +
                        com.example.ykdsummer.common.security.OpaqueUserKey.from(userId)
                        + ":" + id + ":" + mode + ":" + category + ":" + semanticQuery
                        + ":" + safe(color) + ":" + clean(excludedColors)
                        + ":" + clean(excludedCategories) + ":" + clean(excludedPatterns)
                        + ":" + limit + ":" + sharedFacts.query()).orElse("");
        String alreadyCompleted = turnKey.isBlank() ? null : completedTurnSearches.getIfPresent(turnKey);
        if (alreadyCompleted != null) return alreadyCompleted;
        int safeLimit = limit == null ? 6 : Math.max(1, Math.min(limit, 8));
        Set<String> seenCandidateCodes = references.seenCandidateCodes(userId, anchor.id());
        int searchLimit = stylingRecommendations==null?Math.min(20, safeLimit + seenCandidateCodes.size()):20;
        FashionProductSearch request = new FashionProductSearch(
                // Companion scene is advisory, as in catalog companions: imported scene tags are sparse.
                "", category, effectiveColor, null, null, null, null,
                (BigDecimal) null, null, searchLimit, negative, Set.of());

        trace.toolCall("search_temporary_garment_candidates",
                "mode=" + mode + ", category=" + category + ", limit=" + safeLimit);
        try {
            List<com.example.ykdsummer.fashion.domain.FashionUserPreference> preferences = new ArrayList<>();
            FashionCoreService core = fashionCore;
            if (preferenceInputs != null) {
                preferences.addAll(preferenceInputs.forUser(userId));
            } else if (core != null) {
                try {
                    preferences.addAll(core.preferences(userId));
                } catch (RuntimeException preferenceReadFailure) {
                    log.warn("fashion preference read unavailable; continuing without personalization");
                }
            }
            addRoundFeedbackPreferences(preferences, references.sessionFeedbackForAnchor(userId, anchor.id()));
            var visual=com.example.ykdsummer.fashion.application.VisualRecommendationContext.snapshot();
            var facts=com.example.ykdsummer.fashion.application.VisualRecommendationContext.facts();
            Set<String> overrides=visual==null?Set.of():visual.overridden();
            final var policyPreferences=List.copyOf(preferences);
            try(var policy=com.example.ykdsummer.fashion.application.VisualRecommendationContext.constrain(g->
                com.example.ykdsummer.fashion.application.EffectiveColorContext.accepts(g)&&(!targetConditionsApply||persistedTarget.accepts(g))
                &&g.cutoutAssetId()!=null&&!g.cutoutAssetId().isBlank()&&g.cutoutAssetVersion()>0
                &&com.example.ykdsummer.fashion.application.FashionRecommendationPolicy.colorEvidenceAccepts(g,!exclusions.isEmpty(),policyPreferences,overrides),
                g->com.example.ykdsummer.fashion.application.EffectiveColorContext.accepts(g)&&(!targetConditionsApply||persistedTarget.withoutPositiveColor().accepts(g))
                // The near-color lane verifies images after distance sorting, within its image budget.
                &&com.example.ykdsummer.fashion.application.FashionRecommendationPolicy.colorEvidenceAccepts(g,!exclusions.isEmpty(),policyPreferences,overrides))) {
            var excludedCandidateCodes=new LinkedHashSet<>(seenCandidateCodes);
            if(preferenceInputs!=null)excludedCandidateCodes.addAll(preferenceInputs.excludedForUser(userId));
            var targetQuery=new LinkedHashMap<String,Object>(targetConditionsApply?facts.query():Map.of());
            targetQuery.put("category",category);targetQuery.put("color",effectiveColor);targetQuery.put("description",safe(query));
            targetQuery.put("occasion",com.example.ykdsummer.fashion.application.VisualRecommendationContext.occasion());
            targetQuery.put("offSeason",facts.query().getOrDefault("offSeason",false));targetQuery.put("layering",facts.query().getOrDefault("layering",false));
            targetQuery.put("excludedColors",exclusions);targetQuery.put("excludedCategories",excludedCategoryCodes);targetQuery.put("excludedPatterns",excludedPatternCodes);
            var constraints=new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules().valueToTree(Map.of(
                "query",targetQuery,"weather",facts.weather()==null?Map.of():facts.weather(),"withoutWeather",facts.withoutWeather(),
                "overriddenPreferenceKeys",overrides,
                "preferences",preferences.stream().limit(24).map(p->Map.of(
                    "scopeType",p.scopeType(),"scopeCode",p.scopeCode(),"dimension",p.dimensionCode(),
                    "value",p.valueCode(),"polarity",p.polarity())).toList()));
            var retained=mode.equals("COMPANION")
                    ?com.example.ykdsummer.fashion.application.AgentExpertEvidence.temporaryFact(anchor):null;
            String supplementalQuery=safe(stylingRecommendations==null||retained==null?"":
                    stylingRecommendations.supplementalProductQuery(semanticQuery,category,
                            com.example.ykdsummer.fashion.application.VisualRecommendationContext.occasion(),constraints,retained));
            com.example.ykdsummer.fashion.application.FashionPipelineProgress.stage("RETRIEVING");long retrievalStarted=System.nanoTime();
            FashionDatasetSearchResult result = stylingRecommendations!=null
                    ? supplementalQuery.isBlank()
                        ? candidates.searchForStyling(request,semanticQuery,preferences,excludedCandidateCodes)
                        : candidates.searchForStyling(request,semanticQuery,supplementalQuery,preferences,excludedCandidateCodes)
                    : preferences.isEmpty()
                    ? candidates.searchWithSemanticQuery(request, semanticQuery)
                    : candidates.searchWithSemanticQuery(request, semanticQuery, preferences);
            log.info("Temporary candidate metadata retrieval completed, durationMs={}",(System.nanoTime()-retrievalStarted)/1_000_000);
            if (result == null || result.requiresClarification()) {
                return "检索条件存在冲突，暂时没有查找候选；请确认类别或正反条件后再试。";
            }
            List<FashionExternalCandidate> withImages = new ArrayList<>();
            Map<String, byte[]> imagesByCandidate = new LinkedHashMap<>();
            var eligibleImages=result.candidates().stream().filter(c->!targetConditionsApply||persistedTarget.accepts(c))
                .filter(c->!seenCandidateCodes.contains(c.candidateCode())&&(preferenceInputs==null||!preferenceInputs.excludedForUser(userId).contains(c.candidateCode()))).toList();
            com.example.ykdsummer.fashion.application.FashionPipelineProgress.stage("CHECKING_IMAGES");long imageStarted=System.nanoTime();
            var delivered=com.example.ykdsummer.fashion.application.BoundedCandidateImageReads.read(eligibleImages,candidates::image,stylingRecommendations==null?safeLimit:20,12_000,(batch,bytes)->{
                var preview=batch.stream().map(c->com.example.ykdsummer.fashion.application.FashionCandidatePreview.image(c,bytes.get(c.candidateCode()))).flatMap(java.util.Optional::stream).toList();
                com.example.ykdsummer.fashion.application.FashionPipelineProgress.preview(preview);
            });
            withImages.addAll(delivered.candidates());imagesByCandidate.putAll(delivered.bytes());
            com.example.ykdsummer.ai.orchestration.PipelineDiagnostics.record("TEMPORARY_CANDIDATE_DELIVERY",Map.of(
                "hardMatched",result.hardMatched(),"qualified",result.candidates().size(),"eligible",eligibleImages.size(),
                "attempted",delivered.attempted(),"delivered",withImages.size(),"budgetLimited",delivered.budgetLimited(),
                "reason",deliveryReason(result.hardMatched(),eligibleImages.size(),delivered.attempted(),withImages.size(),delivered.budgetLimited(),result.structuredBudgetLimited())));
            log.info("Temporary candidate image delivery completed, attempted={}, delivered={}, budgetLimited={}, durationMs={}",delivered.attempted(),withImages.size(),delivered.budgetLimited(),(System.nanoTime()-imageStarted)/1_000_000);
            if(targetConditionsApply)withImages.sort(java.util.Comparator.comparingDouble(
                    (FashionExternalCandidate c)->persistedTarget.preferenceBonus(c)).reversed());
            if(stylingRecommendations!=null&&!withImages.isEmpty()) {
                var scope=com.example.ykdsummer.fashion.application.RecommendationPreferenceContext.current();
                String requestId=scope==null?AgentTurnContextHolder.current().map(t->t.traceId()).orElse("temporary-query"):scope.requestId();
                long stylingStarted=System.nanoTime();com.example.ykdsummer.fashion.application.FashionPipelineProgress.stage("STYLING");
                withImages=new ArrayList<>(stylingRecommendations.rank(userId,requestId,"TEMPORARY_IMAGE",
                    category,com.example.ykdsummer.fashion.application.VisualRecommendationContext.occasion(),constraints,retained,
                    withImages,withImages.stream().limit(safeLimit).toList(),seenCandidateCodes,Set.of(),safeLimit));
                log.info("Temporary styling comparison completed, durationMs={}",(System.nanoTime()-stylingStarted)/1_000_000);
            }
            String selectionSessionId = "";
            if (!withImages.isEmpty()) {
                java.util.Map<String, com.example.ykdsummer.fashion.application.FashionCandidateRetrievalEvidence>
                        evidenceByCandidate = result.retrievalEvidence().stream()
                        .collect(java.util.stream.Collectors.toMap(
                                com.example.ykdsummer.fashion.application.FashionCandidateRetrievalEvidence::candidateCode,
                                value -> value, (left, right) -> left, java.util.LinkedHashMap::new));
                List<TemporaryGarmentReferenceStore.ExternalCandidate> sessionCandidates = withImages.stream()
                        .map(candidate -> {
                            var evidence = evidenceByCandidate.get(candidate.candidateCode());
                            return new TemporaryGarmentReferenceStore.ExternalCandidate(
                                    candidate.candidateCode(), candidate.displayName(), candidate.categoryCode(),
                                    candidate.subCategoryCode(), candidate.colorPrimary(), candidate.fitCode(),
                                    candidate.patternCode(), candidate.styleTags(), candidate.imageAssetId(),
                                    candidate.imageAssetVersion(),
                                    candidate.approximateColor()?"APPROXIMATE":evidence == null ? "EXACT" : evidence.matchMode(),
                                    candidate.approximateColor()?candidate.colorMatch().difference():evidence == null ? "ACCEPTED" : evidence.filterReason(),candidate.colorMatch());
                        })
                        .toList();
                boolean remembered = references.rememberExternalCandidates(
                        userId, anchor.id(), mode, category,
                        result.query().isBlank() ? semanticQuery : result.query(),
                        effectiveColor, sessionCandidates);
                if (remembered) selectionSessionId = references.currentSessionId(userId).orElse("");
            }
            for (int index = 0; index < withImages.size(); index++) {
                FashionExternalCandidate candidate = withImages.get(index);
                byte[] bytes = imagesByCandidate.get(candidate.candidateCode());
                if (bytes == null || bytes.length == 0) continue;
                int ordinal = index + 1;
                if (selectionSessionId.isBlank()) {
                    artifacts.add(AiArtifact.image(bytes, candidate.displayLabel(),
                            candidate.imageAssetId(), candidate.imageAssetVersion()));
                } else {
                    artifacts.add(AiArtifact.selectableImage(bytes, candidate.displayLabel(),
                            candidate.imageAssetId(), candidate.imageAssetVersion(), ordinal,
                            AiArtifact.SelectionAction.temporaryExternalCandidate(
                                    selectionSessionId, candidate.candidateCode(), ordinal)));
                }
            }
            if (withImages.isEmpty()) {
                log.info("Temporary garment retrieval returned no deliverable candidates: mode={}, category={}, "
                                + "semanticAvailable={}, semanticHits={}, structuredPoolHits={}, hardMatched={}, "
                                + "criteriaRejected={}, categoryRejected={}, candidateRows={}, candidatesWithImages={}",
                        mode, category, result.semanticAvailable(), result.semanticHits(),
                        result.structuredPoolHits(), result.hardMatched(), result.criteriaRejected(),
                        result.categoryRejected(), result.candidates().size(), withImages.size());
            }
            artifacts.recordEvidence(ToolExecutionEvidence.retrievalCompleted(
                    "search_temporary_garment_candidates", "EXTERNAL_CANDIDATE", withImages.size()));
            String response = describe(withImages, category, result);
            if(withImages.isEmpty())response=emptyDeliveryMessage(deliveryReason(result.hardMatched(),eligibleImages.size(),delivered.attempted(),0,delivered.budgetLimited(),result.structuredBudgetLimited()));
            if(preparationService!=null&&preparationService.status(userId,anchor).filter(s->s.status()==TemporaryGarmentCutoutPreparationService.Status.FAILED).isPresent())response+="\n上传衣物的单品图准备未完成，候选推荐可继续；需要搭配图时再处理。";
            if(targetConditionsApply&&!persistedTarget.value("palette").isBlank())response+="\n已保留你要求的色系，具体颜色可以看候选图片。";
            if(!withImages.isEmpty()&&withImages.size()<safeLimit&&(delivered.budgetLimited()||delivered.attempted()>delivered.candidates().size()))response+="\n部分候选图片暂未读出，原条件已保留，可以重试。";
            else if(!withImages.isEmpty()&&withImages.size()<safeLimit&&!result.structuredBudgetLimited())response+="\n符合当前条件的新款不足"+safeLimit+"件，已按实际数量展示。";
            if (!turnKey.isBlank() && !withImages.isEmpty()) completedTurnSearches.put(turnKey, response);
            trace.toolResult("search_temporary_garment_candidates", response);
            return response;
            }
        } catch (RuntimeException failure) {
            trace.toolFailure("search_temporary_garment_candidates", failure);
            return "临时图片候选检索暂时失败，请稍后重试；没有生成或替换候选图片。";
        }
    }

    private static void addRoundFeedbackPreferences(
            List<com.example.ykdsummer.fashion.domain.FashionUserPreference> target,
            List<TemporaryGarmentReferenceStore.SessionFeedback> feedback
    ) {
        if (target == null || feedback == null || feedback.isEmpty()) return;
        BigDecimal weakWeight = new BigDecimal("0.25");
        BigDecimal confidence = new BigDecimal("0.50");
        Instant now = Instant.now();
        for (TemporaryGarmentReferenceStore.SessionFeedback item : feedback) {
            addRoundPreference(target, "CATEGORY", firstKnown(item.subCategoryCode(), item.categoryCode()),
                    item, weakWeight, confidence, now);
            addRoundPreference(target, "COLOR", item.color(), item, weakWeight, confidence, now);
            addRoundPreference(target, "FIT", item.fit(), item, weakWeight, confidence, now);
            addRoundPreference(target, "PATTERN", item.pattern(), item, weakWeight, confidence, now);
            item.styleTags().stream().limit(3).forEach(style -> addRoundPreference(
                    target, "STYLE", style, item, weakWeight, confidence, now));
        }
    }

    private static void addRoundPreference(
            List<com.example.ykdsummer.fashion.domain.FashionUserPreference> target,
            String dimension, String value, TemporaryGarmentReferenceStore.SessionFeedback evidence,
            BigDecimal weight, BigDecimal confidence, Instant now
    ) {
        if (value == null || value.isBlank() || "UNKNOWN".equalsIgnoreCase(value)
                || "UNSPECIFIED".equalsIgnoreCase(value)) return;
        target.add(new com.example.ykdsummer.fashion.domain.FashionUserPreference(0, dimension, value,
                "NEGATIVE", weight, confidence, "CURRENT_CONVERSATION_FEEDBACK",
                "不喜欢候选:" + evidence.displayName(), now, now));
    }

    private static String firstKnown(String preferred, String fallback) {
        return preferred == null || preferred.isBlank() || "UNKNOWN".equalsIgnoreCase(preferred)
                ? fallback : preferred;
    }

    private String currentUser() {
        String userId = AgentSessionContext.currentUserId();
        if (userId != null && !userId.isBlank() && !"anonymous".equalsIgnoreCase(userId)) return userId;
        userId = artifacts.userId();
        return userId == null || "unknown".equalsIgnoreCase(userId) ? "" : userId;
    }

    private static String normalizedAnchorCategory(String value) {
        return switch (safe(value).toUpperCase(Locale.ROOT)) {
            case "TOP" -> "TOP";
            case "BOTTOM" -> "BOTTOM";
            case "OUTERWEAR" -> "OUTERWEAR";
            case "ONE_PIECE" -> "ONE_PIECE";
            case "SHOES" -> "SHOES";
            case "BAG" -> "BAG";
            case "ACCESSORY" -> "ACCESSORY";
            default -> "";
        };
    }

    private static String normalizedTargetCategory(String value) {
        String category = FashionAttributeNormalizer.token(value);
        return Set.of("TOP", "T_SHIRT", "SHIRT", "BLOUSE", "KNITWEAR", "SWEATER", "POLO",
                        "POLO_SHIRT", "KNIT_TOP", "CARDIGAN", "HOODIE", "SWEATSHIRT", "VEST",
                        "TANK_TOP", "CAMISOLE", "OVERSHIRT", "OTHER_TOP", "UNKNOWN_TOP",
                        "BOTTOM", "PANTS", "SHORTS", "DENIM_SHORTS", "JEANS", "STRAIGHT_PANTS",
                        "SKIRT", "CASUAL_PANTS", "CARGO_PANTS", "TROUSERS", "SWEATPANTS",
                        "LEGGINGS", "OTHER_BOTTOM", "UNKNOWN_BOTTOM", "ONE_PIECE", "DRESS",
                        "OUTERWEAR", "JACKET", "DENIM_JACKET", "LEATHER_JACKET", "BLAZER",
                        "TRENCH_COAT", "COAT", "DOWN_JACKET", "PUFFER_JACKET", "WINDBREAKER",
                        "OTHER_OUTERWEAR", "UNKNOWN_OUTERWEAR", "SHOES", "SNEAKERS", "LOAFERS",
                        "BAG", "ACCESSORY")
                .contains(category) ? category : "";
    }

    private static String colorCode(String value) {
        return switch (safe(value).toUpperCase(Locale.ROOT)) {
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
            default -> com.example.ykdsummer.fashion.domain.FashionColorTaxonomy.recognized(value)?com.example.ykdsummer.fashion.domain.FashionColorTaxonomy.label(value):"";
        };
    }

    private static String buildSemanticQuery(String mode, String anchor, String userQuery) {
        String cleanAnchor = safe(anchor);
        String cleanUser = safe(userQuery);
        String relation = mode.equals("COMPANION") ? "搭配参考单品：" : "相似单品参考：";
        if (cleanAnchor.isBlank()) return cleanUser.isBlank() ? relation.strip() : cleanUser;
        if (cleanUser.isBlank()) return relation + cleanAnchor;
        return relation + cleanAnchor + "；用户检索要求：" + cleanUser;
    }

    static String deliveryReason(int hardMatched,int eligible,int attempted,int delivered,boolean imageLimited,boolean scanLimited) {
        if(delivered>0)return "DELIVERED";
        if(attempted>0)return "IMAGE_READ_FAILED";
        if(eligible>0)return imageLimited?"IMAGE_BUDGET_EXHAUSTED":"IMAGE_NOT_ATTEMPTED";
        if(hardMatched>0)return "FILTERED_BEFORE_IMAGE_READ";
        return scanLimited?"CATALOG_SCAN_INCOMPLETE":"NO_MATCHING_METADATA";
    }
    static String emptyDeliveryMessage(String reason) {
        return switch(reason) {
            case "FILTERED_BEFORE_IMAGE_READ" -> "查到了下一级候选，但按当前条件、偏好和已展示记录筛选后没有剩余。尚未读取候选图片，不能据此判断照片无法读取。";
            case "IMAGE_READ_FAILED" -> "有符合条件的候选，但商品图片暂时读取失败。原条件已保留，可以重试。";
            case "IMAGE_BUDGET_EXHAUSTED", "IMAGE_NOT_ATTEMPTED" -> "有符合条件的候选，本次尚未完成图片读取。原条件已保留，可以重试。";
            case "CATALOG_SCAN_INCOMPLETE" -> "本次只检查了部分目录，暂未找到符合条件的新款，可以按原条件继续查找。";
            default -> "当前目录暂未找到符合这些条件的新款，原条件没有放宽。";
        };
    }
    private static String describe(
            List<FashionExternalCandidate> found, String category, FashionDatasetSearchResult diagnostics
    ) {
        if (found.isEmpty()) {
            if(diagnostics!=null&&diagnostics.structuredBudgetLimited())return "本次只检查了部分目录，暂未找到满足条件且图片可用的新候选；不能据此判断整个目录没有合适款式。条件尚未放宽，可以继续查找或调整条件。";
            String conditions = diagnostics == null || diagnostics.criteriaSummary().isBlank()
                    ? "" : "本次类别及明确条件均未放宽。";
            return "已在平台导入的服装图片数据集中检索，但本次暂未找到同时满足条件、未展示且带有可用真实图片的候选。"
                    + conditions + "没有用生成图或不符合条件的图片补足。";
        }
        StringBuilder response = new StringBuilder("已从平台导入的服装图片数据集中找到 ")
                .append(found.size()).append(" 个").append(categoryLabel(category)).append("图片候选；这些不是实时在售商品，")
                .append("不含价格、库存或购买链接，图片已随消息附上：\n");
        for (int index = 0; index < found.size(); index++) {
            FashionExternalCandidate item = found.get(index);
            response.append("- 候选").append(index + 1).append("：").append(item.displayLabel())
                    .append("，").append(subCategoryLabel(item.subCategoryCode()));
            String color = colorLabel(item.colorPrimary());
            if (!color.isBlank()) response.append("，").append(color);
            response.append('\n');
        }
        return response.toString().strip();
    }

    private static String categoryLabel(String category) {
        return switch (category) {
            case "TOP", "T_SHIRT", "SHIRT", "KNITWEAR" -> "上衣";
            case "BOTTOM", "PANTS", "SHORTS", "DENIM_SHORTS", "JEANS", "CASUAL_PANTS",
                    "CARGO_PANTS", "TROUSERS", "SWEATPANTS", "SKIRT" -> "下装";
            case "OUTERWEAR", "JACKET", "COAT" -> "外套";
            case "ONE_PIECE", "DRESS" -> "连衣裙";
            case "SHOES", "SNEAKERS", "LOAFERS" -> "鞋";
            case "BAG" -> "包";
            case "ACCESSORY" -> "配饰";
            default -> "服装";
        };
    }

    private static String subCategoryLabel(String category) {
        return switch (safe(category).toUpperCase(Locale.ROOT)) {
            case "T_SHIRT" -> "T恤";
            case "SHIRT" -> "衬衫";
            case "BLOUSE" -> "女式衬衫";
            case "KNITWEAR", "KNIT_TOP" -> "针织上衣";
            case "CARDIGAN" -> "开衫";
            case "POLO", "POLO_SHIRT" -> "Polo衫";
            case "JEANS" -> "牛仔裤";
            case "SHORTS" -> "短裤";
            case "DENIM_SHORTS" -> "牛仔短裤";
            case "CASUAL_PANTS" -> "休闲裤";
            case "CARGO_PANTS" -> "工装裤";
            case "TROUSERS" -> "西裤";
            case "SWEATPANTS" -> "运动裤";
            case "SKIRT" -> "半身裙";
            case "JACKET" -> "夹克";
            case "COAT" -> "大衣";
            case "DRESS" -> "连衣裙";
            case "SNEAKERS" -> "运动鞋";
            case "LOAFERS" -> "乐福鞋";
            default -> "单品";
        };
    }

    private static String colorLabel(String color) {
        return switch (safe(color).toUpperCase(Locale.ROOT)) {
            case "BLACK" -> "黑色";
            case "WHITE" -> "白色";
            case "OFF_WHITE" -> "米白色";
            case "GRAY", "GREY" -> "灰色";
            case "DARK_GRAY" -> "深灰色";
            case "LIGHT_GRAY" -> "浅灰色";
            case "CHARCOAL" -> "炭灰色";
            case "BLUE" -> "蓝色";
            case "SKY_BLUE" -> "天蓝色";
            case "DARK_BLUE" -> "深蓝色";
            case "BLUE_GRAY" -> "蓝灰色";
            case "NAVY" -> "藏青色";
            case "BROWN" -> "棕色";
            case "KHAKI" -> "卡其色";
            case "BEIGE" -> "米色";
            case "OLIVE" -> "橄榄绿";
            case "RED" -> "红色";
            case "ORANGE" -> "橙色";
            case "YELLOW" -> "黄色";
            case "GREEN" -> "绿色";
            case "PURPLE" -> "紫色";
            case "PINK" -> "粉色";
            case "MULTICOLOR" -> "多色";
            default -> com.example.ykdsummer.fashion.domain.FashionColorTaxonomy.label(safe(color));
        };
    }

    private static LinkedHashSet<String> clean(List<String> values) {
        LinkedHashSet<String> result = new LinkedHashSet<>();
        if (values == null) return result;
        for (String value : values) {
            String item = safe(value);
            if (!item.isBlank()) result.add(item);
        }
        return result;
    }

    private static String safe(String value) {
        return value == null ? "" : value.replace('\u0000', ' ').strip();
    }
}
