package com.example.ykdsummer.fashion.domain;

import java.util.Locale;
import java.util.regex.Pattern;

/** Shared recognition for source changes and explicit replacement follow-ups. */
public final class FashionFollowUpIntent {
    private static final String COUNT = "[0-9零一二三四五六七八九十两]+";
    private static final String UNIT = "(?:套|件|条|个|款|批|组)";
    private static final Pattern QUANTIFIED_REPLACEMENT = Pattern.compile(
            "(?:换|再(?:给我)?(?:找|推荐|来)|重新(?:找|推荐))\\s*" + COUNT
                    + "\\s*" + UNIT + "(?:别的|其他|新的|不同的)?");
    private static final Pattern PREVIOUS_RESULT_REJECTION = Pattern.compile(
            "(?:刚才|之前|上次|前面|已经).{0,24}(?:不要再|别再|不要重复|不再给|排除|不要了)");

    private FashionFollowUpIntent() { }

    public static boolean requestsReplacement(String value) {
        String text = normalize(value);
        return containsAny(text,
                "换一套", "换套", "换一件", "换件", "换一条", "换条", "换一个", "换个",
                "换其他", "换别的", "看看别的", "看看其他", "再来一套", "再来一件", "再来一条",
                "再推荐一套", "再推荐一件", "还有别的", "有没有别的", "看看别的衣服",
                "看看其他衣服", "下一页", "下一批", "换一批", "再看几件", "不同的衣服",
                "改成", "改为", "换成", "替换成", "替换为", "只替换", "只换", "只把", "换掉")
                || QUANTIFIED_REPLACEMENT.matcher(text).find()
                || PREVIOUS_RESULT_REJECTION.matcher(text).find()
                || containsAny(text,
                "不要重复之前", "不要重复刚才", "之前看过的不要", "刚才看过的不要",
                "之前的搭配不要", "刚才的搭配不要");
    }

    public static boolean requestsPersonal(String value) {
        return containsAny(normalize(value),
                "衣柜", "衣橱", "我的衣服", "自己已有", "我已有", "我自己的");
    }

    public static boolean requestsExternal(String value) {
        return containsAny(normalize(value),
                "外部", "外面", "外面的", "公开候选", "公共候选", "网上的衣服");
    }

    private static boolean containsAny(String value, String... tokens) {
        for (String token : tokens) {
            if (value.contains(token)) return true;
        }
        return false;
    }

    private static String normalize(String value) {
        return value == null ? "" : value.replace('\u0000', ' ').strip().toLowerCase(Locale.ROOT);
    }
}
