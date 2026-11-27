package com.example.ykdsummer.fashion.tool;

import com.example.ykdsummer.ai.service.AiTraceLogger;
import com.example.ykdsummer.ai.tool.AiTool;
import com.example.ykdsummer.ai.tool.ToolArtifactCollector;
import com.example.ykdsummer.ai.model.AiArtifact;
import com.example.ykdsummer.ai.model.ToolExecutionEvidence;
import com.example.ykdsummer.fashion.application.FashionDatasetCandidateService;
import com.example.ykdsummer.fashion.application.FashionDatasetSearchResult;
import com.example.ykdsummer.fashion.application.FashionCandidateRetrievalEvidence;
import com.example.ykdsummer.fashion.application.FashionCatalogService;
import com.example.ykdsummer.fashion.application.FashionExternalSelectionStore;
import com.example.ykdsummer.fashion.application.FashionQueryRefinementService;
import com.example.ykdsummer.fashion.application.FashionSearchContext;
import com.example.ykdsummer.fashion.application.FashionSearchContextStore;
import com.example.ykdsummer.fashion.application.FashionSearchScopeResolver;
import com.example.ykdsummer.fashion.domain.FashionExternalCandidate;
import com.example.ykdsummer.fashion.domain.FashionProduct;
import com.example.ykdsummer.fashion.domain.FashionProductSearch;
import com.example.ykdsummer.fashion.domain.FashionQueryConflict;
import com.example.ykdsummer.fashion.domain.FashionQueryPredicate;
import com.example.ykdsummer.fashion.domain.FashionSearchScope;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.stereotype.Component;

/** Agent-facing read-only catalog search. The model cannot change product inventory or prices. */
@Component
@ConditionalOnBean(FashionCatalogService.class)
public class FashionCatalogTools implements AiTool {
    private com.example.ykdsummer.fashion.application.FashionRecommendationPreferences recommendationPreferences;
    @Autowired(required = false)
    void setRecommendationPreferences(com.example.ykdsummer.fashion.application.FashionRecommendationPreferences value) {
        this.recommendationPreferences = value;
    }
    private final FashionCatalogService catalog;
    private final FashionDatasetCandidateService datasetCandidates;
    private final ToolArtifactCollector artifacts;
    private final AiTraceLogger trace;
    private final FashionSearchScopeResolver scopeResolver;
    private final FashionSearchContextStore searchContexts;
    private final FashionQueryRefinementService queryRefinement;
    private final boolean productSearchEnabled;
    private final FashionExternalSelectionStore externalSelections;

    @Autowired
    public FashionCatalogTools(FashionCatalogService catalog, ObjectProvider<FashionDatasetCandidateService> datasetCandidates,
            ToolArtifactCollector artifacts, AiTraceLogger trace, FashionSearchScopeResolver scopeResolver,
            FashionSearchContextStore searchContexts, FashionQueryRefinementService queryRefinement,
            @Value("${app.fashion.catalog.product-search-enabled:false}") boolean productSearchEnabled,
            ObjectProvider<FashionExternalSelectionStore> externalSelections) {
        this(catalog, datasetCandidates.getIfAvailable(), artifacts, trace, scopeResolver, searchContexts,
                queryRefinement, productSearchEnabled, externalSelections.getIfAvailable());
    }

    public FashionCatalogTools(FashionCatalogService catalog, FashionDatasetCandidateService datasetCandidates,
            ToolArtifactCollector artifacts, AiTraceLogger trace) {
        this(catalog, datasetCandidates, artifacts, trace, new FashionSearchScopeResolver(), true);
    }

    public FashionCatalogTools(FashionCatalogService catalog, FashionDatasetCandidateService datasetCandidates,
            ToolArtifactCollector artifacts, AiTraceLogger trace, FashionSearchScopeResolver scopeResolver) {
        this(catalog, datasetCandidates, artifacts, trace, scopeResolver,
                new FashionSearchContextStore(), new FashionQueryRefinementService(), true);
    }

    public FashionCatalogTools(FashionCatalogService catalog, FashionDatasetCandidateService datasetCandidates,
            ToolArtifactCollector artifacts, AiTraceLogger trace, FashionSearchScopeResolver scopeResolver,
            boolean productSearchEnabled) {
        this(catalog, datasetCandidates, artifacts, trace, scopeResolver,
                new FashionSearchContextStore(), new FashionQueryRefinementService(), productSearchEnabled);
    }

    public FashionCatalogTools(FashionCatalogService catalog, FashionDatasetCandidateService datasetCandidates,
            ToolArtifactCollector artifacts, AiTraceLogger trace, FashionSearchScopeResolver scopeResolver,
            FashionSearchContextStore searchContexts, FashionQueryRefinementService queryRefinement,
            boolean productSearchEnabled) {
        this(catalog, datasetCandidates, artifacts, trace, scopeResolver, searchContexts,
                queryRefinement, productSearchEnabled, null);
    }

    FashionCatalogTools(FashionCatalogService catalog, FashionDatasetCandidateService datasetCandidates,
            ToolArtifactCollector artifacts, AiTraceLogger trace, FashionSearchScopeResolver scopeResolver,
            FashionSearchContextStore searchContexts, FashionQueryRefinementService queryRefinement,
            boolean productSearchEnabled, FashionExternalSelectionStore externalSelections) {
        this.catalog = catalog;
        this.datasetCandidates = datasetCandidates;
        this.artifacts = artifacts;
        this.trace = trace;
        this.scopeResolver = scopeResolver;
        this.searchContexts = searchContexts;
        this.queryRefinement = queryRefinement;
        this.productSearchEnabled = productSearchEnabled;
        this.externalSelections = externalSelections;
    }

    /** Compatibility constructor for callers that only enable the structured catalog. */
    public FashionCatalogTools(FashionCatalogService catalog, AiTraceLogger trace) {
        this(catalog, (FashionDatasetCandidateService) null, new ToolArtifactCollector(), trace,
                new FashionSearchScopeResolver(), true);
    }

    @Tool(name = "search_fashion_products", description = "当用户明确要找外部衣服、购买候选或补齐衣橱缺口时调用。"
            + "调用时必须传 sourceScope=EXTERNAL_CANDIDATE；如果用户只说‘找衣服’而未说明来源，先询问用户。"
            + "当前阶段优先从已导入的纯净服装图片数据集召回外部视觉候选，并附带匹配单品图；这些候选不是实时电商商品，"
            + "没有价格、库存或购买链接，禁止把它们说成已在售。真实商品目录只有显式启用后才会参与搜索。"
            + "不能编造商品、价格、库存或图片；最终搭配理由仍需结合用户衣橱、天气和场合。")
    public String searchFashionProducts(
            @ToolParam(required = false, description = "可选类目，例如 T_SHIRT、SHIRT、PANTS、SHORTS、JACKET、JEANS、SNEAKERS、LOAFERS、BAG；也可用中文。") String categoryCode,
            @ToolParam(required = false, description = "可选关键词，匹配商品名称、品牌或描述。") String keyword,
            @ToolParam(required = false, description = "可选主色，例如 黑色、白色、藏青色。") String color,
            @ToolParam(required = false, description = "可选风格标签，例如 简约、通勤、休闲、工装。") String styleTag,
            @ToolParam(required = false, description = "可选季节标签，例如 夏季、春秋、秋冬、四季。") String seasonTag,
            @ToolParam(required = false, description = "可选场合标签，例如 通勤、面试、约会、日常、出行。") String occasionTag,
            @ToolParam(required = false, description = "可选版型，例如 宽松、修身、直筒；外部图片候选会使用它过滤。") String fitCode,
            @ToolParam(required = false, description = "可选最低价格，单位人民币；仅对已接入价格的商品目录有效，当前图片数据集候选忽略此条件。") BigDecimal minPrice,
            @ToolParam(required = false, description = "可选最高价格，单位人民币；仅对已接入价格的商品目录有效，当前图片数据集候选忽略此条件。") BigDecimal maxPrice,
            @ToolParam(required = false, description = "最多返回多少个候选，1 到 12；默认 6。") Integer limit,
            @ToolParam(required = true, description = "固定传 EXTERNAL_CANDIDATE；不能用 PERSONAL_WARDROBE 代替。") String sourceScope
    ) {
        String scopeError = scopeResolver.require(FashionSearchScope.EXTERNAL_CANDIDATE, sourceScope);
        if (!scopeError.isBlank()) return scopeError;
        String userId = currentUser();
        String category = normalizeCategory(categoryCode);
        int safeLimit = limit == null ? 6 : Math.max(1, Math.min(limit, 12));
        FashionSearchContext requested = new FashionSearchContext(
                FashionSearchScope.EXTERNAL_CANDIDATE, keyword, keyword, category, color,
                styleTag == null ? List.of() : List.of(styleTag), fitCode, "",
                seasonTag == null ? List.of() : List.of(seasonTag),
                occasionTag == null ? List.of() : List.of(occasionTag), "", safeLimit);
        FashionSearchContext effective = queryRefinement.merge(
                searchContexts.last(userId).orElse(null), requested);
        if (effective.scope() != FashionSearchScope.EXTERNAL_CANDIDATE) {
            return scopeResolver.require(FashionSearchScope.EXTERNAL_CANDIDATE, effective.scope().code());
        }
        category = effective.categoryCode();
        keyword = effective.keyword();
        color = effective.color();
        styleTag = effective.styleTags().isEmpty() ? null : effective.styleTags().getFirst();
        fitCode = effective.fitCode();
        seasonTag = effective.seasonTags().isEmpty() ? null : effective.seasonTags().getFirst();
        occasionTag = effective.occasionTags().isEmpty() ? null : effective.occasionTags().getFirst();
        safeLimit = effective.limit() > 0 ? effective.limit() : safeLimit;
        trace.toolCall("search_fashion_products", "category=" + category + ", style=" + safe(styleTag)
                + ", occasion=" + safe(occasionTag) + ", limit=" + safeLimit);
        try {
            var preferenceValues=recommendationPreferences==null?List.<com.example.ykdsummer.fashion.domain.FashionUserPreference>of()
                    :recommendationPreferences.forUser(userId);
            var excludedCandidates=recommendationPreferences==null?java.util.Set.<String>of():recommendationPreferences.excludedForUser(userId);
            FashionProductSearch request = new FashionProductSearch(
                    keyword, category, color, styleTag, seasonTag, occasionTag, fitCode, minPrice, maxPrice,
                    excludedCandidates.isEmpty()?safeLimit:20,
                    effective.exclusions(), effective.allowedRelaxations());
            FashionDatasetSearchResult externalDiagnostics = null;
            List<FashionExternalCandidate> external;
            if (datasetCandidates == null) {
                external = List.of();
            } else {
                externalDiagnostics = recommendationPreferences == null ? datasetCandidates.searchWithDiagnostics(request)
                        : datasetCandidates.searchWithSemanticQuery(request, null, preferenceValues);
                // Keep older adapters and focused tests compatible while the
                // real service exposes the richer diagnostic result.
                external = externalDiagnostics == null
                        ? datasetCandidates.search(request) : externalDiagnostics.candidates();
                external = external.stream().filter(c -> !excludedCandidates.contains(c.candidateCode())).limit(safeLimit).toList();
            }
            boolean requiresClarification = externalDiagnostics != null
                    && externalDiagnostics.requiresClarification();
            if (requiresClarification) external = List.of();
            if (!requiresClarification) addImages(userId, external);
            List<FashionProduct> products = !requiresClarification && productSearchEnabled
                    ? catalog.searchActiveProducts(request) : List.of();
            if (!requiresClarification) {
                searchContexts.remember(userId, effective);
                artifacts.recordEvidence(ToolExecutionEvidence.retrievalCompleted(
                        "search_fashion_products", "EXTERNAL_CANDIDATE", external.size() + products.size()));
            }
            String result = describe(external, products, productSearchEnabled,
                    minPrice != null || maxPrice != null, safeLimit, externalDiagnostics);
            trace.toolResult("search_fashion_products", result);
            return result;
        } catch (IllegalArgumentException failure) {
            trace.toolFailure("search_fashion_products", failure);
            return "商品检索条件无效：请检查价格范围和类目后再试。";
        } catch (RuntimeException failure) {
            trace.toolFailure("search_fashion_products", failure);
            return "商品橱窗暂时无法查询，请稍后再试。";
        }
    }

    private void addImages(String userId, List<FashionExternalCandidate> candidates) {
        if (datasetCandidates == null || candidates == null) return;
        List<RenderedCandidate> rendered = new ArrayList<>();
        for (FashionExternalCandidate candidate : candidates) {
            datasetCandidates.image(candidate).ifPresent(bytes -> rendered.add(
                    new RenderedCandidate(candidate, bytes, rendered.size() + 1)));
        }
        if (rendered.isEmpty()) return;

        String recommendationId = UUID.randomUUID().toString();
        FashionExternalSelectionStore selectionStore = externalSelections;
        trace.toolCall("catalog_candidate_binding", "selectionStoreReady=" + (selectionStore != null)
                + ", userScopeReady=" + (userId != null && !userId.isBlank()));
        if (selectionStore != null && userId != null && !userId.isBlank()) {
            selectionStore.openRecommendation(userId, recommendationId, "", rendered.stream()
                    .map(candidate -> new FashionExternalSelectionStore.RecommendationOption(
                            candidate.rank(), candidate.candidate().candidateCode()))
                    .toList());
        }
        for (RenderedCandidate option : rendered) {
            FashionExternalCandidate candidate = option.candidate();
            AiArtifact.SelectionAction action = selectionStore == null || userId == null || userId.isBlank()
                    ? null : AiArtifact.SelectionAction.catalogCandidate(
                            recommendationId, candidate.candidateCode(), option.rank());
            artifacts.add(AiArtifact.selectableImage(option.bytes(), candidate.displayLabel(),
                    candidate.imageAssetId(), candidate.imageAssetVersion(), option.rank(), action));
        }
        long actionCount = rendered.stream().filter(option -> selectionStore != null
                && userId != null && !userId.isBlank()).count();
        trace.toolCall("catalog_candidate_binding_result", "rendered=" + rendered.size()
                + ", actionsCreated=" + actionCount);
    }

    private record RenderedCandidate(FashionExternalCandidate candidate, byte[] bytes, int rank) { }

    private String currentUser() {
        String userId = artifacts.userId();
        return userId == null || userId.isBlank() || "unknown".equalsIgnoreCase(userId) ? "" : userId;
    }

    private static String describe(List<FashionExternalCandidate> external, List<FashionProduct> products,
            boolean productSearchEnabled, boolean priceFilterRequested,
            int requestedLimit, FashionDatasetSearchResult diagnostics) {
        if (diagnostics != null && diagnostics.requiresClarification()) {
            return clarificationRequest(diagnostics.conflicts());
        }
        boolean hasExternal = external != null && !external.isEmpty();
        boolean hasProducts = products != null && !products.isEmpty();
        StringBuilder result = new StringBuilder();
        if (!hasExternal && !hasProducts) {
            if(diagnostics!=null&&diagnostics.structuredBudgetLimited())
                result.append("本次检索达到处理预算，暂未找到合格候选，但尚未查遍图片库。保留当前条件，可继续查询或由用户确认调整条件；不能说库里没有，也不能自动放宽。");
            else result.append("当前外部图片数据集和商品目录都没有符合条件的候选。不要编造商品；可放宽条件或优先使用用户现有衣橱。");
                if (diagnostics != null && !diagnostics.criteriaSummary().isBlank()) {
                    result.append("\n本次精确条件：").append(diagnostics.criteriaSummary())
                            .append("。系统没有用相近类别或违反排除条件的衣服凑数。");
                if (!diagnostics.semanticAvailable() && diagnostics.semanticHits() == 0 && !diagnostics.structuredBudgetLimited()) {
                    result.append("当前语义检索暂不可用，已完成结构化条件检查。");
                }
                if (diagnostics.appliedRelaxations().isEmpty()) {
                    result.append("如需继续，可明确允许放宽颜色或版型；类别、材质、长度和‘不要’条件不会自动放宽。");
                } else {
                    result.append("本次已按你明确允许的 ")
                            .append(String.join("、", diagnostics.appliedRelaxations()))
                            .append(" 放宽，但仍没有可返回候选；类别、材质、长度和‘不要’条件没有放宽。");
                }
            }
        }
        if (hasExternal) {
            result.append("外部图片候选（来自已导入数据集；不是实时电商商品，不含价格、库存和购买链接）：\n");
            for (FashionExternalCandidate candidate : external) {
                result.append("- [").append(candidate.candidateCode()).append("] ").append(candidate.displayLabel())
                        .append("，类目 ").append(candidate.subCategoryCode());
                String matchMode = matchMode(candidate, diagnostics);
                if (matchMode.startsWith("RELAXED_")) result.append("（相近候选 ").append(matchMode).append("）");
                if (!safe(candidate.colorPrimary()).isBlank()) result.append("，").append(candidate.colorPrimary());
                if (!candidate.styleTags().isEmpty()) result.append("，风格 ").append(String.join("、", candidate.styleTags()));
                if (!safe(candidate.fitCode()).isBlank()) result.append("，版型 ").append(candidate.fitCode());
                if (!safe(candidate.patternCode()).isBlank()) result.append("，图案 ").append(candidate.patternCode());
                if (!candidate.seasonTags().isEmpty()) result.append("，季节 ").append(String.join("、", candidate.seasonTags()));
                if (!candidate.occasionTags().isEmpty()) result.append("，场景 ").append(String.join("、", candidate.occasionTags()));
                result.append("；公共套装中的第 ").append(candidate.sourceItemIndex())
                        .append(" 个单品切图，不代表整套服装名称\n");
            }
            int relaxedCount = diagnostics == null ? 0 : diagnostics.relaxedMatched();
            int approximateCount=(int)external.stream().filter(FashionExternalCandidate::approximateColor).count();
            int exactCount = Math.max(0, external.size() - relaxedCount-approximateCount);
            result.append("共返回 ").append(exactCount)
                    .append(" 条满足精确条件的外部图片候选");
            if (relaxedCount > 0) {
                result.append("，另有 ").append(relaxedCount).append(" 条明确授权的相近候选");
            }
            if(approximateCount>0)result.append("，另补充 ").append(approximateCount).append(" 条近似色候选，逐件标明与目标颜色的差别，不计为准确颜色匹配");
            result.append("；系统不会用违反硬条件的候选凑数。\n");
            if (external.size() < requestedLimit) {
                result.append("当前符合条件的候选数量有限（请求 ").append(requestedLimit)
                        .append(" 条，实际返回 ").append(external.size())
                        .append(" 条），未匹配到的部分不会用错误类别或违反排除条件的衣服补齐。\n");
            }
            result
                    .append("已附带匹配的外部候选单品图；如需真实购买链接，后续再接入合法商品源。\n");
            if (diagnostics != null && diagnostics.relaxedMatched() > 0) {
                result.append("其中 ").append(diagnostics.relaxedMatched())
                        .append(" 条是你明确允许后的放宽候选（仅放宽")
                        .append(String.join("、", diagnostics.appliedRelaxations()))
                        .append("），已与精确候选区分；类别、材质、长度、来源和排除条件仍未放宽。\n");
            }
        }
        if (hasProducts) result.append(describeCatalog(products));
        if (priceFilterRequested && !productSearchEnabled) {
            result.append("\n注意：当前处于图片候选模式，价格条件暂未生效；候选没有价格、库存或购买链接。");
        } else if (priceFilterRequested && hasExternal) {
            result.append("\n注意：价格条件仅用于已接入的商品目录，不用于外部图片候选。");
        }
        return result.toString().strip();
    }

    private static String clarificationRequest(List<FashionQueryConflict> conflicts) {
        FashionQueryConflict conflict = conflicts.getFirst();
        String attribute = attributeLabel(conflict.attribute());
        List<String> values = conflict.values().stream().map(FashionCatalogTools::valueLabel).distinct().toList();
        String details = values.isEmpty() ? "" : "（涉及：" + String.join("、", values) + "）";
        return "你的检索条件存在冲突，暂时无法确定" + attribute + details
                + "。请明确要保留哪个条件，例如说清楚‘要’或‘不要’。"
                + "在你澄清前，系统不会执行外部候选检索，也不会返回或编造衣服。";
    }

    private static String attributeLabel(FashionQueryPredicate.Attribute attribute) {
        return switch (attribute) {
            case CATEGORY -> "服装类目";
            case COLOR -> "颜色";
            case STYLE -> "风格";
            case FIT -> "版型";
            case PATTERN -> "图案";
            case SILHOUETTE -> "廓形";
            case LENGTH -> "衣长";
            case MATERIAL -> "材质";
            case SLEEVE -> "袖长";
            case COLLAR -> "领型";
            case CLOSURE -> "开合方式";
            case LEG_SHAPE -> "裤型";
            case THICKNESS -> "厚薄程度";
            case BREATHABILITY -> "透气性";
        };
    }

    private static String valueLabel(String value) {
        return switch (safe(value).toUpperCase(Locale.ROOT)) {
            case "LONG_SLEEVE" -> "长袖";
            case "SHORT_SLEEVE" -> "短袖";
            case "SLEEVELESS" -> "无袖";
            case "HOODED" -> "连帽";
            case "SOLID" -> "纯色";
            case "PRINT" -> "印花";
            case "CHECKED", "PLAID" -> "格纹";
            case "STRIPED" -> "条纹";
            case "CAMOUFLAGE" -> "迷彩";
            default -> safe(value);
        };
    }

    private static String matchMode(FashionExternalCandidate candidate,
            FashionDatasetSearchResult diagnostics) {
        if (candidate == null || diagnostics == null) return "EXACT";
        return diagnostics.retrievalEvidence().stream()
                .filter(evidence -> evidence.candidateCode().equals(candidate.candidateCode()))
                .map(FashionCandidateRetrievalEvidence::matchMode)
                .findFirst().orElse("EXACT");
    }

    private static String describeCatalog(List<FashionProduct> products) {
        StringBuilder result = new StringBuilder("已接入商品目录候选：\n");
        for (FashionProduct product : products) {
            result.append("- [").append(product.productCode()).append("] ").append(product.title())
                    .append("，¥").append(product.price().stripTrailingZeros().toPlainString());
            if (!safe(product.brand()).isBlank()) result.append("，品牌 ").append(product.brand());
            result.append("，类目 ").append(product.subCategoryCode());
            if (!safe(product.colorPrimary()).isBlank()) result.append("，").append(product.colorPrimary());
            if (!product.styleTags().isEmpty()) result.append("，风格 ").append(String.join("、", product.styleTags()));
            if (!product.seasonTags().isEmpty()) result.append("，季节 ").append(String.join("、", product.seasonTags()));
            if (!product.occasionTags().isEmpty()) result.append("，场景 ").append(String.join("、", product.occasionTags()));
            if (!safe(product.sourceUrl()).isBlank()) result.append("，链接 ").append(product.sourceUrl());
            result.append('\n');
        }
        return result.toString().strip();
    }

    private static String normalizeCategory(String input) {
        String raw = safe(input);
        if (raw.isBlank()) return "";
        return switch (raw.toUpperCase(Locale.ROOT)) {
            case "上装", "TOP" -> "TOP";
            case "T恤", "短袖", "T_SHIRT" -> "T_SHIRT";
            case "衬衫", "SHIRT" -> "SHIRT";
            case "针织衫", "毛衣", "KNITWEAR" -> "KNITWEAR";
            case "外套", "OUTERWEAR" -> "OUTERWEAR";
            case "夹克", "JACKET" -> "JACKET";
            case "下装", "BOTTOM" -> "BOTTOM";
            case "裤子", "长裤", "宽松裤", "阔腿裤", "PANTS" -> "PANTS";
            case "休闲裤", "CASUAL_PANTS" -> "CASUAL_PANTS";
            case "工装裤", "CARGO_PANTS" -> "CARGO_PANTS";
            case "西裤", "TROUSERS" -> "TROUSERS";
            case "运动裤", "SWEATPANTS" -> "SWEATPANTS";
            case "短裤", "SHORTS" -> "SHORTS";
            case "牛仔短裤", "丹宁短裤", "DENIM_SHORTS" -> "DENIM_SHORTS";
            case "直筒裤", "STRAIGHT_PANTS" -> "STRAIGHT_PANTS";
            case "牛仔裤", "JEANS" -> "JEANS";
            case "鞋", "鞋子", "鞋履", "SHOES" -> "SHOES";
            case "运动鞋", "SNEAKERS" -> "SNEAKERS";
            case "乐福鞋", "LOAFERS" -> "LOAFERS";
            case "包", "包袋", "BAG" -> "BAG";
            default -> raw.toUpperCase(Locale.ROOT);
        };
    }

    private static String safe(String value) { return value == null ? "" : value.replace('\u0000', ' ').strip(); }
}
