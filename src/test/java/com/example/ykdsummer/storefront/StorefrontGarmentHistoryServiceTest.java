package com.example.ykdsummer.storefront;

import com.example.ykdsummer.fashion.application.*;
import com.example.ykdsummer.fashion.domain.*;
import com.example.ykdsummer.ai.model.AiArtifact.SelectionAction;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.*;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class StorefrontGarmentHistoryServiceTest {
    final ObjectMapper json=new ObjectMapper().findAndRegisterModules();
    final JdbcTemplate jdbc=mock(JdbcTemplate.class);
    final FashionDatasetCandidateService candidates=mock(FashionDatasetCandidateService.class);
    final List<Map<String,Object>> events=new ArrayList<>(),pages=new ArrayList<>();
    final Instant now=Instant.parse("2026-10-16T00:00:00Z");
    final StorefrontGarmentHistoryService service=new StorefrontGarmentHistoryService(jdbc,json,candidates);
    @BeforeEach void queries() {
        when(jdbc.query(contains("UNION ALL"),any(RowMapper.class),eq("journey"),eq("user"),eq("journey"),eq("user")))
            .thenAnswer(a->rows(a.getArgument(1),events,false));
        when(jdbc.query(contains("JSON_EXTRACT(t.payload_json"),any(RowMapper.class),eq("journey"),eq("user")))
            .thenAnswer(a->rows(a.getArgument(1),pages,true));
    }
    static <T> List<T> rows(RowMapper<T> mapper,List<Map<String,Object>> data,boolean page)throws Exception {
        var result=new ArrayList<T>();
        for(var row:data) {
            var rs=mock(ResultSet.class);
            if(page) {when(rs.getString(1)).thenReturn((String)row.get("facts"));when(rs.getTimestamp(2)).thenReturn(Timestamp.from((Instant)row.get("time")));}
            else {when(rs.getString("kind")).thenReturn((String)row.get("kind"));when(rs.getString("facts")).thenReturn((String)row.get("facts"));when(rs.getTimestamp("occurred")).thenReturn(Timestamp.from((Instant)row.get("time")));}
            result.add(mapper.mapRow(rs,result.size()));
        }
        return result;
    }
    FashionExternalCandidate candidate(String code) {
        var c=new FashionExternalCandidate(code,code,"TOP","SHIRT","UNISEX","BLUE",List.of(),List.of(),List.of(),List.of(),"REGULAR","SOLID",0,"look",1,1,.8,"image-"+code,1,"image/png","","hash-"+code);
        when(candidates.findByCandidateCode(code)).thenReturn(Optional.of(c));return c;
    }
    void board(FashionExternalCandidate c,String asset,int version)throws Exception {
        var g=new FashionSelectedOutfitStore.Garment("EXTERNAL_CANDIDATE",0,c.candidateCode(),c.displayName(),"UPPER","TOP","BLUE","owner",asset,version);
        var o=new FashionSelectedOutfitStore.Option(1,List.of(g),"history","CATALOG",List.of());
        events.add(Map.of("kind","OUTFIT","facts",json.writeValueAsString(o),"time",now));
    }
    @Test void retainsOneHundredEarlierSelectionsAndDeduplicatesRecentFirst()throws Exception {
        for(int i=100;i>0;i--) {var c=candidate("shirt-"+i);board(c,c.imageAssetId(),1);if(i==100)board(c,c.imageAssetId(),1);}
        var result=service.selected("journey","user");
        assertThat(result).hasSize(100);assertThat(result.getFirst().candidateCode()).isEqualTo("shirt-100");assertThat(result.getLast().candidateCode()).isEqualTo("shirt-1");
    }
    @Test void staleVersionAndUnrelatedPersonalGarmentsCannotBecomeCatalogAnchors()throws Exception {
        var c=candidate("shirt");board(c,c.imageAssetId(),2);board(c,"replaced-image",1);
        assertThat(service.selected("journey","user")).isEmpty();
    }
    @Test void selectedWithoutBoardIsRecoveredOnlyFromTheExactShownSnapshot()throws Exception {
        var c=candidate("older-shirt");var action=SelectionAction.catalogCandidate("old-batch",c.candidateCode(),2);
        events.add(Map.of("kind","SELECT","facts",json.writeValueAsString(Map.of("action",action)),"time",now));
        pages.add(Map.of("facts",json.writeValueAsString(List.of(Map.of("name","unselectable board"),Map.of("selectionAction",action,"candidateSnapshot",FashionCandidateSnapshot.of(c,"query")))),"time",now.minusSeconds(20)));
        assertThat(service.selected("journey","user")).containsExactly(c);
        verify(jdbc).query(contains("r.status='COMPLETE' AND r.http_status=200"),any(RowMapper.class),eq("journey"),eq("user"),eq("journey"),eq("user"));
    }
    @Test void staleOrFutureSnapshotCannotAuthorizeAnEarlierSelection()throws Exception {
        var c=candidate("shirt");var action=SelectionAction.catalogCandidate("batch",c.candidateCode(),1);
        events.add(Map.of("kind","SELECT","facts",json.writeValueAsString(Map.of("action",action)),"time",now));
        var bad=new FashionCandidateSnapshot(c.candidateCode(),c.imageAssetId(),2,c.imageSha256(),"q",null);
        pages.add(Map.of("facts",json.writeValueAsString(List.of(Map.of("selectionAction",action,"candidateSnapshot",bad))),"time",now.minusSeconds(1)));
        pages.add(Map.of("facts",json.writeValueAsString(List.of(Map.of("selectionAction",action,"candidateSnapshot",FashionCandidateSnapshot.of(c,"q")))),"time",now.plusSeconds(1)));
        assertThat(service.selected("journey","user")).isEmpty();
    }
    @Test void missingJourneyOrForeignScopeDoesNotExposeHistory() {
        assertThat(service.selected("","user")).isEmpty();verifyNoInteractions(jdbc);
        assertThat(service.selected("other","user")).isEmpty();
        verify(jdbc).query(contains("j.scoped_user_id=v.scoped_user_id"),any(RowMapper.class),eq("other"),eq("user"),eq("other"),eq("user"));
    }
}
