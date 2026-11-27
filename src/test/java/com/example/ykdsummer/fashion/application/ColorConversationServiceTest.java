package com.example.ykdsummer.fashion.application;
import com.example.ykdsummer.fashion.domain.*;
import org.junit.jupiter.api.*;
import java.util.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import static org.assertj.core.api.Assertions.*;

class ColorConversationServiceTest {
    org.springframework.jdbc.core.JdbcTemplate jdbc;org.springframework.transaction.support.TransactionTemplate tx;ColorPolicyStore store;
    ColorPaletteService palette;ColorConversationService conversation;FashionColorTaxonomy.Palette original;
    @BeforeEach void init(){
        var fixture=new ColorPolicyStoreTest();fixture.setup();jdbc=fixture.jdbc;tx=fixture.tx;store=fixture.store;
        original=FashionColorTaxonomy.snapshot();
        jdbc.execute("CREATE TABLE fashion_color_palette_state(id INT PRIMARY KEY,revision BIGINT)");
        jdbc.execute("CREATE TABLE fashion_color_palette_versions(revision BIGINT PRIMARY KEY,payload_json CLOB,published_by VARCHAR(191))");
        jdbc.execute("CREATE TABLE fashion_color_term_proposals(id BIGINT AUTO_INCREMENT PRIMARY KEY,term VARCHAR(191),palette_version VARCHAR(191),status VARCHAR(32) DEFAULT 'PENDING',created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,UNIQUE(term,palette_version))");
        jdbc.execute("CREATE TABLE fashion_color_clarifications(scoped_user_id VARCHAR(191),journey_id VARCHAR(191),request_id VARCHAR(191),original_prompt CLOB,question CLOB,updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,PRIMARY KEY(scoped_user_id,journey_id))");
        jdbc.execute("CREATE TABLE fashion_visual_guide_state(journey_id VARCHAR(191),scoped_user_id VARCHAR(191),state_json CLOB)");
        palette=new ColorPaletteService(jdbc,new ObjectMapper(),tx);palette.run(null);conversation=new ColorConversationService(jdbc,palette,store);
    }
    @AfterEach void restore(){FashionColorTaxonomy.install(original);}
    ColorConversationService.Prepared prepare(String user,String journey,String request,String prompt){return tx.execute(t->conversation.prepare(user,journey,request,prompt));}
    @Test void clarificationResumesOriginalNegationAndCategoryAndSurvivesServiceRecreation(){
        var first=prepare("u","j","r1","本次对话衬衫不要浅红色");assertThat(first.question()).isNotBlank();
        assertThat(prepare("u","j","r1","本次对话衬衫不要浅红色").question()).isEqualTo(first.question());
        conversation=new ColorConversationService(jdbc,palette,new ColorPolicyStore(jdbc,new ObjectMapper()));
        assertThat(prepare("other","j","r2","酒红").prompt()).isEqualTo("酒红");
        var resumed=prepare("u","j","r2","酒红色");assertThat(resumed.question()).isBlank();assertThat(resumed.prompt()).isEqualTo("本次对话衬衫不要酒红色");
        assertThat(store.load("u","j").constraints()).singleElement().satisfies(c->{assertThat(c.operation()).isEqualTo(ColorConstraint.Operation.EXCLUDE);assertThat(c.category()).isEqualTo("SHIRT");assertThat(c.lifetime()).isEqualTo(ColorConstraint.Lifetime.JOURNEY);});
    }
    @Test void aNewExplicitTaskDoesNotBecomeAnAnswerToAnOldQuestion(){
        prepare("u","j","r1","衬衫不要浅红色");var next=prepare("u","j","r2","帮我找蓝色裤子");assertThat(next.prompt()).isEqualTo("帮我找蓝色裤子");
    }
    @Test void durablePreferenceIsNotSilentlyWrittenAsJourneyPolicy(){
        prepare("u","j","r1","以后不要推荐深蓝色、酒红色的衣服");assertThat(store.load("u","j").constraints()).isEmpty();
    }
    @Test void unknownWholeWordIsDurableAndNeverStoresTheKnownSuffix(){
        var pending=prepare("u","j","indigo1","本次对话衬衫不要靛蓝色");
        assertThat(pending.question()).contains("靛蓝色");
        assertThat(store.load("u","j").constraints()).isEmpty();
        assertThat(jdbc.queryForObject("SELECT original_prompt FROM fashion_color_clarifications WHERE scoped_user_id='u'",String.class))
            .isEqualTo("本次对话衬衫不要靛蓝色");
        conversation=new ColorConversationService(jdbc,palette,store);
        var confirmed=prepare("u","j","indigo2","藏蓝色");
        assertThat(confirmed.prompt()).isEqualTo("本次对话衬衫不要藏蓝色");
        assertThat(confirmed.question()).isEmpty();
        assertThat(store.load("u","j").constraints()).singleElement().satisfies(c->{
            assertThat(c.value()).isEqualTo("NAVY");assertThat(c.category()).isEqualTo("SHIRT");
            assertThat(c.operation()).isEqualTo(ColorConstraint.Operation.EXCLUDE);
            assertThat(c.lifetime()).isEqualTo(ColorConstraint.Lifetime.JOURNEY);
        });
    }
    @Test void publishedAliasIsVersionedAndStalePublicationRollsBack(){
        var snapshot=FashionColorTaxonomy.snapshot();var aliases=new LinkedHashMap<>(snapshot.aliases());aliases.put("海军蓝","NAVY");
        palette.publish(new ColorPaletteService.Publication(1,snapshot.shades(),aliases),"reviewer");
        assertThat(FashionColorTaxonomy.code("海军蓝")).isEqualTo("NAVY");
        assertThatThrownBy(()->palette.publish(new ColorPaletteService.Publication(1,snapshot.shades(),aliases),"reviewer")).isInstanceOf(IllegalArgumentException.class);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fashion_color_palette_versions",Integer.class)).isEqualTo(2);
    }
}
