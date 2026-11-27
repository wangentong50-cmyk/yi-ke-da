package com.example.ykdsummer.storefront;

import com.example.ykdsummer.ai.service.*;
import com.example.ykdsummer.fashion.application.*;
import com.example.ykdsummer.localchat.*;
import com.example.ykdsummer.testsupport.IsolatedMySqlTestDatabase;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@EnabledIfEnvironmentVariable(named="PERSISTENCE_INTEGRATION",matches="true")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class StorefrontQuoteProvenanceDatabaseTest {
    @TempDir Path root;IsolatedMySqlTestDatabase db;JdbcTemplate jdbc;
    final ObjectMapper json=new ObjectMapper().findAndRegisterModules();
    String journey,user,source;LocalImageAssetStore images;LocalChatEventStore events;StorefrontTurnStore turns;StorefrontImageQuoteService quotes;OutfitImageProvenanceStore provenance;
    @BeforeAll void init(){db=IsolatedMySqlTestDatabase.openFromEnvironment();jdbc=new JdbcTemplate(db.dataSource());jdbc.update("INSERT INTO storefront_stores(id,store_code,display_name,created_at,updated_at) VALUES(1,'quote-test','quote test',NOW(),NOW())");}
    @AfterAll void close(){if(db!=null)db.close();}
    @BeforeEach void setup()throws Exception{
        journey=UUID.randomUUID().toString();user="storefront:guest:"+journey;source=UUID.randomUUID().toString();String device=UUID.randomUUID().toString();
        jdbc.update("INSERT INTO storefront_devices(id,store_id,device_code,display_name,activation_token_hash,created_at,updated_at) VALUES(?,1,?,?,?,NOW(),NOW())",device,device,"test",UUID.randomUUID().toString().replace("-","").repeat(2));
        jdbc.update("INSERT INTO storefront_journeys(id,store_id,device_id,principal_type,visitor_id,conversation_id,scoped_user_id,started_at,last_activity_at,expires_at) VALUES(?,1,?,'GUEST',?,?,?,NOW(),NOW(),TIMESTAMPADD(HOUR,1,NOW()))",journey,device,UUID.randomUUID().toString(),UUID.randomUUID().toString(),user);
        images=new LocalImageAssetStore(root);events=mock(LocalChatEventStore.class);turns=mock(StorefrontTurnStore.class);provenance=new OutfitImageProvenanceStore(jdbc,json);
        quotes=new StorefrontImageQuoteService(jdbc,json,images,events,turns);ReflectionTestUtils.setField(quotes,"provenance",provenance);
        var output=images.saveGeneratedDetached(user,"result",new byte[]{1,2,3},"","image/png");
        when(events.after(user,40)).thenReturn(List.of(new LocalChatEventStore.LocalChatEvent(41,"key","IMAGE","task","result",output.assetId(),output.version(),Instant.now())));
        when(turns.eventOrigins(journey,user,List.of("task"))).thenReturn(Map.of("task",source));
    }
    FashionSelectedOutfitStore.Option option(String id){return new FashionSelectedOutfitStore.Option(1,List.of(
        new FashionSelectedOutfitStore.Garment("EXTERNAL_CANDIDATE",0,id+"pants",id+"裤子","BOTTOM","PANTS","WHITE","public",id+"pants-image",1),
        new FashionSelectedOutfitStore.Garment("EXTERNAL_CANDIDATE",0,id+"top",id+"上衣","TOP","POLO","BLUE","public",id+"top-image",1)),id,"quoted",List.of());}
    StorefrontImageQuoteService.Selector selector(){return new StorefrontImageQuoteService.Selector(source,"assistant",0,41);}
    @Test void aTaskKeepsItsFrozenGarmentsAfterAnyNewSelectionAndCannotChangeOnRepeatedCapture(){
        var original=option("original");
        var external=mock(FashionExternalSelectionStore.class);ReflectionTestUtils.setField(quotes,"external",external);
        try(var owner=RecommendationPreferenceContext.open(user,journey,source)){
            provenance.capture(user,"task",original);provenance.capture(user,"task",option("later"));
        }
        var ref=quotes.resolve(journey,user,selector(),"quote-request");quotes.activate(journey,user,ref);assertThat(quotes.outfit(journey,user,ref)).containsExactlyElementsOf(original.garments());verifyNoInteractions(external);
        assertThat(provenance.find("other",journey,"task")).isEmpty();assertThat(provenance.find(user,"other","task")).isEmpty();
        jdbc.update("UPDATE outfit_image_provenance SET expires_at=TIMESTAMPADD(SECOND,-1,CURRENT_TIMESTAMP(6)) WHERE scoped_user_id=?",user);
        assertThat(provenance.find(user,journey,"task")).isEmpty();assertThat(quotes.outfit(journey,user,ref)).isEmpty();
    }
    @Test void oldTryOnResultsFollowOnlyTheirExactOwnedBoardSource()throws Exception{
        String board=UUID.randomUUID().toString();var original=option("original");
        jdbc.update("INSERT INTO storefront_outfit_versions(journey_id,source_request_id,scoped_user_id,option_json,board_json) VALUES(?,?,?,?,?)",journey,board,user,json.writeValueAsString(original),"{}");
        jdbc.update("INSERT INTO storefront_web_request(journey_id,request_id,request_kind,request_hash,status,http_status,payload_json,response_json) VALUES(?,?,'WORKFLOW',?,'COMPLETE',200,?,?)",journey,source,"a".repeat(64),json.writeValueAsString(Map.of("actionId","TRY_ON","sourceRequestId",board)),"{}");
        jdbc.update("INSERT INTO storefront_outfit_versions(journey_id,source_request_id,scoped_user_id,option_json,board_json) VALUES(?,?,?,?,?)",journey,UUID.randomUUID().toString(),user,json.writeValueAsString(option("new-current")),"{}");
        var ref=quotes.resolve(journey,user,selector(),"quote-request");assertThat(quotes.outfit(journey,user,ref)).containsExactlyElementsOf(original.garments());
        jdbc.update("UPDATE storefront_web_request SET payload_json=? WHERE journey_id=? AND request_id=?",json.writeValueAsString(Map.of("actionId","TRY_ON","sourceRequestId",source)),journey,source);
        assertThat(quotes.outfit(journey,user,ref)).isEmpty(); // Cyclic source chains cannot borrow another current outfit.
    }
    @Test void quoteCannotBorrowAnotherJourneysEventOrReadAfterLogout(){
        assertThatThrownBy(()->quotes.resolve(journey,"other",selector(),"quote")).isInstanceOf(IllegalArgumentException.class);
        when(turns.eventOrigins(journey,user,List.of("task"))).thenReturn(Map.of("task","other-source"));
        assertThatThrownBy(()->quotes.resolve(journey,user,selector(),"quote")).isInstanceOf(IllegalArgumentException.class);
        when(turns.eventOrigins(journey,user,List.of("task"))).thenReturn(Map.of("task",source));
        jdbc.update("UPDATE storefront_journeys SET ended_at=NOW() WHERE id=?",journey);
        assertThatThrownBy(()->quotes.resolve(journey,user,selector(),"quote")).isInstanceOf(IllegalArgumentException.class);
    }
}
