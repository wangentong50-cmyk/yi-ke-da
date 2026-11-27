package com.example.ykdsummer.fashion.tool;

import com.example.ykdsummer.ai.model.AiArtifact;
import com.example.ykdsummer.ai.model.ToolExecutionEvidence;
import com.example.ykdsummer.ai.service.AiTraceLogger;
import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import com.example.ykdsummer.ai.service.LocalImageAssetStore.StoredImage;
import com.example.ykdsummer.ai.tool.ToolArtifactCollector;
import com.example.ykdsummer.fashion.application.FashionHistorySearchService;
import com.example.ykdsummer.fashion.application.FashionHistorySearchService.Match;
import com.example.ykdsummer.fashion.persistence.FashionHistoryRepository.Entry;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.stereotype.Component;

/** Natural-language recall of the current user's successful try-on outputs. */
@Component
@ConditionalOnBean(FashionHistorySearchService.class)
public class FashionHistoryTools {
    private static final ZoneId USER_ZONE = ZoneId.of("Asia/Shanghai");
    private static final Pattern INTERNAL_IDS = Pattern.compile(
            "(?i)img_[a-z0-9]{8,}|\\b[0-9a-f]{8}-[0-9a-f-]{27,}\\b|assetId\\s*=\\s*[^\\s，；]+");
    private static final Pattern INTERNAL_PREFIX = Pattern.compile(
            "(?s)__ykd_multi_refs__:[^\\n]*(?:\\n|$)");
    private static final Pattern INTERNAL_LINEAGE = Pattern.compile(
            "(?m)^\\s*\\[\\[ykd_visual_plan_person=[^\\]]+]]\\s*\\R?");

    private final FashionHistorySearchService history;
    private final LocalImageAssetStore images;
    private final ToolArtifactCollector artifacts;
    private final AiTraceLogger trace;

    @Autowired
    public FashionHistoryTools(FashionHistorySearchService history, LocalImageAssetStore images,
                               ToolArtifactCollector artifacts, AiTraceLogger trace) {
        this.history = history;
        this.images = images;
        this.artifacts = artifacts;
        this.trace = trace;
    }

    @Tool(name = "search_successful_fashion_history",
            description = "按自然语言查找当前用户过去成功生成的换装/试穿效果，例如“9月换过的黑色长裤”“之前那件蓝色Polo上身效果”。"
                    + "仅检索成功且成品图可读取的多图换装和衣橱单品试穿记录；失败或进行中任务使用任务状态工具。"
                    + "query 填衣物、颜色、人物或换装描述，不要要求用户提供内部编号；模型可从上下文中解析日期并以 yyyy-MM-dd 传入。"
                    + "命中后成品效果图会直接附给用户，回复用自然中文说明时间和衣物，不要输出数据库编号、任务编号或图片资产编号。")
    public String searchSuccessfulFashionHistory(
            @ToolParam(description = "自然语言衣物/换装描述，例如“黑色宽松长裤”“蓝色Polo，只换上衣”。") String query,
            @ToolParam(required = false, description = "可选起始日期，格式 yyyy-MM-dd，按中国时区含当天。") String fromDate,
            @ToolParam(required = false, description = "可选结束日期，格式 yyyy-MM-dd，按中国时区含当天。") String toDate,
            @ToolParam(required = false, description = "最多返回几条候选，默认 3，范围 1 到 5。") Integer limit
    ) {
        String userId = artifacts.userId();
        trace.toolCall("search_successful_fashion_history",
                "queryLength=" + length(query) + ", from=" + safe(fromDate) + ", to=" + safe(toDate));
        InstantRange range;
        try {
            range = range(fromDate, toDate);
        } catch (IllegalArgumentException invalidDate) {
            return "日期我没有解析准确，请用“某年某月”或明确日期再查一次。";
        }
        List<Match> matches = history.search(userId, safe(query), range.from(), range.to(),
                limit == null ? 3 : limit);
        if (matches.isEmpty()) {
            artifacts.recordEvidence(ToolExecutionEvidence.retrievalCompleted(
                    "search_successful_fashion_history", "NO_MATCH", 0));
            return "没有找到符合这段描述且已成功生成的换装效果图。可以试试更具体的颜色、衣物类型或日期；当前衣橱单品可单独按衣物描述查询。";
        }

        StringBuilder result = new StringBuilder("找到以下成功换装记录，已按描述相关度排序；成品效果图会一并发送：");
        int attached = 0;
        int ordinal = 0;
        for (Match match : matches) {
            Entry entry = match.entry();
            Optional<StoredImage> image = images.find(userId, entry.resultAssetId(), entry.resultVersion());
            if (image.isEmpty()) continue;
            ordinal++;
            String description = userFacingDescription(entry.description());
            String when = entry.completedAt() == null ? "时间未记录"
                    : entry.completedAt().atZone(USER_ZONE).toLocalDateTime()
                    .toString().replace('T', ' ');
            result.append("\n- ").append(when).append("：")
                    .append(description.isBlank() ? "换装效果" : description);
            if (entry.kind() == com.example.ykdsummer.fashion.persistence.FashionHistoryRepository.Kind.WARDROBE_TRY_ON) {
                result.append("（衣橱单品试穿）");
            } else {
                result.append("（图片换装）");
            }
            StoredImage stored = image.orElseThrow();
            artifacts.add(AiArtifact.image(images.readBytes(stored), "历史换装成品图", null, 0));
            attached++;
        }
        if (attached == 0) {
            return "找到过相关换装记录，但对应成品图当前无法读取；我不会用其他版本替代。可以换个日期或描述再查。";
        }
        artifacts.recordEvidence(ToolExecutionEvidence.retrievalCompleted(
                "search_successful_fashion_history", "SUCCEEDED", attached));
        String response = result.toString();
        trace.toolResult("search_successful_fashion_history", "matches=" + attached);
        return response;
    }

    private static InstantRange range(String fromDate, String toDate) {
        try {
            LocalDate from = parseDate(fromDate);
            LocalDate to = parseDate(toDate);
            if (from != null && to != null && from.isAfter(to)) {
                throw new IllegalArgumentException("date range is reversed");
            }
            return new InstantRange(
                    from == null ? null : from.atStartOfDay(USER_ZONE).toInstant(),
                    to == null ? null : to.plusDays(1).atStartOfDay(USER_ZONE).toInstant());
        } catch (DateTimeParseException failure) {
            throw new IllegalArgumentException("invalid date", failure);
        }
    }

    private static LocalDate parseDate(String value) {
        String normalized = safe(value);
        return normalized.isBlank() ? null : LocalDate.parse(normalized);
    }

    private static String userFacingDescription(String value) {
        String clean = INTERNAL_PREFIX.matcher(safe(value)).replaceAll(" ");
        clean = INTERNAL_LINEAGE.matcher(clean).replaceAll(" ");
        clean = INTERNAL_IDS.matcher(clean).replaceAll("");
        clean = clean.replaceAll("\\s+", " ").replaceAll("(?i)\\b(?:imageAssetIds|plannedPersonAssetId)\\b", "");
        clean = clean.replaceAll("[\\p{Cntrl}&&[^\\r\\n\\t]]", "").strip();
        return clean.length() <= 360 ? clean : clean.substring(0, 360) + "…";
    }

    private static String safe(String value) {
        return value == null ? "" : value.replace('\u0000', ' ').strip();
    }

    private static int length(String value) {
        return value == null ? 0 : value.length();
    }

    private record InstantRange(java.time.Instant from, java.time.Instant to) { }
}
