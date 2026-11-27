package com.example.ykdsummer.fashion.domain;

import java.util.OptionalInt;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Extracts an explicit result count from the user's request as a server-side safety cap. */
public final class FashionRequestedResultCount {
    public static final int DEFAULT_LIMIT = 3;
    public static final int MAX_LIMIT = 10;
    private static final Pattern ARABIC = Pattern.compile("(?<!\\d)(10|[1-9])\\s*(?:条|套|件|个|款|张)(?!\\w)");
    private static final Pattern CHINESE = Pattern.compile(
            "(?<![一二两三四五六七八九十])([一二两三四五六七八九十])\\s*(?:条|套|件|个|款|张)");

    private FashionRequestedResultCount() { }

    public static int cap(String request, Integer modelLimit, int defaultLimit, int maxLimit) {
        int fallback = modelLimit == null ? defaultLimit : modelLimit;
        int boundedFallback = Math.max(1, Math.min(fallback, maxLimit));
        OptionalInt explicit = parse(request);
        return explicit.isPresent()
                ? Math.max(1, Math.min(explicit.getAsInt(), maxLimit))
                : boundedFallback;
    }

    /** Replacement follow-ups retain page size unless the semantic planner chooses a new limit. */
    public static int capReplacement(
            boolean replacement, Integer modelLimit, int defaultLimit, int maxLimit, int previousCount
    ) {
        if (replacement && previousCount > 0
                && (modelLimit == null || modelLimit == defaultLimit)) {
            return Math.max(1, Math.min(previousCount, maxLimit));
        }
        int requested = modelLimit == null ? defaultLimit : modelLimit;
        return Math.max(1, Math.min(requested, maxLimit));
    }

    static OptionalInt parse(String request) {
        String text = request == null ? "" : request.replace('\u0000', ' ').strip();
        Matcher arabic = ARABIC.matcher(text);
        if (arabic.find()) return OptionalInt.of(Integer.parseInt(arabic.group(1)));
        Matcher chinese = CHINESE.matcher(text);
        if (chinese.find()) return OptionalInt.of(chineseNumber(chinese.group(1).charAt(0)));
        return OptionalInt.empty();
    }

    private static int chineseNumber(char value) {
        return switch (value) {
            case '一' -> 1;
            case '二', '两' -> 2;
            case '三' -> 3;
            case '四' -> 4;
            case '五' -> 5;
            case '六' -> 6;
            case '七' -> 7;
            case '八' -> 8;
            case '九' -> 9;
            case '十' -> 10;
            default -> 0;
        };
    }
}
