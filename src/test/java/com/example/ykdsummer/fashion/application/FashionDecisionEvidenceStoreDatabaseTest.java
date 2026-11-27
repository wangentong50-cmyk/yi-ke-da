package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.testsupport.IsolatedMySqlTestDatabase;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.assertj.core.api.Assertions.*;

@EnabledIfEnvironmentVariable(named="PERSISTENCE_INTEGRATION",matches="true")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class FashionDecisionEvidenceStoreDatabaseTest {
    IsolatedMySqlTestDatabase database;JdbcTemplate jdbc;FashionDecisionEvidenceStore store;
    String runId,hash="a".repeat(64);
    @BeforeAll void open(){database=IsolatedMySqlTestDatabase.openFromEnvironment();jdbc=new JdbcTemplate(database.dataSource());store=new FashionDecisionEvidenceStore(jdbc,new ObjectMapper());}
    @BeforeEach void setup(){jdbc.update("DELETE FROM fashion_recommendation_decisions");runId=UUID.randomUUID().toString();
        try(var scope=RecommendationPreferenceContext.open("owner","journey","request")){
            assertThat(store.claimExpert("journey","owner","request",runId,Map.of("state","RUNNING","inputHash",hash))).isTrue();
        }
        jdbc.update("UPDATE fashion_recommendation_decisions SET created_at=TIMESTAMPADD(DAY,-35,CURRENT_TIMESTAMP)");
    }
    @AfterAll void close(){if(database!=null)database.close();}
    @Test void cleanupNeverDeletesUnresolvedClaims(){
        store.cleanup();assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fashion_recommendation_decisions",Integer.class)).isEqualTo(1);
        try(var scope=RecommendationPreferenceContext.open("owner","journey","request")){
            assertThat(store.claimExpert("journey","owner","request",runId,Map.of("state","RUNNING","inputHash",hash))).isFalse();
        }
    }
    @Test void reconciliationIsOwnedHashBoundAndDoesNotGrantReplay(){
        assertThat(store.resolveExpert("journey","another","request",runId,hash,"operator","closed","receipt")).isFalse();
        assertThat(store.resolveExpert("journey","owner","request",runId,"b".repeat(64),"operator","closed","receipt")).isFalse();
        assertThat(store.resolveExpert("journey","owner","request",runId,hash,"operator","provider checked","receipt")).isTrue();
        assertThat(store.resolveExpert("journey","owner","request",runId,hash,"operator","duplicate","receipt")).isFalse();
        try(var scope=RecommendationPreferenceContext.open("owner","journey","request")){
            var result=store.expertSnapshot("journey","owner","request",runId).orElseThrow();
            assertThat(result.path("state").asText()).isEqualTo("RESOLVED");
            assertThat(result.path("reconciliation").path("replayPermitted").asBoolean()).isFalse();
            assertThat(store.claimExpert("journey","owner","request",runId,Map.of("state","RUNNING","inputHash",hash))).isFalse();
        }
    }
    @Test void completionCannotOverwriteOperatorClosure(){
        assertThat(store.resolveExpert("journey","owner","request",runId,hash,"operator","provider checked","receipt")).isTrue();
        try(var scope=RecommendationPreferenceContext.open("owner","journey","request")){
            store.completeExpert("journey","owner","request",runId,Map.of("state","COMPLETE"));
            assertThat(store.expertSnapshot("journey","owner","request",runId).orElseThrow().path("state").asText()).isEqualTo("RESOLVED");
        }
        store.cleanup();assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fashion_recommendation_decisions",Integer.class)).isZero();
    }
}
