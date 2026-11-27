package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.fashion.domain.FashionExternalCandidate;

/** Optional, bounded ranking evidence; never a hard filter or an inferred long-term attribute. */
public interface SessionRecommendationSignals {
    double adjustment(String journey, String user, FashionExternalCandidate candidate);
    default void tryOnStarted(String user, java.util.List<String> candidateCodes) { }
    default int confirmedItemLikes(String journey,String user){return 0;}
}
