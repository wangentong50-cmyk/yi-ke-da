package com.example.ykdsummer.fashion.tool;

import com.example.ykdsummer.fashion.application.FashionCoreService;
import com.example.ykdsummer.fashion.domain.FashionUserPreference;
import com.example.ykdsummer.fashion.domain.FashionUserProfile;
import java.util.List;
import java.util.Optional;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;

/** Deterministic read path for a pure profile request when the model returns no final text. */
@ConditionalOnBean(FashionCoreService.class)
public class FashionProfileCommandHandler {
    private final FashionCoreService fashion;

    public FashionProfileCommandHandler(FashionCoreService fashion) {
        this.fashion = fashion;
    }

    public Optional<String> handle(String externalUserId, String prompt) {
        if (externalUserId == null || externalUserId.isBlank() || !isPureProfileRequest(prompt)) {
            return Optional.empty();
        }
        try {
            FashionUserProfile profile = fashion.profile(externalUserId);
            List<FashionUserPreference> preferences = fashion.preferences(externalUserId);
            return Optional.of(describe(profile, preferences));
        } catch (RuntimeException failure) {
            return Optional.of("读取穿搭档案失败，请稍后再试。");
        }
    }

    private static boolean isPureProfileRequest(String prompt) {
        String value = prompt == null ? "" : prompt.strip().toLowerCase(java.util.Locale.ROOT);
        boolean profile = containsAny(value, "个人时尚档案", "个人档案", "穿衣偏好", "穿衣风格", "风格偏好");
        boolean compound = containsAny(value, "搭配", "穿搭", "推荐", "查衣橱", "找衣服", "添加", "保存");
        return profile && !compound;
    }

    private static String describe(FashionUserProfile profile, List<FashionUserPreference> preferences) {
        StringBuilder result = new StringBuilder("当前穿搭画像：");
        boolean hasProfile = false;
        if (profile != null && notBlank(profile.genderExpression())) {
            result.append("性别表达 ").append(profile.genderExpression());
            hasProfile = true;
        }
        if (profile != null && notBlank(profile.styleSummary())) {
            appendSeparator(result, hasProfile).append("风格 ").append(profile.styleSummary());
            hasProfile = true;
        }
        if (profile != null && (profile.budgetMin() != null || profile.budgetMax() != null)) {
            appendSeparator(result, hasProfile).append("预算 ")
                    .append(profile.budgetMin() == null ? "未设下限" : profile.budgetMin().stripTrailingZeros().toPlainString())
                    .append(" - ")
                    .append(profile.budgetMax() == null ? "未设上限" : profile.budgetMax().stripTrailingZeros().toPlainString());
            hasProfile = true;
        }
        if (profile != null && profile.commonOccasions() != null && !profile.commonOccasions().isEmpty()) {
            appendSeparator(result, hasProfile).append("常见场景 ")
                    .append(String.join("、", profile.commonOccasions()));
            hasProfile = true;
        }
        if (!hasProfile) result.append("暂未补充明确资料");
        if (preferences == null || preferences.isEmpty()) {
            result.append("\n已确认偏好：暂无。");
        } else {
            result.append("\n已确认偏好：");
            preferences.forEach(value -> result.append("NEGATIVE".equalsIgnoreCase(value.polarity())
                    ? "不偏好 " : "偏好 ").append(value.valueCode()).append("；"));
        }
        return result.toString();
    }

    private static StringBuilder appendSeparator(StringBuilder result, boolean alreadyHasValue) {
        return alreadyHasValue ? result.append("；") : result;
    }

    private static boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }

    private static boolean containsAny(String value, String... tokens) {
        for (String token : tokens) if (value.contains(token)) return true;
        return false;
    }
}
