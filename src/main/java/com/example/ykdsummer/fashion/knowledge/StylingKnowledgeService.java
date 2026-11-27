package com.example.ykdsummer.fashion.knowledge;

import com.example.ykdsummer.fashion.config.FashionSemanticProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.qdrant.client.QdrantClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.*;
import org.springframework.ai.vectorstore.qdrant.QdrantVectorStore;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.io.ClassPathResource;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Service;

/** Separate public index. No customer IDs/preferences are written into this collection. */
@Service
@ConditionalOnProperty(name={"app.persistence.enabled","app.fashion.semantic.enabled","app.fashion.knowledge.enabled"},havingValue="true")
public class StylingKnowledgeService {
    public record Evidence(String ruleId,String title,String source,String corpusHash,double score,String advice) {}
    public record Rejected(String ruleId,String reason) {}
    public record Retrieval(String status,String collection,String corpusHash,List<Evidence> evidence,long elapsedMs,List<Rejected> rejected) {
        public Retrieval(String status,String collection,String corpusHash,List<Evidence> evidence,long elapsedMs){this(status,collection,corpusHash,evidence,elapsedMs,List.of());}
        public static Retrieval disabled(){return new Retrieval("DISABLED","","",List.of(),0);}
    }
    private final StylingKnowledgeCorpus corpus;
    private final QdrantClient client;
    private final VectorStore store;
    private final String collection;
    private final ThreadPoolTaskExecutor executor;
    private volatile boolean ready;
    private volatile long retryAfter;
    private final Map<String,Cached> cache=new LinkedHashMap<>(16,.75f,true);
    private record Cached(long expires,Retrieval result){}
    @org.springframework.beans.factory.annotation.Autowired
    public StylingKnowledgeService(QdrantClient client,@Qualifier("fashionEmbeddingModel") EmbeddingModel embedding,
            FashionSemanticProperties settings,ObjectMapper json,@Qualifier("fashionSemanticExecutor") ThreadPoolTaskExecutor executor)throws java.io.IOException {
        this.client=client;this.executor=executor;
        try(var in=new ClassPathResource("fashion/knowledge/styling-knowledge.md").getInputStream()){
            corpus=new StylingKnowledgeCorpus(new String(in.readAllBytes(),StandardCharsets.UTF_8),json);
        }
        collection=corpus.collection(settings.getEmbeddingModel(),settings.getEmbeddingDimensions());
        store=QdrantVectorStore.builder(client,embedding).collectionName(collection).initializeSchema(true).build();
    }
    /** Visible for isolated retrieval tests without a real provider. */
    StylingKnowledgeService(StylingKnowledgeCorpus corpus,VectorStore store){this.corpus=corpus;this.store=store;this.client=null;this.executor=null;this.collection=corpus.collection("test",8);ready=true;}
    @EventListener(ApplicationReadyEvent.class)
    public void warm(){executor.execute(()->{try{initialize();}catch(RuntimeException unavailable){/* fail open; next attempt is bounded by cooldown */}});}
    public synchronized void initialize(){
        if(ready)return;
        if(System.currentTimeMillis()<retryAfter)throw new IllegalStateException("Knowledge index cooling down");
        try{
            if(store instanceof QdrantVectorStore q)q.afterPropertiesSet();
            var docs=corpus.documents();
            // Immutable name includes document content, embedding model/dimension and parser policy.
            if(client.countAsync(collection,Duration.ofSeconds(10)).get(10,TimeUnit.SECONDS)!=docs.size()){
                for(int n=0;n<docs.size();n+=8)store.add(docs.subList(n,Math.min(n+8,docs.size())));
                if(client.countAsync(collection,Duration.ofSeconds(10)).get(10,TimeUnit.SECONDS)!=docs.size())throw new IllegalStateException("Knowledge index incomplete");
            }
            ready=true;
        }catch(Exception failed){retryAfter=System.currentTimeMillis()+60_000;throw new IllegalStateException("Knowledge index unavailable",failed);}
    }
    public Retrieval retrieve(String query,String target,String occasion){
        return retrieve(query,target,occasion,StylingKnowledgeCorpus.Context.none());
    }
    public Retrieval retrieve(String query,String target,String occasion,StylingKnowledgeCorpus.Context applicability){
        long start=System.nanoTime();
        if(query==null || query.isBlank() || query.length()>2400 || !Set.of("TOP","BOTTOM","OUTERWEAR").contains(target))
            return result("NOT_APPLICABLE",List.of(),start);
        String scene=occasion==null?"":occasion;
        String key=StylingKnowledgeCorpus.digest(corpus.hash()+"|"+target+"|"+scene+"|"+query+"|"+applicability.anchorCategory()+"|"+new TreeMap<>(applicability.anchorFacts()));
        synchronized(cache){var hit=cache.get(key);if(hit!=null&&hit.expires()>System.currentTimeMillis())return result("CACHE_HIT",hit.result().evidence(),start,hit.result().rejected());}
        try{
            initialize();
            var hits=store.similaritySearch(SearchRequest.builder().query(query).topK(22).similarityThreshold(.25)
                .filterExpression("scope == 'PUBLIC_STYLING_KNOWLEDGE' && corpusHash == '"+corpus.hash()+"'").build());
            var byId=new HashMap<String,StylingKnowledgeCorpus.Rule>();corpus.rules().forEach(r->byId.put(r.id(),r));
            var evidence=new ArrayList<Evidence>();var used=new HashSet<String>();var rejected=new ArrayList<Rejected>();
            for(var hit:hits){
                var rule=byId.get(String.valueOf(hit.getMetadata().get("ruleId")));
                double score=hit.getScore()==null?0:hit.getScore();
                if(rule==null || !corpus.hash().equals(hit.getMetadata().get("corpusHash"))
                    || !"PUBLIC_STYLING_KNOWLEDGE".equals(hit.getMetadata().get("scope"))
                    || !StylingKnowledgeCorpus.POLICY.equals(hit.getMetadata().get("policyVersion"))
                    || !Double.isFinite(score) || score<.25 || !used.add(rule.id()))continue;
                String reason=rule.rejection(target,scene,applicability);
                if(!reason.isBlank()){rejected.add(new Rejected(rule.id(),reason));continue;}
                // Read advice from the reviewed local manifest, never from mutable external payload text.
                evidence.add(new Evidence(rule.id(),rule.title(),rule.source(),corpus.hash(),score,rule.text()));
                if(evidence.size()>3)evidence.removeLast();
            }
            var result=result(evidence.isEmpty()?"NO_APPLICABLE_EVIDENCE":"RETRIEVED",List.copyOf(evidence),start,List.copyOf(rejected));
            synchronized(cache){cache.put(key,new Cached(System.currentTimeMillis()+300_000,result));while(cache.size()>128)cache.remove(cache.keySet().iterator().next());}
            return result;
        }catch(RuntimeException unavailable){return result("UNAVAILABLE",List.of(),start);}
    }
    /** Only curated, applicable rule metadata may expand a product query; vector payload text is never used. */
    public List<String> retrievalHints(Retrieval retrieval){
        if(retrieval==null||!corpus.hash().equals(retrieval.corpusHash()))return List.of();
        var rules=new HashMap<String,StylingKnowledgeCorpus.Rule>();
        corpus.rules().forEach(rule->rules.put(rule.id(),rule));
        var hints=new LinkedHashSet<String>();
        for(var evidence:retrieval.evidence()){
            if(!corpus.hash().equals(evidence.corpusHash()))continue;
            var rule=rules.get(evidence.ruleId());
            if(rule!=null&&!rule.retrievalHint().isBlank())hints.add(rule.retrievalHint());
            if(hints.size()>=2)break;
        }
        return List.copyOf(hints);
    }
    private Retrieval result(String status,List<Evidence> evidence,long start){return new Retrieval(status,collection,corpus.hash(),evidence,(System.nanoTime()-start)/1_000_000);}
    private Retrieval result(String status,List<Evidence> evidence,long start,List<Rejected> rejected){return new Retrieval(status,collection,corpus.hash(),evidence,(System.nanoTime()-start)/1_000_000,rejected);}
    public StylingKnowledgeCorpus corpus(){return corpus;}
}
