package com.example.ykdsummer.fashion.tool;

import com.example.ykdsummer.ai.model.AiArtifact;
import com.example.ykdsummer.ai.model.ToolExecutionEvidence;
import com.example.ykdsummer.ai.orchestration.AgentSessionContext;
import com.example.ykdsummer.ai.service.AiTraceLogger;
import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import com.example.ykdsummer.ai.tool.AiTool;
import com.example.ykdsummer.ai.tool.ToolArtifactCollector;
import com.example.ykdsummer.fashion.application.OutfitRecommendationService;
import com.example.ykdsummer.fashion.application.FashionVisualPreviewService;
import com.example.ykdsummer.fashion.application.FashionQueryRefinementService;
import com.example.ykdsummer.fashion.application.FashionSearchContext;
import com.example.ykdsummer.fashion.application.FashionSearchContextStore;
import com.example.ykdsummer.fashion.application.FashionGarmentAnchorStore;
import com.example.ykdsummer.fashion.application.FashionQuoteReferenceStore;
import com.example.ykdsummer.fashion.application.FashionSelectedOutfitStore;
import com.example.ykdsummer.fashion.application.FashionWardrobeContactSheet;
import com.example.ykdsummer.fashion.application.FashionRoutePlanSemantics;
import com.example.ykdsummer.fashion.domain.FashionSearchScope;
import com.example.ykdsummer.fashion.domain.OutfitRecommendationResult;
import com.example.ykdsummer.fashion.domain.WardrobeItem;
import com.example.ykdsummer.fashion.domain.WardrobeSearchCriteria;
import com.example.ykdsummer.fashion.runtime.FashionWardrobePreviewSelectionStore;
import com.example.ykdsummer.fashion.runtime.FashionWardrobePreviewSelectionStore.Selection;
import com.example.ykdsummer.fashion.persistence.FashionGarmentAnchorRepository.Anchor;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.stereotype.Component;

/** User-visible image previews for the active try-on template and confirmed wardrobe items. */
@Component
@ConditionalOnBean(FashionVisualPreviewService.class)
public class FashionVisualPreviewTools implements AiTool {
    private static final int MAX_PREVIEW_ITEMS = 5 * FashionWardrobeContactSheet.PAGE_SIZE;
    private static final int PAGE_SIZE = FashionWardrobeContactSheet.PAGE_SIZE;
    private final FashionVisualPreviewService previews;
    private final FashionWardrobePreviewSelectionStore selections;
    private final ToolArtifactCollector artifacts;
    private final AiTraceLogger trace;
    private final FashionSearchContextStore searchContexts;
    private final FashionQueryRefinementService queryRefinement;
    private volatile FashionGarmentAnchorStore garmentAnchors;
    private volatile FashionQuoteReferenceStore quoteReferences;
    private volatile FashionSelectedOutfitStore selectedOutfits;
    private volatile OutfitRecommendationService outfitRecommendations;
    private volatile LocalImageAssetStore imageStore;

    public FashionVisualPreviewTools(FashionVisualPreviewService previews, FashionWardrobePreviewSelectionStore selections,
                                     ToolArtifactCollector artifacts, AiTraceLogger trace) {
        this(previews, selections, artifacts, trace, new FashionSearchContextStore(), new FashionQueryRefinementService());
    }

    @Autowired
    public FashionVisualPreviewTools(FashionVisualPreviewService previews, FashionWardrobePreviewSelectionStore selections,
                                     ToolArtifactCollector artifacts, AiTraceLogger trace,
                                     FashionSearchContextStore searchContexts,
                                     FashionQueryRefinementService queryRefinement) {
        this.previews = previews;
        this.selections = selections;
        this.artifacts = artifacts;
        this.trace = trace;
        this.searchContexts = searchContexts;
        this.queryRefinement = queryRefinement;
    }

    @Autowired(required = false)
    void setGarmentAnchors(FashionGarmentAnchorStore garmentAnchors) {
        this.garmentAnchors = garmentAnchors;
    }

    @Autowired(required = false)
    void setQuoteReferences(FashionQuoteReferenceStore quoteReferences) {
        this.quoteReferences = quoteReferences;
    }

    @Autowired(required = false)
    void setSelectedOutfits(FashionSelectedOutfitStore selectedOutfits) {
        this.selectedOutfits = selectedOutfits;
    }

    @Autowired(required = false)
    void setOutfitRecommendations(OutfitRecommendationService outfitRecommendations) {
        this.outfitRecommendations = outfitRecommendations;
    }

    @Autowired(required = false)
    void setImageStore(LocalImageAssetStore imageStore) {
        this.imageStore = imageStore;
    }

    @Tool(name = "show_current_tryon_template", description = "当用户明确要求查看、重新发送或确认当前启用的试衣人物模板照片时调用。"
            + "只会展示当前微信用户当前启用的模板，不展示其他用户图片。")
    public String showCurrentTryonTemplate() {
        String userId = currentUser();
        if (userId == null) return unavailable();
        trace.toolCall("show_current_tryon_template", "current");
        try {
            return previews.currentTemplate(userId).map(preview -> {
                artifacts.add(AiArtifact.image(preview.imageBytes(), "当前试衣模板", preview.assetId(), preview.version()));
                String message = "已把当前启用的试衣模板照片发给你" + named(preview.displayName()) + "。";
                trace.toolResult("show_current_tryon_template", message);
                return message;
            }).orElseGet(() -> {
                String message = "当前还没有可展示的试衣模板。请先上传并保存一张清晰的全身人物照片。";
                trace.toolResult("show_current_tryon_template", message);
                return message;
            });
        } catch (RuntimeException failure) {
            return failed("show_current_tryon_template", failure, "读取当前试衣模板失败，请稍后再试。");
        }
    }

    @Tool(name = "show_wardrobe_items", description = "当用户明确要求看自己的衣橱图片、展示某类衣服或按颜色/风格等条件查看衣物时调用。"
            + "所有非空条件必须同时满足：类目、颜色、风格、版型、图案、季节、场景、材质。"
            + "每页固定 2 x 2，共 4 件；一批最多连续回传 5 页、共 20 件。"
            + "不足 20 件时直接发完；只有确实还有未展示单品时才提示用户换一批。"
            + "用户引用某一页后只需说左上/右上/左下/右下；未引用时可按“第2页右下”选择。"
            + "如果用户说“看刚才推荐的那套、对应的上衣裤子或推荐原图”，必须调用 show_current_recommended_wardrobe_items，"
            + "不能重新按默认分页猜测推荐单品。")
    public String showWardrobeItems(
            @ToolParam(required = false, description = "可选类目，例如 牛仔裤、外套、裤子、鞋，或 JEANS、JACKET、T_SHIRT。") String categoryCode,
            @ToolParam(required = false, description = "可选颜色，例如 深蓝、白色、黑色；匹配主色或次色。") String color,
            @ToolParam(required = false, description = "可选风格标签；多个标签必须同时满足。") List<String> styleTags,
            @ToolParam(required = false, description = "可选版型，例如 宽松、修身、直筒。") String fitCode,
            @ToolParam(required = false, description = "可选图案，例如 纯色、条纹、格纹。") String patternCode,
            @ToolParam(required = false, description = "可选季节标签；多个标签必须同时满足。") List<String> seasonTags,
            @ToolParam(required = false, description = "可选适用场景标签；多个标签必须同时满足。") List<String> occasionTags,
            @ToolParam(required = false, description = "可选材质，例如 棉、牛仔。") String material,
            @ToolParam(required = false, description = "兼容参数；衣柜浏览固定按每批最多 20 件展示。") Integer limit
    ) {
        String userId = currentUser();
        if (userId == null) return unavailable();
        String currentRequest = AgentSessionContext.currentRequest();
        if (referencesCurrentRecommendation(currentRequest)) {
            trace.toolCall("show_wardrobe_items", "route=PINNED_CURRENT_RECOMMENDATION");
            try {
                WardrobeDisplay display = prepareCurrentRecommendationDisplay(userId);
                display.artifacts().forEach(artifacts::add);
                artifacts.recordEvidence(ToolExecutionEvidence.retrievalCompleted(
                        "show_current_recommended_wardrobe_items", "PINNED_RECOMMENDATION_ITEMS",
                        display.artifacts().size()));
                trace.toolResult("show_wardrobe_items", display.message());
                return display.message();
            } catch (RuntimeException failure) {
                return failed("show_wardrobe_items", failure,
                        "最近推荐的真实衣柜单品暂时读取失败，我不会用普通衣柜分页猜测替代。 ");
            }
        }
        int boundedLimit = MAX_PREVIEW_ITEMS;
        FashionSearchContext requested = new FashionSearchContext(
                FashionSearchScope.PERSONAL_WARDROBE,
                AgentSessionContext.currentRequest(),
                AgentSessionContext.currentRequest(),
                categoryCode, color, styleTags, fitCode, patternCode, seasonTags, occasionTags, material,
                boundedLimit);
        FashionSearchContext effective = queryRefinement.merge(
                searchContexts.last(userId).orElse(null), requested);
        WardrobeSearchCriteria criteria = WardrobeSearchCriteria.from(
                effective.categoryCode(), effective.color(), effective.styleTags(), effective.fitCode(),
                effective.patternCode(), effective.seasonTags(), effective.occasionTags(), effective.material(),
                effective.exclusions().categoryCodes().stream().toList(),
                effective.exclusions().colors().stream().toList(),
                effective.exclusions().materials().stream().toList());
        searchContexts.remember(userId, effective);
        trace.toolCall("show_wardrobe_items", "criteria=" + criteria.summary() + ", limit=" + boundedLimit);
        try {
            WardrobeDisplay display = prepareWardrobeDisplay(userId, criteria, boundedLimit,
                    FashionRoutePlanSemantics.requestsReplacement(AgentSessionContext.currentRoutePlan()));
            display.artifacts().forEach(artifacts::add);
            artifacts.recordEvidence(ToolExecutionEvidence.retrievalCompleted(
                    "show_wardrobe_items", "REAL_IMAGE_PREVIEW", display.artifacts().size()));
            trace.toolResult("show_wardrobe_items", display.message());
            return display.message();
        } catch (RuntimeException failure) {
            return failed("show_wardrobe_items", failure, "读取衣橱展示图失败，请稍后再试。");
        }
    }

    /**
     * Shared by the Agent tool and the deterministic chat command guard. The caller receives the same pages that
     * a normal tool invocation would attach, so the WeChat reply layer can send one image or a batch unchanged.
     */
    public WardrobeDisplay prepareWardrobeDisplay(String userId, WardrobeSearchCriteria criteria, int limit) {
        return prepareWardrobeDisplay(userId, criteria, limit, false);
    }

    public WardrobeDisplay prepareWardrobeDisplay(
            String userId, WardrobeSearchCriteria criteria, int limit, boolean replacement
    ) {
        int boundedLimit = Math.max(1, Math.min(limit, MAX_PREVIEW_ITEMS));
        WardrobeSearchCriteria safeCriteria = criteria == null
                ? WardrobeSearchCriteria.from(null, null, null, null, null, null, null, null)
                : criteria;
        int totalMatches = previews.countWardrobeItems(userId, safeCriteria);
        java.util.Set<Long> excluded = replacement ? selections.seenItemIds(userId) : java.util.Set.of();
        List<FashionVisualPreviewService.WardrobePreview> matches = excluded.isEmpty()
                ? previews.wardrobeItems(userId, safeCriteria, boundedLimit)
                : previews.wardrobeItemsExcluding(userId, safeCriteria, excluded, boundedLimit);
        if (matches.isEmpty()) {
            if (replacement && !excluded.isEmpty()) {
                return new WardrobeDisplay(
                        "这一组条件下没有更多不同的衣服了。你可以换个颜色、类别或风格再找。", List.of());
            }
            String message = safeCriteria.hasFilters()
                    ? "衣橱里没有同时符合这些条件的可展示单品：" + safeCriteria.summary() + "。"
                    : "当前衣橱还没有可展示的已确认单品。";
            return new WardrobeDisplay(message, List.of());
        }
        List<FashionVisualPreviewService.WardrobePreview> withImages = matches.stream()
                .filter(FashionVisualPreviewService.WardrobePreview::hasImage).toList();
        if (withImages.isEmpty()) {
            return new WardrobeDisplay("找到了这些衣橱单品，但它们还没有可用的展示图：\n" + describe(matches), List.of());
        }
        List<WardrobeItem> displayed = withImages.stream()
                .map(FashionVisualPreviewService.WardrobePreview::item).toList();
        if (replacement && !excluded.isEmpty()) selections.advance(userId, displayed);
        else selections.replace(userId, displayed);
        int pages = (int) Math.ceil(withImages.size() / (double) PAGE_SIZE);
        List<AiArtifact> displays = new java.util.ArrayList<>(pages);
        for (int pageIndex = 0; pageIndex < pages; pageIndex++) {
            int from = pageIndex * PAGE_SIZE;
            int to = Math.min(from + PAGE_SIZE, withImages.size());
            byte[] display = FashionWardrobeContactSheet.composePage(withImages.subList(from, to).stream()
                    .map(FashionVisualPreviewService.WardrobePreview::imageBytes).toList(), pageIndex + 1);
            selections.recordPageArtifact(userId, pageIndex + 1, display);
            displays.add(AiArtifact.image(display, "衣橱单品展示第" + (pageIndex + 1) + "页", "", 0));
        }
        String message = "这次按当前条件为你展示了 " + withImages.size() + " 件真实衣橱单品，共 " + pages + " 页。";
        int alreadySeen = replacement ? excluded.size() : 0;
        int remaining = Math.max(0, totalMatches - alreadySeen - matches.size());
        if (remaining > 0) {
            message += "当前衣柜共有 " + totalMatches + " 件符合条件的真实单品，本批先展示其中 "
                    + withImages.size() + " 件，后面还有 " + remaining + " 件；想继续可以说“换一批”。"
                    + "之后从衣柜推荐时仍会检索全部 " + totalMatches + " 件。";
        } else {
            message += "符合当前条件且有可用图片的单品已经全部展示完。";
        }
        message += "想查看刚才推荐的衣服可以直接说“看刚才推荐的衣服”。";
        if (withImages.size() < matches.size()) {
            message += "\n另外有 " + (matches.size() - withImages.size()) + " 件匹配单品尚无可展示图片。";
        }
        return new WardrobeDisplay(message, displays);
    }

    public WardrobeDisplay prepareCurrentRecommendationDisplay(String userId) {
        List<PinnedGarment> pinned = currentPinnedGarments(userId);
        if (pinned.isEmpty()) {
            return new WardrobeDisplay(
                    "当前没有可查看的最近衣柜推荐。我不会用默认衣柜分页冒充刚才的推荐，请先重新生成一套搭配。",
                    List.of());
        }
        LocalImageAssetStore store = imageStore;
        List<AiArtifact> images = new java.util.ArrayList<>();
        List<String> summaries = new java.util.ArrayList<>();
        for (PinnedGarment garment : pinned) {
            summaries.add("第" + garment.rank() + "套" + roleLabel(garment.role()) + " " + garment.displayName());
            if (store == null || garment.assetId().isBlank() || garment.assetVersion() <= 0) continue;
            Optional<LocalImageAssetStore.StoredImage> image = store.find(
                    userId, garment.assetId(), garment.assetVersion());
            if (image.isEmpty()) continue;
            LocalImageAssetStore.StoredImage stored = image.orElseThrow();
            images.add(AiArtifact.image(store.readBytes(stored),
                    "第" + garment.rank() + "套真实衣柜" + roleLabel(garment.role()) + "：" + garment.displayName(),
                    stored.assetId(), stored.version()));
        }
        String message = "我按最近一次推荐的固定记录核对了：" + String.join("；", summaries) + "。"
                + (images.size() == pinned.size()
                ? "对应的真实衣柜单品图片已经发给你了。"
                : "其中只有 " + images.size() + "/" + pinned.size()
                + " 件固定版本图片当前可读取，缺失部分没有用其他衣服替代。")
                + "这些图片不是重新搜索得到的，也不是公共参考图。";
        return new WardrobeDisplay(message, images);
    }

    private List<PinnedGarment> currentPinnedGarments(String userId) {
        Map<String, PinnedGarment> unique = new LinkedHashMap<>();
        FashionSelectedOutfitStore unified = selectedOutfits;
        FashionSelectedOutfitStore.Recommendation current = unified == null
                ? null : unified.current(userId).orElse(null);
        if (current != null) {
            List<FashionSelectedOutfitStore.Option> options = current.selectedRank() == null
                    ? current.options() : current.options().stream()
                    .filter(option -> option.rank() == current.selectedRank()).toList();
            for (FashionSelectedOutfitStore.Option option : options) {
                for (FashionSelectedOutfitStore.Garment garment : option.garments()) {
                    if (!"PERSONAL_WARDROBE".equalsIgnoreCase(garment.scope())
                            || garment.wardrobeItemId() <= 0) continue;
                    putPinned(unique, new PinnedGarment(option.rank(), garment.role(),
                            displayName(garment.displayName(), garment.categoryCode()),
                            garment.assetId(), garment.assetVersion()));
                }
            }
        }
        if (!unique.isEmpty()) return List.copyOf(unique.values());
        OutfitRecommendationService durable = outfitRecommendations;
        Optional<OutfitRecommendationResult> latest = durable == null
                ? Optional.empty() : durable.latest(userId);
        if (latest.isEmpty()) return List.of();
        for (OutfitRecommendationResult.Option option : latest.orElseThrow().options()) {
            for (OutfitRecommendationResult.Item item : option.items()) {
                if (item.wardrobeItemId() <= 0) continue;
                putPinned(unique, new PinnedGarment(option.rank(), item.role(),
                        displayName(item.displayName(), item.categoryCode()),
                        item.sourceAssetId(), item.sourceAssetVersion()));
            }
        }
        return List.copyOf(unique.values());
    }

    private static void putPinned(Map<String, PinnedGarment> values, PinnedGarment garment) {
        String key = garment.assetId() + ":" + garment.assetVersion();
        if (!garment.assetId().isBlank() && garment.assetVersion() > 0) values.putIfAbsent(key, garment);
    }

    static boolean referencesCurrentRecommendation(String request) {
        String value = safe(request);
        if (!value.contains("推荐")) return false;
        // “不要使用外部商品或之前的推荐，先给我新的候选” is a fresh
        // retrieval request. The deterministic visual shortcut must not steal
        // it before the authoritative recommendation route can run.
        boolean negatedHistoricalReference = containsAny(value,
                "不要使用之前", "不要用之前", "不要沿用之前", "不参考之前",
                "不要使用旧推荐", "不要用旧推荐", "不要沿用旧推荐")
                || (containsAny(value, "之前的推荐", "之前推荐", "旧推荐")
                && containsAny(value, "不要", "不用", "不参考", "别用"));
        boolean freshCandidateRequest = containsAny(value, "重新检索", "重新推荐", "新的推荐",
                "新的候选", "先给我", "先把", "候选");
        if (negatedHistoricalReference && freshCandidateRequest) return false;
        // A fresh request such as “推荐一套白色上衣配牛仔裤” must stay on the
        // recommendation route.  Garment-slot words alone are not references to
        // an earlier result; they are ordinary constraints for the new search.
        boolean historical = containsAny(value, "刚才", "刚刚", "前面", "最近", "之前", "上一套", "刚推荐", "是不是我衣柜");
        boolean deicticDisplay = containsAny(value, "这套", "这件", "这身", "那套", "那件", "推荐的")
                && containsAny(value, "看", "查看", "展示", "发", "图片", "原图", "对应");
        return historical || deicticDisplay;
    }

    private static boolean containsAny(String value, String... tokens) {
        for (String token : tokens) if (value.contains(token)) return true;
        return false;
    }

    private static String roleLabel(String role) {
        return switch (safe(role).toUpperCase(Locale.ROOT)) {
            case "TOP" -> "上衣";
            case "BOTTOM" -> "下装";
            case "OUTERWEAR" -> "外套";
            case "SHOES" -> "鞋履";
            default -> "单品";
        };
    }

    private static String displayName(String displayName, String categoryCode) {
        return safe(displayName).isBlank() ? safe(categoryCode) : safe(displayName);
    }

    @Tool(name = "select_wardrobe_preview_item", description = "当用户根据刚才衣橱展示图的位置选择、锁定、试穿或操作某件衣服时调用。"
            + "例如“选左上”“锁定第2页右下”“试第1页右上那件”。该工具将位置精确解析为当前用户的衣橱单品，"
            + "不允许模型根据图片猜测；引用某一页时以被引用页为准，用户无需重复页码。")
    public String selectWardrobePreviewItem(
            @ToolParam(required = false, description = "未引用图片时使用的页码；引用了某一页时可传 1，服务端会以引用页为准。") Integer pageNumber,
            @ToolParam(required = true, description = "格子位置，只能是 左上、右上、左下、右下。") String position
    ) {
        String userId = currentUser();
        if (userId == null) return unavailable();
        int page = pageNumber == null ? 1 : pageNumber;
        trace.toolCall("select_wardrobe_preview_item", "page=" + page + ", position=" + safe(position));
        try {
            return selections.select(userId, page, position).map(selection -> select(userId, selection))
                    .orElseGet(() -> {
                        String message = "找不到这个衣橱展示位置。请先让我展示衣橱，或确认页码和位置是否正确。";
                        trace.toolResult("select_wardrobe_preview_item", message);
                        return message;
                    });
        } catch (RuntimeException failure) {
            return failed("select_wardrobe_preview_item", failure, "选择衣橱单品失败，请重新展示后再试。");
        }
    }

    /** Deterministic bridge for natural-language references such as “刚才结果里的第二条”。 */
    public WardrobeDisplay prepareSelectedWardrobePreview(String userId, int pageNumber, String position) {
        if (userId == null || userId.isBlank()) {
            return new WardrobeDisplay(unavailable(), List.of());
        }
        int page = Math.max(1, pageNumber);
        trace.toolCall("select_wardrobe_preview_item", "deterministic=true, page=" + page
                + ", position=" + safe(position));
        try {
            return selections.select(userId, page, position)
                    .map(selection -> {
                        SelectionResult result = resolveSelection(userId, selection);
                        trace.toolResult("select_wardrobe_preview_item", result.message());
                        return new WardrobeDisplay(result.message(),
                                result.artifact() == null ? List.of() : List.of(result.artifact()));
                    })
                    .orElseGet(() -> new WardrobeDisplay(
                            "找不到这个衣橱展示位置。请先让我展示衣橱，或确认页码和位置是否正确。", List.of()));
        } catch (RuntimeException failure) {
            trace.toolFailure("select_wardrobe_preview_item", failure);
            return new WardrobeDisplay("选择衣橱单品失败，请重新展示后再试。", List.of());
        }
    }

    private String select(String userId, Selection selection) {
        SelectionResult result = resolveSelection(userId, selection);
        if (result.artifact() != null) artifacts.add(result.artifact());
        artifacts.recordEvidence(ToolExecutionEvidence.stateChanged(
                "select_wardrobe_preview_item",
                result.artifact() == null ? "SELECTED" : "PERSONAL_ANCHOR_SELECTED", 1));
        return result.message();
    }

    private SelectionResult resolveSelection(String userId, Selection selection) {
        FashionGarmentAnchorStore anchorStore = garmentAnchors;
        if (anchorStore == null) {
            return new SelectionResult(selectedMessage(selection, ""), null);
        }
        FashionVisualPreviewService.WardrobePreview preview = previews.wardrobeItem(
                userId, selection.wardrobeItemId()).orElse(null);
        if (preview == null || !preview.hasImage()) {
            String message = "这个位置对应的衣柜单品当前没有可读取的真实图片，请重新展示衣柜后再选。";
            trace.toolResult("select_wardrobe_preview_item", message);
            return new SelectionResult(message, null);
        }
        WardrobeItem item = preview.item();
        byte[] image = preview.imageBytes();
        Anchor anchor = new Anchor(
                "PERSONAL_WARDROBE", item.id(), "", displayName(item), role(item), item.categoryCode(),
                item.colorPrimary(), userId, preview.assetId(), preview.version(), sha256(image),
                Instant.now(), Instant.now().plusSeconds(1800));
        anchorStore.select(userId, anchor);
        anchorStore.bindSentImage(userId, image, anchor);
        FashionQuoteReferenceStore pendingQuote = quoteReferences;
        if (pendingQuote != null) pendingQuote.clear(userId);
        return new SelectionResult(selectedMessage(selection, displayName(item)),
                AiArtifact.image(image, "已选个人衣柜真实单品", preview.assetId(), preview.version()));
    }

    private String selectedMessage(Selection selection, String displayName) {
        String message = "已锁定第" + selection.pageNumber() + "页" + selection.slot().displayName()
                + "的衣橱单品" + (safe(displayName).isBlank() ? "" : "：" + safe(displayName))
                + "。这件真实单品图也发给你了。接下来可以让我给它配另一件，我会先从你的衣柜里找。";
        trace.toolResult("select_wardrobe_preview_item", "page=" + selection.pageNumber() + ", slot="
                + selection.slot().displayName() + ", wardrobeItem=" + selection.wardrobeItemId());
        return message;
    }

    private static String displayName(WardrobeItem item) {
        String name = safe(item.displayName());
        return name.isBlank() ? item.categoryCode() : name;
    }

    private static String role(WardrobeItem item) {
        String value = safe(item.parentCategoryCode()).isBlank()
                ? safe(item.categoryCode()) : safe(item.parentCategoryCode());
        String token = value.toUpperCase(Locale.ROOT);
        if (token.contains("BOTTOM") || token.contains("PANTS") || token.contains("JEANS")
                || token.contains("SKIRT") || token.contains("SHORTS")) return "BOTTOM";
        if (token.contains("OUTER") || token.contains("JACKET") || token.contains("COAT")) return "OUTERWEAR";
        return "TOP";
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }

    private static String describe(List<FashionVisualPreviewService.WardrobePreview> values) {
        StringBuilder result = new StringBuilder();
        for (int index = 0; index < values.size(); index++) {
            WardrobeItem item = values.get(index).item();
            int page = index / PAGE_SIZE + 1;
            String position = switch (index % PAGE_SIZE) {
                case 0 -> "左上";
                case 1 -> "右上";
                case 2 -> "左下";
                default -> "右下";
            };
            result.append("第").append(page).append("页").append(position).append("：").append(item.categoryCode());
            if (!safe(item.colorPrimary()).isBlank()) result.append("，").append(item.colorPrimary());
            if (!item.styleTags().isEmpty()) result.append("，").append(String.join("、", item.styleTags()));
            if (!safe(item.fitCode()).isBlank()) result.append("，").append(item.fitCode());
            if (index + 1 < values.size()) result.append('\n');
        }
        return result.toString();
    }

    private String currentUser() {
        String userId = artifacts.userId();
        return userId == null || userId.isBlank() || "unknown".equals(userId) ? null : userId;
    }
    private String failed(String name, RuntimeException failure, String message) {
        trace.toolFailure(name, failure);
        return message;
    }
    private static String unavailable() { return "当前会话身份不可用，暂时不能查看个人衣橱或试衣模板。"; }
    private static String named(String value) { return safe(value).isBlank() ? "" : "（" + safe(value) + "）"; }
    private static String safe(String value) { return value == null ? "" : value.replace('\u0000', ' ').strip(); }

    private record PinnedGarment(int rank, String role, String displayName, String assetId, int assetVersion) {
        private PinnedGarment {
            rank = Math.max(1, rank);
            role = safe(role);
            displayName = safe(displayName);
            assetId = safe(assetId);
            assetVersion = Math.max(0, assetVersion);
        }
    }

    public record WardrobeDisplay(String message, List<AiArtifact> artifacts) {
        public WardrobeDisplay {
            message = safe(message);
            artifacts = artifacts == null ? List.of() : List.copyOf(artifacts);
        }
    }

    private record SelectionResult(String message, AiArtifact artifact) { }
}
