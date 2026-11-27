package com.example.ykdsummer.fashion.tool;

import com.example.ykdsummer.ai.service.AiChatService.AssistantAnswer;
import com.example.ykdsummer.ai.tool.ToolArtifactCollector;
import com.example.ykdsummer.fashion.application.FashionSelectedOutfitStore;
import com.example.ykdsummer.fashion.domain.FashionFollowUpIntent;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Deterministic dispatcher for unambiguous follow-ups on a real outfit.
 *
 * <p>The LLM still performs scene understanding and retrieval. Once the server
 * already owns a source-aware recommendation, short commands such as
 * "选择第一套" and "把这套穿到我身上" must mutate that exact state instead
 * of giving the model an opportunity to claim success without a tool call.</p>
 */
public class FashionSelectedOutfitCommandHandler {
    private static final Pattern RANK = Pattern.compile("第\\s*(10|[1-9一二两三四五六七八九十])\\s*套");
    private static final Pattern ACTION_RANK = Pattern.compile(
            "(?:改选|改为|换成|换为|选择|选|锁定|看看|查看|试穿|穿|要)\\s*第?\\s*"
                    + "(10|[1-9一二两三四五六七八九十])\\s*套?");

    private final FashionSelectedOutfitStore selections;
    private final FashionSelectedOutfitTools outfitTools;
    private final FashionSelectedOutfitTryOnTools tryOnTools;
    private final ToolArtifactCollector artifacts;

    @Autowired
    public FashionSelectedOutfitCommandHandler(
            FashionSelectedOutfitStore selections,
            ObjectProvider<FashionSelectedOutfitTools> outfitTools,
            ObjectProvider<FashionSelectedOutfitTryOnTools> tryOnTools,
            ToolArtifactCollector artifacts
    ) {
        this(selections, outfitTools.getIfAvailable(), tryOnTools.getIfAvailable(), artifacts);
    }

    FashionSelectedOutfitCommandHandler(
            FashionSelectedOutfitStore selections,
            FashionSelectedOutfitTools outfitTools,
            FashionSelectedOutfitTryOnTools tryOnTools,
            ToolArtifactCollector artifacts
    ) {
        this.selections = selections;
        this.outfitTools = outfitTools;
        this.tryOnTools = tryOnTools;
        this.artifacts = artifacts;
    }

    /** Text-only retry commands may still carry the previous image as context. */
    public static boolean isDeterministicFollowUp(String message) {
        String text = safe(message);
        return containsAny(text, "重试刚才的换装", "重试刚才换装", "重试换装", "再试一次换装",
                "重新试换装", "重新生成换装", "重试图片", "重试刚才的图片",
                "重新生成刚才的图片", "重试上一次图片", "重试照片", "重试刚才的照片",
                "重新生成刚才的照片", "重试上一次照片") || isBoardSwapRequest(text);
    }

    public Optional<AssistantAnswer> handle(String userId, String message) {
        String text = safe(message);
        FashionSelectedOutfitStore.Recommendation current = selections.current(userId).orElse(null);
        if (userId == null || userId.isBlank() || text.isBlank() || current == null || outfitTools == null) {
            return Optional.empty();
        }
        Integer[] boardSwap = boardSwapRanks(text);
        String boardSwapRole = boardSwapRole(text);
        boolean boardSwapRequest = isBoardSwapRequest(text);
        if (boardSwapRequest) {
            artifacts.begin(userId);
            try {
                String result = outfitTools.showSwappedOutfitBoard(
                        boardSwap[0], boardSwap[1], boardSwapRole);
                ToolArtifactCollector.Snapshot snapshot = artifacts.finishSnapshot();
                return Optional.of(new AssistantAnswer(result, snapshot.artifacts()));
            } catch (RuntimeException failure) {
                artifacts.discard();
                return Optional.of(AssistantAnswer.text(
                        "这次没有成功生成替换后的组图，原有搭配没有被当作真人换装处理。"));
            }
        }
        // Source changes and replacement requests must return to retrieval routing.
        // Replaying the current board here would silently ignore the user's new constraint.
        if (FashionFollowUpIntent.requestsReplacement(text)
                || FashionFollowUpIntent.requestsPersonal(text)
                || FashionFollowUpIntent.requestsExternal(text)) {
            return Optional.empty();
        }
        Integer rank = rank(text);
        boolean tryOnStatus = containsAny(text, "试穿进度", "换装进度", "试穿状态", "换装状态",
                "试穿好了吗", "换装好了吗", "试穿完成了吗", "换装完成了吗",
                "试穿完成没", "换装完成没", "试穿图片呢", "换装图片呢",
                "换装结果怎么样", "试穿结果怎么样", "换装结果呢", "试穿结果呢",
                "换装生成了吗", "试穿生成了吗", "换装出图了吗", "试穿出图了吗",
                "换装图片出来了吗", "试穿图片出来了吗", "换装还在生成吗", "试穿还在生成吗",
                "任务到底是什么状态", "任务现在什么状态", "当前任务状态",
                "刚才有没有成功", "是否成功");
        boolean tryOnNegated = containsAny(text, "不要试穿", "不试穿", "先不试穿", "暂不试穿",
                "不用试穿", "不要换装", "不换装", "先不换装", "不要换衣", "不换衣", "先不换衣",
                "不要生成换装图", "暂时不要生成换装图", "先不要生成换装图",
                "不要生成真人换装图", "暂时不要生成真人换装图", "先不要生成真人换装图",
                "不生成真人换装图", "暂不生成真人换装图");
        boolean tryOn = !tryOnNegated && containsAny(text, "穿到我身上", "穿我身上", "穿到身上", "穿到模特", "穿到真人",
                "穿到图片", "穿到照片", "穿到我保存的真人模特图", "换到模特图", "换到真人模特图",
                "试穿", "换装", "换衣");
        boolean retry = containsAny(text, "重试", "再试一次", "重新试", "重新生成")
                && containsAny(text, "换装", "试穿", "上身", "那套", "刚才", "图片", "照片");
        boolean board = containsAny(text, "放一起", "拼图", "拼接图", "组图", "套图", "合成图",
                "搭配板", "真实图片", "真实图", "把这几套做成", "把这五套做成", "合成一张");
        boolean bareRank = rank != null && (text.matches("(?:10|[1-9一二两三四五六七八九十])")
                || text.matches("第?\\s*(?:10|[1-9一二两三四五六七八九十])\\s*套"));
        boolean select = rank != null && (bareRank
                || containsAny(text, "选", "锁定", "就要", "要第", "不错", "这套"));
        if (!tryOnStatus && !tryOn && !retry && !board && !select) return Optional.empty();
        if ((tryOnStatus || tryOn) && tryOnTools == null) return Optional.empty();

        artifacts.begin(userId);
        try {
            String result;
            if (retry && tryOnTools != null) {
                Optional<String> retried = tryOnTools.retryFailedSelectedOutfit();
                if (retried.isPresent()) {
                    ToolArtifactCollector.Snapshot snapshot = artifacts.finishSnapshot();
                    return Optional.of(new AssistantAnswer(retried.orElseThrow(), snapshot.artifacts()));
                }
            }
            if (tryOnStatus) {
                result = tryOnTools.checkSelectedOutfitTryOnStatus();
            } else if (tryOn) {
                String selected = rank == null ? "" : outfitTools.selectCurrentOutfit(rank);
                String submitted = tryOnTools.virtualTryOnSelectedOutfit();
                result = selected.isBlank() ? submitted : selected + "\n" + submitted;
            } else if (board) {
                result = outfitTools.showSelectedOutfitBoard(rank);
            } else {
                result = outfitTools.selectCurrentOutfit(rank);
            }
            ToolArtifactCollector.Snapshot snapshot = artifacts.finishSnapshot();
            return Optional.of(new AssistantAnswer(result, snapshot.artifacts()));
        } catch (RuntimeException failure) {
            artifacts.discard();
            return Optional.of(AssistantAnswer.text(
                    "这次没有成功执行真实穿搭操作，请稍后重试；系统没有改用概念生图。"));
        }
    }

    private static Integer rank(String value) {
        String normalized = safe(value);
        if (normalized.matches("(?:10|[1-9一二两三四五六七八九十])")) {
            return parseRank(normalized);
        }
        Integer targeted = null;
        Matcher action = ACTION_RANK.matcher(normalized);
        while (action.find()) {
            targeted = parseRank(action.group(1));
        }
        if (targeted != null) return targeted;
        Matcher matcher = RANK.matcher(value);
        Integer last = null;
        while (matcher.find()) {
            last = parseRank(matcher.group(1));
        }
        return last;
    }

    private static Integer parseRank(String value) {
        return switch (value.toLowerCase(Locale.ROOT)) {
            case "1", "一" -> 1;
            case "2", "二" -> 2;
            case "3", "三" -> 3;
            case "4", "四" -> 4;
            case "5", "五" -> 5;
            case "6", "六" -> 6;
            case "7", "七" -> 7;
            case "8", "八" -> 8;
            case "9", "九" -> 9;
            case "10", "十" -> 10;
            default -> null;
        };
    }

    private static Integer[] boardSwapRanks(String text) {
        Matcher matcher = RANK.matcher(text);
        java.util.ArrayList<Integer> ranks = new java.util.ArrayList<>();
        while (matcher.find()) {
            Integer parsed = parseRank(matcher.group(1));
            if (parsed != null) ranks.add(parsed);
        }
        if (ranks.size() < 2) return null;
        boolean sourceToTarget = text.contains("换到") || text.contains("替换到")
                || text.contains("改到");
        Integer first = ranks.get(0);
        Integer second = ranks.get(1);
        return sourceToTarget ? new Integer[]{second, first} : new Integer[]{first, second};
    }

    private static String boardSwapRole(String text) {
        if (containsAny(text, "上衣", "衬衫", "T恤", "针织", "Polo")) return "TOP";
        if (containsAny(text, "下装", "下衣", "裤子", "裙子", "半裙")) return "BOTTOM";
        if (containsAny(text, "外套", "夹克", "风衣", "大衣")) return "OUTERWEAR";
        return null;
    }

    private static boolean isBoardSwapRequest(String text) {
        if (text == null || text.isBlank()) return false;
        Integer[] ranks = boardSwapRanks(text);
        return ranks != null
                && boardSwapRole(text) != null
                && containsAny(text, "组图", "套图", "拼图", "拼接图", "搭配板", "新的图")
                && containsAny(text, "换成", "替换成", "换到", "替换到", "只把", "只换", "只替换");
    }

    private static boolean containsAny(String value, String... tokens) {
        for (String token : tokens) {
            if (value.contains(token)) return true;
        }
        return false;
    }

    private static String safe(String value) {
        return value == null ? "" : value.replace('\u0000', ' ').strip();
    }
}
