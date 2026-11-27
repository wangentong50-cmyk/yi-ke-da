package com.example.ykdsummer.fashion.tool;

import com.example.ykdsummer.ai.model.AiArtifact;
import com.example.ykdsummer.ai.model.ToolExecutionEvidence;
import com.example.ykdsummer.ai.orchestration.CurrentVisualTurn;
import com.example.ykdsummer.ai.orchestration.CurrentAgentWorkflowIntent;
import com.example.ykdsummer.ai.service.AiTraceLogger;
import com.example.ykdsummer.ai.service.ImageTaskStatusStore;
import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import com.example.ykdsummer.ai.tool.AiTool;
import com.example.ykdsummer.ai.tool.ToolArtifactCollector;
import com.example.ykdsummer.fashion.application.FashionSelectedOutfitTryOnService;
import com.example.ykdsummer.fashion.application.FashionSelectedOutfitStore;
import com.example.ykdsummer.fashion.application.FashionPersonTemplateService;
import com.example.ykdsummer.fashion.application.FashionVisualPreviewService;
import com.example.ykdsummer.fashion.application.TemporaryGarmentSelectedOutfitCoordinator;
import java.util.Optional;
import java.util.Optional;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.stereotype.Component;

/** Exact selected-outfit to person-template image-to-image workflow. */
@Component
@ConditionalOnBean(FashionSelectedOutfitTryOnService.class)
public class FashionSelectedOutfitTryOnTools implements AiTool {
    private final FashionSelectedOutfitTryOnService tryOn;
    private final FashionSelectedOutfitStore selections;
    private final FashionVisualPreviewService previews;
    private final LocalImageAssetStore images;
    private final ToolArtifactCollector artifacts;
    private final AiTraceLogger trace;
    private volatile TemporaryGarmentSelectedOutfitCoordinator temporaryOutfits;
    private volatile FashionPersonTemplateService personTemplates;

    public FashionSelectedOutfitTryOnTools(
            FashionSelectedOutfitTryOnService tryOn,
            FashionSelectedOutfitStore selections,
            FashionVisualPreviewService previews,
            LocalImageAssetStore images,
            ToolArtifactCollector artifacts,
            AiTraceLogger trace
    ) {
        this.tryOn = tryOn;
        this.selections = selections;
        this.previews = previews;
        this.images = images;
        this.artifacts = artifacts;
        this.trace = trace;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setTemporaryOutfits(TemporaryGarmentSelectedOutfitCoordinator temporaryOutfits) {
        this.temporaryOutfits = temporaryOutfits;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setPersonTemplates(FashionPersonTemplateService personTemplates) {
        this.personTemplates = personTemplates;
    }

    @Tool(name = "replace_selected_outfit_garment", description =
            "仅当用户已经选中一套真实穿搭，又明确要求只替换其中的上衣、下装或外套时调用。"
            + "先用 search_wardrobe 精确找到新的个人衣物，再传入其 wardrobeItemId 和槽位。"
            + "服务端会更新当前已选方案的对应槽位，保留其他衣物、人物模板和原有穿搭上下文，"
            + "然后重新走整套真实换装与视觉审核；不得改用 virtual_try_on_wardrobe_item，因为单件换装会丢失其他槽位。")
    public String replaceSelectedOutfitGarment(
            @ToolParam(description = "来自 search_wardrobe 的个人衣物 wardrobeItemId") long wardrobeItemId,
            @ToolParam(description = "要替换的槽位：TOP、BOTTOM 或 OUTERWEAR") String garmentRole
    ) {
        String userId = currentUser();
        if (userId == null) return unavailable();
        trace.toolCall("replace_selected_outfit_garment",
                "wardrobeItem=" + wardrobeItemId + ",role=" + safe(garmentRole));
        try {
            FashionVisualPreviewService.WardrobePreview preview = previews.wardrobeItem(userId, wardrobeItemId)
                    .orElseThrow(() -> new IllegalStateException("没有找到这件个人衣物"));
            if (!preview.hasImage()) return "这件衣物没有可用展示图，暂时不能替换到整套穿搭里。";
            var item = preview.item();
            String role = normalizedRole(garmentRole, item.parentCategoryCode(), item.categoryCode());
            FashionSelectedOutfitStore.Garment garment = new FashionSelectedOutfitStore.Garment(
                    "PERSONAL_WARDROBE", item.id(), "", item.displayName(), role,
                    item.categoryCode(), item.colorPrimary(), userId, preview.assetId(), preview.version());
            FashionSelectedOutfitStore.Replacement replacement = selections
                    .replaceSelectedGarment(userId, role, garment)
                    .orElseThrow(() -> new IllegalStateException("当前没有可替换的已选整套穿搭"));
            tryOn.submit(userId);
            artifacts.recordEvidence(ToolExecutionEvidence.taskCreated(
                    "replace_selected_outfit_garment", "RUNNING", 1));
            String preserved = replacement.option().garments().stream()
                    .filter(value -> !value.role().equals(role))
                    .map(FashionSelectedOutfitStore.Garment::displayName)
                    .reduce((left, right) -> left + "、" + right).orElse("其他已选衣物");
            String message = "已提交局部替换整套换装：将" + roleLabel(role) + "改为"
                    + replacement.replacement().displayName() + "，保留" + preserved
                    + "。人物动作、脸部、姿态、鞋子和背景按原人物模板保留；完成视觉审核后自动发图。";
            trace.toolResult("replace_selected_outfit_garment", message);
            return message;
        } catch (com.example.ykdsummer.fashion.application.FashionGarmentSourceException failure) {
            artifacts.recordEvidence(ToolExecutionEvidence.taskRejected("replace_selected_outfit_garment",failure.code()));
            trace.toolFailure("replace_selected_outfit_garment",failure);return failure.getMessage();
        } catch (IllegalStateException failure) {
            trace.toolFailure("replace_selected_outfit_garment", failure);
            return "还不能局部替换：" + safe(failure.getMessage());
        } catch (RuntimeException failure) {
            trace.toolFailure("replace_selected_outfit_garment", failure);
            return "局部替换整套换装提交失败，没有改用单件换装或概念生图。";
        }
    }

    @Tool(name = "virtual_try_on_selected_outfit", description =
            "仅当用户明确说把已选中的整套真实穿搭穿到自己/人物模板上时调用。"
            + "调用前必须已经通过 select_current_outfit 锁定方案；普通试穿需有启用的人物模板。"
            + "在门店已确认的上传照片续接流程中，本轮唯一照片视为试穿确认；先验证并启用本轮人物全身照，再执行当前锁定搭配。照片不合格时只提示重拍，不回退使用旧模板。"
            + "服务端会把方案中固定版本的真实上衣和下装先组成参考板，再调用已配置的图生图网关换衣，"
            + "并用视觉模型审核人物保持、服装类别/颜色和未确认配饰；审核不通过的图片不会发送。"
            + "不得用 generate_image 代替本工具。")
    public String virtualTryOnSelectedOutfit() {
        String userId = currentUser();
        if (userId == null) return unavailable();
        trace.toolCall("virtual_try_on_selected_outfit", "selected=true");
        try {
            boolean storefrontPhotoContinuation = CurrentAgentWorkflowIntent.isTryOnSelectedOutfit()
                    && !CurrentAgentWorkflowIntent.sourceRequestId().isBlank();
            if (storefrontPhotoContinuation) {
                CurrentVisualTurn.State visualTurn = CurrentVisualTurn.current();
                if (!visualTurn.userUpload() || visualTurn.uploadedImages().size() != 1) {
                    return "请单独上传一张清晰的全身照，我会继续试穿。";
                }
                FashionPersonTemplateService templateService = personTemplates;
                if (templateService == null) return "人物试衣模板服务暂时不可用，试穿任务未提交。";
                CurrentVisualTurn.Image person = visualTurn.uploadedImages().getFirst();
                if(CurrentAgentWorkflowIntent.validatedPerson()!=null)validatePinnedPerson(userId,person,templateService);
                else {
                FashionPersonTemplateService.SaveResult saved = templateService.saveFromPhoto(
                        userId, person.assetId(), person.version(), "本轮试穿全身照");
                if (!saved.saved()) {
                    return "这张照片暂时不适合试穿：" + safe(saved.assessment().retakeGuidance())
                            + "。请重新上传清晰全身照，我会继续用当前这套搭配。";
                }
                }
            }
            FashionSelectedOutfitTryOnService.Submission result = tryOn.submit(userId);
            FashionSelectedOutfitTools.recordSourceEvidence(artifacts,"virtual_try_on_selected_outfit",java.util.List.of(result.outfit()));
            if (CurrentAgentWorkflowIntent.isTryOnWorkflow()
                    && !CurrentAgentWorkflowIntent.sourceRequestId().isBlank()) {
                CurrentAgentWorkflowIntent.markTryOnSubmitted();
            }
            String message;
            if (result.reusedExisting()
                    && result.task().status() == ImageTaskStatusStore.Status.SUCCEEDED) {
                artifacts.recordEvidence(ToolExecutionEvidence.taskStatusRead(
                        "virtual_try_on_selected_outfit", "SUCCEEDED", 1));
                Optional<LocalImageAssetStore.StoredImage> output = tryOn.output(userId, result.task());
                output.ifPresent(image -> artifacts.add(AiArtifact.image(images.readBytes(image),
                        "基于当前人物模板和已选真实衣服生成的AI换装图",
                        image.assetId(), image.version())));
                message = output.isPresent()
                        ? "当前已选整套穿搭已经换装完成并通过视觉审核，本轮已重新附上结果图，没有重复提交。"
                        : "当前已选整套穿搭已经换装完成，但结果图片暂时不可读取，没有重复提交。";
            } else if (result.reusedExisting()) {
                artifacts.recordEvidence(ToolExecutionEvidence.taskStatusRead(
                        "virtual_try_on_selected_outfit", "RUNNING", 1));
                message = "当前已选整套穿搭的换装任务已经在处理中，不会重复提交；"
                        + "完成且通过视觉审核后会自动发图。";
            } else {
                artifacts.recordEvidence(ToolExecutionEvidence.taskCreated(
                        "virtual_try_on_selected_outfit", "RUNNING", 1));
                message = "已提交整套换装任务：" + result.outfit().summary()
                        + "。人物模板、上衣和下装图片版本已锁定；完成并通过视觉一致性审核后才会自动发图。";
            }
            trace.toolResult("virtual_try_on_selected_outfit", message);
            return message;
        } catch (com.example.ykdsummer.fashion.application.FashionGarmentSourceException failure) {
            artifacts.recordEvidence(ToolExecutionEvidence.taskRejected("virtual_try_on_selected_outfit",failure.code()));
            trace.toolFailure("virtual_try_on_selected_outfit",failure);return failure.getMessage();
        } catch (IllegalStateException failure) {
            trace.toolFailure("virtual_try_on_selected_outfit", failure);
            String reason = failure.getMessage() == null ? "" : failure.getMessage();
            if (reason.contains("人物")) return "请先上传一张单人全身清楚的照片，再试穿这套。";
            if (reason.contains("选择")) return "还不能整套换装：请先明确选择第1、第2或第3套真实方案。";
            return "还不能整套换装：" + reason;
        } catch (RuntimeException failure) {
            trace.toolFailure("virtual_try_on_selected_outfit", failure);
            return "整套换装任务提交失败，没有改用概念生图，请稍后重试。";
        }
    }

    @Tool(name = "virtual_try_on_temporary_outfit", description =
            "只在用户明确要求把刚才选中的临时上传衣物与外部候选穿到自己身上时调用。"
            + "调用前必须已有同一张未过期上传图上的已选衣物和已锁定的外部真实候选。"
            + "若本轮又上传唯一一张清晰人物全身照，会先验证并启用它作为试衣模板，再提交试穿；"
            + "否则使用已启用的人物模板。照片不合格时只追问补拍，不会改用旧人物图。"
            + "服务端重新校验图片版本、候选版本和会话归属；外部参考图只存于一小时临时区，不加入个人衣橱。"
            + "然后复用已审核的异步整套试穿流水线，保留人物模板并在视觉一致性审核通过后才发图。")
    public String virtualTryOnTemporaryOutfit() {
        String userId = currentUser();
        if (userId == null) return unavailable();
        TemporaryGarmentSelectedOutfitCoordinator coordinator = temporaryOutfits;
        if (coordinator == null) return "临时搭配试穿服务暂时不可用，没有生成图片。";
        try {
            CurrentVisualTurn.State visualTurn = CurrentVisualTurn.current();
            if (visualTurn.userUpload()) {
                if (visualTurn.uploadedImages().size() != 1) {
                    return "这轮有多张新照片，无法确定哪张是你本人全身照。请单独发送一张清晰全身照后再试。";
                }
                FashionPersonTemplateService templateService = personTemplates;
                if (templateService == null) return "人物试衣模板服务暂时不可用，试穿任务未提交。";
                CurrentVisualTurn.Image person = visualTurn.uploadedImages().getFirst();
                if(CurrentAgentWorkflowIntent.validatedPerson()!=null)validatePinnedPerson(userId,person,templateService);
                else {
                FashionPersonTemplateService.SaveResult saved = templateService.saveFromPhoto(
                        userId, person.assetId(), person.version(), "本轮试穿全身照");
                if (!saved.saved()) {
                    return "这张照片还不能作为试穿人物模板："
                            + safe(saved.assessment().retakeGuidance()) + "。请重发清晰全身照。";
                }
                }
            }
            coordinator.prepare(userId);
            return virtualTryOnSelectedOutfit();
        } catch (IllegalStateException failure) {
            trace.toolFailure("virtual_try_on_temporary_outfit", failure);
            return "还不能试穿这套临时搭配：" + safe(failure.getMessage())
                    + "。请先选好同一张图片里的衣物和外部候选，并确认人物模板有效。";
        } catch (RuntimeException failure) {
            trace.toolFailure("virtual_try_on_temporary_outfit", failure);
            return "临时搭配试穿没有提交成功；未改用概念图，也没有改动你的个人衣橱。";
        }
    }

    @Tool(name = "check_temporary_outfit_tryon_status", description =
            "用户询问刚才临时上传衣物与外部候选的试穿进度或结果时调用。"
            + "只恢复同一临时选择会话并读取真实图片任务状态；成功时附上已审核结果，不重新提交生成。")
    public String checkTemporaryOutfitTryOnStatus() {
        String userId = currentUser();
        if (userId == null) return unavailable();
        TemporaryGarmentSelectedOutfitCoordinator coordinator = temporaryOutfits;
        if (coordinator == null) return "临时搭配试穿服务暂时不可用。";
        try {
            coordinator.prepare(userId);
            return checkSelectedOutfitTryOnStatus();
        } catch (IllegalStateException failure) {
            trace.toolFailure("check_temporary_outfit_tryon_status", failure);
            return "当前没有可恢复的临时搭配试穿会话：" + safe(failure.getMessage()) + "。";
        }
    }

    @Tool(name = "retry_temporary_outfit_tryon", description =
            "只在用户明确要求重试上一张临时上传衣物与外部候选的失败试穿图时调用。"
            + "先重新锁定同一用户、图片版本、公共候选版本和人物模板；只重试已确认失败的任务，不重复运行中的任务。")
    public String retryTemporaryOutfitTryOn() {
        String userId = currentUser();
        if (userId == null) return unavailable();
        TemporaryGarmentSelectedOutfitCoordinator coordinator = temporaryOutfits;
        if (coordinator == null) return "临时搭配试穿服务暂时不可用，没有重新提交任务。";
        try {
            coordinator.prepare(userId);
            return retryFailedSelectedOutfit()
                    .orElse("当前临时搭配没有可重试的失败试穿任务，没有重复提交。" );
        } catch (IllegalStateException failure) {
            trace.toolFailure("retry_temporary_outfit_tryon", failure);
            return "当前临时搭配无法安全重试：" + safe(failure.getMessage()) + "。";
        }
    }

    /**
     * Deterministic retry entry point used by short natural-language follow-ups.
     * A selected-outfit task is also present in the generic image-task ledger,
     * but retrying it through create_image_revision would lose the pinned
     * person template and visual audit workflow.
     */
    public Optional<String> retryFailedSelectedOutfit() {
        String userId = currentUser();
        if (userId == null) return Optional.empty();
        Optional<com.example.ykdsummer.ai.service.ImageTaskStatusStore.ImageTask> current = tryOn.currentTask(userId);
        if (current.isEmpty()
                || current.orElseThrow().status() != com.example.ykdsummer.ai.service.ImageTaskStatusStore.Status.FAILED) {
            return Optional.empty();
        }
        trace.toolCall("retry_selected_outfit", "task=" + current.orElseThrow().taskId());
        try {
            FashionSelectedOutfitTryOnService.Submission result = tryOn
                    .retryFailedCurrentTask(userId, current.orElseThrow().taskId())
                    .orElseThrow(() -> new IllegalStateException("当前没有可重试的整套换装任务"));
            artifacts.recordEvidence(ToolExecutionEvidence.taskCreated(
                    "retry_selected_outfit", "RUNNING", 1));
            String message = "已按当前选中的整套穿搭重新提交换装任务：" + result.outfit().summary()
                    + "。人物模板、上衣和下装会重新锁定并经过视觉审核；"
                    + "完成后自动发图（任务编号 " + result.task().taskId() + "）。";
            trace.toolResult("retry_selected_outfit", message);
            return Optional.of(message);
        } catch (RuntimeException failure) {
            trace.toolFailure("retry_selected_outfit", failure);
            return Optional.of("当前整套换装无法重试：" + safe(failure.getMessage())
                    + "。没有改用普通图片修改。");
        }
    }

    @Tool(name = "check_selected_outfit_tryon_status", description =
            "用户询问最近整套换装‘好了嘛、图片呢、还在生成吗、为什么失败’时调用。"
            + "只读取真实图片任务状态；成功时会把已保存的换装图重新附到本轮回复。"
            + "不得根据聊天历史猜测运行状态。")
    public String checkSelectedOutfitTryOnStatus() {
        String userId = currentUser();
        if (userId == null) return unavailable();
        trace.toolCall("check_selected_outfit_tryon_status", "latest-selected-outfit");
        Optional<ImageTaskStatusStore.ImageTask> current = tryOn.currentTask(userId);
        if (current.isEmpty()) {
            String message = "当前没有已提交的整套换装任务。";
            trace.toolResult("check_selected_outfit_tryon_status", message);
            return message;
        }
        ImageTaskStatusStore.ImageTask task = current.orElseThrow();
        artifacts.recordEvidence(ToolExecutionEvidence.taskStatusRead(
                "check_selected_outfit_tryon_status", task.status().name(), 1));
        String message = switch (task.status()) {
            case RUNNING -> "整套换装任务正在真实后台处理中；完成且通过视觉审核后才会发图。";
            case FAILED -> "最近整套换装没有通过：" + safe(task.failureSummary()) + "。";
            case UNKNOWN -> "上次换装的外部结果尚未核实，选款已保留；请查询原任务回执，不能直接重新生成。";
            case SUCCEEDED -> {
                Optional<LocalImageAssetStore.StoredImage> output = tryOn.output(userId, task);
                if (output.isPresent()) {
                    LocalImageAssetStore.StoredImage image = output.orElseThrow();
                    artifacts.add(AiArtifact.image(images.readBytes(image),
                            "基于当前人物模板和已选真实衣服生成的AI换装图",
                            image.assetId(), image.version()));
                    yield "最近整套换装已完成并通过视觉审核，本轮已重新附上结果图。";
                }
                yield "最近整套换装状态为成功，但结果图片当前不可读取，没有谎称已经发送。";
            }
        };
        trace.toolResult("check_selected_outfit_tryon_status", message);
        return message;
    }

    private String currentUser() {
        String userId = artifacts.userId();
        return userId == null || userId.isBlank() || "unknown".equalsIgnoreCase(userId) ? null : userId;
    }

    private void validatePinnedPerson(String user,CurrentVisualTurn.Image upload,FashionPersonTemplateService templates) {
        var pinned=CurrentAgentWorkflowIntent.validatedPerson();
        if(pinned==null||!user.equals(pinned.user())||templates.active(user)
            .filter(p->p.sourceAssetId().equals(pinned.asset())&&p.sourceAssetVersion()==pinned.version()).isEmpty())
            throw new IllegalStateException("人物照片已变化，请按当前照片继续");
        var image=images.find(user,upload.assetId(),upload.version()).orElseThrow(()->new IllegalStateException("本轮原照片暂不可读取"));
        String hash=image.contentHash();if(hash==null||hash.isBlank())hash=LocalImageAssetStore.sha256(images.readBytes(image));
        if(!pinned.hash().equals(hash))throw new IllegalStateException("本轮照片与已验证的人物照片不一致，未提交试穿");
    }

    private static String unavailable() {
        return "当前会话身份不可用，暂时不能操作整套换装。";
    }

    private static String safe(String value) {
        return value == null ? "" : value.replace('\u0000', ' ').replace('\n', ' ').strip();
    }

    private static String normalizedRole(String requested, String parent, String category) {
        String value = safe(requested).toUpperCase(java.util.Locale.ROOT);
        if (value.isBlank()) value = safe(parent).toUpperCase(java.util.Locale.ROOT);
        if (value.isBlank()) value = safe(category).toUpperCase(java.util.Locale.ROOT);
        return switch (value) {
            case "上衣", "TOP", "T_SHIRT", "SHIRT", "KNITWEAR" -> "TOP";
            case "下装", "裤子", "BOTTOM", "JEANS", "STRAIGHT_PANTS", "SKIRT" -> "BOTTOM";
            case "外套", "OUTERWEAR", "JACKET" -> "OUTERWEAR";
            default -> value;
        };
    }

    private static String roleLabel(String role) {
        return switch (safe(role).toUpperCase(java.util.Locale.ROOT)) {
            case "TOP" -> "上衣";
            case "BOTTOM" -> "下装";
            case "OUTERWEAR" -> "外套";
            default -> role;
        };
    }
}
