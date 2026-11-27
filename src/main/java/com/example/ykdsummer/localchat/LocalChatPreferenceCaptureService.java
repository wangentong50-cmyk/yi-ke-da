package com.example.ykdsummer.localchat;

import com.example.ykdsummer.ai.service.TemporaryGarmentReferenceStore;
import com.example.ykdsummer.fashion.application.FashionDatasetCandidateService;
import com.example.ykdsummer.fashion.application.FashionExternalSelectionStore;
import com.example.ykdsummer.fashion.domain.FashionExternalCandidate;
import com.example.ykdsummer.fashion.application.FashionCoreService;
import com.example.ykdsummer.fashion.domain.FashionPreferenceUpdate;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

/** Persists low-confidence, explicitly clicked feedback from structured candidate attributes. */
@Service
public class LocalChatPreferenceCaptureService {
    private static final BigDecimal CLICK_WEIGHT = new BigDecimal("0.45");
    private static final BigDecimal CLICK_CONFIDENCE = new BigDecimal("0.60");

    private final TemporaryGarmentReferenceStore temporaryReferences;
    private final ObjectProvider<FashionCoreService> fashionCore;
    private final FashionExternalSelectionStore externalSelections;
    private final FashionDatasetCandidateService datasetCandidates;

    public LocalChatPreferenceCaptureService(
            TemporaryGarmentReferenceStore temporaryReferences,
            ObjectProvider<FashionCoreService> fashionCore
    ) {
        this(temporaryReferences, fashionCore,
                (FashionExternalSelectionStore) null, (FashionDatasetCandidateService) null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public LocalChatPreferenceCaptureService(
            TemporaryGarmentReferenceStore temporaryReferences,
            ObjectProvider<FashionCoreService> fashionCore,
            ObjectProvider<FashionExternalSelectionStore> externalSelections,
            ObjectProvider<FashionDatasetCandidateService> datasetCandidates
    ) {
        this(temporaryReferences, fashionCore, externalSelections.getIfAvailable(), datasetCandidates.getIfAvailable());
    }

    private LocalChatPreferenceCaptureService(
            TemporaryGarmentReferenceStore temporaryReferences,
            ObjectProvider<FashionCoreService> fashionCore,
            FashionExternalSelectionStore externalSelections,
            FashionDatasetCandidateService datasetCandidates
    ) {
        this.temporaryReferences = temporaryReferences;
        this.fashionCore = fashionCore;
        this.externalSelections = externalSelections;
        this.datasetCandidates = datasetCandidates;
    }

    public CaptureResult recordSelectedExternalCandidate(String userId, String polarity) {
        if (userId == null || userId.isBlank()) return CaptureResult.notRecorded("身份不可用");
        String normalizedPolarity = normalizePolarity(polarity);
        if (normalizedPolarity.isBlank()) return CaptureResult.notRecorded("反馈类型无效");
        PreferenceCandidate candidate = temporaryReferences.selectedExternalCandidate(userId)
                .map(value -> new PreferenceCandidate(value.displayName(), value.categoryCode(),
                        value.subCategoryCode(), value.colorPrimary(), value.fitCode(), value.patternCode(),
                        value.styleTags()))
                .orElseGet(() -> selectedCatalogCandidate(userId));
        if (candidate == null) return CaptureResult.notRecorded("当前候选没有可沉淀的结构化数据");
        FashionCoreService core = fashionCore.getIfAvailable();
        if (core == null) return CaptureResult.notRecorded("持久化服务当前不可用");

        String evidence = "工作台对候选“" + bounded(candidate.displayName(), 96) + "”点击了"
                + ("POSITIVE".equals(normalizedPolarity) ? "喜欢" : "不喜欢");
        List<FashionPreferenceUpdate> updates = new ArrayList<>();
        add(updates, "CATEGORY", firstKnown(candidate.subCategoryCode(), candidate.categoryCode()),
                normalizedPolarity, evidence);
        add(updates, "COLOR", candidate.colorPrimary(), normalizedPolarity, evidence);
        add(updates, "FIT", candidate.fitCode(), normalizedPolarity, evidence);
        add(updates, "PATTERN", candidate.patternCode(), normalizedPolarity, evidence);
        candidate.styleTags().stream().limit(3)
                .forEach(style -> add(updates, "STYLE", style, normalizedPolarity, evidence));
        if (updates.isEmpty()) return CaptureResult.notRecorded("候选缺少可确认的类别或属性字段");

        List<?> saved = core.updatePreferences(userId, updates);
        return new CaptureResult(true, saved.size(), candidate.displayName());
    }

    private PreferenceCandidate selectedCatalogCandidate(String userId) {
        if (externalSelections == null || datasetCandidates == null) return null;
        FashionExternalSelectionStore.Recommendation recommendation =
                externalSelections.currentRecommendation(userId).orElse(null);
        if (recommendation == null || recommendation.selectedRank() == null) return null;
        String candidateCode = recommendation.options().stream()
                .filter(option -> option.rank() == recommendation.selectedRank())
                .map(FashionExternalSelectionStore.RecommendationOption::candidateCode)
                .findFirst().orElse("");
        FashionExternalCandidate candidate = datasetCandidates.findByCandidateCode(candidateCode).orElse(null);
        if (candidate == null) return null;
        return new PreferenceCandidate(candidate.displayName(), candidate.categoryCode(),
                candidate.subCategoryCode(), candidate.colorPrimary(), candidate.fitCode(),
                candidate.patternCode(), candidate.styleTags());
    }

    private static void add(List<FashionPreferenceUpdate> updates, String dimension, String value,
                            String polarity, String evidence) {
        String code = normalizeCode(value);
        if (code.isBlank() || "UNKNOWN".equals(code) || "UNSPECIFIED".equals(code)) return;
        updates.add(new FashionPreferenceUpdate(dimension, code, polarity, CLICK_WEIGHT, CLICK_CONFIDENCE,
                "WEB_CLICK_FEEDBACK", evidence));
    }

    private static String firstKnown(String preferred, String fallback) {
        return preferred == null || preferred.isBlank() || "UNKNOWN".equalsIgnoreCase(preferred)
                ? fallback : preferred;
    }

    private static String normalizePolarity(String polarity) {
        String value = polarity == null ? "" : polarity.strip().toUpperCase(Locale.ROOT);
        return "POSITIVE".equals(value) || "NEGATIVE".equals(value) ? value : "";
    }

    private static String normalizeCode(String value) {
        return value == null ? "" : value.strip().toUpperCase(Locale.ROOT)
                .replaceAll("[^A-Z0-9_]+", "_").replaceAll("^_+|_+$", "");
    }

    private static String bounded(String value, int max) {
        if (value == null) return "";
        String safe = value.replace('\u0000', ' ').replace('\n', ' ').strip();
        return safe.length() <= max ? safe : safe.substring(0, max);
    }

    public record CaptureResult(boolean recorded, int dimensionsSaved, String candidateName, String reason) {
        private static CaptureResult notRecorded(String reason) {
            return new CaptureResult(false, 0, "", reason);
        }

        private CaptureResult(boolean recorded, int dimensionsSaved, String candidateName) {
            this(recorded, dimensionsSaved, candidateName, "");
        }
    }

    private record PreferenceCandidate(String displayName, String categoryCode, String subCategoryCode,
            String colorPrimary, String fitCode, String patternCode, List<String> styleTags) {
        private PreferenceCandidate {
            styleTags = styleTags == null ? List.of() : List.copyOf(styleTags);
        }
    }
}
