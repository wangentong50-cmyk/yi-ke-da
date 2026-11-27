package com.example.ykdsummer.fashion.application;
import com.example.ykdsummer.fashion.domain.ColorConstraint;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
class ColorPolicyStoreTest {
    @Test void removingAnOrGroupDoesNotRemoveAnotherGroupOrJourneyExclusion(){
        var gray=new ColorConstraint("PANTS","GRAY",ColorConstraint.Operation.INCLUDE,ColorConstraint.Strength.HARD,ColorConstraint.MatchScope.FAMILY,ColorConstraint.Coverage.PRIMARY,ColorConstraint.Lifetime.TARGET,"灰或棕",ColorConstraint.Requirement.PREFERRED,true,List.of(),"","pants");
        var brown=new ColorConstraint("PANTS","BROWN",ColorConstraint.Operation.INCLUDE,ColorConstraint.Strength.HARD,ColorConstraint.MatchScope.FAMILY,ColorConstraint.Coverage.PRIMARY,ColorConstraint.Lifetime.TARGET,"灰或棕",ColorConstraint.Requirement.PREFERRED,true,List.of(),"","pants");
        var excluded=condition("BLACK",ColorConstraint.Lifetime.JOURNEY);
        var previous=new EffectiveColorPolicy(List.of(gray,brown,excluded));
        var removals=List.of(gray,brown).stream().map(c->new ColorConstraint(c.category(),c.value(),ColorConstraint.Operation.REMOVE,c.strength(),c.matchScope(),c.coverage(),c.lifetime(),"颜色不限",c.requirement(),c.relatedPenalty(),List.of(),"",c.anyOfGroup())).toList();
        assertThat(ColorPolicyStore.preview(previous,removals,false,"").constraints()).containsExactly(excluded);
        var wrongGroup=new ColorConstraint("PANTS","GRAY",ColorConstraint.Operation.REMOVE,gray.strength(),gray.matchScope(),gray.coverage(),gray.lifetime(),"撤销另一组",gray.requirement(),true,List.of(),"","other_group");
        assertThat(ColorPolicyStore.preview(previous,List.of(wrongGroup),false,"")).isEqualTo(previous);
    }
    @Test void reviewPreviewAndCommittedRemovalUseTheSameEffectsWithoutWritingDuringPreview(){
        var dark=new ColorConstraint("TOP","DARK",ColorConstraint.Operation.INCLUDE,ColorConstraint.Strength.SOFT,ColorConstraint.MatchScope.TONE,ColorConstraint.Coverage.PRIMARY,ColorConstraint.Lifetime.TARGET,"最好深色",ColorConstraint.Requirement.PREFERRED,true);
        var negative=condition("BLACK",ColorConstraint.Lifetime.JOURNEY);
        var previous=apply("alice","j1","old",List.of(dark,negative),false);
        var removal=new ColorConstraint("TOP","DARK",ColorConstraint.Operation.REMOVE,ColorConstraint.Strength.SOFT,ColorConstraint.MatchScope.TONE,ColorConstraint.Coverage.PRIMARY,ColorConstraint.Lifetime.TARGET,"换成鲜亮一点",ColorConstraint.Requirement.PREFERRED,true);
        var preview=ColorPolicyStore.preview(previous,List.of(removal),false,"");
        assertThat(preview.constraints()).containsExactly(negative);
        assertThat(store.load("alice","j1")).isEqualTo(previous);
        assertThat(apply("alice","j1","new",List.of(removal),false)).isEqualTo(preview);
    }
    @Test void clearingWholeOutfitPositiveColorsDoesNotEraseIndependentJourneyExclusions(){
        var dark=new ColorConstraint("TOP","DARK",ColorConstraint.Operation.INCLUDE,ColorConstraint.Strength.SOFT,ColorConstraint.MatchScope.TONE,ColorConstraint.Coverage.PRIMARY,ColorConstraint.Lifetime.TARGET,"约会最好深色",ColorConstraint.Requirement.PREFERRED,true);
        var excluded=condition("BLACK",ColorConstraint.Lifetime.JOURNEY);
        apply("alice","j1","old-scene",List.of(dark,excluded),false);
        var next=tx.execute(s->store.apply("alice","j1","new-scene",List.of(),false,"ALL"));
        assertThat(next.constraints()).containsExactly(excluded);
    }
    JdbcTemplate jdbc; ColorPolicyStore store;TransactionTemplate tx;
    @BeforeEach void setup(){
        var ds=new DriverManagerDataSource("jdbc:h2:mem:colors_"+UUID.randomUUID()+";MODE=MySQL;DB_CLOSE_DELAY=-1","sa","");
        jdbc=new JdbcTemplate(ds);tx=new TransactionTemplate(new DataSourceTransactionManager(ds));
        jdbc.execute("CREATE TABLE fashion_color_policy_state(scoped_user_id VARCHAR(191),journey_id VARCHAR(191),revision BIGINT DEFAULT 0,policy_json CLOB,PRIMARY KEY(scoped_user_id,journey_id))");
        jdbc.execute("CREATE TABLE fashion_color_policy_events(scoped_user_id VARCHAR(191),journey_id VARCHAR(191),request_id VARCHAR(191),revision BIGINT,policy_json CLOB,PRIMARY KEY(scoped_user_id,journey_id,request_id))");
        store=new ColorPolicyStore(jdbc,new ObjectMapper());
    }
    ColorConstraint condition(String color,ColorConstraint.Lifetime lifetime){return new ColorConstraint("SHIRT",color,ColorConstraint.Operation.EXCLUDE,ColorConstraint.Strength.HARD,ColorConstraint.MatchScope.SHADE,ColorConstraint.Coverage.SIGNIFICANT_COLORS,lifetime,"本次不要这个颜色");}
    EffectiveColorPolicy apply(String user,String journey,String request,List<ColorConstraint> colors,boolean newTarget){return tx.execute(s->store.apply(user,journey,request,colors,newTarget));}
    @Test void stateSurvivesNewServiceInstanceAndIsIsolatedByUserAndJourney(){
        apply("alice","j1","r1",List.of(condition("BLACK",ColorConstraint.Lifetime.JOURNEY)),false);
        assertThat(new ColorPolicyStore(jdbc,new ObjectMapper()).load("alice","j1").constraints()).hasSize(1);
        assertThat(store.load("bob","j1").constraints()).isEmpty();assertThat(store.load("alice","j2").constraints()).isEmpty();
    }
    @Test void oldRetryCannotReactivateOldConditionsOrCreateAnotherEvent(){
        apply("alice","j1","r1",List.of(condition("BLACK",ColorConstraint.Lifetime.TARGET)),false);
        apply("alice","j1","r2",List.of(condition("GRAY",ColorConstraint.Lifetime.TARGET)),true);
        assertThat(apply("alice","j1","r1",List.of(condition("BLACK",ColorConstraint.Lifetime.TARGET)),false).constraints()).extracting(ColorConstraint::value).containsExactly("GRAY");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fashion_color_policy_events",Integer.class)).isEqualTo(2);
    }
    @Test void newTargetDropsTargetRulesButPreservesJourneyRules(){
        apply("alice","j1","r1",List.of(condition("BLACK",ColorConstraint.Lifetime.JOURNEY),condition("RED",ColorConstraint.Lifetime.TARGET)),false);
        assertThat(apply("alice","j1","r2",List.of(),true).constraints()).extracting(ColorConstraint::value).containsExactly("BLACK");
    }
    @Test void rollbackDoesNotLeaveHalfSavedPolicyOrReceipt(){
        tx.execute(s->{store.apply("alice","j1","r1",List.of(condition("BLACK",ColorConstraint.Lifetime.JOURNEY)),false);s.setRollbackOnly();return null;});
        assertThat(store.load("alice","j1").constraints()).isEmpty();assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fashion_color_policy_events",Integer.class)).isZero();
    }
    @Test void multipleExclusionsInTheSameRequestAreNotOverwritten(){
        var result=apply("alice","j1","r1",List.of(condition("BLACK",ColorConstraint.Lifetime.JOURNEY),condition("RED",ColorConstraint.Lifetime.JOURNEY)),false);
        assertThat(result.constraints()).extracting(ColorConstraint::value).containsExactly("BLACK","RED");
    }
    @Test void explicitRemovalIsIdempotentAndDoesNotRemoveOtherColors(){
        apply("alice","j1","r1",List.of(condition("BLACK",ColorConstraint.Lifetime.JOURNEY),condition("RED",ColorConstraint.Lifetime.JOURNEY)),false);
        var remove=new ColorConstraint("SHIRT","BLACK",ColorConstraint.Operation.REMOVE,ColorConstraint.Strength.HARD,ColorConstraint.MatchScope.SHADE,ColorConstraint.Coverage.SIGNIFICANT_COLORS,ColorConstraint.Lifetime.JOURNEY,"取消本次衬衫黑色限制");
        assertThat(apply("alice","j1","r2",List.of(remove),false).constraints()).extracting(ColorConstraint::value).containsExactly("RED");
    }
    @Test void changedPolicyCannotKeepOldExecutionQualification(){
        var first=apply("alice","j1","r1",List.of(condition("BLACK",ColorConstraint.Lifetime.JOURNEY)),false);
        apply("alice","j1","r2",List.of(condition("RED",ColorConstraint.Lifetime.JOURNEY)),false);
        assertThatThrownBy(()->store.verifyCurrent("alice","j1",first)).isInstanceOf(IllegalStateException.class);
    }
    @Test void preferenceDeletionOnlyRemovesItsMatchingJourneyMirrorAndNeverIndependentConstraints(){
        var mirrored=new ColorConstraint("SHIRT","BLACK",ColorConstraint.Operation.EXCLUDE,ColorConstraint.Strength.HARD,ColorConstraint.MatchScope.FAMILY,ColorConstraint.Coverage.PRIMARY,ColorConstraint.Lifetime.JOURNEY,"以后不要黑色衬衫");
        var independent=condition("RED",ColorConstraint.Lifetime.JOURNEY);
        apply("alice","j1","save",List.of(mirrored,independent),false);
        var preference=new com.example.ykdsummer.fashion.domain.FashionUserPreference(1,"COLOR","BLACK","NEGATIVE",java.math.BigDecimal.ONE,java.math.BigDecimal.ONE,"USER_DECLARED","请记住以后不要黑色衬衫",null,null,"CATEGORY","SHIRT",42);
        tx.execute(s->{store.removePreferenceMirror("alice","j1","delete",preference);return null;});
        assertThat(store.load("alice","j1").constraints()).extracting(ColorConstraint::value).containsExactly("RED");
        assertThat(store.load("bob","j1").constraints()).isEmpty();
    }
}
