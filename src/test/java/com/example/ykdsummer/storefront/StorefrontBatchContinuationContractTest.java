package com.example.ykdsummer.storefront;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class StorefrontBatchContinuationContractTest {
    @Test void lowConfidenceNewSearchHandoffNeverAppliesToExistingOrAnchoredRequests()throws Exception{
        var d=json.readTree("{\"action\":\"SEARCH\",\"confidence\":0.82,\"searchScope\":\"SINGLE_ITEM\",\"queryUpdateMode\":\"NEW_TARGET\",\"anchorIntent\":\"INDEPENDENT\",\"query\":{\"category\":\"TOP\"}}");
        assertThat(StorefrontVisualGuideService.lowConfidenceSingleSearchCanHandoff(d,true,true,true)).isTrue();
        assertThat(StorefrontVisualGuideService.lowConfidenceSingleSearchCanHandoff(d,false,true,true)).isFalse();
        assertThat(StorefrontVisualGuideService.lowConfidenceSingleSearchCanHandoff(d,true,false,true)).isFalse();
        assertThat(StorefrontVisualGuideService.lowConfidenceSingleSearchCanHandoff(d,true,true,false)).isFalse();
        ((com.fasterxml.jackson.databind.node.ObjectNode)d).put("anchorReferenceId","ref");
        assertThat(StorefrontVisualGuideService.lowConfidenceSingleSearchCanHandoff(d,true,true,true)).isFalse();
    }
    @Test void currentSelectionCanBeExplicitWithoutOneFixedWordOrder(){
        for(String phrase:new String[]{"上衣保持刚选的这件","保留已选的上衣","刚选好的上衣不变"})
            assertThat(StorefrontVisualGuideService.scopedCurrentSelectionEvidence(phrase,"TOP")).as(phrase).isTrue();
        for(String phrase:new String[]{"找上衣","上衣可以随便换","不要保留刚选的上衣","上衣不保留刚选的这件","裤子保持刚选的这条","保留刚选的裤子配上衣"})
            assertThat(StorefrontVisualGuideService.scopedCurrentSelectionEvidence(phrase,"TOP")).as(phrase).isFalse();
    }
    final ObjectMapper json=new ObjectMapper();
    @Test void onlyAnUnchangedBatchMayRestoreTheOldSnapshot()throws Exception{
        assertThat(StorefrontVisualGuideService.batchChangesExecution(json.readTree("{\"colors\":[],\"proposalQueryPatch\":{},\"includeSeen\":false}"))).isFalse();
        for(String changed:new String[]{"{\"includeSeen\":true}","{\"colors\":[{\"requirement\":\"REQUIRED\"}]}","{\"proposalQueryPatch\":{\"shape\":{\"LENGTH\":\"FULL_LENGTH\"}}}"})
            assertThat(StorefrontVisualGuideService.batchChangesExecution(json.readTree(changed))).as(changed).isTrue();
    }
    @Test void lowConfidenceClarificationRetainsItsQuestionButSearchStillRequiresConfidence()throws Exception{
        var clarify=json.readTree("{\"action\":\"CLARIFY\",\"confidence\":0.45,\"question\":\"浅红还是红色点缀？\",\"query\":{}}");
        var search=json.readTree("{\"action\":\"SEARCH\",\"confidence\":0.45,\"query\":{}}");
        assertThat(StorefrontVisualGuideService.needsFinalConfidenceCheck(clarify)).isFalse();
        assertThat(StorefrontVisualGuideService.needsFinalConfidenceCheck(search)).isTrue();
        var incomplete=json.readTree("{\"action\":\"SEARCH\",\"confidence\":0.72,\"query\":{\"unverifiable\":\"红色点缀面积\"}}");
        assertThat(StorefrontVisualGuideService.needsFinalConfidenceCheck(incomplete)).isTrue();
        assertThat(StorefrontVisualGuideService.lowConfidencePrompt(incomplete)).contains("无法可靠核实","红色点缀面积");
    }
    @Test void invalidAccentPlanExplainsTheBoundaryWithoutInventingAColor(){
        var invalid=new IllegalArgumentException("多色同时出现必须是明确合同");
        assertThat(StorefrontVisualGuideService.invalidQueryPrompt("上衣只要少量绿色点缀",invalid)).contains("点缀的面积","不能按这个条件准确筛选");
        assertThat(StorefrontVisualGuideService.invalidQueryPrompt("上衣要绿色",invalid)).doesNotContain("点缀的面积");
    }
    @Test void seenPermissionMustQuoteCurrentPositiveAuthorizationNotANegatedSubstring()throws Exception{
        var decision=json.readTree("{\"includeSeen\":true,\"includeSeenEvidence\":\"允许看过的款式\"}");
        assertThatCode(()->StorefrontVisualGuideService.validateSeenPermission(decision,"允许看过的款式，但必须灰色或棕色长裤")).doesNotThrowAnyException();
        for(String raw:new String[]{"我只要长裤","不允许看过的款式","别允许看过的款式"})
            assertThatThrownBy(()->StorefrontVisualGuideService.validateSeenPermission(decision,raw)).hasMessageContaining("本轮明确同意");
        assertThatThrownBy(()->StorefrontVisualGuideService.validateSeenPermission(json.readTree("{\"includeSeen\":true}"),"允许看过的款式")).hasMessageContaining("逐字引用");
    }
    @Test void quoteChoiceResumesAMessageAndLetsItsOwnPhotoChecksRunInsteadOfBlockingUnrelatedPhotoState(){
        var quote=new StorefrontTurnStore.Operation("j","r","WORKFLOW","{\"actionId\":\"QUOTE_CHOOSE|source|2\"}","u");
        assertThat(StorefrontOperationWorker.resumesQuotedMessage(quote,json)).isTrue();
        for(String action:new String[]{"TRY_ON","MORE_OPTIONS","SELECT"})
            assertThat(StorefrontOperationWorker.resumesQuotedMessage(new StorefrontTurnStore.Operation("j","r","WORKFLOW","{\"actionId\":\""+action+"\"}","u"),json)).isFalse();
        assertThat(StorefrontOperationWorker.resumesQuotedMessage(new StorefrontTurnStore.Operation("j","r","WORKFLOW","broken","u"),json)).isFalse();
    }
    @Test void explicitSeenAuthorizationSurvivesRefinementButNotANewTargetOrRevocation()throws Exception{
        var query=new StorefrontVisualGuideService.Query("PANTS","","","","","","",false,false,"");
        var state=new StorefrontVisualGuideService.State("old",query,null,false,java.util.List.of(),java.util.List.of(),java.util.Set.of(),java.util.List.of()).withSeenPermission(true);
        var refine=json.readTree("{\"queryUpdateMode\":\"REFINE\",\"query\":{\"category\":\"PANTS\"},\"includeSeen\":true,\"includeSeenEvidence\":\"SAVED_TASK\"}");
        assertThatCode(()->StorefrontVisualGuideService.validateSeenPermission(refine,"颜色不限，仍要长裤",state)).doesNotThrowAnyException();
        assertThat(StorefrontVisualGuideService.seenPermission(refine,state,"颜色不限，仍要长裤")).isTrue();
        var empty=json.readTree("{\"queryUpdateMode\":\"REFINE\",\"query\":{\"category\":\"PANTS\"}}");assertThat(StorefrontVisualGuideService.seenPermission(empty,state,"颜色不限")).isTrue();
        ((com.fasterxml.jackson.databind.node.ObjectNode)refine).put("queryUpdateMode","NEW_TARGET");assertThat(StorefrontVisualGuideService.savedSeenPermission(refine,state)).isFalse();
        ((com.fasterxml.jackson.databind.node.ObjectNode)empty.path("query")).put("category","TOP");assertThat(StorefrontVisualGuideService.seenPermission(empty,state,"另找上衣")).isFalse();
        var revoke=json.readTree("{\"includeSeen\":false,\"includeSeenEvidence\":\"不要重复\",\"query\":{\"category\":\"PANTS\"}}");assertThat(StorefrontVisualGuideService.seenPermission(revoke,state,"不要重复")).isFalse();
        assertThat(state.withSeenPermission(false).asked()).doesNotContain("ALLOW_SEEN");
    }
    @Test void savedSeenPermissionCannotMoveToAnotherPhoto()throws Exception{
        var query=new StorefrontVisualGuideService.Query("TOP","","","","","","",false,false,"");
        var state=new StorefrontVisualGuideService.State("old",query,null,false,java.util.List.of(),java.util.List.of(),
            java.util.Set.of("PHOTO_WAIT:photo-a","ALLOW_SEEN"),java.util.List.of());
        var saved=json.readTree("{\"includeSeen\":true,\"includeSeenEvidence\":\"SAVED_TASK\",\"queryUpdateMode\":\"REFINE\",\"query\":{\"category\":\"TOP\"}}");
        assertThatCode(()->StorefrontVisualGuideService.validateSeenPermission(saved,"换一批",StorefrontVisualGuideService.photoSeenPermissionSource(state,"photo-a"))).doesNotThrowAnyException();
        var other=StorefrontVisualGuideService.photoSeenPermissionSource(state,"photo-b");
        assertThat(other.asked()).doesNotContain("ALLOW_SEEN");
        assertThatThrownBy(()->StorefrontVisualGuideService.validateSeenPermission(saved,"换一批",other)).hasMessageContaining("本轮明确同意");
        var explicit=json.readTree("{\"includeSeen\":true,\"includeSeenEvidence\":\"可以包含看过的\",\"query\":{\"category\":\"TOP\"}}");
        assertThatCode(()->StorefrontVisualGuideService.validateSeenPermission(explicit,"可以包含看过的上衣",other)).doesNotThrowAnyException();
    }
}
