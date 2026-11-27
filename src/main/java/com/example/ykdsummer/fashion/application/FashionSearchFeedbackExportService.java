package com.example.ykdsummer.fashion.application;

import java.util.List;
import org.springframework.stereotype.Service;

/** Exports bounded, evaluation-safe feedback snapshots without exposing a user id or image payload. */
@Service
public class FashionSearchFeedbackExportService {
    private final FashionSearchFeedbackRecorder recorder;

    public FashionSearchFeedbackExportService(FashionSearchFeedbackRecorder recorder) {
        this.recorder = recorder;
    }

    public List<FashionSearchFeedbackSnapshot> snapshot(String userId, int limit) {
        return recorder.recent(userId, limit).stream()
                .map(FashionSearchFeedbackExportService::snapshot)
                .toList();
    }

    private static FashionSearchFeedbackSnapshot snapshot(FashionSearchFeedbackEvent event) {
        FashionSearchContext context = event.context();
        return new FashionSearchFeedbackSnapshot(
                event.occurredAt(), event.outcome(), event.correction(), context.scope(), context.rawQuery(),
                context.categoryCode(), context.color(),
                context.exclusions().categoryCodes().stream().toList(),
                context.exclusions().colors().stream().toList(),
                context.exclusions().materials().stream().toList());
    }
}
