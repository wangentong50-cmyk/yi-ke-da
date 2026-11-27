package com.example.ykdsummer.fashion.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

/** Frozen garment identities belong to a task, never to whichever outfit is selected later. */
@Service
@ConditionalOnProperty(name="app.persistence.enabled",havingValue="true")
public class OutfitImageProvenanceStore {
    private final JdbcTemplate jdbc;private final ObjectMapper json;
    public OutfitImageProvenanceStore(JdbcTemplate jdbc,ObjectMapper json){this.jdbc=jdbc;this.json=json;}
    public void capture(String user,String task,FashionSelectedOutfitStore.Option option){
        var owner=RecommendationPreferenceContext.current();
        if(owner==null||!user.equals(owner.userId())||owner.journeyId().isBlank())return;
        try{
            jdbc.update("INSERT IGNORE INTO outfit_image_provenance(task_id,scoped_user_id,journey_id,source_request_id,option_json,expires_at) VALUES(?,?,?,?,?,TIMESTAMPADD(HOUR,2,CURRENT_TIMESTAMP(6)))",
                task,user,owner.journeyId(),owner.requestId(),json.writeValueAsString(option));
        }catch(com.fasterxml.jackson.core.JsonProcessingException invalid){throw new IllegalStateException("Cannot preserve outfit provenance",invalid);}
    }
    public Optional<FashionSelectedOutfitStore.Option> find(String user,String journey,String task){
        return jdbc.query("SELECT option_json FROM outfit_image_provenance WHERE task_id=? AND scoped_user_id=? AND journey_id=? AND expires_at>CURRENT_TIMESTAMP(6)",
            (rs,n)->{try{return json.readValue(rs.getString(1),FashionSelectedOutfitStore.Option.class);}catch(Exception invalid){throw new IllegalStateException("Invalid outfit provenance",invalid);}},task,user,journey).stream().findFirst();
    }
    @org.springframework.scheduling.annotation.Scheduled(fixedDelay=300000,initialDelay=300000)
    public void purgeExpired(){jdbc.update("DELETE FROM outfit_image_provenance WHERE expires_at<=CURRENT_TIMESTAMP(6) LIMIT 1000");}
}
