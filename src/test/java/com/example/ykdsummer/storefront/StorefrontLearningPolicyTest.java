package com.example.ykdsummer.storefront;

import com.example.ykdsummer.fashion.domain.FashionExternalCandidate;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class StorefrontLearningPolicyTest {
    final ObjectMapper json=new ObjectMapper();
    FashionExternalCandidate item(String id,String category,String color) {
        return new FashionExternalCandidate(id,"衣服",category,category,"UNISEX",color,List.of(),List.of(),List.of(),List.of(),
            "REGULAR","SOLID",0,"look",0,1,.7,"asset",1,"image/png","","sha");
    }
    StorefrontLearningStore.Event event(String id,String journey,String candidate,String kind,boolean saved,boolean active) throws Exception {
        return new StorefrontLearningStore.Event(id,journey,candidate,kind,"LIKE".equals(kind)?"EXPLICIT":"WEAK",saved,active,
            json.readTree("{\"category\":\"OUTERWEAR\",\"subCategory\":\"OUTERWEAR\",\"color\":\"BLACK\",\"fit\":\"REGULAR\"}"),"2026-10-03T00:00:00Z");
    }
    @Test void weakSelectionStaysInThisJourneyAndCategoryAndNeverBlocksAnything() throws Exception {
        var e=event("e","j1","c1","SELECT",false,true);
        assertThat(StorefrontLearningStore.score(item("c2","OUTERWEAR","BLACK"),List.of(e),"j1")).isPositive().isLessThan(.08);
        assertThat(StorefrontLearningStore.score(item("c2","TOP","BLACK"),List.of(e),"j1")).isZero();
        assertThat(StorefrontLearningStore.score(item("c2","OUTERWEAR","BLACK"),List.of(e),"j2")).isZero();
    }
    @Test void repeatedViewsDoNotAccumulateAndTryOnDoesNotMeanSatisfaction() throws Exception {
        var e=event("e","j","c","VIEW",false,true);
        var events=new ArrayList<>(Collections.nCopies(100,e));
        var c=item("other","OUTERWEAR","BLACK");
        assertThat(StorefrontLearningStore.score(c,events,"j")).isEqualTo(StorefrontLearningStore.score(c,List.of(e),"j"));
        assertThat(StorefrontLearningStore.score(c,List.of(event("t","j","c","TRY_ON",false,true)),"j")).isZero();
    }
    @Test void explicitLikeIsAnItemFactNotAnAttributePreferenceAndIsRetractable() throws Exception {
        var like=event("e","old","c","LIKE",true,true);
        assertThat(StorefrontLearningStore.score(item("c","OUTERWEAR","BLACK"),List.of(like),"new")).isEqualTo(.05);
        assertThat(StorefrontLearningStore.score(item("other","OUTERWEAR","BLACK"),List.of(like),"new")).isZero();
        assertThat(StorefrontLearningStore.score(item("c","OUTERWEAR","BLACK"),List.of(event("e","old","c","LIKE",true,false)),"new")).isZero();
        assertThat(StorefrontLearningStore.score(item("c","OUTERWEAR","BLACK"),List.of(event("e","old","c","LIKE",false,true)),"new")).isZero();
    }
    @Test void combinedWeakEvidenceHasABoundedContribution() throws Exception {
        var events=new ArrayList<StorefrontLearningStore.Event>();
        for(int n=0;n<100;n++)events.add(event("e"+n,"j","c"+n,"SELECT",false,true));
        assertThat(StorefrontLearningStore.score(item("x","OUTERWEAR","BLACK"),events,"j")).isEqualTo(.08);
    }
    @Test void unknownAttributesDoNotBecomeSharedTasteEvidence() throws Exception {
        var e=new StorefrontLearningStore.Event("e","j","c","SELECT","WEAK",false,true,
            json.readTree("{\"subCategory\":\"OUTERWEAR\",\"color\":\"UNKNOWN\",\"fit\":\"UNKNOWN\"}"),"2026-10-03T00:00:00Z");
        var c=new FashionExternalCandidate("x","衣服","OUTERWEAR","OUTERWEAR","UNISEX","UNKNOWN",List.of(),List.of(),List.of(),List.of(),
            "UNKNOWN","UNKNOWN",0,"look",0,1,.7,"asset",1,"image/png","","sha");
        assertThat(StorefrontLearningStore.score(c,List.of(e),"j")).isZero();
    }
    @Test void diagnosticsDoNotExposePromptsCredentialsPhotosOrResults() throws Exception {
        var facts=StorefrontJourneyInsightsController.safeFacts(json.readTree("{\"taskId\":\"t\",\"state\":\"FAILED\",\"prompt\":\"private\",\"apiKey\":\"secret\",\"resultAssetId\":\"private-result\",\"sourceAssetId\":\"private-photo\",\"query\":{\"message\":\"private\"}}"));
        assertThat(facts).containsOnlyKeys("taskId","state");
    }
}
