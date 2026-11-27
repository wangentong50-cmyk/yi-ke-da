package com.example.ykdsummer.storefront;

import com.example.ykdsummer.fashion.application.*;
import com.example.ykdsummer.fashion.domain.FashionExternalCandidate;
import com.example.ykdsummer.testsupport.IsolatedMySqlTestDatabase;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@EnabledIfEnvironmentVariable(named="PERSISTENCE_INTEGRATION",matches="true")
class StorefrontRetainedGarmentDatabaseTest {
    @Test void earlierTopSurvivesLaterPantsAndRecentHistoryButExpiredJourneyNeverAuthorizesIt()throws Exception{
        try(var db=IsolatedMySqlTestDatabase.openFromEnvironment()){
            var jdbc=new JdbcTemplate(db.dataSource());var json=new ObjectMapper().findAndRegisterModules();
            var catalog=mock(FashionDatasetCandidateService.class);String journey=UUID.randomUUID().toString(),user="fixture:"+journey,device=UUID.randomUUID().toString();
            jdbc.update("INSERT INTO storefront_stores(id,store_code,display_name,created_at,updated_at) VALUES(1,'retained-test','test',NOW(),NOW())");
            jdbc.update("INSERT INTO storefront_devices(id,store_id,device_code,display_name,activation_token_hash,created_at,updated_at) VALUES(?,1,?,?,?,NOW(),NOW())",device,device,"test",UUID.randomUUID().toString().replace("-","").repeat(2));
            jdbc.update("INSERT INTO storefront_journeys(id,store_id,device_id,principal_type,visitor_id,conversation_id,scoped_user_id,started_at,last_activity_at,expires_at) VALUES(?,1,?,'GUEST',?,?,?,NOW(),NOW(),TIMESTAMPADD(HOUR,1,NOW()))",journey,device,UUID.randomUUID().toString(),UUID.randomUUID().toString(),user);
            var top=new FashionExternalCandidate("DATASET-brown-1","brown shirt","TOP","SHIRT","UNISEX","BROWN",List.of(),List.of(),List.of(),List.of(),"REGULAR","SOLID",0,"look",1,1,.8,"brown-image",1,"image/png","","brown-sha");
            var pants=new FashionExternalCandidate("DATASET-white-1","white pants","BOTTOM","CASUAL_PANTS","UNISEX","WHITE",List.of(),List.of(),List.of(),List.of(),"REGULAR","SOLID",0,"look",1,1,.8,"white-image",1,"image/png","","white-sha");
            for(var c:List.of(top,pants)){
                when(catalog.findByCandidateCode(c.candidateCode())).thenReturn(Optional.of(c));
                var option=new FashionSelectedOutfitStore.Option(1,List.of(FashionCrossSourceCompanionService.externalGarment(c)),c.displayName(),"test",List.of());
                jdbc.update("INSERT INTO storefront_outfit_versions(journey_id,source_request_id,scoped_user_id,option_json,board_json) VALUES(?,?,?,?,?)",journey,UUID.randomUUID().toString(),user,json.writeValueAsString(option),"{}");
            }
            var history=new StorefrontGarmentHistoryService(jdbc,json,catalog);
            assertThat(history.selected(journey,user)).containsExactlyInAnyOrder(top,pants);
            assertThat(history.selected(journey,"foreign")).isEmpty();
            jdbc.update("UPDATE storefront_journeys SET ended_at=NOW() WHERE id=?",journey);
            assertThat(history.selected(journey,user)).isEmpty();
        }
    }
}
