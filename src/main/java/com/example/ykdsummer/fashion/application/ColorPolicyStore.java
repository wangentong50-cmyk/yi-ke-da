package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.fashion.domain.ColorConstraint;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import java.util.*;

/** Stores only general-Agent constraints. No model supplied user/journey IDs are accepted. */
@Service
@ConditionalOnProperty(name="app.persistence.enabled",havingValue="true")
public class ColorPolicyStore {
    private final JdbcTemplate jdbc; private final ObjectMapper json;
    public ColorPolicyStore(JdbcTemplate jdbc,ObjectMapper json){this.jdbc=jdbc;this.json=json;}
    public EffectiveColorPolicy load(String user,String journey){
        return jdbc.query("SELECT policy_json FROM fashion_color_policy_state WHERE scoped_user_id=? AND journey_id=?",
            (rs,n)->decode(rs.getString(1)),user,journey).stream().findFirst().orElse(EffectiveColorPolicy.empty());
    }
    @Transactional
    public EffectiveColorPolicy apply(String user,String journey,String request,List<ColorConstraint> proposed,boolean newTarget){
        return apply(user,journey,request,proposed,newTarget,"");
    }
    @Transactional
    public EffectiveColorPolicy apply(String user,String journey,String request,List<ColorConstraint> proposed,boolean newTarget,String clearTargetPositiveCategory){
        if(user==null||user.isBlank()||journey==null||journey.isBlank()||request==null||request.isBlank())throw new IllegalArgumentException("Server request scope required");
        jdbc.update("INSERT IGNORE INTO fashion_color_policy_state(scoped_user_id,journey_id,policy_json) VALUES(?,?,'[]')",user,journey);
        var previous=jdbc.query("SELECT policy_json FROM fashion_color_policy_state WHERE scoped_user_id=? AND journey_id=? FOR UPDATE",
            (rs,n)->decode(rs.getString(1)),user,journey).getFirst();
        var replay=jdbc.query("SELECT policy_json FROM fashion_color_policy_events WHERE scoped_user_id=? AND journey_id=? AND request_id=?",
            (rs,n)->decode(rs.getString(1)),user,journey,request);
        // An old retry cannot reactivate an older policy; execution uses the current row.
        if(!replay.isEmpty())return previous;
        var result=preview(previous,proposed,newTarget,clearTargetPositiveCategory);
        String payload=encode(result.constraints());
        jdbc.update("UPDATE fashion_color_policy_state SET revision=revision+1,policy_json=? WHERE scoped_user_id=? AND journey_id=?",payload,user,journey);
        jdbc.update("INSERT INTO fashion_color_policy_events(scoped_user_id,journey_id,request_id,revision,policy_json) SELECT scoped_user_id,journey_id,?,revision,policy_json FROM fashion_color_policy_state WHERE scoped_user_id=? AND journey_id=?",request,user,journey);
        return result;
    }
    /** The reviewer and committing transaction share exactly the same transition semantics. No writes. */
    public static EffectiveColorPolicy preview(EffectiveColorPolicy previous,List<ColorConstraint> proposed,boolean newTarget,String clearTargetPositiveCategory){
        var next=new ArrayList<>(previous.constraints().stream().filter(c->!newTarget||c.lifetime()==ColorConstraint.Lifetime.JOURNEY).toList());
        if(clearTargetPositiveCategory!=null&&!clearTargetPositiveCategory.isBlank())next.removeIf(c->c.lifetime()==ColorConstraint.Lifetime.TARGET
            &&c.operation()==ColorConstraint.Operation.INCLUDE&&EffectiveColorPolicy.overlaps(c.category(),clearTargetPositiveCategory));
        for(var c:proposed)next.removeIf(old->(old.category().equals(c.category())
            ||c.lifetime()==ColorConstraint.Lifetime.TARGET&&c.operation()==ColorConstraint.Operation.INCLUDE&&old.operation()==ColorConstraint.Operation.INCLUDE
                &&("ALL".equals(old.category())||"ALL".equals(c.category())||!Collections.disjoint(com.example.ykdsummer.fashion.domain.WardrobeSearchCriteria.categories(old.category()),com.example.ykdsummer.fashion.domain.WardrobeSearchCriteria.categories(c.category()))))&&old.lifetime()==c.lifetime()
            &&(c.operation()==ColorConstraint.Operation.REMOVE?old.value().equals(c.value())&&(c.anyOfGroup().isBlank()||old.operation()==ColorConstraint.Operation.INCLUDE&&old.anyOfGroup().equals(c.anyOfGroup())):old.operation()==c.operation()&&(c.operation()==ColorConstraint.Operation.INCLUDE||old.value().equals(c.value()))));
        for(var c:proposed)if(c.operation()==ColorConstraint.Operation.INCLUDE&&c.strength()==ColorConstraint.Strength.HARD)
            next.removeIf(old->old.lifetime()==ColorConstraint.Lifetime.TARGET&&old.operation()==ColorConstraint.Operation.EXCLUDE
                &&EffectiveColorPolicy.overlaps(c.category(),old.category())&&old.matches(c.value()));
        next.addAll(proposed.stream().filter(c->c.operation()!=ColorConstraint.Operation.REMOVE).toList());
        if(next.size()>48)throw new IllegalArgumentException("Too many active color constraints");
        return new EffectiveColorPolicy(next);
    }
    public void verifyCurrent(String user,String journey,EffectiveColorPolicy expected){
        if(!load(user,journey).hash().equals(expected.hash()))throw new IllegalStateException("颜色条件已更新，请按最新条件重新检索");
    }
    @Transactional
    public void removePreferenceMirror(String user,String journey,String request,com.example.ykdsummer.fashion.domain.FashionUserPreference preference) {
        if(!"COLOR".equals(preference.dimensionCode())||preference.lastEvidence()==null||preference.lastEvidence().isBlank())return;
        String category="EXPLICIT_GLOBAL".equals(preference.scopeType())?"ALL":preference.scopeCode();
        var rows=jdbc.query("SELECT policy_json FROM fashion_color_policy_state WHERE scoped_user_id=? AND journey_id=? FOR UPDATE",
            (rs,n)->decode(rs.getString(1)),user,journey);
        if(rows.isEmpty())return;
        var removals=rows.getFirst().constraints().stream().filter(c->c.lifetime()==ColorConstraint.Lifetime.JOURNEY
            &&c.category().equals(category)&&c.value().equals(preference.valueCode())
            &&c.operation()==("NEGATIVE".equals(preference.polarity())?ColorConstraint.Operation.EXCLUDE:ColorConstraint.Operation.INCLUDE)
            &&!c.evidence().isBlank()&&preference.lastEvidence().contains(c.evidence()))
            .map(c->new ColorConstraint(c.category(),c.value(),ColorConstraint.Operation.REMOVE,c.strength(),c.matchScope(),c.coverage(),c.lifetime(),c.evidence(),c.requirement(),c.relatedPenalty())).toList();
        if(removals.isEmpty())return;
        var next=apply(user,journey,request+":pref:"+preference.preferenceId(),removals,false);
        var owner=RecommendationPreferenceContext.current();
        if(owner!=null&&user.equals(owner.userId())&&journey.equals(owner.journeyId()))EffectiveColorContext.replacePlanned(next);
        com.example.ykdsummer.ai.orchestration.PipelineDiagnostics.record("PREFERENCE_COLOR_MIRROR_REMOVED",Map.of("preferenceId",preference.preferenceId(),"category",category,"color",preference.valueCode(),"removed",removals.size()));
    }
    private EffectiveColorPolicy decode(String value){try{return new EffectiveColorPolicy(Arrays.asList(json.readValue(value,ColorConstraint[].class)));}catch(Exception e){throw new IllegalStateException("Color policy unavailable",e);}}
    private String encode(Object value){try{return json.writeValueAsString(value);}catch(Exception e){throw new IllegalStateException(e);}}
}
