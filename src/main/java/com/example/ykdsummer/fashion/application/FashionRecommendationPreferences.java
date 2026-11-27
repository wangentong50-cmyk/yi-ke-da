package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.fashion.domain.FashionUserPreference;
import com.example.ykdsummer.fashion.domain.FashionExternalCandidate;
import com.example.ykdsummer.fashion.domain.FashionPreferenceScope;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** One preference input for every retrieval entry; current journey overrides the same profile fact. */
@Service
public class FashionRecommendationPreferences {
    private static final Logger log = LoggerFactory.getLogger(FashionRecommendationPreferences.class);
    private final ObjectProvider<FashionCoreService> core;
    private final ObjectProvider<SessionRecommendationFeedback> feedback;
    private VisualMemoryPolicyStore policies;
    private ObjectProvider<SessionRecommendationSignals> signals;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void setSignals(ObjectProvider<SessionRecommendationSignals> value){signals=value;}
    public double behaviorAdjustment(String user, FashionExternalCandidate candidate) {
        String journey=RecommendationPreferenceContext.journeyFor(user);
        var source=signals==null?null:signals.getIfAvailable();
        return source==null||journey.isBlank()?0:source.adjustment(journey,user,candidate);
    }
    public int confirmedItemLikes(String journey,String user){var source=signals==null?null:signals.getIfAvailable();return source==null?0:source.confirmedItemLikes(journey,user);}
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void setPolicies(VisualMemoryPolicyStore policies){this.policies=policies;}
    public FashionRecommendationPreferences(ObjectProvider<FashionCoreService> core,
            ObjectProvider<SessionRecommendationFeedback> feedback) { this.core = core; this.feedback = feedback; }
    public List<FashionUserPreference> forUser(String userId) {
        Map<String, FashionUserPreference> result = new LinkedHashMap<>();
        FashionCoreService persistent = core.getIfAvailable();
        List<FashionUserPreference> profile = persistent == null ? List.of() : persistent.preferences(userId);
        String journey = RecommendationPreferenceContext.journeyFor(userId);
        SessionRecommendationFeedback rounds = feedback.getIfAvailable();
        List<FashionUserPreference> local = journey.isBlank() || rounds == null ? List.of()
                : rounds.preferences(journey, userId);
        for(var item:profile) {
            boolean overridden=local.stream().anyMatch(p->p.scopeType().equals(item.scopeType())&&p.scopeCode().equals(item.scopeCode())
                && (p.dimensionCode().equals(item.dimensionCode())||Set.of("FIT","FIT_DIRECTION").contains(p.dimensionCode())
                    &&Set.of("FIT","FIT_DIRECTION").contains(item.dimensionCode())));
            if(!overridden)result.put(key(item),item);
        }
        for (var item : local) result.put(key(item), item);
        log.info("recommendation_preferences loaded profileCount={} sessionCount={} journeyScoped={}",
                profile.size(), local.size(), !journey.isBlank());
        var effective=policies==null?List.copyOf(result.values()):policies.effective(userId,List.copyOf(result.values()),VisualRecommendationContext.occasion());
        return effective.stream().filter(p->!"UNSCOPED_LEGACY".equals(p.scopeType()))
                .filter(p->com.example.ykdsummer.fashion.domain.FashionVisualFeatures.DIMENSIONS.contains(p.dimensionCode()))
                .filter(p->!VisualRecommendationContext.overridden(p)&&!EffectiveColorContext.effective().overrides(p)).limit(200).toList();
    }
    private static String key(FashionUserPreference p) { return p.scopeType()+":"+p.scopeCode()+":"+p.dimensionCode()+":"+p.valueCode(); }
    public static boolean isSoftNegative(FashionUserPreference preference) {
        return "NEGATIVE".equals(preference.polarity())
            && Set.of("SOFT_NEGATIVE", "USER_DECLARED_SOFT").contains(preference.source());
    }
    public Set<String> excludedForUser(String userId) {
        String journey=RecommendationPreferenceContext.journeyFor(userId);
        var store=feedback.getIfAvailable();
        return journey.isBlank()||store==null?Set.of():store.excludedCandidates(journey,userId);
    }
    public static boolean matches(FashionExternalCandidate c, FashionUserPreference p) {
        if (!FashionPreferenceScope.applies(p.scopeType(),p.scopeCode(),c.categoryCode(),c.subCategoryCode())) return false;
        String value = p.valueCode();
        return switch (p.dimensionCode()) {
            case "COLOR" -> com.example.ykdsummer.fashion.domain.FashionVisualFeatures.preferenceColorMatches(p,c.colorPrimary(),c.secondaryColors());
            case "COLOR_TONE" -> value.equals(com.example.ykdsummer.fashion.domain.FashionVisualFeatures.colorTone(c.colorPrimary()));
            case "FIT" -> value.equals(c.fitCode());
            case "FIT_DIRECTION" -> directionMatches(c.fitCode(), value);
            case "STYLE" -> c.styleTags().contains(value);
            case "PATTERN" -> value.equals(c.patternCode());
            case "FABRIC_APPEARANCE" -> c.fabricAppearanceTags().contains(value);
            case "LENGTH","SLEEVE","LEG_SHAPE","SILHOUETTE" -> value.equals(c.visibleShapeFacts().get(p.dimensionCode()));
            case "CATEGORY" -> value.equals(c.categoryCode()) || value.equals(c.subCategoryCode());
            default -> false;
        };
    }
    public static boolean directionMatches(String actual, String value) {
        String[] parts=value.split("_",2);
        if(parts.length!=2) return false;
        int a=FashionPreferenceScope.fitOrder(actual), b=FashionPreferenceScope.fitOrder(parts[1]);
        return a!=Integer.MIN_VALUE && b!=Integer.MIN_VALUE
                && ("CLOSER".equals(parts[0]) ? a<b : "LOOSER".equals(parts[0]) && a>b);
    }
    public static double adjustment(FashionExternalCandidate c, List<FashionUserPreference> values) {
        double score = 0;
        for (var p : values) if (matches(c, p)) {
            double distance=1;
            if("FIT_DIRECTION".equals(p.dimensionCode())) {
                String[] parts=p.valueCode().split("_",2);
                distance=Math.max(1,Math.abs(FashionPreferenceScope.fitOrder(c.fitCode())-FashionPreferenceScope.fitOrder(parts[1])));
            }
            score += ("NEGATIVE".equals(p.polarity()) ? -1 : 1)
                * p.weight().doubleValue() * p.confidence().doubleValue() * .12 / distance;
        }
        for(var p:values)if("COLOR".equals(p.dimensionCode())&&"NEGATIVE".equals(p.polarity())&&!isSoftNegative(p)
                &&FashionPreferenceScope.applies(p.scopeType(),p.scopeCode(),c.categoryCode(),c.subCategoryCode())
                &&!com.example.ykdsummer.fashion.domain.FashionColorTaxonomy.family(p.valueCode()).equals(p.valueCode())
                &&com.example.ykdsummer.fashion.domain.FashionColorTaxonomy.family(p.valueCode()).equals(com.example.ykdsummer.fashion.domain.FashionColorTaxonomy.family(c.colorPrimary()))&&!matches(c,p))score-=.08;
        return Math.max(-.35, Math.min(.35, score));
    }
}
