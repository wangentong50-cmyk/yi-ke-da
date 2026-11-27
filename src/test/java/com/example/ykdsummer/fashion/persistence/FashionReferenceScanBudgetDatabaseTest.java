package com.example.ykdsummer.fashion.persistence;

import com.example.ykdsummer.testsupport.IsolatedMySqlTestDatabase;
import com.example.ykdsummer.fashion.domain.WardrobeSearchCriteria;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import static org.assertj.core.api.Assertions.*;

@EnabledIfEnvironmentVariable(named="PERSISTENCE_INTEGRATION",matches="true")
class FashionReferenceScanBudgetDatabaseTest {
    IsolatedMySqlTestDatabase database;JdbcTemplate jdbc;JdbcFashionReferenceRepository repository;
    @BeforeEach void setup(){database=IsolatedMySqlTestDatabase.openFromEnvironment();jdbc=new JdbcTemplate(database.dataSource());
        repository=new JdbcFashionReferenceRepository(jdbc,new TransactionTemplate(new DataSourceTransactionManager(database.dataSource())),new ObjectMapper());
        for(int i=0;i<5;i++){
            jdbc.update("INSERT INTO fashion_reference_looks(reference_code,source_file_name,sha256,annotation_json,reference_status) VALUES (?,'fixture.jpg',SHA2(?,256),'{}','ACTIVE')","scan-"+i,"scan-"+i);
            jdbc.update("INSERT INTO fashion_reference_garments(reference_look_id,item_index,display_name,category_code,sub_category_code,color_primary,attributes_json) SELECT id,1,'fixture','TOP','T_SHIRT','BLACK','{}' FROM fashion_reference_looks WHERE reference_code=?","scan-"+i);
        }
    }
    @AfterEach void close(){if(database!=null)database.close();}
    @Test void colorFamiliesSpecificShadesAndSecondaryExclusionsWorkAgainstRealMysql() {
        jdbc.update("UPDATE fashion_reference_garments g JOIN fashion_reference_looks l ON l.id=g.reference_look_id SET g.color_primary='CHERRY_BLOSSOM_PINK' WHERE l.reference_code='scan-0'");
        jdbc.update("UPDATE fashion_reference_garments g JOIN fashion_reference_looks l ON l.id=g.reference_look_id SET g.color_primary='DARK_PINK' WHERE l.reference_code='scan-1'");
        jdbc.update("UPDATE fashion_reference_garments g JOIN fashion_reference_looks l ON l.id=g.reference_look_id SET g.color_primary='WHITE',g.color_secondary_json='[\"LIGHT_PINK\"]' WHERE l.reference_code='scan-2'");
        var pink=repository.activeHardMatchesPage(WardrobeSearchCriteria.from("TOP","PINK",List.of(),null,null,List.of(),List.of(),null),20);
        assertThat(pink.looks()).extracting(l->l.referenceCode()).contains("scan-0","scan-1");
        var cherry=repository.activeHardMatchesPage(WardrobeSearchCriteria.from("TOP","樱花粉",List.of(),null,null,List.of(),List.of(),null),20);
        assertThat(cherry.looks()).extracting(l->l.referenceCode()).containsExactly("scan-0");
        var withoutPink=WardrobeSearchCriteria.from("TOP",null,List.of(),null,null,List.of(),List.of(),null,List.of(),List.of("PINK"),List.of());
        assertThat(repository.activeHardMatchesPage(withoutPink,20).looks()).extracting(l->l.referenceCode()).doesNotContain("scan-0","scan-1","scan-2");
    }
    @Test void colorMigrationRequeuesActiveDocumentsAndFencesOldGenerations() throws Exception {
        jdbc.update("INSERT INTO fashion_reference_semantic_index_jobs(reference_look_id,operation,status,generation,attempts) SELECT id,'DELETE','PROCESSING',4,2 FROM fashion_reference_looks WHERE reference_code='scan-0'");
        try(var input=getClass().getResourceAsStream("/db/migration/V67__color_evidence_reference_reindex.sql")) {
            jdbc.execute(new String(input.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));
        }
        var row=jdbc.queryForMap("SELECT operation,status,generation,attempts FROM fashion_reference_semantic_index_jobs");
        assertThat(row.get("operation")).isEqualTo("UPSERT");assertThat(row.get("status")).isEqualTo("PENDING");
        assertThat(((Number)row.get("generation")).longValue()).isEqualTo(5);assertThat(((Number)row.get("attempts")).intValue()).isZero();
    }
    WardrobeSearchCriteria criteria(){return WardrobeSearchCriteria.from("TOP",null,List.of(),null,null,List.of(),List.of(),null);}
    @Test void garmentHashLookupIncludesOnlyActiveLooksAndHydratesGarments() {
        String sha="a".repeat(64);
        jdbc.update("UPDATE fashion_reference_garments SET cutout_sha256=?",sha);
        jdbc.update("UPDATE fashion_reference_looks SET reference_status='ARCHIVED' WHERE reference_code='scan-0'");
        var result=repository.findActiveByGarmentSha256(sha);
        assertThat(result).hasSize(4).allSatisfy(l->{assertThat(l.status()).isEqualTo("ACTIVE");assertThat(l.garments()).hasSize(1);assertThat(l.garments().getFirst().cutoutSha256()).isEqualTo(sha);});
        assertThat(repository.findActiveByGarmentSha256("b".repeat(64))).isEmpty();
    }
    @Test void limitDoesNotPretendSourceExhausted(){
        repository.configureScanBudget(2,5000);var page=repository.activeHardMatchesPage(criteria(),20);
        assertThat(page.scanned()).isEqualTo(2);assertThat(page.looks()).hasSize(2);
        assertThat(page.completion()).isEqualTo(FashionReferenceSearchPage.Completion.SCAN_LIMIT);assertThat(page.exhausted()).isFalse();
    }
    @Test void exhaustedAndEnoughResultsAreDifferentFacts(){
        repository.configureScanBudget(20,5000);var all=repository.activeHardMatchesPage(criteria(),20);
        assertThat(all.looks()).hasSize(5);assertThat(all.exhausted()).isTrue();
        var first=repository.activeHardMatchesPage(criteria(),1);
        assertThat(first.looks()).hasSize(1);assertThat(first.completion()).isEqualTo(FashionReferenceSearchPage.Completion.RESULT_LIMIT);
    }
    @Test void callerInterruptionStopsWithoutClaimingNoMatches(){
        Thread.currentThread().interrupt();
        try{var page=repository.activeHardMatchesPage(criteria(),20);assertThat(page.budgetLimited()).isTrue();assertThat(page.exhausted()).isFalse();assertThat(page.scanned()).isZero();}
        finally{Thread.interrupted();}
    }
    @Test @EnabledIfEnvironmentVariable(named="FASHION_REFERENCE_SCALE",matches="true")
    void sparseOlderMatchSurvivesLargeCatalogWithBoundedRead()throws Exception {
        String digits="(SELECT 0 n UNION ALL SELECT 1 UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4 UNION ALL SELECT 5 UNION ALL SELECT 6 UNION ALL SELECT 7 UNION ALL SELECT 8 UNION ALL SELECT 9)";
        String sequence="SELECT a.n+10*b.n+100*c.n+1000*d.n+10000*e.n n FROM "+digits+" a CROSS JOIN "+digits+" b CROSS JOIN "+digits+" c CROSS JOIN "+digits+" d CROSS JOIN "+digits+" e";
        var criteria=WardrobeSearchCriteria.from("TOP","RED",List.of(),null,null,List.of(),List.of(),null);
        var observations=new java.util.ArrayList<java.util.Map<String,Object>>();int previous=0;
        repository.configureScanBudget(10000,2000);
        for(int size:List.of(1000,10000,100000)) {
            jdbc.update("INSERT INTO fashion_reference_looks(reference_code,source_file_name,sha256,annotation_json,reference_status) SELECT CONCAT('large-',n),'synthetic.jpg',SHA2(CONCAT('large-',n),256),'{}','ACTIVE' FROM ("+sequence+") numbers WHERE n>=? AND n<?",previous,size);
            jdbc.update("""
                INSERT INTO fashion_reference_garments(reference_look_id,item_index,display_name,category_code,sub_category_code,color_primary,attributes_json)
                SELECT l.id,1,'synthetic','TOP','T_SHIRT',IF(l.reference_code='large-0','RED','BLACK'),'{}'
                FROM fashion_reference_looks l WHERE l.reference_code LIKE 'large-%'
                AND NOT EXISTS(SELECT 1 FROM fashion_reference_garments g WHERE g.reference_look_id=l.id)
                """);
            var times=new java.util.ArrayList<Long>();
            for(int i=0;i<3;i++) {
                var page=repository.activeHardMatchesPage(criteria,6);
                assertThat(page.looks()).hasSize(1);assertThat(page.looks().getFirst().referenceCode()).isEqualTo("large-0");
                assertThat(page.exhausted()).isTrue();assertThat(page.scanned()).isEqualTo(1);
                times.add(page.elapsedMs());
            }
            observations.add(java.util.Map.of("syntheticCatalogSize",size,"queryMilliseconds",times));previous=size;
        }
        java.nio.file.Files.writeString(java.nio.file.Path.of("target/closeout-reference-scale-report.json"),new ObjectMapper().writeValueAsString(java.util.Map.of(
            "source","REAL_MYSQL_SYNTHETIC_CATALOG","results",observations,"paidCalls",0,
            "scope","Sparse structured-filter recall and latency. Not vector quality, concurrency or human quality.")));
    }
}
