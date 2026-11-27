package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.fashion.persistence.FashionHistoryRepository;
import com.example.ykdsummer.fashion.persistence.FashionHistoryRepository.Entry;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/** Bounded lexical retrieval over persisted, successful try-on records. */
@Service
@ConditionalOnProperty(prefix = "app.persistence", name = "enabled", havingValue = "true")
public class FashionHistorySearchService {
    private static final Pattern LATIN_OR_NUMBER = Pattern.compile("[a-z0-9]{2,}");
    private static final Set<String> STOP_WORDS = Set.of(
            "之前", "以前", "历史", "记录", "换装", "换衣", "效果图", "成品图", "结果", "图片",
            "衣服", "衣物", "那个", "那件", "给我", "找一下", "查一下", "查查", "什么时候", "哪天",
            "哪一天", "几号", "去年", "今年", "月份", "月", "号", "的", "了", "我", "身上");

    private final FashionHistoryRepository repository;

    public FashionHistorySearchService(FashionHistoryRepository repository) {
        this.repository = repository;
    }

    public List<Match> search(String userId, String query, Instant from, Instant to, int limit) {
        if (userId == null || userId.isBlank()) return List.of();
        int boundedLimit = Math.max(1, Math.min(limit, 5));
        List<Entry> candidates = new ArrayList<>();
        candidates.addAll(repository.successfulMultiImageEdits(userId, from, to, 300));
        candidates.addAll(repository.successfulWardrobeTryOns(userId, from, to, 300));
        List<String> terms = terms(query);
        return candidates.stream()
                .map(entry -> new Match(entry, score(entry.description(), query, terms)))
                .filter(match -> terms.isEmpty() || match.score() > 0)
                .sorted(Comparator.comparingInt(Match::score).reversed()
                        .thenComparing(match -> match.entry().completedAt(),
                                Comparator.nullsLast(Comparator.reverseOrder())))
                .limit(boundedLimit)
                .toList();
    }

    static int score(String description, String query, List<String> terms) {
        String searchable = normalize(description);
        String requested = normalize(query);
        int score = 0;
        if (!requested.isBlank() && searchable.contains(requested)) score += 12;
        for (String term : terms) {
            if (searchable.contains(term)) score += term.length() > 1 ? 3 : 1;
        }
        return score;
    }

    static List<String> terms(String value) {
        String normalized = normalize(value);
        if (normalized.isBlank()) return List.of();
        LinkedHashSet<String> result = new LinkedHashSet<>();
        var matcher = LATIN_OR_NUMBER.matcher(normalized);
        while (matcher.find()) result.add(matcher.group());
        StringBuilder cjk = new StringBuilder();
        normalized.codePoints().forEach(codePoint -> {
            if (Character.UnicodeScript.of(codePoint) == Character.UnicodeScript.HAN) {
                cjk.appendCodePoint(codePoint);
            } else {
                addChineseTerms(cjk.toString(), result);
                cjk.setLength(0);
            }
        });
        addChineseTerms(cjk.toString(), result);
        result.removeIf(STOP_WORDS::contains);
        return List.copyOf(result);
    }

    private static void addChineseTerms(String text, Set<String> result) {
        if (text.isBlank()) return;
        if (text.length() <= 2) {
            result.add(text);
            return;
        }
        for (int size = 2; size <= Math.min(4, text.length()); size++) {
            for (int start = 0; start + size <= text.length(); start++) {
                String term = text.substring(start, start + size);
                if (!STOP_WORDS.contains(term)) result.add(term);
            }
        }
    }

    private static String normalize(String value) {
        return value == null ? "" : value.replaceAll("\\s+", "")
                .toLowerCase(Locale.ROOT);
    }

    public record Match(Entry entry, int score) { }
}
