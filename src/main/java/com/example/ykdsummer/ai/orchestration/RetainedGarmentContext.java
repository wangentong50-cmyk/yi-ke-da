package com.example.ykdsummer.ai.orchestration;

import com.example.ykdsummer.ai.service.LlmToolRoutePlanner;
import com.example.ykdsummer.fashion.application.FashionSelectedOutfitStore;
import com.example.ykdsummer.fashion.application.RecommendationPreferenceContext;
import com.example.ykdsummer.fashion.domain.FashionExternalCandidate;
import java.util.List;

/** Request-owned, versioned selected garments; independent of mutable candidate-page ranks. */
public final class RetainedGarmentContext implements AutoCloseable {
    public static final class Snapshot {
        private final String user, journey, request;
        private final List<FashionExternalCandidate> garments;
        private FashionSelectedOutfitStore.Option assembled;
        private Snapshot(String user, String journey, String request, List<FashionExternalCandidate> garments) {
            this.user=user;this.journey=journey;this.request=request;this.garments=List.copyOf(garments);
        }
        public String user(){return user;} public String journey(){return journey;} public String request(){return request;}
        public List<FashionExternalCandidate> garments(){return garments;}
        public FashionSelectedOutfitStore.Option assembled(){return assembled;}
    }
    private static final ThreadLocal<Snapshot> CURRENT=new ThreadLocal<>();
    private final Snapshot previous;
    private RetainedGarmentContext(Snapshot snapshot){previous=CURRENT.get();CURRENT.set(snapshot);}
    public static RetainedGarmentContext open(String user,String journey,String request,List<FashionExternalCandidate> garments){
        return new RetainedGarmentContext(new Snapshot(user,journey,request,garments==null?List.of():garments));
    }
    public static Snapshot current(){
        var snapshot=CURRENT.get();var scope=RecommendationPreferenceContext.current();
        return snapshot!=null&&scope!=null&&snapshot.user.equals(scope.userId())&&snapshot.journey.equals(scope.journeyId())
                &&snapshot.request.equals(scope.requestId())?snapshot:null;
    }
    public static boolean available(){var s=current();return s!=null&&!s.garments.isEmpty()&&QuotedImageContext.current()==null;}
    public static com.fasterxml.jackson.databind.JsonNode bindOriginal(com.fasterxml.jackson.databind.JsonNode proposal){
        var s=current();if(!available()||s==null||!"ROUTE".equals(proposal.path("decision").asText())||!"EXTERNAL_CANDIDATE".equals(proposal.path("source").asText())||proposal.path("generateImage").asBoolean())return proposal;
        var tools=proposal.path("tools");if(tools.size()!=1||!tools.path(0).asText().equals("recommend_external_companion_garments"))return proposal;
        var refs=proposal.path("references");if(refs.size()!=1||!refs.path(0).path("type").asText().equals("EXTERNAL_CANDIDATE"))return proposal;
        var r=refs.path(0);var ref=new LlmToolRoutePlanner.Reference("EXTERNAL_CANDIDATE",r.path("id").asText(),r.path("assetId").asText(),r.path("version").asInt());
        if(!matches(s.user(),ref))return proposal;
        var g=s.garments.stream().filter(c->c.candidateCode().equals(ref.id())).findFirst().orElseThrow();
        String role=com.example.ykdsummer.fashion.domain.FashionAttributeCatalog.sameCategoryFamily(g.categoryCode(),"BOTTOM")?"BOTTOM":com.example.ykdsummer.fashion.domain.FashionAttributeCatalog.sameCategoryFamily(g.categoryCode(),"OUTERWEAR")?"OUTERWEAR":"TOP";
        PipelineDiagnostics.record("CONFIRMED_CATALOG_ORIGIN_BOUND",java.util.Map.of("reference",ref.id(),"origin","CATALOG","role",role));
        return com.example.ykdsummer.fashion.domain.FashionPreservedGarment.bindConfirmed(proposal,role,"CATALOG",ref.id());
    }
    public static boolean matches(String user,LlmToolRoutePlanner.Reference ref){
        var s=current();return s!=null&&s.user.equals(user)&&s.garments.stream().anyMatch(g->g.candidateCode().equals(ref.id())
                &&g.imageAssetId().equals(ref.assetId())&&g.imageAssetVersion()==ref.version());
    }
    public static void bind(FashionSelectedOutfitStore.Option outfit){
        var snapshot=current();if(snapshot==null)throw new IllegalArgumentException("已选衣物会话已变化");snapshot.assembled=outfit;
    }
    @Override public void close(){if(previous==null)CURRENT.remove();else CURRENT.set(previous);}
}
