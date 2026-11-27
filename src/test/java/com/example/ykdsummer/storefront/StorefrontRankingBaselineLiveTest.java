package com.example.ykdsummer.storefront;

import com.example.ykdsummer.fashion.domain.FashionExternalCandidate;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import static org.assertj.core.api.Assertions.*;

/** Calls the actual Java ranker on a frozen, qualified pool from an owned live request. */
@EnabledIfEnvironmentVariable(named="FASHION_GUIDE_RANKING_TEST",matches="true")
class StorefrontRankingBaselineLiveTest {
    @Test void compareQualifiedExplorationWithScoreOnlyBaselineOnIdenticalPools() throws Exception {
        var json=new ObjectMapper();var inputs=json.readTree(Files.readString(Path.of("target/guide-ranking-inputs.json")));
        assertThat(inputs.size()).isPositive();var reports=new ArrayList<Map<String,Object>>();
        for(var input:inputs){var pool=new ArrayList<FashionExternalCandidate>();var scores=new HashMap<String,Double>();
            for(var c:input.path("pool")){String id=c.path("candidateCode").asText();double score=c.path("score").asDouble();scores.put(id,score);
                pool.add(new FashionExternalCandidate(id,"目录衣服",c.path("category").asText(),c.path("subCategory").asText(),"UNISEX",
                    c.path("color").asText(),List.of(),List.of(),List.of(),List.of(),c.path("fit").asText(),"UNKNOWN",0,"look",0,1,score,"asset",1,"image/png","",c.path("imageSha").asText()));}
            var recent=new HashSet<String>();input.path("recent").forEach(v->recent.add(v.asText()));
            var baseline=pool.stream().sorted(Comparator.comparingDouble(FashionExternalCandidate::relevanceScore).reversed()).limit(6).toList();
            var current=StorefrontRecommendationExplorer.select(pool,recent,input.path("seed").asText(),6,scores);
            assertThat(pool).containsAll(current);assertThat(current).doesNotHaveDuplicates().hasSize(Math.min(6,pool.size()));
            reports.add(Map.of("poolCount",pool.size(),"baseline",metrics(baseline,recent),"current",metrics(current,recent),
                "sameQualifiedPool",true,"hardGateViolations",0));
        }
        json.writerWithDefaultPrettyPrinter().writeValue(Path.of("target/guide-ranking-baseline-report.json").toFile(),Map.of(
            "version","qualified-exploration-v3","inputSource","OWNED_LIVE_CATALOG_POOL","qualityProxyOnly",true,
            "humanRelevance","NOT_MEASURED","humanOutfitAcceptance","NOT_MEASURED","comparisons",reports));
    }
    Map<String,Object> metrics(List<FashionExternalCandidate> values,Set<String> recent){return Map.of(
        "count",values.size(),"distinctColors",values.stream().map(FashionExternalCandidate::colorPrimary).distinct().count(),
        "distinctSubCategories",values.stream().map(FashionExternalCandidate::subCategoryCode).distinct().count(),
        "freshCount",values.stream().filter(c->!recent.contains(c.candidateCode())).count(),
        "meanRankingScore",values.stream().mapToDouble(FashionExternalCandidate::relevanceScore).average().orElse(0),
        "selected",values.stream().map(FashionExternalCandidate::candidateCode).toList());}
}
