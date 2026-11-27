package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.fashion.domain.FashionUserPreference;
import java.util.List;

public interface SessionRecommendationFeedback {
    List<FashionUserPreference> preferences(String journeyId, String userId);
    default java.util.Set<String> excludedCandidates(String journeyId,String userId) { return java.util.Set.of(); }
}
