package com.example.ykdsummer.fashion.tool;

import com.example.ykdsummer.ai.service.AiTraceLogger;
import com.example.ykdsummer.ai.tool.AiTool;
import com.example.ykdsummer.ai.tool.ToolArtifactCollector;
import com.example.ykdsummer.ai.model.AiArtifact;
import com.example.ykdsummer.ai.model.ToolExecutionEvidence;
import com.example.ykdsummer.ai.service.LocalImageAssetStore.StoredImage;
import com.example.ykdsummer.fashion.application.FashionItemNamer;
import com.example.ykdsummer.fashion.application.FashionWardrobeIngestionService;
import com.example.ykdsummer.fashion.domain.ClothingCandidate;
import com.example.ykdsummer.fashion.domain.ClothingCandidateLabels;
import com.example.ykdsummer.fashion.domain.ClothingCandidateStatus;
import com.example.ykdsummer.fashion.domain.ClothingCompletenessStatus;
import com.example.ykdsummer.fashion.domain.GarmentCutoutTask;
import com.example.ykdsummer.fashion.domain.GarmentDraftVersion;
import com.example.ykdsummer.fashion.domain.WardrobeItem;
import java.util.List;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.stereotype.Component;

/** User-confirmed photo intake workflow: analyze -> review/edit -> cutout -> final wardrobe confirmation. */
@Component
@ConditionalOnBean(FashionWardrobeIngestionService.class)
public class FashionWardrobeIntakeTools implements AiTool {
    private final FashionWardrobeIngestionService intake;
    private final ToolArtifactCollector artifacts;
    private final AiTraceLogger trace;

    public FashionWardrobeIntakeTools(FashionWardrobeIngestionService intake, ToolArtifactCollector artifacts,
                                      AiTraceLogger trace) {
        this.intake = intake;
        this.artifacts = artifacts;
        this.trace = trace;
    }

    @Tool(name = "analyze_wardrobe_photo", description = "仅当用户明确要求识别、提取或把已上传服装照片加入衣橱时调用。"
            + "必须先获得 img_ 图片编号。工具会识别一张图中的多个可用单品并检查完整度；不能因为用户只发图而自动保存。"
            + "衣服穿在人身上、被手或其他衣物轻微遮挡时仍可识别；只有主要轮廓或类别无法可靠判断时才返回重拍要求。")
    public String analyzeWardrobePhoto(
            @ToolParam(description = "服装照片编号，必须来自当前或已保存的 img_ 图片。") String imageAssetId,
            @ToolParam(required = false, description = "图片版本；为空时使用最新版本。") Integer imageVersion
    ) {
        String userId = currentUser();
        if (userId == null) return unavailable();
        trace.toolCall("analyze_wardrobe_photo", "hasImage=true");
        try {
            FashionWardrobeIngestionService.IntakeResult result = intake.analyzePhoto(userId, imageAssetId, imageVersion);
            artifacts.recordEvidence(ToolExecutionEvidence.imageInspected("analyze_wardrobe_photo"));
            String message = describeCandidates(result.summary(), result.candidates(), result.reusedExistingDrafts());
            trace.toolResult("analyze_wardrobe_photo", message);
            return message;
        } catch (IllegalArgumentException failure) {
            return failed("analyze_wardrobe_photo", failure, "服装识别失败：请确认图片编号属于当前用户。");
        } catch (RuntimeException failure) {
            return failed("analyze_wardrobe_photo", failure, "服装识别暂时不可用，请稍后重试或重新拍摄清晰单品图。");
        }
    }

    @Tool(name = "list_wardrobe_photo_candidates", description = "当用户询问刚才照片识别出了什么，"
            + "或准备选择、修改某个候选单品时调用。返回的 candidateId 是内部关联键，绝不可在微信回复中展示。")
    public String listWardrobePhotoCandidates(
            @ToolParam(description = "原始服装照片的 img_ 编号。") String imageAssetId,
            @ToolParam(required = false, description = "图片版本；为空时使用最新版本。") Integer imageVersion
    ) {
        String userId = currentUser();
        if (userId == null) return unavailable();
        try {
            List<ClothingCandidate> values = intake.candidatesForPhoto(userId, imageAssetId, imageVersion);
            String message = describeCandidates("", values, true);
            trace.toolResult("list_wardrobe_photo_candidates", message);
            return message;
        } catch (RuntimeException failure) {
            return failed("list_wardrobe_photo_candidates", failure, "读取服装候选失败，请稍后重试。");
        }
    }

    @Tool(name = "update_wardrobe_candidate_labels", description = "仅当用户明确要求修改尚未入库的服装候选标签时调用，"
            + "例如颜色、类别、名称、版型、风格、季节、材质、图案或适用场景。candidateId 是内部关联键；"
            + "用户刚收到且仅有一张待确认草稿时可留空，工具会自动定位。"
            + "没有提及的字段必须保留原值，不能猜测或清空。")
    public String updateWardrobeCandidateLabels(
            @ToolParam(required = false, description = "内部服装候选编号 UUID；不要向用户索要或展示。当前只有一张待确认草稿时可为空。") String candidateId,
            @ToolParam(required = false, description = "新的显示名称；未提及则为空。") String displayName,
            @ToolParam(required = false, description = "新的标准类目，例如 T_SHIRT、JACKET、JEANS、SHOES；未提及则为空。") String categoryCode,
            @ToolParam(required = false, description = "新的主色；未提及则为空。") String colorPrimary,
            @ToolParam(required = false, description = "新的次要颜色列表；未提及传 null。") List<String> secondaryColors,
            @ToolParam(required = false, description = "新的风格标签列表；未提及传 null。") List<String> styleTags,
            @ToolParam(required = false, description = "新的版型；未提及则为空。") String fitCode,
            @ToolParam(required = false, description = "新的季节标签列表；未提及传 null。") List<String> seasonTags,
            @ToolParam(required = false, description = "新的材质，例如 COTTON、DENIM、KNIT；未提及则为空。") String material,
            @ToolParam(required = false, description = "新的图案，例如 SOLID、STRIPED、CHECKED、PRINTED；未提及则为空。") String patternCode,
            @ToolParam(required = false, description = "新的适用场景标签，例如 CASUAL、COMMUTE、DATE；未提及传 null。") List<String> occasionTags
    ) {
        String userId = currentUser();
        if (userId == null) return unavailable();
        try {
            String resolvedCandidateId = resolveMutableCandidateId(userId, candidateId);
            ClothingCandidate current = intake.candidate(userId, resolvedCandidateId)
                    .orElseThrow(() -> new IllegalArgumentException("Candidate is not available"));
            ClothingCandidateLabels labels = new ClothingCandidateLabels(
                    choose(displayName, current.displayName()), choose(categoryCode, current.categoryCode()),
                    choose(colorPrimary, current.colorPrimary()), secondaryColors == null ? current.secondaryColors() : secondaryColors,
                    styleTags == null ? current.styleTags() : styleTags, choose(fitCode, current.fitCode()),
                    seasonTags == null ? current.seasonTags() : seasonTags, safe(material), safe(patternCode), occasionTags);
            ClothingCandidate updated = intake.updateCandidateLabels(userId, resolvedCandidateId, labels);
            String message = "草稿标签已更新：\n" + intake.draftReviewSummary(updated)
                    + "\n请根据图片和标签继续确认或提出调整。";
            trace.toolResult("update_wardrobe_candidate_labels", message);
            return message;
        } catch (IllegalArgumentException | IllegalStateException failure) {
            return failed("update_wardrobe_candidate_labels", failure, "修改标签失败：请确认候选编号和当前状态。");
        } catch (RuntimeException failure) {
            return failed("update_wardrobe_candidate_labels", failure, "修改标签失败，请稍后重试。");
        }
    }

    @Tool(name = "submit_garment_cutout", description = "仅当用户已经查看识别候选并明确选择要提取的单品时调用。"
            + "这是创建真实 MySQL 抠图任务的唯一入口；没有调用成功就绝对不能回复“已提交、生成中、后台处理中”。"
            + "只可提交完整度 READY 的候选；完成后会主动发送草稿图、识别属性和最终确认提示。"
            + "用户说“都要、全部提取、两件都要”时必须设置 allFromLatestPhoto=true，工具会只选择最近上传照片的整批候选；"
            + "用户只选择部分衣物时传 candidateIds；当前仅有一个待选候选时两者都可为空。")
    public String submitGarmentCutout(
            @ToolParam(required = false, description = "用户明确选中的一个或多个完整候选 UUID；选择部分衣物时填写。")
            List<String> candidateIds,
            @ToolParam(required = false, description = "仅当用户明确说“都要/全部提取/两件都要”时传 true；"
                    + "true 表示选择最近一张上传照片中的全部待选衣物，不会包含旧照片候选。")
            Boolean allFromLatestPhoto
    ) {
        String userId = currentUser();
        if (userId == null) return unavailable();
        try {
            List<String> resolvedIds = resolveSelectionCandidateIds(
                    userId, candidateIds, Boolean.TRUE.equals(allFromLatestPhoto));
            List<GarmentCutoutTask> tasks = intake.selectCandidatesForCutout(userId, resolvedIds);
            artifacts.recordEvidence(ToolExecutionEvidence.taskCreated(
                    "submit_garment_cutout", "PENDING", tasks.size()));
            String message = "已提交 " + tasks.size() + " 件衣物的草稿生成。完成后会自动把抠图和识别属性发到微信，"
                    + "用户确认后才会加入衣橱。";
            trace.toolResult("submit_garment_cutout", message);
            return message;
        } catch (IllegalArgumentException | IllegalStateException failure) {
            return failed("submit_garment_cutout", failure, "提交抠图失败：请确认用户已选择完整、未遮挡的候选单品。");
        } catch (RuntimeException failure) {
            return failed("submit_garment_cutout", failure, "提交抠图失败，请稍后重试。");
        }
    }

    @Tool(name = "get_garment_cutout_status", description = "用户问“好了嘛、图片呢、抠图完成了吗、处理到哪了”时必须调用。"
            + "它会查询 MySQL 中最近上传照片整批候选的真实任务状态；不得根据聊天历史猜测“处理中”。"
            + "返回结果会明确区分尚未提交、排队、处理中、成功和失败。")
    public String getGarmentCutoutStatus(
            @ToolParam(required = false, description = "要查询的内部候选 UUID；通常留空以查询最近照片整批候选。")
            List<String> candidateIds
    ) {
        String userId = currentUser();
        if (userId == null) return unavailable();
        try {
            List<ClothingCandidate> candidates = resolveStatusCandidates(userId, candidateIds);
            StringBuilder message = new StringBuilder("数据库真实任务状态：");
            int taskCount = 0;
            java.util.Set<String> taskStates = new java.util.LinkedHashSet<>();
            for (ClothingCandidate candidate : candidates) {
                List<GarmentDraftVersion> versions = intake.draftVersions(userId, candidate.id());
                java.util.Optional<GarmentCutoutTask> latestTask = intake.latestCutoutTask(userId, candidate.id());
                String status;
                if (latestTask.isPresent()) {
                    GarmentCutoutTask task = latestTask.orElseThrow();
                    taskCount++;
                    taskStates.add(task.status().name());
                    status = describeTaskStatus(task, !versions.isEmpty());
                } else {
                    status = describeCandidateWithoutTask(candidate);
                }
                message.append("\n- ")
                        .append(FashionItemNamer.nameFor(candidate.categoryCode(), candidate.colorPrimary(),
                                candidate.displayName() + " " + candidate.analysisAttributesJson(),
                                candidate.fitCode(), ""))
                        .append("：").append(status);
            }
            String result = message.toString();
            artifacts.recordEvidence(ToolExecutionEvidence.taskStatusRead(
                    "get_garment_cutout_status", String.join(",", taskStates), taskCount));
            trace.toolResult("get_garment_cutout_status", result);
            return result;
        } catch (IllegalArgumentException | IllegalStateException failure) {
            return failed("get_garment_cutout_status", failure,
                    "当前没有可查询的衣物抠图任务；系统不会把未创建的任务说成正在处理。");
        } catch (RuntimeException failure) {
            return failed("get_garment_cutout_status", failure, "查询衣物抠图状态失败，请稍后重试。");
        }
    }

    @Tool(name = "cancel_wardrobe_candidate", description = "仅当用户明确拒绝、取消或说不要继续处理尚未入库的衣物时调用。"
            + "会取消尚未完成的抠图任务并关闭候选，不会删除已经正式加入衣橱的单品。"
            + "candidateIds 来自内部衣橱流程状态；当前只有一个活动候选时可为空。")
    public String cancelWardrobeCandidate(
            @ToolParam(required = false, description = "要取消的内部候选 UUID 列表；唯一活动候选时可为空。")
            List<String> candidateIds
    ) {
        String userId = currentUser();
        if (userId == null) return unavailable();
        try {
            List<String> resolvedIds = resolveActiveCandidateIds(userId, candidateIds);
            int cancelled = intake.cancelCandidates(userId, resolvedIds);
            String message = cancelled == 0
                    ? "这些衣物候选已经取消，不会继续处理。"
                    : "已取消 " + cancelled + " 件待处理衣物，不会加入衣橱。";
            trace.toolResult("cancel_wardrobe_candidate", message);
            return message;
        } catch (IllegalArgumentException | IllegalStateException failure) {
            return failed("cancel_wardrobe_candidate", failure, "取消失败：请说明要取消哪件尚未入库的衣物。");
        } catch (RuntimeException failure) {
            return failed("cancel_wardrobe_candidate", failure, "取消衣物处理失败，请稍后重试。");
        }
    }

    @Tool(name = "retry_garment_cutout", description = "仅当用户明确要求基于原始上传照片重新提取、重新抠图或从原图重新生成时调用。"
            + "该工具始终只发送原始照片，不使用已有草稿；如果用户明确要求改变衣长、宽窄或颜色，可把该要求写入 instruction。"
            + "candidateId 是内部关联键；当前只有一件可重试衣物时可留空。")
    public String retryGarmentCutout(
            @ToolParam(required = false, description = "内部服装候选编号 UUID；当前只有一张待确认草稿时可为空。") String candidateId,
            @ToolParam(required = false, description = "基于原始照片重新生成时的明确要求，例如 保留完整裤脚、整体窄一点；为空表示忠实重新提取。") String instruction
    ) {
        String userId = currentUser();
        if (userId == null) return unavailable();
        try {
            String resolvedCandidateId = resolveRetryCandidateId(userId, candidateId);
            GarmentCutoutTask task = intake.retryCutout(userId, resolvedCandidateId, safe(instruction));
            String message = "已重新提交衣物草稿生成。完成后会自动发送新草稿。";
            trace.toolResult("retry_garment_cutout", message);
            return message;
        } catch (IllegalArgumentException | IllegalStateException failure) {
            return failed("retry_garment_cutout", failure, "重新抠图失败：该候选当前不能重试，或需要先重新拍摄完整照片。");
        } catch (RuntimeException failure) {
            return failed("retry_garment_cutout", failure, "重新抠图失败，请稍后重试。");
        }
    }

    @Tool(name = "list_garment_draft_versions", description = "当用户询问衣物图片是否完成、还在不在处理，或想比较、查看、选择不同草稿版本时调用。"
            + "一个衣物草稿可以保留原版和多次修改后的多个可选版本；返回的版本序号可供后续预览、继续修改和确认。"
            + "它会读取 MySQL 中最近任务状态，不得根据聊天上下文猜测。candidateId 是内部关联键；仅有一件活动衣物时可为空。")
    public String listGarmentDraftVersions(
            @ToolParam(required = false, description = "内部服装候选编号 UUID；当前仅一件待确认草稿时可为空。") String candidateId
    ) {
        String userId = currentUser();
        if (userId == null) return unavailable();
        try {
            String resolvedCandidateId = resolveStatusCandidateId(userId, candidateId);
            List<GarmentDraftVersion> values = intake.draftVersions(userId, resolvedCandidateId);
            String status = intake.latestCutoutTask(userId, resolvedCandidateId)
                    .map(task -> describeTaskStatus(task, !values.isEmpty()))
                    .orElse("当前没有已提交的衣物图片任务。");
            String versionSummary = values.stream().map(this::describeVersion)
                    .reduce((left, right) -> left + "\n" + right)
                    .orElse("这件衣物还没有生成可查看的草稿版本。");
            String message = status + "\n" + versionSummary
                    + "\n修改时可以说“基于原始照片重新做”或“基于第一版再改长一点”；来源不明确时必须先询问。";
            trace.toolResult("list_garment_draft_versions", message);
            return message;
        } catch (IllegalArgumentException | IllegalStateException failure) {
            return failed("list_garment_draft_versions", failure, "读取衣物草稿版本失败：请先等待抠图完成，或说明要查看哪件衣物。");
        }
    }

    @Tool(name = "preview_garment_draft_version", description = "仅当用户要求看某一个衣物草稿版本时调用。"
            + "会把选中的版本图片随本轮微信消息发回；candidateId 是内部关联键，当前只有一件待确认草稿时可为空。")
    public String previewGarmentDraftVersion(
            @ToolParam(required = false, description = "内部服装候选编号 UUID；当前仅一件待确认草稿时可为空。") String candidateId,
            @ToolParam(description = "用户要查看的草稿版本序号，从 1 开始。") int versionNumber
    ) {
        String userId = currentUser();
        if (userId == null) return unavailable();
        try {
            String resolvedCandidateId = resolveReviewCandidateId(userId, candidateId);
            StoredImage image = intake.draftPreviewImage(userId, resolvedCandidateId, versionNumber);
            artifacts.add(AiArtifact.image(readDraftImage(userId, resolvedCandidateId, versionNumber),
                    "衣物草稿第" + versionNumber + "版", image.assetId(), image.version()));
            String message = "已回传衣物草稿第" + versionNumber + "版。";
            trace.toolResult("preview_garment_draft_version", message);
            return message;
        } catch (IllegalArgumentException | IllegalStateException failure) {
            return failed("preview_garment_draft_version", failure, "读取该衣物草稿版本失败：请先查看可选版本。");
        }
    }

    @Tool(name = "edit_garment_draft", description = "仅当用户明确要求修改已完成衣物草稿本身时调用，"
            + "例如基于第一版、第二版或当前版调整衣长、裤长、宽窄、颜色或展示效果。它始终只发送一张选定草稿图，"
            + "不会覆盖或删除旧版本。candidateId 是内部关联键；仅有一件待确认草稿时可为空。"
            + "sourceVersionNumber 为空时以当前最新版为基础。用户没有说明基于原始照片还是草稿时，先调用 list_garment_draft_versions 并追问，不得猜测。")
    public String editGarmentDraft(
            @ToolParam(required = false, description = "内部服装候选编号 UUID；当前仅一件待确认草稿时可为空。") String candidateId,
            @ToolParam(required = false, description = "作为参考的草稿版本序号；为空时使用当前最新版。") Integer sourceVersionNumber,
            @ToolParam(description = "用户希望保留和调整的具体视觉要求。") String instruction
    ) {
        String userId = currentUser();
        if (userId == null) return unavailable();
        try {
            String resolvedCandidateId = resolveReviewCandidateId(userId, candidateId);
            List<GarmentDraftVersion> versions = intake.draftVersions(userId, resolvedCandidateId);
            int source = resolveSourceVersion(versions, sourceVersionNumber);
            int output = nextVersionNumber(versions);
            intake.reviseDraft(userId, resolvedCandidateId, source, safe(instruction));
            String message = "已基于第" + source + "版提交第" + output
                    + "版生成；相同修改若仍在处理中会复用原任务，不会重复生成。旧版本会继续保留，完成后自动发到微信。";
            trace.toolResult("edit_garment_draft", message);
            return message;
        } catch (IllegalArgumentException | IllegalStateException failure) {
            return failed("edit_garment_draft", failure, "修改衣物草稿失败：请先等待一版草稿生成完成，再说明想怎么调整。");
        } catch (RuntimeException failure) {
            return failed("edit_garment_draft", failure, "修改衣物草稿失败，请稍后重试。");
        }
    }

    @Tool(name = "confirm_wardrobe_candidate", description = "仅当用户明确确认一张已完成的衣物抠图满意并要求加入衣橱时调用。"
            + "candidateId 是内部关联键；用户刚收到且仅有一张待确认草稿时必须留空，让工具自动定位。"
            + "存在多个草稿版本时必须传 versionNumber，不可猜测最新版；不可在抠图前或用户未确认时调用。"
            + "同一候选重复确认会返回已有入库结果，不会创建第二条衣橱单品。")
    public String confirmWardrobeCandidate(
            @ToolParam(required = false, description = "内部服装候选编号 UUID；当前只有一张待确认草稿时留空。") String candidateId,
            @ToolParam(required = false, description = "用户确认的草稿版本序号；只有一个版本时可为空，多个版本时必填。") Integer versionNumber
    ) {
        String userId = currentUser();
        if (userId == null) return unavailable();
        try {
            String resolvedCandidateId = resolveConfirmationCandidateId(userId, candidateId);
            java.util.Optional<com.example.ykdsummer.fashion.domain.WardrobeConfirmationOperation> previous =
                    intake.successfulConfirmation(userId, resolvedCandidateId);
            if (previous.isPresent()) {
                com.example.ykdsummer.fashion.application.WardrobeConfirmationRequest.record(
                        userId, resolvedCandidateId, versionNumber);
                if (versionNumber != null && versionNumber > 0
                        && previous.get().selectedVersion() > 0
                        && versionNumber != previous.get().selectedVersion()) {
                    String message = "这件衣物已经确认过第" + previous.get().selectedVersion()
                            + "版，不能再用第" + versionNumber + "版重复入库。";
                    trace.toolResult("confirm_wardrobe_candidate", message);
                    return message;
                }
                String message = "这件衣物之前已经加入个人衣橱。\n" + previous.get().resultSummary();
                artifacts.recordEvidence(ToolExecutionEvidence.stateChanged(
                        "confirm_wardrobe_candidate", "REPLAYED", 1));
                trace.toolResult("confirm_wardrobe_candidate", message);
                return message;
            }
            ClothingCandidate candidate = intake.candidate(userId, resolvedCandidateId)
                    .orElseThrow(() -> new IllegalArgumentException("Candidate is not available"));
            List<GarmentDraftVersion> versions = intake.draftVersions(userId, resolvedCandidateId);
            if ((versionNumber == null || versionNumber < 1) && versions.size() > 1) {
                String message = "这件衣物有多个草稿版本，请明确回复要确认第几版加入衣橱（"
                        + versionChoices(versions) + "）。";
                trace.toolResult("confirm_wardrobe_candidate", message);
                return message;
            }
            com.example.ykdsummer.fashion.application.WardrobeConfirmationRequest.record(
                    userId, resolvedCandidateId, versionNumber);
            WardrobeItem item = versionNumber == null || versionNumber < 1
                    ? intake.confirmCandidate(userId, resolvedCandidateId)
                    : intake.confirmCandidate(userId, resolvedCandidateId, versionNumber);
            int confirmedVersion = versionNumber != null && versionNumber > 0 ? versionNumber
                    : versions.stream().mapToInt(GarmentDraftVersion::versionNumber).findFirst().orElse(1);
            String message = "已加入个人衣橱（衣物草稿第" + confirmedVersion + "版）。\n"
                    + intake.draftReviewSummary(candidate)
                    + "\n后续搭配会优先检索这件单品。";
            artifacts.recordEvidence(ToolExecutionEvidence.stateChanged(
                    "confirm_wardrobe_candidate", "FINAL_CONFIRMED", 1));
            trace.toolResult("confirm_wardrobe_candidate", message);
            return message;
        } catch (IllegalArgumentException | IllegalStateException failure) {
            return failed("confirm_wardrobe_candidate", failure, "确认入衣橱失败：请先等待抠图完成，并确认候选编号正确。");
        } catch (RuntimeException failure) {
            return failed("confirm_wardrobe_candidate", failure, "确认入衣橱失败，请稍后重试。");
        }
    }

    @Tool(name = "get_wardrobe_confirmation_result", description = "当用户询问刚才确认入衣橱是否成功、模型刚才超时、"
            + "或需要核对某次确认结果时调用。它查询 MySQL 中的持久化成功回执，不根据聊天历史猜测。"
            + "candidateId 和 operationId 都是内部编号；请使用上下文中明确的编号。"
            + "都留空时仅能查询本轮唯一的确认操作；无法定位时请让用户明确衣物，不得猜测最近成功记录。")
    public String getWardrobeConfirmationResult(
            @ToolParam(required = false, description = "可选内部候选 UUID；不要向用户索要或展示。") String candidateId,
            @ToolParam(required = false, description = "可选内部业务操作 ID；不要向用户索要或展示。") String operationId
    ) {
        String userId = currentUser();
        if (userId == null) return unavailable();
        try {
            java.util.Optional<com.example.ykdsummer.fashion.domain.WardrobeConfirmationOperation> result;
            if (!safe(operationId).isBlank()) {
                result = intake.confirmationByOperationId(userId, operationId);
            } else if (!safe(candidateId).isBlank()) {
                result = intake.successfulConfirmation(userId, candidateId);
            } else {
                var attempts = com.example.ykdsummer.fashion.application.WardrobeConfirmationRequest.attempts(userId);
                if (attempts.isEmpty()) attempts = intake.recentConfirmationReferences(userId);
                var operationIds = attempts.stream().map(attempt -> attempt.operationId()).distinct().toList();
                if (operationIds.size() != 1) return "请明确要查询哪件衣物的确认结果，可以引用对应衣物消息。";
                result = intake.confirmationByOperationId(userId, operationIds.getFirst());
            }
            if (result.isEmpty()) {
                String message = "没有查到这次衣橱确认的成功回执，暂时无法确认是否入库。";
                trace.toolResult("get_wardrobe_confirmation_result", message);
                return message;
            }
            String message = "数据库确认结果：这件衣物已经成功加入个人衣橱。\n"
                    + result.get().resultSummary();
            artifacts.recordEvidence(ToolExecutionEvidence.retrievalCompleted(
                    "get_wardrobe_confirmation_result", "PERSISTED_CONFIRMATION_RECEIPT", 1));
            trace.toolResult("get_wardrobe_confirmation_result", message);
            return message;
        } catch (RuntimeException failure) {
            return failed("get_wardrobe_confirmation_result", failure, "暂时无法查询衣橱确认结果，请稍后重试。");
        }
    }

    private String currentUser() {
        String userId = artifacts.userId();
        return userId == null || userId.isBlank() || "unknown".equals(userId) ? null : userId;
    }
    private String failed(String name, RuntimeException failure, String message) {
        trace.toolFailure(name, failure);
        return message;
    }
    private static String unavailable() { return "当前会话身份不可用，暂时不能管理个人衣橱。"; }
    private String resolveReviewCandidateId(String userId, String candidateId) {
        if (!safe(candidateId).isBlank()) return safe(candidateId);
        List<ClothingCandidate> values = intake.awaitingFinalConfirmationCandidates(userId);
        if (values.size() == 1) return values.getFirst().id();
        if (values.isEmpty()) throw new IllegalStateException("No completed wardrobe draft is awaiting confirmation");
        throw new IllegalStateException("More than one wardrobe draft is awaiting confirmation");
    }

    private String resolveConfirmationCandidateId(String userId, String candidateId) {
        if (!safe(candidateId).isBlank()) return safe(candidateId);
        List<ClothingCandidate> values = intake.awaitingFinalConfirmationCandidates(userId);
        if (values.size() == 1) return values.getFirst().id();
        if (values.size() > 1) throw new IllegalStateException("More than one wardrobe draft is awaiting confirmation");
        List<com.example.ykdsummer.fashion.application.WardrobeConfirmationRequest.Attempt> attempts =
                intake.recentConfirmationReferences(userId);
        if (attempts.size() == 1) return attempts.getFirst().candidateId();
        throw new IllegalStateException("No wardrobe candidate is awaiting confirmation; specify the referenced candidate");
    }
    private static int resolveSourceVersion(List<GarmentDraftVersion> versions, Integer requested) {
        if (versions == null || versions.isEmpty()) {
            throw new IllegalStateException("No completed garment draft is available for editing");
        }
        if (requested != null && requested > 0) {
            return versions.stream().filter(version -> version.versionNumber() == requested)
                    .mapToInt(GarmentDraftVersion::versionNumber).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("Selected garment draft version is not available"));
        }
        return versions.stream().filter(GarmentDraftVersion::current)
                .mapToInt(GarmentDraftVersion::versionNumber).findFirst()
                .orElseGet(() -> versions.stream().mapToInt(GarmentDraftVersion::versionNumber).max().orElseThrow());
    }
    private static int nextVersionNumber(List<GarmentDraftVersion> versions) {
        return versions.stream().mapToInt(GarmentDraftVersion::versionNumber).max().orElse(0) + 1;
    }
    private static String versionChoices(List<GarmentDraftVersion> versions) {
        return versions.stream().map(version -> "第" + version.versionNumber() + "版")
                .reduce((left, right) -> left + "、" + right).orElse("暂无可选版本");
    }
    private String resolveStatusCandidateId(String userId, String candidateId) {
        if (!safe(candidateId).isBlank()) return safe(candidateId);
        List<ClothingCandidate> values = intake.activeWorkflowCandidates(userId);
        if (values.size() == 1) return values.getFirst().id();
        if (values.isEmpty()) throw new IllegalStateException("No active wardrobe candidate is available");
        throw new IllegalStateException("More than one active wardrobe candidate is available");
    }
    private String resolveMutableCandidateId(String userId, String candidateId) {
        if (!safe(candidateId).isBlank()) return safe(candidateId);
        List<ClothingCandidate> values = new java.util.ArrayList<>(intake.pendingSelectionCandidates(userId));
        values.addAll(intake.awaitingFinalConfirmationCandidates(userId));
        List<ClothingCandidate> distinct = values.stream()
                .collect(java.util.stream.Collectors.toMap(
                        ClothingCandidate::id,
                        value -> value,
                        (left, right) -> left,
                        java.util.LinkedHashMap::new))
                .values().stream().toList();
        if (distinct.size() == 1) return distinct.getFirst().id();
        if (distinct.isEmpty()) throw new IllegalStateException("No mutable wardrobe candidate is available");
        throw new IllegalStateException("More than one mutable wardrobe candidate is available");
    }
    private String resolveRetryCandidateId(String userId, String candidateId) {
        if (!safe(candidateId).isBlank()) return safe(candidateId);
        List<ClothingCandidate> values = intake.activeWorkflowCandidates(userId).stream()
                .filter(value -> value.completenessStatus() == ClothingCompletenessStatus.READY)
                .filter(value -> value.status() == ClothingCandidateStatus.FAILED
                        || value.status() == ClothingCandidateStatus.AWAITING_FINAL_CONFIRMATION)
                .toList();
        if (values.size() == 1) return values.getFirst().id();
        if (values.isEmpty()) throw new IllegalStateException("No wardrobe candidate can be retried");
        throw new IllegalStateException("More than one wardrobe candidate can be retried");
    }
    private List<String> resolveSelectionCandidateIds(
            String userId, List<String> candidateIds, boolean allFromLatestPhoto
    ) {
        List<String> requested = candidateIds == null ? List.of() : candidateIds.stream()
                .filter(value -> !safe(value).isBlank()).map(FashionWardrobeIntakeTools::safe).distinct().toList();
        if (!requested.isEmpty()) return requested;
        if (allFromLatestPhoto) {
            List<ClothingCandidate> latest = intake.latestPendingSelectionBatch(userId);
            if (latest.isEmpty()) throw new IllegalStateException("No clothing candidate is waiting in the latest photo");
            return latest.stream().map(ClothingCandidate::id).toList();
        }
        List<ClothingCandidate> values = intake.pendingSelectionCandidates(userId);
        if (values.size() == 1) return List.of(values.getFirst().id());
        if (values.isEmpty()) throw new IllegalStateException("No clothing candidate is waiting for selection");
        throw new IllegalStateException("More than one clothing candidate is waiting for selection");
    }
    private List<ClothingCandidate> resolveStatusCandidates(String userId, List<String> candidateIds) {
        List<String> requested = candidateIds == null ? List.of() : candidateIds.stream()
                .filter(value -> !safe(value).isBlank()).map(FashionWardrobeIntakeTools::safe).distinct().toList();
        if (!requested.isEmpty()) {
            return requested.stream()
                    .map(candidateId -> intake.candidate(userId, candidateId)
                            .orElseThrow(() -> new IllegalArgumentException("Candidate is not available")))
                    .toList();
        }
        List<ClothingCandidate> latest = intake.latestActiveWorkflowBatch(userId);
        if (latest.isEmpty()) throw new IllegalStateException("No active wardrobe workflow candidate is available");
        return latest;
    }
    private List<String> resolveActiveCandidateIds(String userId, List<String> candidateIds) {
        List<String> requested = candidateIds == null ? List.of() : candidateIds.stream()
                .filter(value -> !safe(value).isBlank()).map(FashionWardrobeIntakeTools::safe).distinct().toList();
        if (!requested.isEmpty()) return requested;
        List<ClothingCandidate> values = intake.activeWorkflowCandidates(userId);
        if (values.size() == 1) return List.of(values.getFirst().id());
        if (values.isEmpty()) throw new IllegalStateException("No active wardrobe candidate is available");
        throw new IllegalStateException("More than one active wardrobe candidate is available");
    }
    private static String choose(String requested, String fallback) { return safe(requested).isBlank() ? fallback : safe(requested); }
    private static String safe(String value) { return value == null ? "" : value.replace('\u0000', ' ').strip(); }
    private byte[] readDraftImage(String userId, String candidateId, int versionNumber) {
        return intake.draftPreviewBytes(userId, candidateId, versionNumber);
    }
    private String describeVersion(GarmentDraftVersion value) {
        String kind = value.instruction() == null || value.instruction().isBlank() ? "初始抠图" : "按要求调整";
        return "第" + value.versionNumber() + "版：" + kind + (value.current() ? "（当前最新版）" : "");
    }
    private static String describeTaskStatus(GarmentCutoutTask task, boolean hasExistingDraft) {
        return switch (task.status()) {
            case PENDING -> "当前状态：任务已排队，尚未开始生成。";
            case PROCESSING -> "当前状态：图片正在后台生成。";
            case SUCCEEDED -> "当前状态：最近一次图片任务已经完成。";
            case FAILED -> hasExistingDraft
                    ? "当前状态：最近一次修改失败，但已有草稿仍然保留，可以继续查看、确认或重试。"
                    : "当前状态：最近一次生成失败，目前没有可确认草稿，可以基于原始照片重试。";
            case CANCELLED -> "当前状态：最近一次图片任务已取消。";
            case EXPIRED -> hasExistingDraft
                    ? "当前状态：最近一次任务已过期，但已有草稿仍然保留。"
                    : "当前状态：图片任务已过期，目前没有可确认草稿。";
        };
    }
    private static String describeCandidateWithoutTask(ClothingCandidate candidate) {
        return switch (candidate.status()) {
            case PENDING_SELECTION -> "尚未提交抠图任务，仍在等待用户确认。";
            case AWAITING_FINAL_CONFIRMATION -> "草稿已经生成，正在等待用户确认是否加入衣橱。";
            case FINAL_CONFIRMED -> "已经确认并加入衣橱。";
            case RETAKE_REQUIRED -> "尚未提交任务，需要补充更清晰或完整的图片。";
            case FAILED -> "当前没有运行中的任务，最近处理失败。";
            case REJECTED, EXPIRED -> "当前没有运行中的任务。";
            case CUTOUT_SUBMITTED -> "候选标记为已提交，但没有找到任务记录；不得声称仍在处理。";
        };
    }
    private static String describeCandidates(String summary, List<ClothingCandidate> candidates, boolean reused) {
        if (candidates == null || candidates.isEmpty()) {
            return "没有识别到可可靠提取的单品。请补拍目标衣物的大部分轮廓，确保类别、颜色和主要形状清晰可见。";
        }
        StringBuilder message = new StringBuilder();
        if (!safe(summary).isBlank()) message.append(summary).append('\n');
        message.append("内部候选（仅用于后续工具调用，严禁向用户展示编号）：\n");
        candidates.forEach(candidate -> message.append("- ").append(describe(candidate)).append('\n'));
        message.append("用户只需用名称或描述选择单品；如标签不对，可先修改。只有确认选择后才能提交抠图。");
        return message.toString().strip();
    }
    private static String describe(ClothingCandidate candidate) {
        StringBuilder line = new StringBuilder("candidateId=").append(candidate.id()).append(" | ")
                .append(FashionItemNamer.nameFor(candidate.categoryCode(), candidate.colorPrimary(),
                        candidate.displayName() + " " + candidate.analysisAttributesJson(), candidate.fitCode(), ""));
        line.append(" | ").append(candidate.completenessStatus() == ClothingCompletenessStatus.READY ? "可提交抠图" : "需要补拍");
        if (!safe(candidate.retakeGuidance()).isBlank()) line.append(" | ").append(candidate.retakeGuidance());
        return line.toString();
    }
}
