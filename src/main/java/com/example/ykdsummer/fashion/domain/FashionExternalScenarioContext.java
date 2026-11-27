package com.example.ykdsummer.fashion.domain;

import java.util.List;

/** Structured scene facts used by external anchor-driven retrieval. */
public record FashionExternalScenarioContext(
        String city,
        String targetTime,
        String weatherSummary,
        List<String> occasionTags,
        List<String> seasonTags,
        List<String> styleTags,
        String fitCode
) {
    public FashionExternalScenarioContext {
        city = safe(city);
        targetTime = safe(targetTime);
        weatherSummary = safe(weatherSummary);
        occasionTags = clean(occasionTags);
        seasonTags = clean(seasonTags);
        styleTags = clean(styleTags);
        fitCode = safe(fitCode);
    }

    public boolean hasFacts() {
        return !city.isBlank() || !targetTime.isBlank() || !weatherSummary.isBlank()
                || !occasionTags.isEmpty() || !seasonTags.isEmpty() || !styleTags.isEmpty()
                || !fitCode.isBlank();
    }

    private static List<String> clean(List<String> values) {
        return values == null ? List.of() : values.stream()
                .map(FashionExternalScenarioContext::safe)
                .filter(value -> !value.isBlank())
                .toList();
    }

    private static String safe(String value) {
        return value == null ? "" : value.replace('\u0000', ' ').replace('\n', ' ').strip();
    }
}
