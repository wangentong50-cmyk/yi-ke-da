package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.ai.orchestration.AgentExpertContract.*;
import com.example.ykdsummer.ai.service.AgentExpertCoordinator;
import com.example.ykdsummer.fashion.domain.FashionExternalCandidate;
import com.example.ykdsummer.fashion.knowledge.StylingKnowledgeCorpus;
import com.example.ykdsummer.fashion.knowledge.StylingKnowledgeService;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** Shared advisory stage after authoritative retrieval for catalog and uploaded garments. */
@Service
public final class StylingRecommendationService {
    private final ObjectMapper json;
    private final StylingKnowledgeService knowledge;
    private final AgentExpertCoordinator experts;
    private final FashionDecisionEvidenceStore journal;
    @Value("${app.fashion.knowledge.pre-retrieval-enabled:true}")
    private boolean preRetrievalEnabled=true;

    @Autowired
    public StylingRecommendationService(ObjectMapper json, ObjectProvider<StylingKnowledgeService> knowledge,
            ObjectProvider<AgentExpertCoordinator> experts, ObjectProvider<FashionDecisionEvidenceStore> journal) {
        this(json, knowledge.getIfAvailable(), experts.getIfAvailable(), journal.getIfAvailable());
    }
    public StylingRecommendationService(ObjectMapper json, StylingKnowledgeService knowledge,
            AgentExpertCoordinator experts, FashionDecisionEvidenceStore journal) {
        this.json=json; this.knowledge=knowledge; this.experts=experts; this.journal=journal;
    }

    /** A second, advisory product query. The original query and all hard filters remain unchanged. */
    public String supplementalProductQuery(String original, String target, String occasion,
            JsonNode constraints, Candidate retained) {
        if(!preRetrievalEnabled||knowledge==null||retained==null||original==null||original.isBlank()||original.length()>1400)
            return "";
        var evidence=retrieveKnowledge(target,occasion,constraints,retained);
        var hints=knowledge.retrievalHints(evidence);
        return hints.isEmpty()?"":original+"；穿搭参考方向："+String.join("；",hints);
    }

    private StylingKnowledgeService.Retrieval retrieveKnowledge(String target,String occasion,
            JsonNode constraints,Candidate retained) {
        if(knowledge==null)return StylingKnowledgeService.Retrieval.disabled();
        // This exact query is reused after retrieval, so the knowledge service cache avoids a second provider call.
        String query=json.valueToTree(Map.of("target",constraints.path("query"),
                "retained",retained==null?Map.of():retained.visualFacts())).toString();
        var context=retained==null?StylingKnowledgeCorpus.Context.none():
                new StylingKnowledgeCorpus.Context(retained.category(),retained.visualFacts());
        return knowledge.retrieve(query,targetFamily(target),occasion==null?"":occasion,context);
    }

    public List<FashionExternalCandidate> rank(String owner, String requestId, String source,
            String target, String occasion, JsonNode constraints, Candidate retained,
            List<FashionExternalCandidate> pool, List<FashionExternalCandidate> preferred,
            Set<String> excluded, Set<Capability> requestedRoles, int count) {
        var scope=RecommendationPreferenceContext.current();
        if(scope!=null&&!scope.userId().equals(owner))throw new IllegalArgumentException("Styling owner mismatch");
        if(!AgentExpertEvidence.verifiable(pool)||pool.stream().anyMatch(c->excluded.contains(c.candidateCode())))
            throw new IllegalArgumentException("Unverified styling pool");
        var ids=pool.stream().map(FashionExternalCandidate::candidateCode).collect(java.util.stream.Collectors.toSet());
        if(preferred.stream().anyMatch(c->!ids.contains(c.candidateCode())))throw new IllegalArgumentException("Styling fallback outside pool");
        List<FashionExternalCandidate> fallback=preferred.stream().limit(count).toList();
        if(journal!=null)journal.record("RECOMMENDATION_CONTEXT",Map.of("source",source,"targetSlot",target,
            "occasion",occasion==null?"":occasion,"weather",constraints.path("weather"),
            "withoutWeather",constraints.path("withoutWeather").asBoolean(),"query",constraints.path("query"),
            "anchorPresent",retained!=null,"preferenceCount",constraints.path("preferences").size()),0,0);
        var evidence=StylingKnowledgeService.Retrieval.disabled();
        if(knowledge!=null&&!pool.isEmpty()) {
            // Public index stores reviewed rules only; the query carries no account or asset identity.
            evidence=retrieveKnowledge(target,occasion,constraints,retained);
        }
        ObjectNode frozen=constraints.isObject()?((ObjectNode)constraints).deepCopy():json.createObjectNode();
        frozen.set("allowedApproximateColors",json.valueToTree(pool.stream().filter(FashionExternalCandidate::approximateColor)
            .map(c->Map.of("candidateId",c.candidateCode(),"match",c.colorMatch())).toList()));
        var grounded=new ArrayList<>(evidence.evidence());
        do {
            frozen.set("knowledgeEvidence",json.valueToTree(grounded));
            if(frozen.toString().length()<=7800||grounded.isEmpty())break;
            grounded.removeLast();
        }while(true);
        Set<Capability> roles=new LinkedHashSet<>(requestedRoles);
        if(retained!=null||!grounded.isEmpty())roles.add(Capability.STYLIST);
        if(journal!=null)journal.record("KNOWLEDGE_RETRIEVAL",Map.ofEntries(
            Map.entry("status",evidence.status()),Map.entry("collection",evidence.collection()),
            Map.entry("corpusHash",evidence.corpusHash()),Map.entry("evidence",grounded),
            Map.entry("rejected",evidence.rejected()),Map.entry("applicabilityPolicy",com.example.ykdsummer.fashion.knowledge.StylingKnowledgeCorpus.POLICY),
            Map.entry("rankingRequested",!grounded.isEmpty()),Map.entry("source",source),
            Map.entry("scope","PUBLIC_ADVISORY"),Map.entry("priority","AFTER_EXPLICIT_QUERY_ANCHOR_PREFERENCES_WEATHER")),
            evidence.elapsedMs(),grounded.size());
        if(experts==null||pool.isEmpty()||frozen.toString().length()>7800)return FashionCandidateDiversity.choose(java.util.stream.Stream.concat(fallback.stream(),pool.stream().filter(c->fallback.stream().noneMatch(f->f.candidateCode().equals(c.candidateCode())))).toList(),frozen,retained==null?"":String.valueOf(retained.visualFacts().getOrDefault("pattern","")),count);
        // Only a backend-established journey scope can admit a storefront request to the local canary.
        String origin=scope!=null&&!scope.journeyId().isBlank()&&!scope.requestId().isBlank()
                &&scope.requestId().equals(requestId)?"STOREFRONT":"GATEWAY";
        var intent=new Intent(retained==null?"SEARCH":"COMPANION_SEARCH",source,target,frozen,roles);
        var request=experts.request(owner,requestId,origin,intent,pool.stream().map(AgentExpertEvidence::fact).toList(),
                retained,excluded,count);
        var result=experts.evaluate(request);
        var ranked=result!=null&&"PASS".equals(result.status())?AgentExpertEvidence.reorder(pool,result.candidateIds()):fallback;
        // Match types come from backend evidence. Experts may compare allowed near-color candidates,
        // but cannot promote them to exact or displace sufficient exact matches with a near-only list.
        return FashionCandidateDiversity.choose(ranked,frozen,retained==null?"":String.valueOf(retained.visualFacts().getOrDefault("pattern","")),count);
    }
    private static String targetFamily(String target) {
        for(String family:List.of("TOP","BOTTOM","OUTERWEAR"))
            if(com.example.ykdsummer.fashion.domain.WardrobeSearchCriteria.categories(family).contains(target))return family;
        return "PANTS".equals(target)?"BOTTOM":target;
    }
}
