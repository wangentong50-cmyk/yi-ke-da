package com.example.ykdsummer.storefront;

import com.example.ykdsummer.fashion.application.SessionRecommendationSignals;
import com.example.ykdsummer.fashion.domain.FashionExternalCandidate;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.time.Duration;
import java.util.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** Facts are resolved from the catalog at the server; the client cannot supply attributes or membership. */
@Repository
@ConditionalOnProperty(name={"app.storefront.enabled","app.persistence.enabled"},havingValue="true")
public class StorefrontLearningStore implements SessionRecommendationSignals {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private org.springframework.beans.factory.ObjectProvider<com.example.ykdsummer.fashion.application.FashionDatasetCandidateService> catalog;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void setCatalog(org.springframework.beans.factory.ObjectProvider<com.example.ykdsummer.fashion.application.FashionDatasetCandidateService> value){catalog=value;}
    private final Cache<Key,List<Event>> cache=Caffeine.newBuilder().maximumSize(1000).expireAfterWrite(Duration.ofSeconds(30)).build();
    public StorefrontLearningStore(JdbcTemplate jdbc,ObjectMapper json){this.jdbc=jdbc;this.json=json;}
    @Transactional
    public boolean record(String journey,String user,String eventId,String kind,FashionExternalCandidate candidate) {
        if(eventId==null||!eventId.matches("[A-Za-z0-9_-]{1,64}")||!Set.of("VIEW","SELECT","TRY_ON","LIKE").contains(kind))
            throw new IllegalArgumentException("行为信息无效");
        var owners=jdbc.queryForList("SELECT principal_type FROM storefront_journeys WHERE id=? AND scoped_user_id=? AND ended_at IS NULL AND expires_at>CURRENT_TIMESTAMP",String.class,journey,user);
        if(owners.size()!=1)throw new IllegalArgumentException("本次体验已结束");
        boolean strong="LIKE".equals(kind),saved=strong&&"MEMBER".equals(owners.getFirst());
        String facts;
        try{facts=json.writeValueAsString(Map.of("name",candidate.displayName(),"category",candidate.categoryCode(),
            "subCategory",candidate.subCategoryCode(),"color",candidate.colorPrimary(),"fit",candidate.fitCode(),
            "pattern",candidate.patternCode(),"styles",candidate.styleTags()));}
        catch(Exception invalid){throw new IllegalArgumentException("衣服资料不完整");}
        var old=jdbc.queryForList("SELECT candidate_code,event_kind FROM storefront_learning_events WHERE journey_id=? AND event_id=? AND scoped_user_id=?",journey,eventId,user);
        if(!old.isEmpty()) {
            if(!candidate.candidateCode().equals(old.getFirst().get("candidate_code"))||!kind.equals(old.getFirst().get("event_kind")))
                throw new IllegalArgumentException("重复请求的内容不同");
            return false;
        }
        int changed=jdbc.update("INSERT IGNORE INTO storefront_learning_events(event_id,journey_id,scoped_user_id,candidate_code,event_kind,strength,saved_long_term,facts_json) VALUES(?,?,?,?,?,?,?,?)",
            eventId,journey,user,candidate.candidateCode(),kind,strong?"EXPLICIT":"WEAK",saved,facts);
        if(changed==0){var existing=jdbc.queryForList("SELECT candidate_code,event_kind FROM storefront_learning_events WHERE journey_id=? AND event_id=? AND scoped_user_id=?",journey,eventId,user);
            if(existing.size()!=1||!candidate.candidateCode().equals(existing.getFirst().get("candidate_code"))||!kind.equals(existing.getFirst().get("event_kind")))throw new IllegalArgumentException("重复请求的内容不同");}
        cache.invalidate(new Key(journey,user));return changed==1;
    }
    public List<Event> events(String journey,String user) {
        return jdbc.query("""
            SELECT event_id,journey_id,candidate_code,event_kind,strength,saved_long_term,active,facts_json,created_at
            FROM storefront_learning_events WHERE scoped_user_id=? AND (journey_id=? OR saved_long_term=TRUE)
            ORDER BY created_at DESC LIMIT 300
            """,(rs,n)->new Event(rs.getString(1),rs.getString(2),rs.getString(3),rs.getString(4),rs.getString(5),
                rs.getBoolean(6),rs.getBoolean(7),parse(rs.getString(8)),rs.getTimestamp(9).toInstant().toString()),user,journey);
    }
    public boolean retract(String journey,String user,String id) {
        int changed=jdbc.update("UPDATE storefront_learning_events SET active=FALSE WHERE event_id=? AND scoped_user_id=? AND active=TRUE AND (journey_id=? OR saved_long_term=TRUE)",id,user,journey);
        cache.invalidateAll();return changed>0;
    }
    @Override public double adjustment(String journey,String user,FashionExternalCandidate candidate) {
        return score(candidate,cache.get(new Key(journey,user),key->events(key.journey(),key.user())),journey);
    }
    @Override public int confirmedItemLikes(String journey,String user) {
        Integer value=jdbc.queryForObject("SELECT COUNT(DISTINCT candidate_code) FROM storefront_learning_events WHERE scoped_user_id=? AND event_kind='LIKE' AND active=TRUE AND saved_long_term=TRUE",Integer.class,user);
        return value==null?0:value;
    }
    @Override public void tryOnStarted(String user,List<String> codes) {
        var scope=com.example.ykdsummer.fashion.application.RecommendationPreferenceContext.current();
        if(scope==null||!user.equals(scope.userId())||scope.requestId().isBlank()||catalog==null)return;
        var source=catalog.getIfAvailable();if(source==null)return;
        for(String code:codes.stream().filter(c->c!=null&&!c.isBlank()).distinct().toList())
            source.findByCandidateCode(code).ifPresent(c->record(scope.journeyId(),user,
                UUID.nameUUIDFromBytes((scope.requestId()+":TRY_ON:"+code).getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString(),"TRY_ON",c));
    }
    static double score(FashionExternalCandidate c,List<Event> events,String journey) {
        double result=0;
        Set<String> seen=new HashSet<>();
        for(var e:events) {
            if(!e.active()||(!journey.equals(e.journeyId())&&!e.savedLongTerm()))continue;
            // Repeated views are one piece of weak evidence, never an accumulating strong preference.
            if(!seen.add(e.candidateCode()+":"+e.kind()))continue;
            if("EXPLICIT".equals(e.strength())) {
                if(c.candidateCode().equals(e.candidateCode()))result+=.05;
                continue; // Liking one item does not imply liking every attribute of the item.
            }
            if(!journey.equals(e.journeyId())||!known(c.subCategoryCode())||!c.subCategoryCode().equals(e.facts().path("subCategory").asText()))continue;
            double weight=switch(e.kind()){case "SELECT"->.018;case "VIEW"->.006;default->0;};
            if(known(c.colorPrimary())&&c.colorPrimary().equals(e.facts().path("color").asText()))result+=weight;
            if(known(c.fitCode())&&c.fitCode().equals(e.facts().path("fit").asText()))result+=weight/2;
            // A try-on is not evidence of satisfaction. It is visible in the timeline, with zero taste weight.
        }
        return Math.min(.08,result);
    }
    private static boolean known(String value){return value!=null&&!value.isBlank()&&!Set.of("UNKNOWN","UNSPECIFIED","NOT_APPLICABLE").contains(value);}
    private JsonNode parse(String value){try{return json.readTree(value);}catch(Exception invalid){throw new IllegalStateException("Learning evidence invalid",invalid);}}
    private record Key(String journey,String user){}
    public record Event(String eventId,String journeyId,String candidateCode,String kind,String strength,boolean savedLongTerm,boolean active,JsonNode facts,String createdAt){}
}
