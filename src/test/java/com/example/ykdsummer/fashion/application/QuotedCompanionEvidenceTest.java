package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.ai.model.*;
import com.example.ykdsummer.ai.service.LlmToolRoutePlanner;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class QuotedCompanionEvidenceTest {
    final LlmToolRoutePlanner.Plan plan=new LlmToolRoutePlanner.Plan(LlmToolRoutePlanner.Decision.ROUTE,List.of("resolve_quoted_garments","search_quoted_companions"),"","SEARCH_QUOTED_COMPANION_GARMENT","REPLACE_GARMENT",Set.of(),List.of(),"EXTERNAL_CANDIDATE","BOTTOM",LlmToolRoutePlanner.Constraints.empty(),List.of(),false,1);
    final List<ToolExecutionEvidence> proof=List.of(ToolExecutionEvidence.retrievalCompleted("search_quoted_companions","FOUND",3),ToolExecutionEvidence.sourceVerified("search_quoted_companions","EXTERNAL_CANDIDATE",6));
    @Test void readingQuoteAndFindingNewOptionsDoesNotClaimAConfirmedSelection(){
        var checked=new FashionResponseEvidenceGuard().evaluate("user","保留这件蓝上衣，找黑裤子","保留蓝上衣，找到三套搭配。",List.of(AiArtifact.transientImage(new byte[]{1,2,3},"搭配")),proof,plan);
        assertThat(checked.missingEvidence()).isEmpty();assertThat(checked.requiresRepair()).isFalse();
    }
    @Test void nonemptySearchStillRequiresRealImages(){
        var checked=new FashionResponseEvidenceGuard().evaluate("user","帮这件上衣找裤子","找到三套搭配。",List.of(),proof,plan);assertThat(checked.requiresRepair()).isTrue();
    }
}
