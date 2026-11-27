package com.example.ykdsummer.fashion.application;
import java.util.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class FashionCandidateDiversityTest {
    @Test void variedColorsGetAChanceWithoutChangingCandidateIdentity(){var pool=new ArrayList<com.example.ykdsummer.fashion.domain.FashionExternalCandidate>();for(int i=0;i<10;i++)pool.add(StylingRecommendationServiceTest.item("black"+i,"BLACK"));pool.add(StylingRecommendationServiceTest.item("gray","GRAY"));pool.add(StylingRecommendationServiceTest.item("brown","BROWN"));var out=FashionCandidateDiversity.choose(pool,new ObjectMapper().createObjectNode(),"STRIPED",6);assertThat(out).hasSize(6);assertThat(out.stream().map(c->c.colorPrimary()).distinct().count()).isGreaterThan(1);assertThat(pool).containsAll(out);}
    @Test void explicitColorKeepsTheAuthoritativeOrder(){var pool=List.of(StylingRecommendationServiceTest.item("a","BLACK"),StylingRecommendationServiceTest.item("b","BLACK"),StylingRecommendationServiceTest.item("c","GRAY"));var constraints=new ObjectMapper().createObjectNode();constraints.putObject("query").put("color","BLACK").put("pattern","SOLID");assertThat(FashionCandidateDiversity.choose(pool,constraints,"STRIPED",3)).isEqualTo(pool);}
}
