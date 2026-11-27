package com.example.ykdsummer.storefront;

import com.example.ykdsummer.fashion.application.SessionRecommendationFeedback;
import com.example.ykdsummer.fashion.domain.FashionUserPreference;
import com.example.ykdsummer.fashion.domain.FashionPreferenceUpdate;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

@Repository
@ConditionalOnProperty(prefix="app.storefront", name="enabled", havingValue="true")
public class StorefrontCandidateFeedbackStore implements SessionRecommendationFeedback {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private com.example.ykdsummer.fashion.application.FashionExternalSelectionStore external;
    private com.example.ykdsummer.ai.service.TemporaryGarmentReferenceStore temporary;
    private com.example.ykdsummer.ai.service.LocalImageAssetStore images;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void setAnchors(com.example.ykdsummer.fashion.application.FashionExternalSelectionStore external,
        com.example.ykdsummer.ai.service.TemporaryGarmentReferenceStore temporary,
        com.example.ykdsummer.ai.service.LocalImageAssetStore images){this.external=external;this.temporary=temporary;this.images=images;}
    private String outfitKey(String user){
        if(temporary!=null&&images!=null){var anchor=temporary.currentExternalBatch(user,images);if(anchor.isPresent())return "TEMP:"+anchor.get().anchorReferenceId();}
        if(external!=null){var anchor=external.currentAnchor(user);if(anchor.isPresent())return "EXTERNAL:"+anchor.get().candidateCode();}
        return "";
    }
    public StorefrontCandidateFeedbackStore(JdbcTemplate jdbc, ObjectMapper json) { this.jdbc=jdbc; this.json=json; }
    public void record(String journey, String id, String user, String candidate, Object action,
            Object reasons, List<FashionPreferenceUpdate> preferences, Object original) {
        jdbc.update("""
            INSERT INTO storefront_candidate_feedback
            (journey_id, feedback_id, scoped_user_id, candidate_code, action_json, reasons_json, preferences_json, original_batch_json,outfit_context_key)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?,?)
            ON DUPLICATE KEY UPDATE feedback_id=feedback_id
            """, journey,id,user,candidate,encode(action),encode(reasons),encode(preferences),encode(original),outfitKey(user));
    }
    public Row find(String journey, String id, String user) {
        return jdbc.query("SELECT * FROM storefront_candidate_feedback WHERE journey_id=? AND feedback_id=? AND scoped_user_id=?",
            (rs,n)->new Row(rs.getString("feedback_id"),rs.getString("action_json"),rs.getString("reasons_json"),
                rs.getString("preferences_json"),rs.getString("original_batch_json"),rs.getString("replacement_batch_json"),
                rs.getString("status"),rs.getBoolean("saved_long_term")),journey,id,user).stream().findFirst().orElse(null);
    }
    public void replacement(String journey,String id,String user,Object value) {
        jdbc.update("UPDATE storefront_candidate_feedback SET replacement_batch_json=?,updated_at=CURRENT_TIMESTAMP WHERE journey_id=? AND feedback_id=? AND scoped_user_id=?",
            encode(value),journey,id,user);
    }
    public void undo(String journey,String id,String user) {
        jdbc.update("UPDATE storefront_candidate_feedback SET status='UNDONE',updated_at=CURRENT_TIMESTAMP WHERE journey_id=? AND feedback_id=? AND scoped_user_id=?",journey,id,user);
    }
    public void saved(String journey,String id,String user) {
        jdbc.update("UPDATE storefront_candidate_feedback SET saved_long_term=TRUE,updated_at=CURRENT_TIMESTAMP WHERE journey_id=? AND feedback_id=? AND scoped_user_id=?",journey,id,user);
    }
    public List<FashionPreferenceUpdate> updates(Row row) {
        try { return json.readValue(row.preferencesJson(), json.getTypeFactory().constructCollectionType(List.class,FashionPreferenceUpdate.class)); }
        catch(Exception e) { throw new IllegalStateException("Stored feedback invalid",e); }
    }
    @Override public List<FashionUserPreference> preferences(String journey,String user) {
        Map<String,FashionUserPreference> result=new LinkedHashMap<>();
        var rows=jdbc.query("SELECT preferences_json FROM storefront_candidate_feedback WHERE journey_id=? AND scoped_user_id=? AND status='ACTIVE' ORDER BY created_at,feedback_id",
            (rs,n)->rs.getString(1),journey,user);
        for(String payload:rows) {
            try {
                List<FashionPreferenceUpdate> values=json.readValue(payload,json.getTypeFactory().constructCollectionType(List.class,FashionPreferenceUpdate.class));
                for(var p:values) result.put(p.scopeType()+":"+p.scopeCode()+":"+p.dimensionCode()+":"+p.valueCode(),new FashionUserPreference(0,p.dimensionCode(),p.valueCode(),p.polarity(),
                    p.weight(),p.confidence(),"CURRENT_JOURNEY",p.evidence(),null,null,p.scopeType(),p.scopeCode(),0));
            } catch(Exception e) { throw new IllegalStateException("Stored feedback invalid",e); }
        }
        return List.copyOf(result.values());
    }
    public String context(String journey,String user) {
        var rows=jdbc.query("SELECT candidate_code,reasons_json FROM storefront_candidate_feedback WHERE journey_id=? AND scoped_user_id=? AND status='ACTIVE' ORDER BY created_at DESC LIMIT 12",
            (rs,n)->Map.of("candidate",rs.getString(1),"reasons",rs.getString(2)),journey,user);
        return rows.isEmpty()?"":"\n[本次体验已确认的逐件反馈；只修改明确指出的属性，不推断其他偏好]\n"+encode(rows);
    }
    public void evidence(String journey,String feedbackId,FashionUserPreference preference,FashionPreferenceUpdate update) {
        if(preference==null||preference.preferenceId()<1) return;
        jdbc.update("INSERT IGNORE INTO fashion_preference_evidence (journey_id,feedback_id,preference_id,update_json) VALUES (?,?,?,?)",
                journey,feedbackId,preference.preferenceId(),encode(update));
        recompute(preference.preferenceId());
    }
    public void withdraw(String journey,String feedback,String user) {
        List<Long> ids=jdbc.query("""
            SELECT e.preference_id FROM fashion_preference_evidence e
            JOIN storefront_candidate_feedback f ON f.journey_id=e.journey_id AND f.feedback_id=e.feedback_id
            WHERE e.journey_id=? AND e.feedback_id=? AND f.scoped_user_id=?
            """,(rs,n)->rs.getLong(1),journey,feedback,user);
        for(long id:ids) {
            jdbc.update("UPDATE fashion_preference_evidence SET active=FALSE WHERE journey_id=? AND feedback_id=? AND preference_id=?",journey,feedback,id);
            recompute(id);
        }
        jdbc.update("UPDATE storefront_candidate_feedback SET status='UNDONE',saved_long_term=FALSE WHERE journey_id=? AND feedback_id=? AND scoped_user_id=?",journey,feedback,user);
    }
    private void recompute(long id) {
        Integer count=jdbc.queryForObject("SELECT COUNT(*) FROM fashion_preference_evidence WHERE preference_id=? AND active=TRUE",Integer.class,id);
        if(count==null||count==0) {
            jdbc.update("DELETE FROM fashion_user_preferences WHERE id=? AND source='MEMBER_CONFIRMED'",id);
        } else {
            jdbc.update("UPDATE fashion_user_preferences SET weight=?,confidence=?,updated_at=CURRENT_TIMESTAMP WHERE id=? AND source='MEMBER_CONFIRMED'",
                Math.min(1.5,1+.1*(count-1)),Math.min(.95,.8+.03*(count-1)),id);
        }
    }
    @Override public Set<String> excludedCandidates(String journey,String user) {
        String current=outfitKey(user);
        return Set.copyOf(jdbc.query("""
            SELECT candidate_code,reasons_json,outfit_context_key,journey_id,status,saved_long_term
            FROM storefront_candidate_feedback WHERE scoped_user_id=? AND (journey_id=? OR saved_long_term=TRUE)
            ORDER BY created_at DESC LIMIT 500
            """,(rs,n)->{
                try{
                    var reasons=json.readTree(rs.getString(2));
                    boolean contextual=reasons.isArray()&&reasons.size()==1&&"NOT_MATCHING".equals(reasons.get(0).asText());
                    boolean applies=contextual?journey.equals(rs.getString(4))&&"ACTIVE".equals(rs.getString(5))&&current.equals(rs.getString(3))
                        :rs.getBoolean(6)||journey.equals(rs.getString(4))&&"ACTIVE".equals(rs.getString(5));
                    return applies?rs.getString(1):"";
                }catch(Exception invalid){throw new IllegalStateException("Feedback reason invalid",invalid);}
            },user,journey).stream().filter(c->!c.isBlank()).toList());
    }
    private String encode(Object value) { try { return json.writeValueAsString(value); } catch(Exception e){throw new IllegalStateException(e);} }
    public record Row(String id,String actionJson,String reasonsJson,String preferencesJson,String originalJson,
                      String replacementJson,String status,boolean savedLongTerm) { }
}
