package com.example.ykdsummer.ai.service;

import com.example.ykdsummer.ai.service.LocalImageAssetStore.StoredImage;
import com.example.ykdsummer.fashion.application.FashionSelectedOutfitStore;
import com.example.ykdsummer.fashion.domain.FashionTryOnContract.OriginalAppearance;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Service;

/** Compares generated clothing against owned source photographs, independently of matching labels. */
@Service
public class OriginalGarmentAppearanceReview {
    public static final String POLICY = "original-garment-appearance-v1";
    public static final String EXTRACTION_POLICY = "original-garment-extraction-v2";
    private final LocalImageAssetStore images;
    private final ImageInspectionService inspection;

    public OriginalGarmentAppearanceReview(LocalImageAssetStore images, ImageInspectionService inspection) {
        this.images = images;
        this.inspection = inspection;
    }

    /** Capture before dispatch. Missing original provenance must never silently become an optional check. */
    public static List<OriginalAppearance> capture(String user, List<FashionSelectedOutfitStore.Garment> garments,
                                                   LocalImageAssetStore images) {
        var originals = new ArrayList<OriginalAppearance>();
        for (var garment : garments) {
            if (!"TEMPORARY_UPLOAD".equals(garment.scope())) continue;
            var origin = garment.origin();
            if (origin == null || !user.equals(origin.sourceOwner()))
                throw new IllegalStateException("本人衣物缺少可核对的原照片，请重新选择本人衣物");
            var original = images.find(user, origin.sourceAssetId(), origin.sourceVersion())
                    .orElseThrow(() -> new IllegalStateException("本人衣物原照片已不可用，请重新上传"));
            requireOriginal(original, origin.sourceHash());
            originals.add(new OriginalAppearance(garment.role(), original.assetId(), original.version(),
                    original.contentHash(), List.of()));
        }
        return List.copyOf(originals);
    }

    public String review(String user, StoredImage output, List<OriginalAppearance> originals, boolean extraction) {
        if (originals == null || originals.isEmpty()) return "PASS";
        var evidence = new ArrayList<String>();
        for (var pinned : originals) {
            StoredImage source;
            try {
                source = images.find(user, pinned.assetId(), pinned.assetVersion()).orElseThrow();
                requireOriginal(source, pinned.sourceSha256());
                if (!pinned.sourceSha256().equalsIgnoreCase(LocalImageAssetStore.sha256(images.readBytes(source))))
                    return "FAIL\n原衣物照片内容已变化，未放行生成结果";
            } catch (RuntimeException unavailable) {
                return "FAIL\n原衣物照片已过期或无法核实，未放行生成结果";
            }
            String question = "第1张是" + (extraction ? "从照片提取的单品图" : "最终试穿结果")
                    + "，第2张是顾客上传的原照片。只核对原照片中部位为" + pinned.role() + switch(pinned.role()){case "BOTTOM"->"（下装：裤子或裙子，不是衬衫）";case "TOP"->"（上衣，不是裤子）";case "OUTERWEAR"->"（外套，不是内搭或裤子）";default->"";} + "的那件衣物。"
                    + (pinned.locator().isEmpty() ? "" : "衣物内部定位区域=" + pinned.locator()
                        + "；这是内部取色区，不是完整轮廓，请对照包含此区域的整件衣物。")
                    + "原照片可见衣物是颜色、图案、版型和结构的外观依据，不能按识别标签、用户确认的颜色名称或标准色盘重新染色。"
                    + "只比较该件衣物，不比较原照片里其他衣服、人物和背景。允许自然褶皱、透视、遮挡及合理光照差异，"
                    + "但灰蓝变白、灰绿变鲜绿、明显更换色相或大幅漂白等属于MAIN_COLOR=DIFFERENT。"
                    + "关键图案、条纹、口袋和可见结构不得被重画为另一款。双方确实不可见的结构可记NOT_VISIBLE，不猜测隐藏部分。"
                    + (extraction ? "结果应是该件独立衣物，不得包含人物、其他衣服或把内部小块布料当整件衣服。" : "");
            final String verdict;
            try {
                verdict = extraction?inspection.inspectExtractionReferences(List.of(output,source),question,pinned.role()):inspection.inspectAuditReferences(List.of(output, source), question,
                        ImageInspectionService.AuditScope.TARGET_GARMENT);
            } catch (RuntimeException unavailable) {
                return ImageInspectionService.TEMPORARY_UNAVAILABLE_REPLY;
            }
            if (ImageInspectionService.isTemporaryUnavailableReply(verdict)) return verdict;
            if (verdict == null || !verdict.strip().split("\\R", 2)[0].equalsIgnoreCase("PASS"))
                return "FAIL\n原衣物外观核对未通过：" + pinned.role() + "：" + (verdict == null ? "无审核结果" : verdict);
            evidence.add(pinned.role() + "原照片外观一致");
        }
        return "PASS\n" + String.join("；", evidence);
    }

    private static void requireOriginal(StoredImage source, String expectedHash) {
        if (!"uploaded".equalsIgnoreCase(source.source()) || source.createdAt() == null
                || !source.createdAt().plus(TemporaryGarmentReferenceStore.RETENTION).isAfter(Instant.now())
                || expectedHash == null || !expectedHash.matches("[a-fA-F0-9]{64}")
                || !expectedHash.equalsIgnoreCase(source.contentHash()))
            throw new IllegalStateException("本人衣物原照片已过期或版本不一致");
    }
}
