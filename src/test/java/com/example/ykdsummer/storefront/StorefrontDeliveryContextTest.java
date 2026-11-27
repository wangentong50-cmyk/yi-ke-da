package com.example.ykdsummer.storefront;

import com.example.ykdsummer.ai.model.AiArtifact.SelectionAction;
import com.example.ykdsummer.ai.orchestration.GarmentTaskContext;
import com.example.ykdsummer.ai.service.*;
import com.example.ykdsummer.fashion.application.*;
import com.example.ykdsummer.fashion.domain.*;
import com.example.ykdsummer.localchat.LocalChatController.AttachmentView;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class StorefrontDeliveryContextTest {
    static final class Fixture {
        final JdbcTemplate jdbc=new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:delivery-"+UUID.randomUUID()+";DB_CLOSE_DELAY=-1","sa",""));
        final FashionDatasetCandidateService catalog=mock(FashionDatasetCandidateService.class);
        final ColorPolicyStore policies=mock(ColorPolicyStore.class);final StorefrontCandidatePresentation service;
        Fixture(){
            jdbc.execute("create table storefront_journeys(id varchar(80),scoped_user_id varchar(80))");jdbc.execute("create table fashion_visual_guide_state(journey_id varchar(80),state_json varchar(4000))");jdbc.update("insert into storefront_journeys values('journey','user')");
            jdbc.update("insert into fashion_visual_guide_state values('journey','{\"query\":{\"category\":\"PANTS\",\"color\":\"\"}}')");
            service=new StorefrontCandidatePresentation(jdbc,catalog,new FashionExternalSelectionStore(),null,null);org.springframework.test.util.ReflectionTestUtils.setField(service,"colorPolicies",policies);when(policies.load("user","journey")).thenReturn(EffectiveColorPolicy.empty());
        }
        AttachmentView candidate(String code,String color,String length){
            var c=new FashionExternalCandidate(code,code,"BOTTOM","CASUAL_PANTS","",color,List.of(),List.of(),List.of(),List.of(),"","",0,"look",1,1,1d,"asset-"+code,1,"image/png","","hash-"+code,List.of(),Map.of(),Map.of());when(catalog.findByCandidateCode(code)).thenReturn(Optional.of(c));
            var g=mock(FashionReferenceGarment.class);when(g.categoryCode()).thenReturn("CASUAL_PANTS");when(g.subCategoryCode()).thenReturn("");when(g.colorPrimary()).thenReturn(color);when(g.secondaryColors()).thenReturn(List.of());when(g.attributesJson()).thenReturn("{}");when(g.lengthCode()).thenReturn(length);
            when(catalog.colorEligible(argThat(v->v!=null&&v.candidateCode().equals(code)))).thenAnswer(i->EffectiveColorContext.accepts(g)&&VisualRecommendationContext.accepts(g));
            return new AttachmentView(code,"image/png","data:image/png;base64,AQ==",1,SelectionAction.catalogCandidate("batch",code,1));
        }
        void query(String json){jdbc.update("update fashion_visual_guide_state set state_json=?",json);}
    }
    ColorConstraint includeBlue(){return new ColorConstraint("PANTS","BLUE",ColorConstraint.Operation.INCLUDE,ColorConstraint.Strength.HARD,ColorConstraint.MatchScope.FAMILY,ColorConstraint.Coverage.PRIMARY,ColorConstraint.Lifetime.TARGET,"之前蓝裤",ColorConstraint.Requirement.PREFERRED,true);}
    @Test void clearedBlueRequirementCannotReturnFromTheOldOuterScope(){
        var f=new Fixture();var items=List.of(f.candidate("charcoal","CHARCOAL","FULL_LENGTH"),f.candidate("black","BLACK","FULL_LENGTH"),f.candidate("olive","OLIVE","FULL_LENGTH"));
        var old=new VisualRecommendationContext.State(Set.of("old-exception"),g->false,"",new VisualRecommendationContext.Facts(Map.of("category","PANTS","color","BLUE"),null,false));
        try(var outer=VisualRecommendationContext.open(old);var color=EffectiveColorContext.open(new EffectiveColorPolicy(List.of(includeBlue())))){
            assertThat(f.service.captureAll("journey","current-request",items)).hasSize(3).allSatisfy(a->assertThat(a.candidateSnapshot()).isNotNull());
            assertThat(VisualRecommendationContext.snapshot()).isSameAs(old);assertThat(EffectiveColorContext.current().constraints()).containsExactly(includeBlue());
        }
    }
    @Test void genuineCurrentBlueConditionStillRejectsCharcoal(){
        var f=new Fixture();f.query("{\"query\":{\"category\":\"PANTS\",\"color\":\"BLUE\"}}");var item=f.candidate("charcoal","CHARCOAL","FULL_LENGTH");
        assertThatThrownBy(()->f.service.capture("journey","request",item)).isInstanceOf(StorefrontCandidatePresentation.DeliveryRejected.class);
    }
    @Test void persistedExclusionsAreStillEnforcedAfterClearingTheOldPositiveColor(){
        var f=new Fixture();var black=f.candidate("black","BLACK","FULL_LENGTH");var exclusion=new ColorConstraint("PANTS","BLACK",ColorConstraint.Operation.EXCLUDE,ColorConstraint.Strength.HARD,ColorConstraint.MatchScope.SHADE,ColorConstraint.Coverage.PRIMARY,ColorConstraint.Lifetime.JOURNEY,"不要黑裤");when(f.policies.load("user","journey")).thenReturn(new EffectiveColorPolicy(List.of(exclusion)));
        assertThatThrownBy(()->f.service.capture("journey","request",black)).isInstanceOf(StorefrontCandidatePresentation.DeliveryRejected.class);
    }
    @Test void authoritativeTaskQuerySurvivesAnOlderGuideStateAndScope(){
        var f=new Fixture();f.query("{\"query\":{\"category\":\"PANTS\",\"color\":\"BLUE\"}}");var item=f.candidate("charcoal","CHARCOAL","FULL_LENGTH");
        var fixed=new FashionSelectedOutfitStore.Garment("EXTERNAL_CANDIDATE",0,"own-top","原上衣","TOP","T_SHIRT","WHITE","public","top",1);
        var c=new LlmToolRoutePlanner.Constraints("PANTS",Set.of(),Set.of(),List.of(),List.of(new FashionGarmentRequirement("BOTTOM","PANTS","裤子",List.of())));
        var task=new GarmentTaskContract("task",1,"user","journey","request",List.of(fixed),c,Map.of("category","PANTS","color",""));
        try(var owner=RecommendationPreferenceContext.open("user","journey","request");var scope=GarmentTaskContext.open()){GarmentTaskContext.bind(task);assertThat(f.service.capture("journey","request",item).candidateSnapshot()).isNotNull();}
    }
    @Test void aDifferentRequestCannotSupplyTheDeliveryTask(){
        var f=new Fixture();var item=f.candidate("charcoal","CHARCOAL","FULL_LENGTH");var fixed=new FashionSelectedOutfitStore.Garment("EXTERNAL_CANDIDATE",0,"top","上衣","TOP","T_SHIRT","WHITE","public","top",1);
        var task=new GarmentTaskContract("task",1,"user","journey","other-request",List.of(fixed),new LlmToolRoutePlanner.Constraints("PANTS",Set.of(),Set.of()));
        try(var owner=RecommendationPreferenceContext.open("user","journey","request");var scope=GarmentTaskContext.open()){GarmentTaskContext.bind(task);assertThatThrownBy(()->f.service.capture("journey","request",item)).isInstanceOf(StorefrontCandidatePresentation.DeliveryRejected.class).hasMessageContaining("版本");}
    }
    @Test void shapeRequirementsRemainPartOfFinalDeliveryChecks(){
        var f=new Fixture();f.query("{\"query\":{\"category\":\"PANTS\",\"shape\":{\"LENGTH\":\"FULL_LENGTH\"}}}");var item=f.candidate("cropped","GRAY","SHORTS_LENGTH");assertThatThrownBy(()->f.service.capture("journey","request",item)).isInstanceOf(StorefrontCandidatePresentation.DeliveryRejected.class);
    }
    @Test void anotherUsersContextCannotCaptureThisJourneysImages(){
        var f=new Fixture();var item=f.candidate("gray","GRAY","FULL_LENGTH");try(var scope=RecommendationPreferenceContext.open("another-user","journey","request")){assertThatThrownBy(()->f.service.capture("journey","request",item)).hasMessageContaining("会话");}
    }
    @Test void aChangedPaletteOrPolicyProducesARecoverableDeliveryError(){
        var f=new Fixture();var item=f.candidate("gray","GRAY","FULL_LENGTH");try(var scope=EffectiveColorContext.open(EffectiveColorPolicy.empty(),()->{throw new IllegalStateException("词库已更新");})){
            assertThatThrownBy(()->f.service.capture("journey","request",item)).isInstanceOf(StorefrontCandidatePresentation.DeliveryRejected.class).hasMessageContaining("重新核对");
        }
    }
}
