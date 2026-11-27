package com.example.ykdsummer.storefront;

import com.example.ykdsummer.ai.service.LlmToolRoutePlanner;
import com.example.ykdsummer.fashion.application.*;
import com.example.ykdsummer.fashion.domain.*;
import com.example.ykdsummer.weather.StoreWeatherPolicy;
import com.fasterxml.jackson.databind.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class StorefrontVisualGuideServiceTest {
    @Test void unknownColorDoesNotReachSearchAsItsKnownSuffix()throws Exception {
        decision("CLARIFY","{}"," ,\"question\":\"你想找偏向藏青还是亮蓝的上衣？\"");
        var result=run("帮我找一个靛蓝色的上衣");
        assertThat(result.reply().text()).contains("藏青");
        verify(planner,times(1)).proposeGuideJson(eq(com.example.ykdsummer.ai.service.JsonOutputContract.GUIDE_ACTION),anyString(),anyString());
        verify(candidates,never()).searchWithSemanticQuery(any(),anyString(),anyList());
    }
    @Test void unknownModelColorCannotBeRepairedByBroadeningItToBlue()throws Exception {
        decision("SEARCH","{\"category\":\"TOP\",\"color\":\"INDIGO\"}",",\"anchorIntent\":\"INDEPENDENT\"");
        var result=run("找一件适合我的上衣");
        assertThat(result.reply().text()).contains("我还没能准确整理这些条件","保留当前选款");
        verify(planner,times(2)).proposeGuideJson(eq(com.example.ykdsummer.ai.service.JsonOutputContract.GUIDE_ACTION),anyString(),anyString());
        verify(candidates,never()).searchWithSemanticQuery(any(),anyString(),anyList());
    }
    void mixedTemporaryPage(FashionExternalCandidate kept)throws Exception {
        when(turns.timeline("journey")).thenReturn(List.of(json.readTree("{\"attachments\":[{\"selectionAction\":{\"type\":\"TEMPORARY_EXTERNAL_CANDIDATE\"}}]}")));
        var references=mock(com.example.ykdsummer.ai.service.TemporaryGarmentReferenceStore.class);
        var images=mock(com.example.ykdsummer.ai.service.LocalImageAssetStore.class);
        service.setTemporaryReferences(references);service.setImageAssets(images);
        when(references.selectedOutfitIdentity("user",images)).thenReturn(Optional.of("mixed-pair"));
        when(references.selectedExternalCandidate("user")).thenReturn(Optional.of(
                new com.example.ykdsummer.ai.service.TemporaryGarmentReferenceStore.ExternalCandidate(
                        kept.candidateCode(),kept.displayName(),kept.categoryCode(),kept.subCategoryCode(),kept.imageAssetId(),kept.imageAssetVersion(),"", "")));
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"TOP","BOTTOM"})
    void mixedPhotoAndCatalogPairSwitchesToChosenCatalogAnchor(String category)throws Exception {
        var kept=retainedAnchor(category);mixedTemporaryPage(kept);String target=category.equals("TOP")?"BOTTOM":"TOP";
        state.set(new StorefrontVisualGuideService.State("old",new StorefrontVisualGuideService.Query(category,"BLUE","","","","","DAILY",false,false,""),null,true,List.of(),List.of(),Set.of(),List.of()));
        var companion=mock(FashionExternalCompanionRecommendationService.class);service.setCompanions(companion);
        when(companion.qualifiedPool(anyString(),eq(target),any(),eq(24),anySet(),any(),anyList())).thenReturn(new FashionExternalCompanionRecommendationResult("batch",kept,target,null,"",List.of(),0,0));
        decision("COMPANION_SEARCH","{\"category\":\""+target+"\"}",",\"anchorCandidateId\":\"kept\"");
        assertThat(runConfirmed("保留刚选中的商品衣服，把我自己的另一件换成商品")).isNotNull();
        assertThat(state.get().anchorCode()).isEqualTo("kept");assertThat(state.get().query().category()).isEqualTo(target);
        verify(companion).qualifiedPool(eq("user"),eq(target),any(),eq(24),anySet(),any(),anyList());
        verify(candidates,never()).searchWithSemanticQuery(any(),anyString(),anyList());
        verify(planner,times(1)).proposeGuideJson(eq(com.example.ykdsummer.ai.service.JsonOutputContract.GUIDE_ACTION),anyString(),anyString());
    }
    @Test void mixedPairCanStillExplicitlyContinueOriginalPhotoAnchor()throws Exception {
        var kept=retainedAnchor("TOP");mixedTemporaryPage(kept);
        state.set(new StorefrontVisualGuideService.State("old",new StorefrontVisualGuideService.Query("TOP","BLUE","","","","","DAILY",false,false,""),null,true,List.of(),List.of(),Set.of(),List.of()));
        when(planner.proposeGuideJson(eq(com.example.ykdsummer.ai.service.JsonOutputContract.GUIDE_ACTION),anyString(),anyString())).thenReturn(Optional.of(json.readTree("{\"action\":\"PHOTO_CONTINUE\",\"searchScope\":\"SINGLE_ITEM\",\"colors\":[],\"confidence\":0.99,\"query\":{}}")));
        when(planner.proposeGuideJson(eq(com.example.ykdsummer.ai.service.JsonOutputContract.PHOTO_REQUIREMENTS),anyString(),anyString())).thenReturn(Optional.of(json.readTree("{\"changed\":true,\"confidence\":0.99,\"query\":{\"category\":\"TOP\",\"color\":\"PINK\"}}")));
        assertThat(run("保留照片里的灰裤子，换件粉色上衣")).isNull();
        assertThat(state.get().anchorCode()).isEmpty();assertThat(state.get().query().color()).isEqualTo("PINK");
        verify(candidates,never()).searchWithSemanticQuery(any(),anyString(),anyList());
    }
    @Test void explicitPhotoColorOverridesOnlyTheMatchingMemoryAndSurvivesRefresh()throws Exception {
        var black=new FashionUserPreference(1,"COLOR","BLACK","NEGATIVE",BigDecimal.ONE,BigDecimal.ONE,"MEMBER_CONFIRMED","",null,null,"CATEGORY","CASUAL_PANTS",1);
        var dark=new FashionUserPreference(1,"COLOR_TONE","DARK","NEGATIVE",BigDecimal.ONE,BigDecimal.ONE,"MEMBER_CONFIRMED","",null,null,"CATEGORY","JEANS",2);
        var unrelated=dislike();
        when(preferences.forUser("user")).thenReturn(List.of(black,dark,unrelated));
        var q=json.readValue("{\"category\":\"BOTTOM\",\"color\":\"BLACK\",\"occasion\":\"DAILY\"}",StorefrontVisualGuideService.Query.class);
        state.set(new StorefrontVisualGuideService.State("old",q,null,true,List.of(),List.of(),Set.of(),List.of(),"top"));
        try(var scope=service.photoScope(op,false,"")) {
            assertThat(VisualRecommendationContext.overridden(black)).isTrue();
            assertThat(VisualRecommendationContext.overridden(dark)).isTrue();
            assertThat(VisualRecommendationContext.overridden(unrelated)).isFalse();
        }
        try(var scope=service.continuationScope(op)) {
            assertThat(VisualRecommendationContext.snapshot().overridden()).containsExactlyInAnyOrder(VisualRecommendationContext.key(black),VisualRecommendationContext.key(dark));
        }
        var refresh=new StorefrontTurnStore.Operation("journey","refresh","WORKFLOW","{\"actionId\":\"MORE_OPTIONS\"}","user");
        try(var scope=service.scope(refresh)) {
            assertThat(VisualRecommendationContext.snapshot().overridden()).containsExactlyInAnyOrder(VisualRecommendationContext.key(black),VisualRecommendationContext.key(dark));
        }
        state.set(new StorefrontVisualGuideService.State("new",q.changed("COLOR","GRAY"),null,true,List.of(),List.of(),Set.of(),List.of(),"top"));
        try(var scope=service.continuationScope(op)) {
            assertThat(VisualRecommendationContext.overridden(black)).isFalse();
            assertThat(VisualRecommendationContext.overridden(dark)).isFalse();
        }
        verifyNoInteractions(memory);
    }
    @Test void photoColorContractRepairNamesTheFieldAndKeepsTheAnchorAndSharedRequirements()throws Exception {
        var q=json.readValue("{\"category\":\"BOTTOM\",\"occasion\":\"COMMUTE\",\"fit\":\"LOOSE\",\"layering\":true}",StorefrontVisualGuideService.Query.class);
        state.set(new StorefrontVisualGuideService.State("old",q,null,true,List.of(),List.of(),Set.of(),List.of("shown"),"kept-top"));
        when(planner.proposeGuideJson(org.mockito.ArgumentMatchers.any(com.example.ykdsummer.ai.service.JsonOutputContract.class),anyString(),anyString())).thenReturn(
            Optional.of(json.readTree("{\"changed\":true,\"confidence\":0.95,\"query\":{\"category\":\"BOTTOM\",\"color\":\"灰色\"}}")),
            Optional.of(json.readTree("{\"changed\":true,\"confidence\":0.95,\"query\":{\"category\":\"BOTTOM\",\"color\":\"GRAY\"}}")));
        try(var scope=service.photoScope(op,false,"保留上衣，裤子换灰色")) {
            assertThat(state.get().query().color()).isEqualTo("GRAY");
            assertThat(state.get().query().fit()).isEqualTo("RELAXED");
            assertThat(state.get().query().occasion()).isEqualTo("COMMUTE");
            assertThat(state.get().query().layering()).isTrue();
            assertThat(state.get().anchorCode()).isEqualTo("kept-top");
            assertThat(VisualRecommendationContext.facts().query()).containsEntry("color","GRAY");
        }
        verify(planner).proposeGuideJson(org.mockito.ArgumentMatchers.any(com.example.ykdsummer.ai.service.JsonOutputContract.class),contains("query.color必须使用标准英文代码"),anyString());
    }
    @Test void inheritedColorPlaceholderMustBeRepairedBeforeUpdatingThePhotoState()throws Exception {
        var q=json.readValue("{\"category\":\"BOTTOM\",\"palette\":\"LIGHT\",\"excluded\":{\"COLOR\":[\"GRAY\"]},\"occasion\":\"DAILY\"}",StorefrontVisualGuideService.Query.class);
        state.set(new StorefrontVisualGuideService.State("old",q,null,true,List.of(),List.of(),Set.of(),List.of(),"kept-top"));
        when(planner.proposeGuideJson(org.mockito.ArgumentMatchers.any(com.example.ykdsummer.ai.service.JsonOutputContract.class),anyString(),anyString())).thenReturn(
            Optional.of(json.readTree("{\"changed\":true,\"confidence\":0.95,\"query\":{\"color\":\"BLACK\",\"excluded\":{\"COLOR\":[\"PREVIOUS_COLOR\"]}}}")),
            Optional.of(json.readTree("{\"changed\":true,\"confidence\":0.95,\"query\":{\"color\":\"BLACK\",\"palette\":\"\",\"excluded\":{}}}")));
        try(var scope=service.photoScope(op,false,"现在裤子改黑色")) {
            assertThat(state.get().query().color()).isEqualTo("BLACK");
            assertThat(state.get().query().palette()).isEmpty();
            assertThat(state.get().query().excluded()).isEmpty();
            assertThat(state.get().anchorCode()).isEqualTo("kept-top");
        }
        verify(planner).proposeGuideJson(org.mockito.ArgumentMatchers.any(com.example.ykdsummer.ai.service.JsonOutputContract.class),contains("query.excluded.COLOR[0]不能使用占位符"),anyString());
    }
    @Test void repeatedMalformedColorLeavesTheOriginalPhotoStateUntouched()throws Exception {
        var q=json.readValue("{\"category\":\"BOTTOM\",\"color\":\"BLUE\"}",StorefrontVisualGuideService.Query.class);
        var original=new StorefrontVisualGuideService.State("old",q,null,true,List.of(),List.of(),Set.of(),List.of(),"top");
        state.set(original);
        when(planner.proposeGuideJson(org.mockito.ArgumentMatchers.any(com.example.ykdsummer.ai.service.JsonOutputContract.class),anyString(),anyString())).thenReturn(Optional.of(json.readTree("{\"changed\":true,\"confidence\":0.95,\"query\":{\"color\":\"灰色\"}}")));
        assertThatThrownBy(()->service.photoScope(op,false,"裤子换灰色")).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("query.color");
        assertThat(state.get()).isEqualTo(original);
        verify(planner,times(2)).proposeGuideJson(org.mockito.ArgumentMatchers.any(com.example.ykdsummer.ai.service.JsonOutputContract.class),anyString(),anyString());
    }
    @Test void inventedYouthfulBooleanPreferenceGetsSpecificRepairAndPreservesAestheticIntent()throws Exception {
        when(turns.timeline("journey")).thenReturn(List.of(json.readTree("{\"attachments\":[{\"selectionAction\":{\"type\":\"TEMPORARY_EXTERNAL_CANDIDATE\"}}]}")));
        state.set(new StorefrontVisualGuideService.State("photo",json.readValue("{\"occasion\":\"DAILY\"}",StorefrontVisualGuideService.Query.class),null,true,List.of(),List.of(),Set.of(),List.of()));
        when(planner.proposeGuideJson(org.mockito.ArgumentMatchers.any(com.example.ykdsummer.ai.service.JsonOutputContract.class),anyString(),anyString())).thenReturn(
            Optional.of(json.readTree("{\"changed\":true,\"confidence\":0.95,\"query\":{\"category\":\"TOP\",\"palette\":\"LIVELY\",\"preferred\":{\"youthful\":true}}}")),
            Optional.of(json.readTree("{\"changed\":true,\"confidence\":0.95,\"query\":{\"category\":\"TOP\",\"palette\":\"LIVELY\",\"preferred\":{},\"intent\":\"青春鲜亮上衣\"}}")));
        assertThat(service.handle(op,"保留裤子找青春鲜亮的上衣",null)).isEmpty();
        assertThat(state.get().query().preferred()).isEmpty();assertThat(state.get().query().intent()).contains("青春");
        verify(planner).proposeGuideJson(org.mockito.ArgumentMatchers.any(com.example.ykdsummer.ai.service.JsonOutputContract.class),contains("query.preferred.youthful不符合合同"),anyString());
    }
    @Test void invalidPhotoSemanticProposalIsRepairedBeforeSearchRatherThanAskingAgain()throws Exception {
        when(turns.timeline("journey")).thenReturn(List.of(json.readTree("{\"attachments\":[{\"selectionAction\":{\"type\":\"TEMPORARY_EXTERNAL_CANDIDATE\"}}]}")));
        state.set(new StorefrontVisualGuideService.State("photo",json.readValue("{\"occasion\":\"DAILY\"}",StorefrontVisualGuideService.Query.class),null,true,List.of(),List.of(),Set.of(),List.of()));
        when(planner.proposeGuideJson(org.mockito.ArgumentMatchers.any(com.example.ykdsummer.ai.service.JsonOutputContract.class),anyString(),anyString())).thenReturn(
            Optional.of(json.readTree("{\"changed\":true,\"confidence\":0.0,\"query\":{\"category\":\"TOP\",\"palette\":\"LIVELY\"}}")),
            Optional.of(json.readTree("{\"changed\":true,\"confidence\":0.99,\"query\":{\"category\":\"TOP\",\"palette\":\"LIVELY\",\"intent\":\"鲜亮上衣\"}}")));
        assertThat(service.handle(op,"保留照片里的裤子，找鲜亮上衣",null)).isEmpty();
        assertThat(state.get().query().palette()).isEqualTo("LIVELY");
        verify(planner).proposeGuideJson(org.mockito.ArgumentMatchers.any(com.example.ykdsummer.ai.service.JsonOutputContract.class),contains("上次结构化结果未通过后端校验"),anyString());
    }
    @Test void naturalCompanionSearchInheritsSharedSceneUnlessExplicitlyCancelled()throws Exception {
        var retained=retainedAnchor("BOTTOM");
        var companions=mock(FashionExternalCompanionRecommendationService.class);service.setCompanions(companions);
        when(companions.qualifiedPool(anyString(),anyString(),any(),anyInt(),anySet(),any(),anyList())).thenReturn(
                new FashionExternalCompanionRecommendationResult("batch",retained,"TOP",null,"",List.of(),0,0));
        var q=json.readValue("{\"category\":\"BOTTOM\",\"occasion\":\"DAILY\",\"layering\":true}",StorefrontVisualGuideService.Query.class);
        state.set(new StorefrontVisualGuideService.State("old",q,null,true,List.of(),List.of(),Set.of(),List.of()));
        decision("COMPANION_SEARCH","{\"category\":\"TOP\",\"palette\":\"LIVELY\"}",",\"anchorCandidateId\":\"kept\"");
        runConfirmed("保留这条裤子，配鲜亮上衣");
        assertThat(state.get().query().occasion()).isEqualTo("DAILY");assertThat(state.get().query().layering()).isTrue();
        decision("COMPANION_SEARCH","{\"category\":\"TOP\",\"palette\":\"LIVELY\"}",",\"anchorCandidateId\":\"kept\",\"clearOccasion\":true,\"sharedRequirementsChanged\":true");
        runConfirmed("不限场景，也不需要叠穿");
        assertThat(state.get().query().occasion()).isEmpty();assertThat(state.get().query().layering()).isFalse();
    }
    @Test void unavailablePhotoSemanticsRetriesThenAsksWithoutSearchingUnderStaleConditions()throws Exception {
        var q=json.readValue("{\"category\":\"TOP\",\"palette\":\"LIVELY\"}",StorefrontVisualGuideService.Query.class);
        state.set(new StorefrontVisualGuideService.State("old",q,null,true,List.of(),List.of(),Set.of(),List.of()));
        when(turns.timeline("journey")).thenReturn(List.of(json.readTree("{\"attachments\":[{\"selectionAction\":{\"type\":\"TEMPORARY_EXTERNAL_CANDIDATE\"}}]}")));
        when(planner.proposeGuideJson(org.mockito.ArgumentMatchers.any(com.example.ykdsummer.ai.service.JsonOutputContract.class),anyString(),anyString())).thenReturn(Optional.empty());
        assertThat(service.handle(op,"改成深色",null).orElseThrow().reply().text()).contains("筛选要求","会保留");
        assertThat(state.get().query()).isEqualTo(q);verify(planner,times(2)).proposeGuideJson(org.mockito.ArgumentMatchers.any(com.example.ykdsummer.ai.service.JsonOutputContract.class),anyString(),anyString());verifyNoInteractions(candidates);
    }
    @Test void uploadPersonForTryOnCannotClearTheSavedTargetFilters()throws Exception {
        var q=json.readValue("{\"category\":\"TOP\",\"palette\":\"LIVELY\",\"intent\":\"青春上衣\",\"occasion\":\"COMMUTE\"}",StorefrontVisualGuideService.Query.class);
        state.set(new StorefrontVisualGuideService.State("old",q,null,true,List.of(),List.of(),Set.of(),List.of("shown"),"anchor"));
        try(var scope=service.photoScope(op,false,"")) {
            assertThat(state.get().query()).isEqualTo(q);assertThat(state.get().anchorCode()).isEqualTo("anchor");
            assertThat(state.get().resultCodes()).containsExactly("shown");
        }
        try(var scope=service.photoScope(op,true,"")) {
            assertThat(state.get().query().category()).isEmpty();assertThat(state.get().query().palette()).isEmpty();
            assertThat(state.get().query().occasion()).isEqualTo("COMMUTE");
        }
    }
    @Test void partialPhotoQueryRetainsOmittedFieldsButChangingSlotsClearsOldTarget()throws Exception {
        var q=json.readValue("{\"category\":\"TOP\",\"palette\":\"LIVELY\",\"fit\":\"REGULAR\",\"occasion\":\"COMMUTE\"}",StorefrontVisualGuideService.Query.class);
        state.set(new StorefrontVisualGuideService.State("old",q,null,true,List.of(),List.of(),Set.of(),List.of()));
        when(turns.timeline("journey")).thenReturn(List.of(json.readTree("{\"attachments\":[{\"selectionAction\":{\"type\":\"TEMPORARY_EXTERNAL_CANDIDATE\"}}]}")));
        when(planner.proposeGuideJson(org.mockito.ArgumentMatchers.any(com.example.ykdsummer.ai.service.JsonOutputContract.class),anyString(),anyString())).thenReturn(Optional.of(json.readTree("{\"changed\":true,\"confidence\":0.99,\"query\":{\"pattern\":\"SOLID\"}}")));
        service.handle(op,"要纯色",null);assertThat(state.get().query().palette()).isEqualTo("LIVELY");
        assertThat(state.get().query().fit()).isEqualTo("REGULAR");assertThat(state.get().query().occasion()).isEqualTo("COMMUTE");
        when(planner.proposeGuideJson(org.mockito.ArgumentMatchers.any(com.example.ykdsummer.ai.service.JsonOutputContract.class),anyString(),anyString())).thenReturn(Optional.of(json.readTree("{\"changed\":true,\"confidence\":0.99,\"query\":{\"category\":\"BOTTOM\"}}")));
        service.handle(op,"这次找裤子",null);assertThat(state.get().query().palette()).isEmpty();
        assertThat(state.get().query().fit()).isEmpty();assertThat(state.get().query().occasion()).isEqualTo("COMMUTE");
    }
    @Test void photoTargetConditionsPersistAcrossRefreshAndDoNotBecomeAnchorAttributes()throws Exception {
        var own=mock(StorefrontOwnClothesService.class);service.setOwnClothes(own);
        when(own.continueConfirmedCandidates(eq("user"),anyString(),anyString())).thenReturn(
            new com.example.ykdsummer.localchat.LocalChatWorkflowActionService.Result(true,"ok",new com.example.ykdsummer.bot.service.ILinkReply.Text("继续推荐"),200));
        state.set(new StorefrontVisualGuideService.State("photo",json.readValue("{\"occasion\":\"COMMUTE\"}",StorefrontVisualGuideService.Query.class),null,true,List.of(),List.of(),Set.of(),List.of()));
        when(turns.timeline("journey")).thenReturn(List.of(json.readTree("{\"attachments\":[{\"selectionAction\":{\"type\":\"TEMPORARY_EXTERNAL_CANDIDATE\"}}]}")));
        when(planner.proposeGuideJson(org.mockito.ArgumentMatchers.any(com.example.ykdsummer.ai.service.JsonOutputContract.class),anyString(),anyString())).thenReturn(Optional.of(json.readTree("""
            {"changed":true,"confidence":0.99,"query":{"category":"TOP","palette":"LIVELY","fit":"REGULAR",
            "occasion":"COMMUTE","preferred":{"STYLE":"PREPPY"},"intent":"青春、明快的上衣"}}
            """)));
        assertThat(service.handle(op,"给刚才裤子找青春鲜亮的上衣",null)).isEmpty();
        var saved=state.get().query();assertThat(saved.palette()).isEqualTo("LIVELY");assertThat(saved.fit()).isEqualTo("REGULAR");
        assertThat(saved.intent()).contains("青春");
        try(var context=service.continuationScope(op)) {
            assertThat(VisualRecommendationContext.facts().query()).containsEntry("palette","LIVELY").containsEntry("category","TOP");
        }
        assertThat(service.continuationButton(op,"MORE_OPTIONS")).isPresent();
        verify(own).continueConfirmedCandidates(eq("user"),eq("version-1"),anyString());
        assertThat(state.get().query()).isEqualTo(saved);
        assertThat(saved.companion("BOTTOM").palette()).isEmpty();
        assertThat(saved.companion("BOTTOM").fit()).isEmpty();
        assertThat(saved.changed("COLOR","RED").palette()).isEqualTo("LIVELY");
        assertThat(json.readValue(json.writeValueAsString(state.get()),StorefrontVisualGuideService.State.class).query()).isEqualTo(saved);
    }
    @Test void paletteHardGateRejectsDarkUnknownAndNeutralHuesWithoutChangingSoftPreferences()throws Exception {
        var q=json.readValue("{\"category\":\"TOP\",\"palette\":\"LIVELY\"}",StorefrontVisualGuideService.Query.class);
        var g=mock(FashionReferenceGarment.class);when(g.categoryCode()).thenReturn("TOP");
        when(g.attributesJson()).thenReturn("{\"colors\":{\"estimatedHex\":\"#FF6677\"},\"confidence\":{\"color\":0.92}}");
        for(String rejected:List.of("NAVY","BLACK","GRAY","WHITE","UNKNOWN","")) {
            when(g.colorPrimary()).thenReturn(rejected);assertThat(StorefrontVisualGuideService.exact(q,g)).isFalse();
        }
        for(String accepted:List.of("RED","LIGHT_YELLOW","SKY_BLUE")) {
            when(g.colorPrimary()).thenReturn(accepted);assertThat(StorefrontVisualGuideService.exact(q,g)).isTrue();
        }
        assertThat(q.changed("PALETTE","").palette()).isEmpty();
        assertThat(q.changed("PALETTE","").category()).isEqualTo("TOP");
        assertThatThrownBy(()->json.readValue("{\"palette\":\"imaginary\"}",StorefrontVisualGuideService.Query.class)).hasRootCauseInstanceOf(IllegalArgumentException.class);
    }
    @Test void latestOwnedPhotoPageDefersToItsAnchorInsteadOfAnOldCatalogQuery()throws Exception {
        var own=mock(StorefrontOwnClothesService.class);service.setOwnClothes(own);
        when(own.continueConfirmedCandidates(eq("user"),anyString(),anyString())).thenReturn(
            new com.example.ykdsummer.localchat.LocalChatWorkflowActionService.Result(true,"ok",new com.example.ykdsummer.bot.service.ILinkReply.Text("照片换批"),200));
        when(planner.proposeGuideJson(org.mockito.ArgumentMatchers.any(com.example.ykdsummer.ai.service.JsonOutputContract.class),anyString(),anyString())).thenReturn(Optional.of(json.readTree("{\"changed\":false}")));
        var q=json.readValue("{\"category\":\"TOP\"}",StorefrontVisualGuideService.Query.class);
        state.set(new StorefrontVisualGuideService.State("old-catalog",q,null,true,List.of(),List.of(),Set.of(),List.of("old-top")));
        when(turns.timeline("journey")).thenReturn(List.of(json.readTree(
            "{\"attachments\":[{\"selectionAction\":{\"type\":\"TEMPORARY_EXTERNAL_CANDIDATE\",\"candidateId\":\"pants\"}}]}")));
        var op=new StorefrontTurnStore.Operation("journey","refresh","WORKFLOW","{}","user");
        assertThat(service.continuationButton(op,"MORE_OPTIONS")).isPresent();
        verify(own).continueConfirmedCandidates(eq("user"),eq("refresh"),anyString());
        assertThat(service.handle(op,"保留我的上衣，裤子再换一批",null)).isEmpty();
        verifyNoInteractions(candidates);
        verify(planner).proposeGuideJson(org.mockito.ArgumentMatchers.any(com.example.ykdsummer.ai.service.JsonOutputContract.class),argThat(s->s.contains("场景要求")),anyString());
    }
    @Test void alternativeCategoriesAreAUnionWhileSoftStyleNeverBecomesAHardGate()throws Exception {
        var q=json.readValue("{\"category\":\"TOP\",\"categories\":[\"POLO\",\"SHIRT\"],\"preferred\":{\"STYLE\":\"MINIMAL\"}}",StorefrontVisualGuideService.Query.class);
        var garment=mock(FashionReferenceGarment.class);when(garment.categoryCode()).thenReturn("TOP");
        when(garment.styleTags()).thenReturn(List.of("CASUAL"));
        when(garment.subCategoryCode()).thenReturn("POLO");assertThat(StorefrontVisualGuideService.exact(q,garment)).isTrue();
        when(garment.subCategoryCode()).thenReturn("SHIRT");assertThat(StorefrontVisualGuideService.exact(q,garment)).isTrue();
        when(garment.subCategoryCode()).thenReturn("T_SHIRT");assertThat(StorefrontVisualGuideService.exact(q,garment)).isFalse();
        when(garment.subCategoryCode()).thenReturn("SHIRT");assertThat(StorefrontVisualGuideService.exact(q.changed("STYLE","MINIMAL"),garment)).isFalse();
        var c=mock(FashionExternalCandidate.class);when(c.styleTags()).thenReturn(List.of("CASUAL"));
        assertThat(StorefrontVisualGuideService.preferenceBonus(q,c)).isZero();
        when(c.styleTags()).thenReturn(List.of("MINIMAL"));assertThat(StorefrontVisualGuideService.preferenceBonus(q,c)).isPositive();
    }
    @Test void queryRoundTripKeepsAlternativesAndChangingCategoryCreatesANewHardBoundary()throws Exception {
        var q=json.readValue("{\"category\":\"POLO\",\"categories\":[\"POLO\",\"SHIRT\"],\"preferred\":{\"STYLE\":\"MINIMAL\"}}",StorefrontVisualGuideService.Query.class);
        assertThat(q.category()).isEqualTo("TOP");
        assertThat(json.readValue(json.writeValueAsString(q),StorefrontVisualGuideService.Query.class)).isEqualTo(q);
        assertThat(q.changed("COLOR","BLUE").categories()).containsExactly("POLO","SHIRT");
        assertThat(q.changed("CATEGORY","TROUSERS").allowedCategories()).containsExactly("TROUSERS");
        assertThatThrownBy(()->json.readValue("{\"categories\":[\"POLO\",\"TROUSERS\"]}",StorefrontVisualGuideService.Query.class)).hasRootCauseInstanceOf(IllegalArgumentException.class);
        assertThat(json.readValue("{\"category\":\"POLO\"}",StorefrontVisualGuideService.Query.class).preferred()).isEmpty();
    }
    @Test void semanticAlternativesPersistAndIndependentNextBatchKeepsThemWithoutCallingPlannerAgain()throws Exception {
        var json1=enrichDecision((com.fasterxml.jackson.databind.node.ObjectNode)json.readTree("{\"action\":\"SEARCH\",\"searchScope\":\"SINGLE_ITEM\",\"confidence\":0.99,\"query\":{\"category\":\"TOP\",\"categories\":[\"POLO\",\"SHIRT\"],\"preferred\":{\"STYLE\":\"MINIMAL\"}}}"));
        when(planner.proposeGuideJson(org.mockito.ArgumentMatchers.any(com.example.ykdsummer.ai.service.JsonOutputContract.class),anyString(),anyString())).thenReturn(Optional.of(json1));
        run("干净清爽的POLO或者衬衫都可以");
        var previous=state.get().query();
        try(var scope=RecommendationPreferenceContext.open("user","journey","next-batch")) {
            assertThat(service.continuationButton(new StorefrontTurnStore.Operation("journey","next-batch","WORKFLOW","{}","user"),"MORE_OPTIONS")).isPresent();
        }
        assertThat(state.get().query()).isEqualTo(previous);assertThat(state.get().version()).isEqualTo("next-batch");
        verify(planner,times(1)).proposeGuideJson(org.mockito.ArgumentMatchers.any(com.example.ykdsummer.ai.service.JsonOutputContract.class),anyString(),anyString());
        verify(candidates,times(2)).searchWithSemanticQuery(argThat(q->"TOP".equals(q.categoryCode())&&q.styleTag().isBlank()),anyString(),anyList());
    }
    @Test void independentNextBatchExcludesShownBeforeRetrievalAndCannotForgetTheSubtype()throws Exception {
        decision("SEARCH","{\"category\":\"POLO\",\"offSeason\":true}","");run("找POLO");
        var old=mock(FashionExternalCandidate.class);when(old.categoryCode()).thenReturn("TOP");when(old.sourceLookId()).thenReturn(42L);when(old.sourceItemIndex()).thenReturn(1);
        when(candidates.findByCandidateCode("old-polo")).thenReturn(Optional.of(old));
        when(turns.timeline("journey")).thenReturn(List.of(json.readTree("{\"attachments\":[{\"selectionAction\":{\"candidateId\":\"old-polo\"}}]}")));
        when(candidates.searchWithSemanticQuery(any(),anyString(),anyList())).thenAnswer(a->{
            if(((FashionProductSearch)a.getArgument(0)).limit()==24) {
                var g=mock(FashionReferenceGarment.class);when(g.categoryCode()).thenReturn("TOP");when(g.subCategoryCode()).thenReturn("POLO");when(g.referenceLookId()).thenReturn(42L);when(g.itemIndex()).thenReturn(1);
                assertThat(VisualRecommendationContext.accepts(g)).isFalse();
                when(g.referenceLookId()).thenReturn(43L);assertThat(VisualRecommendationContext.accepts(g)).isTrue();
                when(g.subCategoryCode()).thenReturn("SHIRT");assertThat(VisualRecommendationContext.accepts(g)).isFalse();
            }
            return new FashionDatasetSearchResult(List.of(),"","",0,0,0,0,0,0,false);
        });
        try(var scope=RecommendationPreferenceContext.open("user","journey","next")) {
            var result=service.continuationButton(new StorefrontTurnStore.Operation("journey","next","WORKFLOW","{}","user"),"MORE_OPTIONS").orElseThrow();
            assertThat(result.reply().text()).contains("没有找到未展示过");
            assertThat(result.reply().actions()).anyMatch(a->a.id().startsWith("VISUAL_REVIEW|"));
        }
        assertThat(state.get().query().category()).isEqualTo("POLO");
    }
    @Test void naturalNextBatchUsesTheSavedQueryInsteadOfANewBroadSearch()throws Exception {
        decision("SEARCH","{\"category\":\"TOP\",\"categories\":[\"POLO\",\"SHIRT\"],\"preferred\":{\"STYLE\":\"MINIMAL\"}}","");
        run("POLO或者衬衫，干净清爽一点");var old=state.get().query();
        decision("NEXT_BATCH","{}","");assertThat(run("再推荐一批，条件不变").reply().attachments()).isNotEmpty();
        assertThat(state.get().query()).isEqualTo(old);
        verify(candidates,times(2)).searchWithSemanticQuery(argThat(q->"TOP".equals(q.categoryCode())),anyString(),anyList());
    }
    @Test void previousPoloNegativeCannotExpandToShirtsOrCreateFreshMemory()throws Exception {
        var store=mock(StorefrontCandidateFeedbackStore.class);service.setFeedbackStore(store);
        var old=json.readValue("{\"category\":\"POLO\",\"excluded\":{\"COLOR_TONE\":[\"LIGHT\"]}}",StorefrontVisualGuideService.Query.class);
        state.set(new StorefrontVisualGuideService.State("old",old,null,true,List.of(),List.of(),Set.of(),List.of()));
        var invalid=json.readTree("{\"action\":\"SEARCH\",\"searchScope\":\"SINGLE_ITEM\",\"confidence\":0.99,\"excludedSource\":\"SAVED_QUERY\",\"colors\":[],\"query\":{\"categories\":[\"POLO\",\"SHIRT\"],\"excluded\":{\"COLOR_TONE\":[\"LIGHT\"]}}}");
        var repaired=json.readTree("{\"action\":\"SEARCH\",\"searchScope\":\"SINGLE_ITEM\",\"queryUpdateMode\":\"NEW_TARGET\",\"confidence\":0.99,\"colors\":[],\"query\":{\"categories\":[\"POLO\",\"SHIRT\"],\"preferred\":{\"STYLE\":\"MINIMAL\"}}}");
        when(planner.proposeGuideJson(org.mockito.ArgumentMatchers.any(com.example.ykdsummer.ai.service.JsonOutputContract.class),anyString(),anyString())).thenReturn(Optional.of(invalid),Optional.of(repaired));
        run("干净清爽的POLO或者衬衫都可以");
        assertThat(state.get().query().excluded()).isEmpty();assertThat(state.get().query().categories()).containsExactly("POLO","SHIRT");
        verifyNoInteractions(store);verify(planner,times(2)).proposeGuideJson(org.mockito.ArgumentMatchers.any(com.example.ykdsummer.ai.service.JsonOutputContract.class),anyString(),anyString());
    }
    @Test void copiedNegativeEvidenceFromAnOlderMessageCannotAuthorizeANewDeclaration()throws Exception {
        var store=mock(StorefrontCandidateFeedbackStore.class);service.setFeedbackStore(store);
        var invalid=json.readTree("{\"action\":\"SEARCH\",\"searchScope\":\"SINGLE_ITEM\",\"confidence\":0.99,\"excludedSource\":\"CURRENT_MESSAGE\",\"negativeEvidence\":\"我不喜欢浅色POLO\",\"colors\":[],\"query\":{\"category\":\"POLO\",\"excluded\":{\"COLOR_TONE\":[\"LIGHT\"]}}}");
        when(planner.proposeGuideJson(org.mockito.ArgumentMatchers.any(com.example.ykdsummer.ai.service.JsonOutputContract.class),anyString(),anyString())).thenReturn(Optional.of(invalid));
        assertThat(run("帮我找POLO或者衬衫").reply().text()).contains("确认");
        assertThat(state.get()).isNull();verifyNoInteractions(store,candidates);
    }
    @Test void malformedVisualExclusionIsReplannedWithoutDroppingTheExactCategory()throws Exception {
        var invalid=json.readTree("{\"action\":\"SEARCH\",\"searchScope\":\"SINGLE_ITEM\",\"confidence\":0.99,\"colors\":[],\"query\":{\"category\":\"TROUSERS\",\"excluded\":{\"CATEGORY\":[\"CASUAL_PANTS\"]}}}");
        var repaired=json.readTree("{\"action\":\"SEARCH\",\"searchScope\":\"SINGLE_ITEM\",\"confidence\":0.99,\"colors\":[],\"query\":{\"category\":\"TROUSERS\"}}");
        when(planner.proposeGuideJson(org.mockito.ArgumentMatchers.any(com.example.ykdsummer.ai.service.JsonOutputContract.class),anyString(),anyString())).thenReturn(Optional.of(invalid),Optional.of(repaired));
        run("找宽松西裤，不要休闲裤");
        assertThat(state.get().query().category()).isEqualTo("TROUSERS");
        verify(planner,times(2)).proposeGuideJson(org.mockito.ArgumentMatchers.any(com.example.ykdsummer.ai.service.JsonOutputContract.class),anyString(),anyString());
    }
    @Test void unrepairedSemanticContractAsksRatherThanFailingOrChangingState()throws Exception {
        var invalid=json.readTree("{\"action\":\"SEARCH\",\"searchScope\":\"SINGLE_ITEM\",\"confidence\":0.99,\"colors\":[],\"query\":{\"category\":\"TROUSERS\",\"excluded\":{\"CATEGORY\":[\"CASUAL_PANTS\"]}}}");
        when(planner.proposeGuideJson(org.mockito.ArgumentMatchers.any(com.example.ykdsummer.ai.service.JsonOutputContract.class),anyString(),anyString())).thenReturn(Optional.of(invalid));
        assertThat(run("找西裤，不要休闲裤").reply().text()).contains("确认","保留当前选款");
        assertThat(state.get()).isNull();verifyNoInteractions(candidates);
        verify(planner,times(2)).proposeGuideJson(org.mockito.ArgumentMatchers.any(com.example.ykdsummer.ai.service.JsonOutputContract.class),anyString(),anyString());
    }
    @Test void exactSuitTrouserCategoryCannotBeSatisfiedByCommuterCasualPants() {
        var q=new StorefrontVisualGuideService.Query("TROUSERS","","","","","","",true,false,"");
        var garment=mock(FashionReferenceGarment.class);
        when(garment.categoryCode()).thenReturn("BOTTOM");when(garment.subCategoryCode()).thenReturn("CASUAL_PANTS");
        when(garment.styleTags()).thenReturn(List.of("COMMUTER"));
        assertThat(StorefrontVisualGuideService.exact(q,garment)).isFalse();
        when(garment.subCategoryCode()).thenReturn("TROUSERS");
        assertThat(StorefrontVisualGuideService.exact(q,garment)).isTrue();
        when(garment.subCategoryCode()).thenReturn("UNKNOWN_BOTTOM");
        assertThat(StorefrontVisualGuideService.exact(q,garment)).isFalse();
    }
    final ObjectMapper json=new ObjectMapper().findAndRegisterModules();
    JdbcTemplate jdbc;LlmToolRoutePlanner planner;FashionDatasetCandidateService candidates;
    FashionExternalSelectionStore selections;StorefrontTurnStore turns;
    FashionRecommendationPreferences preferences;VisualMemoryPolicyStore memory;StoreWeatherPolicy weather;
    StorefrontVisualGuideService service;final AtomicReference<StorefrontVisualGuideService.State> state=new AtomicReference<>();
    final StorefrontTurnStore.Operation op=new StorefrontTurnStore.Operation("journey","version-1","MESSAGE","{}","user");
    private VisualRecommendationContext visualScope;
    private EffectiveColorContext colorScope;
    private com.example.ykdsummer.ai.orchestration.AgentExecutionBudgetHolder.Scope budgetScope;
    @BeforeEach void setup() {
        teardown();
        visualScope=VisualRecommendationContext.open(new VisualRecommendationContext.State(Set.of(),g->true,""));
        colorScope=EffectiveColorContext.open(EffectiveColorPolicy.empty());
        budgetScope=com.example.ykdsummer.ai.orchestration.AgentExecutionBudgetHolder.open(new com.example.ykdsummer.ai.orchestration.AgentExecutionBudget(16,16));
        state.set(null);jdbc=mock(JdbcTemplate.class);planner=mock(LlmToolRoutePlanner.class);candidates=mock(FashionDatasetCandidateService.class);
        preferences=mock(FashionRecommendationPreferences.class);memory=mock(VisualMemoryPolicyStore.class);weather=mock(StoreWeatherPolicy.class);
        turns=mock(StorefrontTurnStore.class);when(turns.timeline(anyString())).thenReturn(List.of());
        var feedback=mock(StorefrontCandidateFeedbackService.class);when(feedback.details(anyString(),anyString())).thenReturn(List.of());
        when(preferences.forUser("user")).thenReturn(List.of());
        when(memory.effective(anyString(),anyList(),anyString())).thenAnswer(a->a.getArgument(1));
        when(jdbc.query(anyString(),any(RowMapper.class),eq("journey"),eq("user"))).thenAnswer(a->state.get()==null?List.of():List.of(state.get()));
        doAnswer(a->{state.set(json.readValue((String)a.getArgument(4),StorefrontVisualGuideService.State.class));return 1;})
            .when(jdbc).update(startsWith("INSERT INTO fashion_visual_guide_state"),any(),any(),any(),any());
        doAnswer(a->{var cur=state.get();if(cur!=null&&cur.version().equals(a.getArgument(3)))state.set(new StorefrontVisualGuideService.State(cur.version(),cur.query(),cur.weather(),cur.withoutWeather(),List.of(),cur.conflicts(),cur.asked(),cur.resultCodes(),cur.anchorCode(),cur.experts()));return 1;})
            .when(jdbc).update(startsWith("UPDATE fashion_visual_guide_state"),any(),any(),any());
        var c=mock(FashionExternalCandidate.class);when(c.candidateCode()).thenReturn("DATASET-one-1");when(c.displayName()).thenReturn("白色POLO");when(c.imageMediaType()).thenReturn("image/png");when(c.colorPrimary()).thenReturn("WHITE");when(c.colorMatch()).thenReturn(FashionColorMatch.unspecified());
        when(candidates.image(c)).thenReturn(Optional.of(new byte[]{1,2}));
        var result=mock(FashionDatasetSearchResult.class);when(result.candidates()).thenReturn(List.of(c));
        when(candidates.searchWithSemanticQuery(any(),anyString(),anyList())).thenReturn(result);
        when(weather.current()).thenReturn(new StoreWeatherPolicy.Snapshot("武汉",25,"晴",Instant.now(),Instant.now(),"source"));
        selections=mock(FashionExternalSelectionStore.class);
        service=new StorefrontVisualGuideService(jdbc,json,planner,turns,candidates,selections,preferences,memory,weather,feedback,mock(FashionSearchContextStore.class));
    }
    @AfterEach void teardown() {
        if(budgetScope!=null){budgetScope.close();budgetScope=null;}
        if(colorScope!=null){colorScope.close();colorScope=null;}
        if(visualScope!=null){visualScope.close();visualScope=null;}
    }
    void decision(String action,String query,String extra)throws Exception {
        var node=(com.fasterxml.jackson.databind.node.ObjectNode)json.readTree("{\"action\":\""+action+"\",\"confidence\":0.99,\"query\":"+query+extra+"}");
        enrichDecision(node);
        when(planner.proposeGuideJson(org.mockito.ArgumentMatchers.any(com.example.ykdsummer.ai.service.JsonOutputContract.class),anyString(),anyString())).thenReturn(Optional.of(node));
    }
    com.fasterxml.jackson.databind.node.ObjectNode enrichDecision(com.fasterxml.jackson.databind.node.ObjectNode node) {
        String action=node.path("action").asText("");
        if(!node.has("searchScope"))node.put("searchScope",switch(action){case "COMPANION_SEARCH"->"COMPANION";case "SEARCH","NEXT_BATCH","PHOTO_CONTINUE"->"SINGLE_ITEM";default->"NONE";});
        if(!node.has("queryUpdateMode")&&Set.of("SEARCH","COMPANION_SEARCH","NEXT_BATCH","PHOTO_CONTINUE").contains(action))
            node.put("queryUpdateMode","NEXT_BATCH".equals(action)?"CONTINUE":"NEW_TARGET");
        if(!node.has("colors")) {
            var colors=node.putArray("colors");
            var q=node.path("query");
            var patch=node.path("proposalQueryPatch");
            String cat=q.path("category").asText("");
            if(cat.isBlank()&&state.get()!=null)cat=state.get().query().category();
            if(cat.isBlank())cat="ALL";
            String color=q.path("color").asText("");
            if(color.isBlank()&&patch.isObject())color=patch.path("color").asText("");
            if(!color.isBlank()&&FashionColorTaxonomy.recognized(color))
                colors.add(colorItem(cat,color,"INCLUDE","PRIMARY","PREFERRED",FashionColorTaxonomy.label(color)));
            if("CURRENT_MESSAGE".equals(node.path("excludedSource").asText())) {
                for(var exc:q.path("excluded").path("COLOR")) {
                    String c=exc.asText("");
                    if(FashionColorTaxonomy.recognized(c))colors.add(colorItem(cat,c,"EXCLUDE","SIGNIFICANT_COLORS","REQUIRED",FashionColorTaxonomy.label(c)));
                }
            }
        }
        return node;
    }
    private com.fasterxml.jackson.databind.node.ObjectNode colorItem(String category,String code,String operation,String coverage,String requirement,String evidence) {
        String norm=FashionColorTaxonomy.code(code).replace("EXACT:","");
        String scope=norm.equals(FashionColorTaxonomy.family(norm))?"FAMILY":"SHADE";
        var item=json.createObjectNode().put("category",category).put("value",norm).put("operation",operation)
            .put("strength","HARD").put("matchScope",scope).put("coverage",coverage).put("lifetime","TARGET")
            .put("evidence",evidence).put("requirement",requirement).put("relatedPenalty",true).put("interpretationFamily","").put("anyOfGroup","");
        item.putArray("interpretedAlternatives");return item;
    }
    String query(){return "{\"category\":\"POLO\",\"color\":\"WHITE\",\"offSeason\":true}";}
    StorefrontVisualGuideService.Result run(String text){try(var scope=RecommendationPreferenceContext.open("user","journey","version-1")){return service.handle(op,text,null).orElse(null);}}
    StorefrontVisualGuideService.Result runConfirmed(String text) {
        var proposed=run(text);
        if(proposed!=null&&state.get()!=null&&state.get().proposals().stream().anyMatch(p->p.dimension().startsWith("ANCHOR_"))) {
            var action=proposed.reply().actions().getFirst();
            try(var scope=RecommendationPreferenceContext.open("user","journey","customer-confirmation")) {
                return service.button(new StorefrontTurnStore.Operation("journey","customer-confirmation","WORKFLOW","{}","user"),action.id());
            }
        }
        return proposed;
    }
    FashionUserPreference dislike(){return new FashionUserPreference(1,"COLOR","WHITE","NEGATIVE",BigDecimal.ONE,BigDecimal.ONE,"MEMBER_CONFIRMED","",null,null,"CATEGORY","POLO",1);}
    @Test void staleConditionEditDoesNotModifySavedIntent()throws Exception {
        var q=json.readValue("{\"category\":\"BOTTOM\",\"color\":\"BLUE\",\"fit\":\"LOOSE\"}",StorefrontVisualGuideService.Query.class);
        var original=new StorefrontVisualGuideService.State("current",q,null,true,List.of(),List.of(),Set.of(),List.of(),"top");state.set(original);
        assertThatThrownBy(()->service.button(op,"VISUAL_EDIT|old|COLOR:CYAN")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->service.button(op,"VISUAL_EDIT|current|CATEGORY:TOP")).isInstanceOf(IllegalArgumentException.class);
        assertThat(state.get()).isEqualTo(original);verifyNoInteractions(candidates);
        assertThat(service.conditionView("journey","user")).containsEntry("version","current").containsEntry("anchor","top");
    }
    @Test void conditionsExposeFineColorLabelWithoutChangingItsStoredCode()throws Exception {
        var q=json.readValue("{\"category\":\"BOTTOM\",\"color\":\"BURGUNDY\"}",StorefrontVisualGuideService.Query.class);
        state.set(new StorefrontVisualGuideService.State("v",q,null,true,List.of(),List.of(),Set.of(),List.of(),"top"));
        var fields=(List<?>)service.conditionView("journey","user").get("fields");
        var color=fields.stream().map(f->(Map<?,?>)f).filter(f->"COLOR".equals(f.get("dimension"))).findFirst().orElseThrow();
        assertThat(color.get("value")).isEqualTo("BURGUNDY");assertThat(color.get("valueLabel")).isEqualTo("酒红色");
        assertThat(state.get().query().color()).isEqualTo("BURGUNDY");
    }
    @Test void incompleteSearchDoesNotClaimNoInventoryAndRetainsConditionsForRetry()throws Exception {
        decision("SEARCH",query(),"");
        var result=mock(FashionDatasetSearchResult.class);when(result.candidates()).thenReturn(List.of());
        when(result.structuredBudgetLimited()).thenReturn(true);
        when(candidates.searchWithSemanticQuery(any(),anyString(),anyList())).thenReturn(result);
        var reply=run("找白色POLO").reply();
        assertThat(reply.text()).contains("还没检查完整个服饰库").doesNotContain("没有完整符合");
        assertThat(state.get().query().category()).isEqualTo("POLO");
        assertThat(reply.actions()).hasSize(1);
    }
    @Test void explicitDemandSearchesBeforeConflictQuestionAndDoesNotWriteMemory()throws Exception {
        when(preferences.forUser("user")).thenReturn(List.of(dislike()));decision("SEARCH",query(),"");
        var result=run("我要白色POLO");assertThat(result.reply().attachments()).hasSize(1);assertThat(result.reply().text()).contains("找到 1 件");
        assertThat(state.get().conflicts()).hasSize(1);verify(memory,never()).transition(any(),any(),any(),any(),any(),any(),any());
    }
    @Test void explicitBluePoloDoesNotTriggerHardConflictForLongTermSoftNegative()throws Exception {
        var soft=new FashionUserPreference(1,"COLOR","BLUE","NEGATIVE",BigDecimal.ONE,BigDecimal.ONE,
            "USER_DECLARED_SOFT","",null,null,"CATEGORY","POLO",1);
        when(preferences.forUser("user")).thenReturn(List.of(soft));
        decision("SEARCH","{\"category\":\"POLO\",\"color\":\"BLUE\",\"offSeason\":true}","");
        var result=run("这次我要蓝色 POLO");
        assertThat(result.reply().text()).doesNotContain("之前对");
        assertThat(state.get().conflicts()).isEmpty();
        verify(memory,never()).transition(any(),any(),any(),any(),any(),any(),any());
    }
    @Test void sameConflictIsOnlyAskedOnce()throws Exception {
        when(preferences.forUser("user")).thenReturn(List.of(dislike()));decision("SEARCH",query(),"");run("我要白色POLO");
        assertThat(run("再看看白色POLO").reply().text()).doesNotContain("对了");
    }
    @Test void ordinaryDemandDowngradesWithoutInventingLike()throws Exception {
        when(preferences.forUser("user")).thenReturn(List.of(dislike()));decision("SEARCH",query(),"");run("我要白色POLO");
        decision("MEMORY_SOFT","{}",",\"conflictKey\":\"CATEGORY:POLO:COLOR:WHITE\"");run("平时也想试试");
        verify(memory).transition("user","journey","version-1","CATEGORY:POLO:COLOR:WHITE","SOFT","","平时也想试试");
    }
    @Test void clearCategoryNegativeAtPointNineIsJourneyOnlyButAmbiguousBelowItIsNot()throws Exception {
        var store=mock(StorefrontCandidateFeedbackStore.class);service.setFeedbackStore(store);
        var proposal=enrichDecision((com.fasterxml.jackson.databind.node.ObjectNode)json.readTree("{\"action\":\"SEARCH\",\"confidence\":0.90,\"excludedSource\":\"CURRENT_MESSAGE\",\"negativeEvidence\":\"不喜欢白色Polo\",\"query\":{\"category\":\"POLO\",\"offSeason\":true,\"excluded\":{\"COLOR\":[\"WHITE\"]}}}"));
        when(planner.proposeGuideJson(org.mockito.ArgumentMatchers.any(com.example.ykdsummer.ai.service.JsonOutputContract.class),anyString(),anyString())).thenReturn(Optional.of(proposal));
        run("不喜欢白色Polo，帮我看看别的颜色");
        verify(store).record(eq("journey"),eq("version-1"),eq("user"),eq(""),any(),any(),anyList(),eq(List.of()));
        verify(store,never()).saved(anyString(),anyString(),anyString());
        verify(jdbc,never()).queryForObject(contains("principal_type='MEMBER'"),eq(Integer.class),any(),any());
        reset(store);proposal.put("confidence",0.89);
        assertThat(run("可能不喜欢这种颜色").reply().text()).contains("确认");verifyNoInteractions(store);
    }
    @Test void longTermSoftDeclarationGoesToTheMemoryToolWithoutHardQueryExclusion()throws Exception {
        var store=mock(StorefrontCandidateFeedbackStore.class);service.setFeedbackStore(store);
        decision("OTHER","{}","");
        assertThat(run("以后少推荐蓝色 POLO")).isNull();
        verifyNoInteractions(store,candidates,memory);
    }
    @Test void lowConfidenceCurrentDemandIsRecheckedSemanticallyBeforeAskingUser()throws Exception {
        var first=enrichDecision((com.fasterxml.jackson.databind.node.ObjectNode)json.readTree("{\"action\":\"SEARCH\",\"confidence\":0.8,\"query\":{\"category\":\"POLO\",\"color\":\"WHITE\",\"offSeason\":true}}"));
        var checked=enrichDecision((com.fasterxml.jackson.databind.node.ObjectNode)json.readTree("{\"action\":\"SEARCH\",\"confidence\":0.99,\"query\":{\"category\":\"POLO\",\"color\":\"WHITE\",\"offSeason\":true}}"));
        when(preferences.forUser("user")).thenReturn(List.of(dislike()));
        when(planner.proposeGuideJson(org.mockito.ArgumentMatchers.any(com.example.ykdsummer.ai.service.JsonOutputContract.class),anyString(),anyString())).thenReturn(Optional.of(first),Optional.of(checked));
        assertThat(run("这次明确要白色Polo").reply().attachments()).hasSize(1);verify(memory,never()).transition(any(),any(),any(),any(),any(),any(),any());
    }
    @Test void ambiguousScenarioDoesNotWrite()throws Exception {
        when(preferences.forUser("user")).thenReturn(List.of(dislike()));decision("SEARCH",query(),"");run("我要白色POLO");
        decision("MEMORY_SCENARIO","{}",",\"conflictKey\":\"CATEGORY:POLO:COLOR:WHITE\"");assertThat(run("有个场合").reply().text()).contains("什么场合");
        verify(memory,never()).transition(any(),any(),any(),any(),any(),any(),any());
    }
    @Test void scenarioMissingRequiredFieldCanBeRepairedByLlmWithoutKeywordInference()throws Exception {
        when(preferences.forUser("user")).thenReturn(List.of(dislike()));decision("SEARCH",query(),"");run("我要白色POLO");
        var incomplete=json.readTree("{\"action\":\"MEMORY_SCENARIO\",\"searchScope\":\"NONE\",\"colors\":[],\"confidence\":0.99,\"conflictKey\":\"CATEGORY:POLO:COLOR:WHITE\",\"query\":{}}");
        var repaired=json.readTree("{\"action\":\"MEMORY_SCENARIO\",\"searchScope\":\"NONE\",\"colors\":[],\"confidence\":0.99,\"conflictKey\":\"CATEGORY:POLO:COLOR:WHITE\",\"query\":{\"occasion\":\"COMMUTE\"}}");
        when(planner.proposeGuideJson(org.mockito.ArgumentMatchers.any(com.example.ykdsummer.ai.service.JsonOutputContract.class),anyString(),anyString())).thenReturn(Optional.of(incomplete),Optional.of(repaired));
        assertThat(run("只是工作通勤需要").reply().text()).contains("这个场合");verify(memory).transition("user","journey","version-1","CATEGORY:POLO:COLOR:WHITE","SCENARIO","COMMUTE","只是工作通勤需要");
    }
    @Test void unrelatedConflictKeyCannotRewriteOtherCategory()throws Exception {
        when(preferences.forUser("user")).thenReturn(List.of(dislike()));decision("SEARCH",query(),"");run("我要白色POLO");
        decision("MEMORY_CHANGED","{}",",\"conflictKey\":\"CATEGORY:JACKET:COLOR:WHITE\"");run("现在喜欢白色");
        verify(memory,never()).transition(any(),any(),any(),any(),any(),any(),any());
    }
    @Test void malformedMemoryTargetCanBeRepairedOnlyToExistingConflict()throws Exception {
        when(preferences.forUser("user")).thenReturn(List.of(dislike()));decision("SEARCH",query(),"");run("找白色POLO");
        var missing=json.readTree("{\"action\":\"MEMORY_SCENARIO\",\"searchScope\":\"NONE\",\"colors\":[],\"confidence\":0.99,\"conflictKey\":\"POLO_WHITE\",\"query\":{\"occasion\":\"COMMUTE\"}}");
        var repaired=json.readTree("{\"action\":\"MEMORY_SCENARIO\",\"searchScope\":\"NONE\",\"colors\":[],\"confidence\":0.99,\"conflictKey\":\"CATEGORY:POLO:COLOR:WHITE\",\"query\":{\"occasion\":\"COMMUTE\"}}");
        when(planner.proposeGuideJson(org.mockito.ArgumentMatchers.any(com.example.ykdsummer.ai.service.JsonOutputContract.class),anyString(),anyString())).thenReturn(Optional.of(missing),Optional.of(repaired));
        assertThat(run("只在通勤时考虑").reply().text()).contains("这个场合");verify(memory).transition("user","journey","version-1","CATEGORY:POLO:COLOR:WHITE","SCENARIO","COMMUTE","只在通勤时考虑");
    }
    @Test void weatherOutageRequiresExplicitPermission()throws Exception {
        when(weather.current()).thenThrow(new IllegalStateException("offline"));decision("SEARCH","{\"category\":\"TOP\"}","");
        var result=run("推荐上衣");assertThat(result.reply().attachments()).hasSize(1);
        assertThat(state.get().weather()).isNull();
        verify(candidates).searchWithSemanticQuery(any(),anyString(),anyList());
    }
    @Test void explicitEntryButtonCannotBeMisclassifiedAsOrdinaryChatAndAlwaysUsesWeather(){
        try(var scope=RecommendationPreferenceContext.open("user","journey","version-1")) {
            var result=service.handle(op,"",StorefrontScenario.TOPS).orElseThrow();
            assertThat(result.reply().attachments()).hasSize(1);verify(weather).current();verifyNoInteractions(planner);
        }
    }
    @Test void selectingAnchorAppliesWeatherOnlyIfAutoAdvanceRetrievesCompanions()throws Exception {
        decision("SEARCH","{\"category\":\"TOP\"}","");run("找上衣");clearInvocations(weather);
        var cold=new StoreWeatherPolicy.Snapshot("武汉",14,"",Instant.now(),Instant.now(),"source");
        when(weather.current()).thenReturn(cold);
        var selected=new StorefrontTurnStore.Operation("journey","select","SELECT","{}","user");
        try(var context=service.scope(selected)) {
            verifyNoInteractions(weather);
            var summer=mock(FashionReferenceGarment.class);when(summer.seasonTags()).thenReturn(List.of("SUMMER"));
            assertThat(VisualRecommendationContext.accepts(summer)).isTrue();verify(weather).current();
            assertThat(FashionRecommendationPolicy.weatherSuitable(cold,false,false,summer.seasonTags())).isFalse();
        }
    }
    @Test void staleConfirmationCannotChangeCurrentRequest()throws Exception {
        decision("SEARCH",query(),"");run("我要白色POLO");
        assertThatThrownBy(()->service.button(op,"VISUAL_APPROVE|old-version|0")).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("之前");
    }
    @Test void physicalRequirementIsNotMappedToVisualFabric()throws Exception {
        decision("SEARCH","{\"category\":\"SHIRT\",\"unverifiable\":\"必须纯棉且不扎人\"}","");
        var result=run("必须纯棉");assertThat(result.reply().text()).contains("无法从当前图片库核实");assertThat(result.reply().attachments()).isEmpty();
    }
    @Test void otherIntentKeepsExistingAgentAndDoesNotTouchMemory()throws Exception {
        decision("OTHER","{}","");assertThat(run("把选中的这套穿到我身上")).isNull();verifyNoInteractions(memory);
    }
    @Test void explicitScopeDoesNotLeakToTshirt(){
        var q=new StorefrontVisualGuideService.Query("T_SHIRT","WHITE","","","","","",true,false,"");
        assertThat(StorefrontVisualGuideService.explicitConflict(q,dislike())).isFalse();
    }
    @Test void currentBlackShirtRecognizesParentPreferenceWithoutRewritingIt(){
        var p=new FashionUserPreference(1,"COLOR","BLACK","NEGATIVE",java.math.BigDecimal.ONE,java.math.BigDecimal.ONE,
                "USER_DECLARED","",null,null,"CATEGORY","TOP",1);
        var shirt=new StorefrontVisualGuideService.Query("SHIRT","BLACK","","","","","",true,false,"");
        var jeans=new StorefrontVisualGuideService.Query("JEANS","BLACK","","","","","",true,false,"");
        var jacket=new StorefrontVisualGuideService.Query("OUTERWEAR","BLACK","","","","","",true,false,"");
        assertThat(StorefrontVisualGuideService.explicitConflict(shirt,p)).isTrue();
        assertThat(StorefrontVisualGuideService.explicitConflict(jeans,p)).isFalse();
        assertThat(StorefrontVisualGuideService.explicitConflict(jacket,p)).isFalse();
        assertThat(p.scopeCode()).isEqualTo("TOP");
    }
    @Test void unknownColorCannotBypassScopedNegativeButOtherCategoriesAndExplicitOverrideRemainAvailable(){
        var q=new StorefrontVisualGuideService.Query("TOP","","","","","","",true,false,"");
        var g=mock(FashionReferenceGarment.class);
        when(g.categoryCode()).thenReturn("TOP");when(g.subCategoryCode()).thenReturn("POLO_SHIRT");
        when(g.colorPrimary()).thenReturn("UNKNOWN");
        assertThat(StorefrontVisualGuideService.colorEvidenceAccepts(q,g,List.of(dislike()),Set.of())).isFalse();
        assertThat(StorefrontVisualGuideService.colorEvidenceAccepts(q,g,List.of(dislike()),Set.of(VisualRecommendationContext.key(dislike())))).isTrue();
        when(g.subCategoryCode()).thenReturn("T_SHIRT");
        assertThat(StorefrontVisualGuideService.colorEvidenceAccepts(q,g,List.of(dislike()),Set.of())).isTrue();
        when(g.subCategoryCode()).thenReturn("POLO");when(g.colorPrimary()).thenReturn("BLACK");
        when(g.attributesJson()).thenReturn("{\"colorProfile\":{\"status\":\"ACCEPTED\",\"secondaryCoverage\":\"COMPLETE\"}}");
        assertThat(StorefrontVisualGuideService.colorEvidenceAccepts(q,g,List.of(dislike()),Set.of())).isTrue();
    }
    @Test void broadCategoryRelaxationKeepsItsWearRole(){
        assertThat(StorefrontVisualGuideService.parent("BOTTOM")).isEqualTo("BOTTOM");
        assertThat(StorefrontVisualGuideService.parent("OUTERWEAR")).isEqualTo("OUTERWEAR");
        assertThat(StorefrontVisualGuideService.parent("DRESS")).isEqualTo("ONE_PIECE");
    }
    @Test void coldWeatherAllowsLayeringAndOffSeasonButRejectsSummerOnly(){
        var g=mock(FashionReferenceGarment.class);when(g.seasonTags()).thenReturn(List.of("SUMMER"));
        var w=new StoreWeatherPolicy.Snapshot("武汉",5,"",Instant.now(),Instant.now(),"source");
        assertThat(StorefrontVisualGuideService.weatherAccepts(new StorefrontVisualGuideService.Query("TOP","","","","","","",false,false,""),w,g)).isTrue();
        assertThat(FashionRecommendationPolicy.weatherSuitable(w,false,false,g.seasonTags())).isFalse();
        assertThat(FashionRecommendationPolicy.weatherSuitable(w,false,true,g.seasonTags())).isTrue();
        assertThat(FashionRecommendationPolicy.weatherSuitable(w,true,false,g.seasonTags())).isTrue();
    }
    @Test void exhaustedFeedbackOffersVerifiedLayeringWithoutAutomaticallyChangingWeatherOrMemory() {
        var q=new StorefrontVisualGuideService.Query("TOP","","","","","","",false,false,"");
        var w=new StoreWeatherPolicy.Snapshot("武汉",17,"",Instant.now(),Instant.now(),"source");
        state.set(new StorefrontVisualGuideService.State("feedback-version",q,w,false,List.of(),List.of(),Set.of(),List.of()));
        var rejected=mock(FashionExternalCandidate.class);when(rejected.subCategoryCode()).thenReturn("POLO");
        when(candidates.findByCandidateCode("rejected")).thenReturn(Optional.of(rejected));
        var g=mock(FashionReferenceGarment.class);when(g.categoryCode()).thenReturn("TOP");when(g.subCategoryCode()).thenReturn("SHIRT");
        when(g.colorPrimary()).thenReturn("BLACK");when(g.seasonTags()).thenReturn(List.of("SUMMER"));
        when(g.attributesJson()).thenReturn("{\"colorProfile\":{\"status\":\"ACCEPTED\",\"secondaryCoverage\":\"COMPLETE\"}}");
        var dark=new FashionExternalCandidate("dark","黑色衬衫","TOP","SHIRT","UNISEX","BLACK",List.of(),List.of(),List.of("SUMMER"),List.of(),"REGULAR","SOLID",0,"look",1,1,.8,"asset",1,"image/png","","hash");
        when(preferences.forUser("user")).thenReturn(List.of(dislike()));
        when(candidates.searchWithSemanticQuery(any(),anyString(),anyList())).thenAnswer(a->
            new FashionDatasetSearchResult(VisualRecommendationContext.accepts(g)?List.of(dark):List.of(),"","",1,1,0,1,0,0,false));
        try(var scope=RecommendationPreferenceContext.open("user","journey","feedback-version")) {
            var offered=service.replacementAlternatives(new StorefrontTurnStore.Operation("journey","feedback-version","FEEDBACK","{}","user"),"rejected");
            assertThat(offered.reply().attachments()).isEmpty();assertThat(offered.reply().actions()).hasSize(1);
            assertThat(state.get().proposals().getFirst().value()).isEqualTo("SHIRT");
            assertThat(state.get().withoutWeather()).isFalse();
            when(candidates.image(dark)).thenReturn(Optional.of(new byte[]{1,2}));
            var approved=service.button(new StorefrontTurnStore.Operation("journey","approve-version","WORKFLOW","{}","user"),offered.reply().actions().getFirst().id());
            assertThat(approved.reply().attachments()).hasSize(1);assertThat(state.get().query().category()).isEqualTo("SHIRT");
            verify(memory,never()).transition(any(),any(),any(),any(),any(),any(),any());
        }
    }
    @Test void webSemanticsPassExpertNeedsAndExactRetainedGarmentToSharedBoundary()throws Exception{
        var anchor=retainedAnchor("TOP");var companion=mock(FashionExternalCompanionRecommendationService.class);service.setCompanions(companion);
        var pants=new FashionExternalCandidate("pants","灰色裤子","BOTTOM","JEANS","UNISEX","GRAY",List.of(),List.of("CASUAL"),List.of(),List.of(),"REGULAR","SOLID",0,"look2",2,1,.8,"pants-asset",3,"image/png","","pants-hash");
        when(candidates.image(pants)).thenReturn(Optional.of(new byte[]{1,2}));
        when(companion.qualifiedPool(anyString(),eq("BOTTOM"),any(),eq(24),anySet(),any(),anyList())).thenReturn(new FashionExternalCompanionRecommendationResult("batch",anchor,"BOTTOM",null,"",List.of(new FashionExternalCompanionRecommendationResult.Option(1,pants,.8,false,List.of())),1,1));
        var experts=spy(new com.example.ykdsummer.ai.service.AgentExpertCoordinator(mock(LlmToolRoutePlanner.class),json));
        var knowledge=mock(com.example.ykdsummer.fashion.knowledge.StylingKnowledgeService.class);
        service.setStylingRecommendations(new StylingRecommendationService(json,knowledge,experts,null));
        when(knowledge.retrieve(anyString(),eq("BOTTOM"),anyString(),any())).thenReturn(new com.example.ykdsummer.fashion.knowledge.StylingKnowledgeService.Retrieval(
            "RETRIEVED","isolated-kb","version-a",List.of(new com.example.ykdsummer.fashion.knowledge.StylingKnowledgeService.Evidence(
                "R006","灰色上衣找裤子","S2","version-a",.8,"适用：灰上衣。建议：比较蓝裤。例外：用户要求优先。")),12));
        decision("COMPANION_SEARCH","{\"category\":\"BOTTOM\"}",",\"anchorCandidateId\":\"kept\",\"experts\":[\"STYLIST\"]");
        assertThat(runConfirmed("保留上衣，裤子换成适合通勤的").reply().attachments()).hasSize(1);
        var capture=org.mockito.ArgumentCaptor.forClass(com.example.ykdsummer.ai.orchestration.AgentExpertContract.Request.class);verify(experts).evaluate(capture.capture());
        assertThat(capture.getValue().retained().assetId()).isEqualTo(anchor.imageAssetId());
        assertThat(capture.getValue().candidates().getFirst().assetVersion()).isEqualTo(3);
        assertThat(capture.getValue().intent().capabilities()).contains(com.example.ykdsummer.ai.orchestration.AgentExpertContract.Capability.STYLIST);
        assertThat(capture.getValue().intent().constraints().path("knowledgeEvidence").get(0).path("corpusHash").asText()).isEqualTo("version-a");
        assertThat(capture.getValue().intent().constraints().path("query").path("category").asText()).isEqualTo("BOTTOM");
        verify(knowledge).retrieve(argThat(s->!s.contains("journey")&&!s.contains("scopedUserId")),eq("BOTTOM"),anyString(),any());
        assertThat(state.get().anchorCode()).isEqualTo("kept");assertThat(state.get().experts()).contains(com.example.ykdsummer.ai.orchestration.AgentExpertContract.Capability.STYLIST);
    }

    List<FashionExternalCandidate> historicalAnchors(String category,int count) {
        var history=mock(StorefrontGarmentHistoryService.class);service.setGarmentHistory(history);
        var result=new ArrayList<FashionExternalCandidate>();
        for(int n=count;n>0;n--) {
            var c=new FashionExternalCandidate("old-"+n,"历史衣服"+n,category,category.equals("TOP")?"SHIRT":"JEANS","UNISEX","BLUE",List.of(),List.of(),List.of(),List.of(),"REGULAR","SOLID",0,"look",1,1,.8,"history-"+n,1,"image/png","","hash-"+n);
            result.add(c);when(candidates.findByCandidateCode(c.candidateCode())).thenReturn(Optional.of(c));
        }
        when(history.selected("journey","user")).thenReturn(result);return result;
    }
    @Test void oneHundredPriorGarmentsOfferOnlyLatestThreeWithoutSearching()throws Exception {
        historicalAnchors("TOP",100);
        decision("SEARCH","{\"category\":\"BOTTOM\"}",",\"anchorIntent\":\"UNSPECIFIED\"");
        var answer=run("找条裤子");
        assertThat(answer.reply().actions()).extracting(a->a.label()).containsExactly("搭历史衣服100","搭历史衣服99","搭历史衣服98","单独挑条裤子","其他／重新描述");
        assertThat(answer.reply().text()).contains("更早的款式");
        verify(candidates,never()).searchWithSemanticQuery(any(),anyString(),anyList());
        verify(planner).proposeGuideJson(any(com.example.ykdsummer.ai.service.JsonOutputContract.class),anyString(),contains("历史衣服1"));
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"藏蓝长袖上衣","早先的藏蓝长袖上衣"})
    void namedOldGarmentBeyondTheThreeButtonsIsTheExactCompanionAnchor(String quotedEvidence)throws Exception {
        var history=historicalAnchors("TOP",100);var older=history.getLast();
        var companion=mock(FashionExternalCompanionRecommendationService.class);service.setCompanions(companion);
        when(companion.qualifiedPool(anyString(),anyString(),any(),anyInt(),anySet(),any(),anyList())).thenReturn(new FashionExternalCompanionRecommendationResult("b",older,"BOTTOM",null,"",List.of(),0,0));
        // Use a full, uniquely identifying name; "历史衣服1" alone also matches 10..19/100.
        var unique=new FashionExternalCandidate("early","藏蓝长袖上衣","TOP","SHIRT","UNISEX","BLUE",List.of(),List.of(),List.of(),List.of(),"REGULAR","SOLID",0,"look",1,1,.8,"early-image",1,"image/png","","early-hash");
        var all=new ArrayList<>(history);all.add(unique);
        var store=mock(StorefrontGarmentHistoryService.class);service.setGarmentHistory(store);when(store.selected("journey","user")).thenReturn(all);
        when(candidates.findByCandidateCode("early")).thenReturn(Optional.of(unique));
        decision("COMPANION_SEARCH","{\"category\":\"BOTTOM\",\"fit\":\"LOOSE\"}",",\"anchorIntent\":\"EXPLICIT\",\"anchorEvidence\":\""+quotedEvidence+"\",\"anchorCandidateId\":\"early\"");
        run("给早先的藏蓝长袖上衣配条宽松裤子");
        assertThat(state.get().anchorCode()).isEqualTo("early");
        verify(selections).selectAnchor(eq("user"),argThat(b->b.candidateCode().equals("early")&&b.imageAssetId().equals("early-image")));
        verify(companion).qualifiedPool(eq("user"),eq("BOTTOM"),any(),eq(24),anySet(),argThat(q->q.fit().equals("RELAXED")),anyList());
    }
    @Test void vagueContinueWithMultipleHistoricalChoicesCannotApproveTheFirst()throws Exception {
        historicalAnchors("TOP",4);decision("SEARCH","{\"category\":\"BOTTOM\"}",",\"anchorIntent\":\"UNSPECIFIED\"");
        var choices=run("找裤子").reply().actions();
        decision("APPROVE","{}",",\"proposalIndex\":0,\"anchorEvidence\":\"继续\"");
        assertThat(run("继续").reply().actions()).isEqualTo(choices);
        verify(selections,never()).selectAnchor(anyString(),any());verify(candidates,never()).searchWithSemanticQuery(any(),anyString(),anyList());
    }
    @Test void fullSpecificGarmentNameDoesNotBecomeAmbiguousBecauseAnotherShirtIsSimplyNamedTshirt()throws Exception {
        var first=retainedAnchor("TOP");
        var specific=new FashionExternalCandidate("black","黑色T恤","TOP","T_SHIRT","UNISEX","BLACK",List.of(),List.of(),List.of(),List.of(),"REGULAR","SOLID",0,"look",1,1,.8,"black-image",1,"image/png","","black-hash");
        var generic=new FashionExternalCandidate("generic","T恤","TOP","T_SHIRT","UNISEX","WHITE",List.of(),List.of(),List.of(),List.of(),"REGULAR","SOLID",0,"look",1,1,.8,"generic-image",1,"image/png","","generic-hash");
        var store=mock(StorefrontGarmentHistoryService.class);service.setGarmentHistory(store);when(store.selected("journey","user")).thenReturn(List.of(first,generic,specific));
        var companion=mock(FashionExternalCompanionRecommendationService.class);service.setCompanions(companion);
        when(companion.qualifiedPool(anyString(),anyString(),any(),anyInt(),anySet(),any(),anyList())).thenReturn(new FashionExternalCompanionRecommendationResult("b",specific,"BOTTOM",null,"",List.of(),0,0));
        decision("COMPANION_SEARCH","{\"category\":\"BOTTOM\"}",",\"anchorIntent\":\"EXPLICIT\",\"anchorEvidence\":\"之前选过的黑色T恤\",\"anchorCandidateId\":\"black\"");
        run("给之前选过的黑色T恤配裤子");assertThat(state.get().anchorCode()).isEqualTo("black");
        verify(selections).selectAnchor(eq("user"),argThat(b->b.candidateCode().equals("black")));
    }
    @Test void historyButtonsChooseExactOlderGarmentAndStaleImageChangesInvalidateThem()throws Exception {
        var history=historicalAnchors("TOP",4);decision("SEARCH","{\"category\":\"BOTTOM\"}",",\"anchorIntent\":\"UNSPECIFIED\"");
        var choices=run("找裤子").reply().actions();
        var store=mock(StorefrontGarmentHistoryService.class);service.setGarmentHistory(store);when(store.selected("journey","user")).thenReturn(history.subList(1,4));
        assertThatThrownBy(()->service.button(op,choices.get(1).id())).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("已更新");
    }
    @Test void expandedUserQuoteCanApproveTheNamedHistoricalButtonWithoutReasking()throws Exception {
        var history=historicalAnchors("TOP",4);decision("SEARCH","{\"category\":\"BOTTOM\"}",",\"anchorIntent\":\"UNSPECIFIED\"");run("找裤子");
        var companion=mock(FashionExternalCompanionRecommendationService.class);service.setCompanions(companion);
        when(companion.qualifiedPool(anyString(),anyString(),any(),anyInt(),anySet(),any(),anyList())).thenReturn(new FashionExternalCompanionRecommendationResult("b",history.getFirst(),"BOTTOM",null,"",List.of(),0,0));
        decision("APPROVE","{}",",\"proposalIndex\":0,\"anchorEvidence\":\"之前的历史衣服4\"");
        run("搭之前的历史衣服4");assertThat(state.get().anchorCode()).isEqualTo("old-4");
        verify(companion).qualifiedPool(eq("user"),eq("BOTTOM"),any(),eq(24),anySet(),any(),anyList());
    }
    @Test void historicalBottomsAlsoOfferLatestThreeForTopSearch()throws Exception {
        historicalAnchors("BOTTOM",5);decision("SEARCH","{\"category\":\"TOP\"}",",\"anchorIntent\":\"UNSPECIFIED\"");
        var answer=run("找件上衣");assertThat(answer.reply().actions()).extracting(a->a.label()).containsExactly("搭历史衣服5","搭历史衣服4","搭历史衣服3","单独挑件上衣","其他／重新描述");
    }
    FashionExternalCandidate retainedAnchor(String category) {
        var c=new FashionExternalCandidate("kept","保留衣服",category,category.equals("TOP")?"SHIRT":"JEANS","UNISEX","GRAY",List.of(),List.of("CASUAL"),List.of("SPRING"),List.of(),"REGULAR","SOLID",0,"look",1,1,.8,"asset",1,"image/png","","hash");
        when(candidates.findByCandidateCode("kept")).thenReturn(Optional.of(c));
        when(selections.currentAnchor("user")).thenReturn(Optional.of(new com.example.ykdsummer.fashion.persistence.FashionExternalSelectionRepository.Anchor("kept","look",1,1,"hash","asset",1,Instant.now(),Instant.now().plusSeconds(100))));
        return c;
    }
    @Test void semanticCompanionRequestUsesOwnedAnchorAndExcludesEveryShownCandidateWithoutSecondPlanner()throws Exception {
        var anchor=retainedAnchor("TOP");var companion=mock(FashionExternalCompanionRecommendationService.class);service.setCompanions(companion);
        when(turns.timeline("journey")).thenReturn(List.of(json.readTree("{\"attachments\":[{\"selectionAction\":{\"candidateId\":\"old-pants\"}}]}")));
        when(companion.qualifiedPool(eq("user"),eq("BOTTOM"),any(),eq(24),anySet(),any(),anyList())).thenReturn(
            new FashionExternalCompanionRecommendationResult("batch",anchor,"BOTTOM",null,"",List.of(),0,0));
        decision("COMPANION_SEARCH","{\"category\":\"BOTTOM\",\"color\":\"BLUE\"}",",\"anchorCandidateId\":\"kept\"");
        var result=runConfirmed("我想再加个蓝色裤子");
        assertThat(result.reply().text()).contains("保留衣服","还没展示");
        assertThat(state.get().anchorCode()).isEqualTo("kept");assertThat(state.get().query().category()).isEqualTo("BOTTOM");
        verify(companion).qualifiedPool(eq("user"),eq("BOTTOM"),any(),eq(24),eq(Set.of("old-pants")),argThat(f->"BLUE".equals(f.color())),anyList());
        verify(planner,times(1)).proposeGuideJson(org.mockito.ArgumentMatchers.any(com.example.ykdsummer.ai.service.JsonOutputContract.class),anyString(),anyString());
        verify(selections,never()).selectAnchor(anyString(),any());
    }
    @Test void reverseCompanionButtonKeepsBottomAndDoesNotCallLlm() {
        var anchor=retainedAnchor("BOTTOM");var companion=mock(FashionExternalCompanionRecommendationService.class);service.setCompanions(companion);
        when(companion.qualifiedPool(anyString(),eq("TOP"),any(),eq(24),anySet(),any(),anyList())).thenReturn(
            new FashionExternalCompanionRecommendationResult("batch",anchor,"TOP",null,"",List.of(),0,0));
        try(var scope=RecommendationPreferenceContext.open("user","journey","version-1")) {
            assertThat(service.continuationButton(op,"FIND_COMPANION")).isPresent();
        }
        assertThat(state.get().query().category()).isEqualTo("TOP");verifyNoInteractions(planner);
    }
    @Test void purposeAfterPhotoBeforeDirectionIsPersistedWithoutCatalogSearch()throws Exception {
        when(turns.timeline("journey")).thenReturn(List.of(json.readTree("{\"attachments\":[{\"selectionAction\":{\"type\":\"TEMPORARY_EXTERNAL_CANDIDATE\"}}]}")));
        var photo=new StorefrontVisualGuideService.Query("","","","","","","DAILY",false,false,"");
        state.set(new StorefrontVisualGuideService.State("photo",photo,null,false,List.of(),List.of(),Set.of(),List.of()));
        when(planner.proposeGuideJson(org.mockito.ArgumentMatchers.any(com.example.ykdsummer.ai.service.JsonOutputContract.class),anyString(),anyString())).thenReturn(Optional.of(json.readTree("{\"changed\":true,\"confidence\":0.99,\"occasion\":\"COMMUTE\",\"offSeason\":false,\"layering\":false}")));
        assertThat(service.handle(op,"保留照片里的裤子，要通勤的上衣",null)).isEmpty();
        assertThat(state.get().query().occasion()).isEqualTo("COMMUTE");
        assertThat(state.get().query().category()).isEmpty();verifyNoInteractions(candidates);
    }
    @Test void companionInheritsSceneAndWearRoleButNotAnchorSpecificFilters() {
        for(String anchorCategory:List.of("TOP","BOTTOM")) {
            var anchor=retainedAnchor(anchorCategory);String target=anchorCategory.equals("TOP")?"BOTTOM":"TOP";
            var companion=mock(FashionExternalCompanionRecommendationService.class);service.setCompanions(companion);
            when(companion.qualifiedPool(anyString(),eq(target),any(),eq(24),anySet(),any(),anyList())).thenReturn(
                new FashionExternalCompanionRecommendationResult("batch",anchor,target,null,"",List.of(),0,0));
            var q=new StorefrontVisualGuideService.Query(anchorCategory,"WHITE","LOOSE","MINIMAL","SOLID","MATTE","COMMUTE",true,true,"",Map.of("COLOR",List.of("BLACK")));
            state.set(new StorefrontVisualGuideService.State("old",q,null,true,List.of(),List.of(),Set.of(),List.of()));
            try(var scope=RecommendationPreferenceContext.open("user","journey","next")) {
                service.continuationButton(new StorefrontTurnStore.Operation("journey","next","WORKFLOW","{}","user"),"FIND_COMPANION");
            }
            var next=state.get().query();assertThat(next.category()).isEqualTo(target);assertThat(next.occasion()).isEqualTo("COMMUTE");
            assertThat(next.offSeason()).isTrue();assertThat(next.layering()).isTrue();
            assertThat(next.explicit()).isEmpty();assertThat(next.excluded()).isEmpty();
            verify(companion).qualifiedPool(anyString(),eq(target),argThat(c->c.occasionTags().contains("COMMUTE")),eq(24),anySet(),any(),anyList());
        }
        verifyNoInteractions(planner);
    }
    @Test void photoRecognitionPreservesSharedSceneAndScopePublishesActualWeather()throws Exception {
        var q=new StorefrontVisualGuideService.Query("TROUSERS","BLACK","LOOSE","","","","COMMUTE",false,false,"");
        state.set(new StorefrontVisualGuideService.State("old",q,null,false,List.of(),List.of(),Set.of(),List.of()));
        try(var context=service.photoScope(op,true)) {
            assertThat(VisualRecommendationContext.occasion()).isEqualTo("COMMUTE");
            verifyNoInteractions(weather);
            assertThat(state.get().query().color()).isEmpty();
        }
        try(var context=service.scope(new StorefrontTurnStore.Operation("journey","own","WORKFLOW","{\"actionId\":\"OWN_MATCH|choice|ref\"}","user"))) {
            assertThat(VisualRecommendationContext.occasion()).isEqualTo("COMMUTE");
            assertThat(VisualRecommendationContext.facts().weather().city()).isEqualTo("武汉");
        }
        when(planner.proposeGuideJson(org.mockito.ArgumentMatchers.any(com.example.ykdsummer.ai.service.JsonOutputContract.class),anyString(),anyString())).thenReturn(Optional.of(json.readTree("{\"changed\":true,\"confidence\":0.99,\"occasion\":\"DAILY\"}")));
        try(var context=service.photoScope(op,true,"这次只想日常穿，不用通勤")) {
            assertThat(VisualRecommendationContext.occasion()).isEqualTo("DAILY");
        }
    }
    @Test void candidateIdNotOwnedByCurrentSelectionCannotBecomeCompanionAnchor()throws Exception {
        retainedAnchor("TOP");var companion=mock(FashionExternalCompanionRecommendationService.class);service.setCompanions(companion);
        decision("COMPANION_SEARCH","{\"category\":\"BOTTOM\"}",",\"anchorCandidateId\":\"another-user-candidate\"");
        assertThat(run("保留这个上衣配裤子").reply().text()).contains("我还没能准确整理这些条件","保留当前选款");verifyNoInteractions(companion);
    }
    @Test void exhaustedCompanionsOnlyReuseShownAfterExplicitCurrentVersionApproval()throws Exception {
        var anchor=retainedAnchor("TOP");var companion=mock(FashionExternalCompanionRecommendationService.class);service.setCompanions(companion);
        when(turns.timeline("journey")).thenReturn(List.of(json.readTree("{\"attachments\":[{\"selectionAction\":{\"candidateId\":\"old-pants\"}}]}")));
        when(companion.qualifiedPool(anyString(),eq("BOTTOM"),any(),eq(24),anySet(),any(),anyList())).thenReturn(
            new FashionExternalCompanionRecommendationResult("batch",anchor,"BOTTOM",null,"",List.of(),0,0));
        decision("COMPANION_SEARCH","{\"category\":\"BOTTOM\"}",",\"anchorCandidateId\":\"kept\"");
        var result=runConfirmed("再来一批裤子");String review=result.reply().actions().stream().filter(a->a.id().startsWith("VISUAL_REVIEW|")).findFirst().orElseThrow().id();
        assertThatThrownBy(()->service.button(op,"VISUAL_REVIEW|old|0")).isInstanceOf(IllegalArgumentException.class);
        try(var scope=RecommendationPreferenceContext.open("user","journey","version-2")) {
            service.button(new StorefrontTurnStore.Operation("journey","version-2","WORKFLOW","{}","user"),review);
        }
        verify(companion).qualifiedPool(eq("user"),eq("BOTTOM"),any(),eq(24),eq(Set.of()),any(),anyList());
    }

    com.example.ykdsummer.ai.service.TemporaryGarmentReferenceStore.Reference photoForClarification(String category) {
        var refs=mock(com.example.ykdsummer.ai.service.TemporaryGarmentReferenceStore.class);
        var images=mock(com.example.ykdsummer.ai.service.LocalImageAssetStore.class);
        var photo=new com.example.ykdsummer.ai.service.TemporaryGarmentReferenceStore.Reference("photo-ref","photo",2,"garment","photo-hash","照片中的条纹衣物",category,"WHITE","STRIPED",new BigDecimal(".95"),Instant.parse("2026-10-15T05:00:00Z"));
        when(refs.selected("user",images)).thenReturn(Optional.of(photo));
        service.setTemporaryReferences(refs);service.setImageAssets(images);
        service.setOwnClothes(mock(StorefrontOwnClothesService.class));
        return photo;
    }
    @Test void vaguePantsRequestAsksExactThreeChoicesBeforeChangingSelectionOrSearching()throws Exception {
        retainedAnchor("TOP");photoForClarification("TOP");
        decision("COMPANION_SEARCH","{\"category\":\"BOTTOM\",\"fit\":\"LOOSE\",\"excluded\":{\"COLOR\":[\"GRAY\"]}}",
            ",\"anchorIntent\":\"UNSPECIFIED\",\"anchorCandidateId\":\"kept\",\"excludedSource\":\"CURRENT_MESSAGE\",\"negativeEvidence\":\"不要灰色\"");
        var result=run("给我挑条裤子，宽松的，不要灰色");
        assertThat(result.reply().text()).isEqualTo("这条裤子想搭哪件上衣？也可以单独挑。");
        assertThat(result.reply().actions()).extracting(a->a.label()).containsExactly("搭刚选的保留衣服","搭照片里的上衣","单独挑条裤子","其他／重新描述");
        assertThat(state.get().proposals()).allSatisfy(p->{assertThat(p.query().fit()).isEqualTo("RELAXED");assertThat(p.query().excluded()).containsEntry("COLOR",List.of("GRAY"));});
        verify(candidates,never()).searchWithSemanticQuery(any(),anyString(),anyList());
        verify(selections,never()).selectAnchor(anyString(),any());
        verify(selections,never()).openRecommendation(anyString(),anyString(),anyString(),anyList());
    }
    @Test void catalogChoiceKeepsTheExactAnchorAndNewConstraintsWithoutAnotherModelCall()throws Exception {
        var anchor=retainedAnchor("TOP");photoForClarification("TOP");
        var companion=mock(FashionExternalCompanionRecommendationService.class);service.setCompanions(companion);
        when(companion.qualifiedPool(anyString(),anyString(),any(),anyInt(),anySet(),any(),anyList())).thenReturn(new FashionExternalCompanionRecommendationResult("b",anchor,"BOTTOM",null,"",List.of(),0,0));
        decision("SEARCH","{\"category\":\"BOTTOM\",\"fit\":\"LOOSE\"}",",\"anchorIntent\":\"UNSPECIFIED\"");
        var choice=run("挑条宽松裤子").reply().actions().getFirst();
        try(var scope=RecommendationPreferenceContext.open("user","journey","answer")) {
            service.button(new StorefrontTurnStore.Operation("journey","answer","WORKFLOW","{}","user"),choice.id());
        }
        assertThat(state.get().anchorCode()).isEqualTo("kept");
        verify(companion).qualifiedPool(eq("user"),eq("BOTTOM"),any(),eq(24),anySet(),argThat(q->q.fit().equals("RELAXED")),anyList());
        verify(planner,times(1)).proposeGuideJson(any(com.example.ykdsummer.ai.service.JsonOutputContract.class),anyString(),anyString());
    }
    @Test void independentChoiceDoesNotUseTheCatalogOrPhotoAnchor()throws Exception {
        retainedAnchor("TOP");photoForClarification("TOP");
        var companion=mock(FashionExternalCompanionRecommendationService.class);service.setCompanions(companion);
        decision("SEARCH","{\"category\":\"JEANS\",\"fit\":\"LOOSE\"}",",\"anchorIntent\":\"UNSPECIFIED\"");
        var choices=run("单独还是搭配没想好，先挑宽松牛仔裤").reply().actions();
        String independentId=choices.stream().filter(a->a.label().startsWith("单独挑")).findFirst().orElseThrow().id();
        try(var scope=RecommendationPreferenceContext.open("user","journey","independent")) {
            service.button(new StorefrontTurnStore.Operation("journey","independent","WORKFLOW","{}","user"),independentId);
        }
        assertThat(state.get().anchorCode()).isEmpty();assertThat(state.get().query().category()).isEqualTo("JEANS");
        verifyNoInteractions(companion);verify(candidates).searchWithSemanticQuery(any(),anyString(),anyList());
    }
    @Test void photoChoiceUsesOwnedReferenceAndPreservesTargetQuery()throws Exception {
        retainedAnchor("TOP");var photo=photoForClarification("TOP");
        var own=mock(StorefrontOwnClothesService.class);service.setOwnClothes(own);
        when(own.recommendConfirmedReference(eq("user"),eq(photo),eq("photo-answer"),anyString(),any())).thenReturn(
            new com.example.ykdsummer.localchat.LocalChatWorkflowActionService.Result(true,"ok",new com.example.ykdsummer.bot.service.ILinkReply.Text("照片上衣的裤子候选"),200));
        decision("COMPANION_SEARCH","{\"category\":\"BOTTOM\",\"fit\":\"LOOSE\"}",",\"anchorIntent\":\"UNSPECIFIED\"");
        var action=run("挑条宽松裤子").reply().actions().get(1);
        try(var scope=RecommendationPreferenceContext.open("user","journey","photo-answer")) {
            var result=service.button(new StorefrontTurnStore.Operation("journey","photo-answer","WORKFLOW","{}","user"),action.id());
            assertThat(result.reply().text()).contains("照片上衣");
        }
        verify(own).recommendConfirmedReference(eq("user"),eq(photo),eq("photo-answer"),contains("RELAXED"),any());
        assertThat(state.get().anchorCode()).isEmpty();assertThat(state.get().query().fit()).isEqualTo("RELAXED");
        verify(candidates,never()).searchWithSemanticQuery(any(),anyString(),anyList());
    }
    @Test void changedClothingOrReplacedQuestionRejectsOldAnchorButtons()throws Exception {
        retainedAnchor("TOP");photoForClarification("TOP");
        decision("SEARCH","{\"category\":\"BOTTOM\"}",",\"anchorIntent\":\"UNSPECIFIED\"");
        var old=run("挑条裤子").reply().actions().getFirst().id();
        when(selections.currentAnchor("user")).thenReturn(Optional.empty());
        assertThatThrownBy(()->service.button(op,old)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("已更新");
        assertThatThrownBy(()->service.button(op,old.replace("version-1","stale"))).isInstanceOf(IllegalArgumentException.class);
        verify(candidates,never()).searchWithSemanticQuery(any(),anyString(),anyList());
    }
    @Test void explicitIndependentDemandBypassesAnchorQuestionEvenWithBothSources()throws Exception {
        retainedAnchor("TOP");photoForClarification("TOP");
        decision("SEARCH","{\"category\":\"JEANS\"}",",\"anchorIntent\":\"INDEPENDENT\",\"anchorEvidence\":\"不用搭配\"");
        assertThat(run("不用搭配，单独买条牛仔裤").reply().attachments()).isNotEmpty();
        assertThat(state.get().anchorCode()).isEmpty();
    }
    @Test void reverseDirectionOffersPhotoPantsAndDoesNotConfuseTheTarget()throws Exception {
        retainedAnchor("BOTTOM");photoForClarification("BOTTOM");
        decision("SEARCH","{\"category\":\"TOP\"}",",\"anchorIntent\":\"UNSPECIFIED\"");
        var result=run("挑件上衣");
        assertThat(result.reply().text()).contains("上衣想搭哪条裤子");
        assertThat(result.reply().actions()).extracting(a->a.label()).contains("搭照片里的裤子","单独挑件上衣");
    }
    @Test void emptyReviewDoesNotInviteTheSameReviewAgain()throws Exception {
        var anchor=retainedAnchor("TOP");var companion=mock(FashionExternalCompanionRecommendationService.class);service.setCompanions(companion);
        when(companion.qualifiedPool(anyString(),anyString(),any(),anyInt(),anySet(),any(),anyList())).thenReturn(new FashionExternalCompanionRecommendationResult("b",anchor,"BOTTOM",null,"",List.of(),0,0));
        decision("COMPANION_SEARCH","{\"category\":\"BOTTOM\"}",",\"anchorIntent\":\"EXPLICIT\",\"anchorCandidateId\":\"kept\",\"anchorEvidence\":\"保留衣服\"");
        var review=run("给保留衣服配裤子").reply().actions().getFirst().id();
        var answer=service.button(op,review);
        assertThat(answer.reply().text()).contains("看过的款式也查了","仍没有符合条件");
        assertThat(answer.reply().actions()).noneMatch(a->a.id().startsWith("VISUAL_REVIEW|"));
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"NEXT_BATCH","COMPANION_SEARCH","SEARCH"})
    void repeatedVagueRequestCannotSkipConfirmationThroughAnySearchRoute(String action)throws Exception {
        retainedAnchor("TOP");photoForClarification("TOP");
        var old=json.readValue("{\"category\":\"BOTTOM\",\"fit\":\"LOOSE\",\"excluded\":{\"COLOR\":[\"GRAY\"]}}",StorefrontVisualGuideService.Query.class);
        state.set(new StorefrontVisualGuideService.State("legacy",old,null,true,List.of(),List.of(),Set.of(),List.of(),"kept"));
        decision(action,"{\"category\":\"BOTTOM\",\"fit\":\"LOOSE\",\"excluded\":{\"COLOR\":[\"GRAY\"]}}",
            ",\"anchorIntent\":\"EXPLICIT\",\"anchorEvidence\":\"保留衣服\",\"anchorCandidateId\":\"kept\",\"excludedSource\":\"CURRENT_MESSAGE\",\"negativeEvidence\":\"不要灰色\"");
        var answer=run("你给我挑一个裤子吧，宽松的，不要灰色");
        assertThat(answer.reply().text()).contains("想搭哪件上衣");
        assertThat(answer.reply().actions()).hasSize(4);
        assertThat(state.get().proposals()).allSatisfy(p->{assertThat(p.query().fit()).isEqualTo("RELAXED");assertThat(p.query().excluded()).containsEntry("COLOR",List.of("GRAY"));});
        verify(candidates,never()).searchWithSemanticQuery(any(),anyString(),anyList());
    }
    @Test void legacyNextBatchWithoutNewMetadataStillAsksBeforeSearching()throws Exception {
        retainedAnchor("TOP");
        state.set(new StorefrontVisualGuideService.State("legacy",new StorefrontVisualGuideService.Query("BOTTOM","","LOOSE","","","","",false,false,""),null,true,List.of(),List.of(),Set.of(),List.of(),"kept"));
        decision("NEXT_BATCH","{}","");
        assertThat(run("挑个裤子吧").reply().text()).contains("想搭哪件上衣");
        verify(candidates,never()).searchWithSemanticQuery(any(),anyString(),anyList());
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value=StorefrontScenario.class,names={"TOPS","BOTTOMS"})
    void entryWithoutCompatibleGarmentsSearchesWithoutInheritingOldFilters(StorefrontScenario scenario) {
        var companions=mock(FashionExternalCompanionRecommendationService.class);service.setCompanions(companions);
        String oldCat=scenario==StorefrontScenario.BOTTOMS?"TOP":"BOTTOM";
        state.set(new StorefrontVisualGuideService.State("old",new StorefrontVisualGuideService.Query(oldCat,"GRAY","LOOSE","","","","",false,false,""),null,true,List.of(),List.of(),Set.of(),List.of(),"kept"));
        try(var scope=RecommendationPreferenceContext.open("user","journey","entry")) {
            service.handle(new StorefrontTurnStore.Operation("journey","entry","MESSAGE","{}","user"),"",scenario);
        }
        assertThat(state.get().anchorCode()).isEmpty();assertThat(state.get().query().color()).isEmpty();assertThat(state.get().query().fit()).isEmpty();
        assertThat(state.get().query().category()).isEqualTo(scenario==StorefrontScenario.TOPS?"TOP":"BOTTOM");
        verifyNoInteractions(companions,planner);
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value=StorefrontScenario.class,names={"TOPS","BOTTOMS"})
    void categoryEntryAsksTheSameAnchorChoicesWithoutSearchingOrPlanning(StorefrontScenario scenario) {
        String anchorCategory=scenario==StorefrontScenario.TOPS?"BOTTOM":"TOP";
        retainedAnchor(anchorCategory);photoForClarification(anchorCategory);
        String oldCat=scenario==StorefrontScenario.BOTTOMS?"TOP":"BOTTOM";
        state.set(new StorefrontVisualGuideService.State("old",new StorefrontVisualGuideService.Query(oldCat,"GRAY","LOOSE","","","","",false,false,""),null,true,List.of(),List.of(),Set.of(),List.of(),"kept"));
        try(var scope=RecommendationPreferenceContext.open("user","journey","entry")) {
            var result=service.handle(new StorefrontTurnStore.Operation("journey","entry","MESSAGE","{}","user"),"",scenario).orElseThrow();
            assertThat(result.reply().actions()).hasSize(4);
            assertThat(result.reply().actions().get(1).label()).startsWith("搭照片里的");
        }
        assertThat(state.get().query().color()).isEmpty();assertThat(state.get().query().fit()).isEmpty();
        assertThat(state.get().query().category()).isEqualTo(scenario==StorefrontScenario.TOPS?"TOP":"BOTTOM");
        verify(candidates,never()).searchWithSemanticQuery(any(),anyString(),anyList());
        verify(selections,never()).selectAnchor(anyString(),any());verifyNoInteractions(planner);
    }
    @Test void entryOffersOnlyThreeOfOneHundredHistoryItemsPlusPhotoAndIndependentChoices() {
        historicalAnchors("TOP",100);photoForClarification("TOP");
        try(var scope=RecommendationPreferenceContext.open("user","journey","entry")) {
            var result=service.handle(new StorefrontTurnStore.Operation("journey","entry","MESSAGE","{}","user"),"",StorefrontScenario.BOTTOMS).orElseThrow();
            assertThat(result.reply().actions()).extracting(a->a.label()).containsExactly(
                "搭历史衣服100","搭历史衣服99","搭历史衣服98","搭照片里的上衣","单独挑条裤子","其他／重新描述");
        }
        verifyNoInteractions(planner);verify(candidates,never()).searchWithSemanticQuery(any(),anyString(),anyList());
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints={0,1,2})
    void categoryEntryContinuesOnlyTheChosenLane(int index)throws Exception {
        var anchor=retainedAnchor("TOP");var photo=photoForClarification("TOP");
        var own=mock(StorefrontOwnClothesService.class);service.setOwnClothes(own);
        when(own.recommendConfirmedReference(eq("user"),eq(photo),anyString(),anyString(),any())).thenReturn(
            new com.example.ykdsummer.localchat.LocalChatWorkflowActionService.Result(true,"ok",new com.example.ykdsummer.bot.service.ILinkReply.Text("照片搭配"),200));
        var companions=mock(FashionExternalCompanionRecommendationService.class);service.setCompanions(companions);
        when(companions.qualifiedPool(anyString(),anyString(),any(),anyInt(),anySet(),any(),anyList())).thenReturn(new FashionExternalCompanionRecommendationResult("b",anchor,"BOTTOM",null,"",List.of(),0,0));
        try(var scope=RecommendationPreferenceContext.open("user","journey","entry")) {
            var result=service.handle(new StorefrontTurnStore.Operation("journey","entry","MESSAGE","{}","user"),"",StorefrontScenario.BOTTOMS).orElseThrow();
            verify(candidates,never()).searchWithSemanticQuery(any(),anyString(),anyList());
            service.button(new StorefrontTurnStore.Operation("journey","answer","WORKFLOW","{}","user"),result.reply().actions().get(index).id());
        }
        if(index==0) {
            verify(companions).qualifiedPool(eq("user"),eq("BOTTOM"),any(),eq(24),anySet(),any(),anyList());
            verifyNoInteractions(own);verify(candidates,never()).searchWithSemanticQuery(any(),anyString(),anyList());
            assertThat(state.get().anchorCode()).isEqualTo("kept");
        } else if(index==1) {
            verify(own).recommendConfirmedReference(eq("user"),eq(photo),eq("answer"),anyString(),any());
            verifyNoInteractions(companions);verify(candidates,never()).searchWithSemanticQuery(any(),anyString(),anyList());
        } else {
            verify(candidates).searchWithSemanticQuery(any(),anyString(),anyList());verifyNoInteractions(own,companions);
            assertThat(state.get().anchorCode()).isEmpty();
        }
        verifyNoInteractions(planner);
    }
    @Test void confirmedPhotoNextBatchKeepsPhotoLaneAndFiltersWithoutAskingAgain()throws Exception {
        var photo=photoForClarification("TOP");var own=mock(StorefrontOwnClothesService.class);service.setOwnClothes(own);
        when(own.recommendConfirmedReference(eq("user"),eq(photo),anyString(),anyString(),any())).thenReturn(
            new com.example.ykdsummer.localchat.LocalChatWorkflowActionService.Result(true,"ok",new com.example.ykdsummer.bot.service.ILinkReply.Text("照片搭配"),200));
        try(var scope=RecommendationPreferenceContext.open("user","journey","entry")) {
            var question=service.handle(new StorefrontTurnStore.Operation("journey","entry","MESSAGE","{}","user"),"",StorefrontScenario.BOTTOMS).orElseThrow();
            service.button(new StorefrontTurnStore.Operation("journey","answer","WORKFLOW","{}","user"),question.reply().actions().getFirst().id());
        }
        when(turns.timeline("journey")).thenReturn(List.of(json.readTree("{\"attachments\":[{\"selectionAction\":{\"type\":\"TEMPORARY_EXTERNAL_CANDIDATE\"}}]}")));
        decision("NEXT_BATCH","{\"category\":\"BOTTOM\",\"fit\":\"LOOSE\"}",",\"anchorIntent\":\"EXPLICIT\",\"queryUpdateMode\":\"REFINE\",\"proposalQueryPatch\":{\"fit\":\"LOOSE\"}");
        assertThat(run("再换一批，宽松一点")).isNull();
        assertThat(state.get().query().fit()).isEqualTo("RELAXED");assertThat(state.get().proposals()).isEmpty();
        verify(candidates,never()).searchWithSemanticQuery(any(),anyString(),anyList());
    }
    @Test void independentEmptyResultsDoNotFallBackToAnOlderPhotoBatchOnNextRequest()throws Exception {
        photoForClarification("TOP");
        var own=mock(StorefrontOwnClothesService.class);service.setOwnClothes(own);
        when(turns.timeline("journey")).thenReturn(List.of(json.readTree("{\"attachments\":[{\"selectionAction\":{\"type\":\"TEMPORARY_EXTERNAL_CANDIDATE\"}}]}")));
        var empty=mock(FashionDatasetSearchResult.class);when(empty.candidates()).thenReturn(List.of());
        when(candidates.searchWithSemanticQuery(any(),anyString(),anyList())).thenReturn(empty);
        decision("SEARCH","{\"category\":\"BOTTOM\"}",",\"anchorIntent\":\"INDEPENDENT\",\"anchorEvidence\":\"单独挑\"");
        run("单独挑条裤子");
        clearInvocations(candidates);
        decision("NEXT_BATCH","{}",",\"anchorIntent\":\"EXPLICIT\"");
        assertThat(run("再换一批").reply().text()).doesNotContain("想搭哪件");
        assertThat(state.get().asked()).contains("ANCHOR_LANE:INDEPENDENT");
        verify(candidates,atLeastOnce()).searchWithSemanticQuery(any(),anyString(),anyList());
        verifyNoInteractions(own);
    }
    @Test void explicitNamedCatalogNextBatchDoesNotAskTheSameQuestionAgain()throws Exception {
        var anchor=retainedAnchor("TOP");var companion=mock(FashionExternalCompanionRecommendationService.class);service.setCompanions(companion);
        when(companion.qualifiedPool(anyString(),anyString(),any(),anyInt(),anySet(),any(),anyList())).thenReturn(new FashionExternalCompanionRecommendationResult("b",anchor,"BOTTOM",null,"",List.of(),0,0));
        decision("COMPANION_SEARCH","{\"category\":\"BOTTOM\"}",",\"anchorIntent\":\"EXPLICIT\",\"anchorEvidence\":\"保留衣服\",\"anchorCandidateId\":\"kept\"");
        run("搭保留衣服，找条裤子");
        decision("NEXT_BATCH","{}",",\"anchorIntent\":\"EXPLICIT\"");
        assertThat(run("再换一批").reply().text()).doesNotContain("想搭哪件");
        verify(companion,times(2)).qualifiedPool(eq("user"),eq("BOTTOM"),any(),eq(24),anySet(),any(),anyList());
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"UNSPECIFIED","EXPLICIT"})
    void previousIndependentChoiceDoesNotAuthorizeAnOrdinaryNewRequestMisroutedAsNextBatch(String intent)throws Exception {
        retainedAnchor("BOTTOM");
        decision("SEARCH","{\"category\":\"TOP\"}",",\"anchorIntent\":\"INDEPENDENT\",\"anchorEvidence\":\"单独挑\"");
        run("单独挑件上衣");
        decision("NEXT_BATCH","{\"category\":\"TOP\"}",",\"anchorIntent\":\""+intent+"\"");
        var result=run("帮我找一件上衣");
        assertThat(result.reply().text()).contains("想搭哪条裤子");
        assertThat(result.reply().attachments()).isEmpty();
        verify(candidates,times(1)).searchWithSemanticQuery(any(),anyString(),anyList());
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value=StorefrontScenario.class,names={"TOPS","BOTTOMS"})
    void photoOnlyEntryStillAsksBeforeSearching(StorefrontScenario scenario)throws Exception {
        photoForClarification(scenario==StorefrontScenario.TOPS?"BOTTOM":"TOP");
        when(turns.timeline("journey")).thenReturn(List.of(json.readTree("{\"attachments\":[{\"selectionAction\":{\"type\":\"TEMPORARY_EXTERNAL_CANDIDATE\"}}]}")));
        try(var scope=RecommendationPreferenceContext.open("user","journey","entry")) {
            var result=service.handle(new StorefrontTurnStore.Operation("journey","entry","MESSAGE","{}","user"),"",scenario).orElseThrow();
            assertThat(result.reply().actions()).hasSize(3);
            assertThat(result.reply().actions().getFirst().label()).startsWith("搭照片里的");
        }
        verifyNoInteractions(planner,candidates);
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"SEARCH","COMPANION_SEARCH","PHOTO_CONTINUE"})
    void photoOnlyVagueTextCannotBypassAnchorConfirmation(String action)throws Exception {
        photoForClarification("TOP");
        when(turns.timeline("journey")).thenReturn(List.of(json.readTree("{\"attachments\":[{\"selectionAction\":{\"type\":\"TEMPORARY_EXTERNAL_CANDIDATE\"}}]}")));
        decision(action,"{\"category\":\"BOTTOM\",\"fit\":\"LOOSE\"}",",\"anchorIntent\":\"EXPLICIT\",\"anchorEvidence\":\"裤子\",\"anchorReferenceId\":\"photo-ref\"");
        var result=run("找条宽松裤子");
        assertThat(result.reply().text()).contains("想搭哪件上衣");
        assertThat(result.reply().actions()).extracting(a->a.label()).containsExactly("搭照片里的上衣","单独挑条裤子","其他／重新描述");
        verify(candidates,never()).searchWithSemanticQuery(any(),anyString(),anyList());
    }
    @Test void explicitPhotoTextUsesTheExactOwnedPhotoWithoutRepeatedQuestion()throws Exception {
        var photo=photoForClarification("TOP");var own=mock(StorefrontOwnClothesService.class);service.setOwnClothes(own);
        when(own.recommendConfirmedReference(eq("user"),eq(photo),eq("version-1"),anyString(),any())).thenReturn(
            new com.example.ykdsummer.localchat.LocalChatWorkflowActionService.Result(true,"ok",new com.example.ykdsummer.bot.service.ILinkReply.Image(new byte[]{(byte)0xFF,(byte)0xD8,(byte)0xFF},"按照片上衣配裤子","裤子",1),200));
        decision("PHOTO_CONTINUE","{\"category\":\"BOTTOM\",\"fit\":\"LOOSE\"}",",\"anchorIntent\":\"EXPLICIT\",\"anchorEvidence\":\"照片里的上衣\",\"anchorReferenceId\":\"photo-ref\"");
        assertThat(run("搭照片里的上衣，找宽松裤子").reply().text()).contains("按照片上衣");
        assertThat(state.get().proposals()).isEmpty();assertThat(state.get().query().fit()).isEqualTo("RELAXED");
        verify(own).recommendConfirmedReference(eq("user"),eq(photo),eq("version-1"),contains("RELAXED"),any());
        verify(planner,times(1)).proposeGuideJson(any(com.example.ykdsummer.ai.service.JsonOutputContract.class),anyString(),anyString());
        verify(candidates,never()).searchWithSemanticQuery(any(),anyString(),anyList());
    }
    @Test void incompletePhotoPlanCannotSilentlyDelegateAnUnconfirmedAnchor()throws Exception {
        photoForClarification("TOP");
        when(turns.timeline("journey")).thenReturn(List.of(json.readTree("{\"attachments\":[{\"selectionAction\":{\"type\":\"TEMPORARY_EXTERNAL_CANDIDATE\"}}]}")));
        decision("PHOTO_CONTINUE","{}",",\"anchorIntent\":\"UNSPECIFIED\"");
        var reply=run("帮我搭一下").reply();
        assertThat(reply.text()).contains("你想保留");
        assertThat(reply.actions()).extracting(a->a.label()).containsExactly("保留照片上衣，找裤子");
        verify(candidates,never()).searchWithSemanticQuery(any(),anyString(),anyList());
    }
    @Test void incompatiblePersistedCompanionStateCannotSearchOrBuildUpperWithUpper() {
        retainedAnchor("TOP");var companions=mock(FashionExternalCompanionRecommendationService.class);service.setCompanions(companions);
        state.set(new StorefrontVisualGuideService.State("bad",new StorefrontVisualGuideService.Query("TOP","","","","","","",false,false,""),null,true,List.of(),List.of(),Set.of(),List.of(),"kept"));
        var reply=service.button(op,"VISUAL_RETRY|bad|0");
        assertThat(reply.reply().text()).contains("不配套","先确认");
        verifyNoInteractions(companions);verify(candidates,never()).searchWithSemanticQuery(any(),anyString(),anyList());
    }
    @Test void oldIncompatibleNextBatchKeepsTheRequestedSlotAndWaitsInsteadOfChangingIt()throws Exception {
        retainedAnchor("OUTERWEAR");var companions=mock(FashionExternalCompanionRecommendationService.class);service.setCompanions(companions);
        state.set(new StorefrontVisualGuideService.State("bad",new StorefrontVisualGuideService.Query("TOP","","","","","","",false,false,""),null,true,List.of(),List.of(),Set.of(),List.of(),"kept"));
        decision("NEXT_BATCH","{}","");
        assertThat(run("再挑件上衣").reply().text()).contains("上衣想搭哪条裤子");
        assertThat(state.get().proposals()).hasSize(2).first().satisfies(p->{assertThat(p.query().category()).isEqualTo("TOP");assertThat(p.dimension()).isEqualTo("ANCHOR_INDEPENDENT");});
        verifyNoInteractions(companions);verify(candidates,never()).searchWithSemanticQuery(any(),anyString(),anyList());
    }
    @Test void confirmedCatalogChoiceAllowsLaterNextBatchWithoutAskingTheSameQuestion()throws Exception {
        var anchor=retainedAnchor("TOP");photoForClarification("TOP");
        var companion=mock(FashionExternalCompanionRecommendationService.class);service.setCompanions(companion);
        when(companion.qualifiedPool(anyString(),anyString(),any(),anyInt(),anySet(),any(),anyList())).thenReturn(new FashionExternalCompanionRecommendationResult("b",anchor,"BOTTOM",null,"",List.of(),0,0));
        decision("COMPANION_SEARCH","{\"category\":\"BOTTOM\"}",",\"anchorCandidateId\":\"kept\"");
        runConfirmed("挑条裤子");
        assertThat(state.get().asked()).anyMatch(k->k.startsWith("ANCHOR_CONFIRMED:"));
        decision("NEXT_BATCH","{}",",\"anchorIntent\":\"EXPLICIT\"");
        assertThat(run("再换一批").reply().text()).doesNotContain("想搭哪件");
        verify(companion,times(2)).qualifiedPool(anyString(),anyString(),any(),anyInt(),anySet(),any(),anyList());
    }
    @Test void oldClearedPhotoReferencesRecoverFromVerifiedFactsBeforeTheVagueNextBatchQuestion()throws Exception {
        retainedAnchor("TOP");
        var folder=java.nio.file.Files.createTempDirectory("anchor-reference-test-");
        var images=new com.example.ykdsummer.ai.service.LocalImageAssetStore(folder);
        var references=new com.example.ykdsummer.ai.service.TemporaryGarmentReferenceStore();
        var photo=images.saveIncoming("user","已上传的照片",new byte[]{2,6,4},"image/png");
        var evidence=new com.example.ykdsummer.ai.service.PhotoGarmentEvidence("WHITE","TOP","UNKNOWN","SHIRT",BigDecimal.ONE,BigDecimal.ONE,List.of(),"USER_SELECTED_REGION",null,"READY","已确认","USER_CONFIRMED");
        var garment=new com.example.ykdsummer.ai.service.TemporaryGarmentImageAnalyzer.Garment("g","TOP","WHITE","STRIPED","照片里的条纹上衣","上身",BigDecimal.ONE,"UNKNOWN",BigDecimal.ZERO,evidence);
        var result=new com.example.ykdsummer.ai.service.TemporaryGarmentImageAnalyzer.Result(com.example.ykdsummer.ai.service.TemporaryGarmentImageAnalyzer.Status.GARMENTS_FOUND,com.example.ykdsummer.ai.service.TemporaryGarmentImageAnalyzer.SCHEMA_VERSION,com.example.ykdsummer.common.security.OpaqueUserKey.from("user"),"turn",photo.assetId(),photo.version(),photo.contentHash(),"",List.of(garment));
        var recognition=mock(com.example.ykdsummer.ai.service.PhotoRecognitionWorkflow.class);
        when(recognition.current("journey","user")).thenReturn(List.of(new com.example.ykdsummer.ai.service.PhotoRecognitionWorkflow.View("recognized",2,"READY","",result,"")));
        service.setPhotoRecognitions(recognition);service.setTemporaryReferences(references);service.setImageAssets(images);service.setOwnClothes(mock(StorefrontOwnClothesService.class));
        state.set(new StorefrontVisualGuideService.State("legacy",new StorefrontVisualGuideService.Query("BOTTOM","","LOOSE","","","","",false,false,""),null,true,List.of(),List.of(),Set.of(),List.of(),"kept"));
        decision("NEXT_BATCH","{}","");
        var answer=run("挑个裤子，宽松点");
        assertThat(answer.reply().actions()).extracting(a->a.label()).containsExactly("搭刚选的保留衣服","搭照片里的上衣","单独挑条裤子","其他／重新描述");
        assertThat(references.active("user",images)).hasSize(1);
        verify(recognition,times(1)).current("journey","user");
        verify(candidates,never()).searchWithSemanticQuery(any(),anyString(),anyList());
        images.deleteVersion("user",photo.assetId(),photo.version());
    }
}
