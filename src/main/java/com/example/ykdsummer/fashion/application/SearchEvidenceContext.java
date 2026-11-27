package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.ai.service.LlmToolRoutePlanner.Plan;
import com.example.ykdsummer.fashion.domain.ColorConstraint;
import com.example.ykdsummer.fashion.domain.FashionGarmentRequirement;
import com.example.ykdsummer.fashion.domain.FashionQueryPredicate;
import java.util.ArrayList;
import java.util.List;

/** Inheritance proves exact typed values against one owned search snapshot, never arbitrary chat text. */
public final class SearchEvidenceContext implements AutoCloseable {
    public record Source(String user, String journey, String request, String evidenceText, Plan plan, long savedAt,boolean verified) {
        public Source(String user,String journey,String request,String evidenceText,Plan plan,long savedAt){this(user,journey,request,evidenceText,plan,savedAt,true);}
    }
    private static final ThreadLocal<Source> CURRENT = new ThreadLocal<>();
    private final Source previous;
    private SearchEvidenceContext(Source source) { previous=CURRENT.get();if(source==null)CURRENT.remove();else CURRENT.set(source); }
    public static SearchEvidenceContext open(Source source) { return new SearchEvidenceContext(source); }
    public static Source current() {
        Source source=CURRENT.get();var owner=RecommendationPreferenceContext.current();
        return source!=null&&owner!=null&&owner.userId().equals(source.user())&&owner.journeyId().equals(source.journey())
                &&System.currentTimeMillis()-source.savedAt()<2*60*60_000L ? source:null;
    }
    public static boolean category(FashionGarmentRequirement slot) {
        var s=current();return s!=null&&!slot.evidence().isBlank()&&s.evidenceText().contains(slot.evidence())
                &&s.plan().constraints().garments().stream().anyMatch(p->p.role().equals(slot.role())
                    &&p.category().equals(slot.category())&&p.evidence().equals(slot.evidence()));
    }
    public static boolean predicate(FashionGarmentRequirement slot,FashionQueryPredicate predicate) {
        var s=current();return s!=null&&s.evidenceText().contains(predicate.evidence())
                &&s.plan().constraints().garments().stream().anyMatch(p->p.role().equals(slot.role())
                    &&p.category().equals(slot.category())&&p.predicates().contains(predicate));
    }
    public static boolean color(ColorConstraint color) {
        var s=current();return s!=null&&s.evidenceText().contains(color.evidence())&&s.plan().constraints().colors().contains(color);
    }
    public static String retainedEvidence(Plan plan,String raw) {
        List<String> clauses=new ArrayList<>();clauses.add(raw==null?"":raw);
        for(var slot:plan.constraints().garments()) {
            if(category(slot))clauses.add(slot.evidence());
            for(var p:slot.predicates())if(predicate(slot,p))clauses.add(p.evidence());
        }
        for(var c:plan.constraints().colors())if(color(c))clauses.add(c.evidence());
        return String.join("\n",clauses.stream().distinct().toList());
    }
    public static boolean inherited(Plan plan,String raw) {
        String text=raw==null?"":raw;
        return plan.constraints().garments().stream().anyMatch(s->!s.evidence().isBlank()&&!text.contains(s.evidence())
                    ||s.predicates().stream().anyMatch(p->!text.contains(p.evidence())))
                ||plan.constraints().colors().stream().anyMatch(c->!text.contains(c.evidence())
                    &&!(c.lifetime()==ColorConstraint.Lifetime.JOURNEY&&EffectiveColorContext.current().constraints().contains(c)));
    }
    @Override public void close() { if(previous==null)CURRENT.remove();else CURRENT.set(previous); }
}
