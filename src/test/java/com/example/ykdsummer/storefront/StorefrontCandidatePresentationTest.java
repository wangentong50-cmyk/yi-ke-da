package com.example.ykdsummer.storefront;

import com.example.ykdsummer.fashion.application.*;
import com.example.ykdsummer.fashion.domain.*;
import com.example.ykdsummer.ai.model.AiArtifact.SelectionAction;
import com.example.ykdsummer.localchat.LocalChatController.AttachmentView;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class StorefrontCandidatePresentationTest {
    @Test void restoresApprovedApproximateMatchBeforeTheFinalCatalogGateAndRechecksSavedSnapshots() {
        var jdbc=new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:presentation-"+UUID.randomUUID()+";DB_CLOSE_DELAY=-1","sa",""));
        jdbc.execute("create table storefront_journeys(id varchar(80),scoped_user_id varchar(80))");
        jdbc.execute("create table fashion_visual_guide_state(journey_id varchar(80),state_json varchar(2000))");
        jdbc.update("insert into storefront_journeys values('journey','user')");
        jdbc.update("insert into fashion_visual_guide_state values('journey','{\"query\":{\"category\":\"TOP\",\"color\":\"MINT_GREEN\"}}')");
        var candidate=new FashionExternalCandidate("candidate","绿色上衣","TOP","T_SHIRT","","GREEN",List.of(),List.of(),List.of(),List.of(),"","",0,"look",1,1,1d,"asset",1,"image/png","","hash",List.of(),Map.of(),Map.of());
        var match=new FashionColorMatch("APPROXIMATE","MINT_GREEN","GREEN","CATALOG_LABEL_ESTIMATE",18d,"实际主色绿色","test");
        var catalog=mock(FashionDatasetCandidateService.class);when(catalog.findByCandidateCode("candidate")).thenReturn(Optional.of(candidate));
        when(catalog.colorEligible(any())).thenAnswer(call->"APPROXIMATE".equals(((FashionExternalCandidate)call.getArgument(0)).colorMatch().mode()));
        var selections=new FashionExternalSelectionStore();selections.openRecommendation("user","batch","",List.of(new FashionExternalSelectionStore.RecommendationOption(1,"candidate",match)));
        var service=new StorefrontCandidatePresentation(jdbc,catalog,selections,null,null);
        var attachment=new AttachmentView("绿色上衣","image/png","data:image/png;base64,AQ==",1,SelectionAction.catalogCandidate("batch","candidate",1));
        var captured=service.capture("journey","request",attachment);
        assertThat(captured.candidateSnapshot().colorMatch()).isEqualTo(match);
        assertThat(service.capture("journey","request",captured)).isEqualTo(captured);
        verify(catalog,times(2)).colorEligible(argThat(c->c.colorMatch().equals(match)));
    }
}
