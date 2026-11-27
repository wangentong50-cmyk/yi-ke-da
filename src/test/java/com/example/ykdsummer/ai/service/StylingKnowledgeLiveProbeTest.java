package com.example.ykdsummer.ai.service;

import com.example.ykdsummer.ai.orchestration.*;
import com.example.ykdsummer.ai.orchestration.AgentExpertContract.*;
import com.example.ykdsummer.fashion.application.*;
import com.example.ykdsummer.fashion.config.FashionSemanticProperties;
import com.example.ykdsummer.fashion.knowledge.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.qdrant.client.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.ai.document.MetadataMode;
import org.springframework.ai.openai.*;
import org.springframework.ai.openai.api.OpenAiApi;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import static org.assertj.core.api.Assertions.*;

/** Real isolated public knowledge + identical actual catalog pools; no customer photo or profile writes. */
@EnabledIfEnvironmentVariable(named="STYLING_KNOWLEDGE_LIVE",matches="true")
class StylingKnowledgeLiveProbeTest {
    @Test void pairedKnowledgeRankingForThreeScenarios() throws Exception {
        var settings=new Properties();
        for(String name:List.of("src/main/resources/application.properties","src/main/resources/application-local.properties","application-local.properties"))
            if(Files.exists(Path.of(name)))try(var reader=Files.newBufferedReader(Path.of(name))){settings.load(reader);}
        var json=new ObjectMapper().findAndRegisterModules();
        var jdbc=new JdbcTemplate(new DriverManagerDataSource(setting(settings,"app.persistence.jdbc-url"),setting(settings,"app.persistence.username"),setting(settings,"app.persistence.password")));
        var qsettings=new FashionSemanticProperties();
        qsettings.setEmbeddingModel(setting(settings,"app.fashion.semantic.embedding-model"));
        qsettings.setEmbeddingDimensions(Integer.parseInt(setting(settings,"app.fashion.semantic.embedding-dimensions")));
        var builder=QdrantGrpcClient.newBuilder(setting(settings,"app.fashion.semantic.qdrant-host"),Integer.parseInt(setting(settings,"app.fashion.semantic.qdrant-port")),Boolean.parseBoolean(setting(settings,"app.fashion.semantic.qdrant-tls")));
        String qkey=setting(settings,"app.fashion.semantic.qdrant-api-key");if(!qkey.isBlank())builder.withApiKey(qkey);
        var embeddingApi=OpenAiApi.builder().baseUrl(setting(settings,"app.fashion.semantic.embedding-base-url")).apiKey(setting(settings,"app.fashion.semantic.embedding-api-key")).embeddingsPath("/embeddings").build();
        var embedding=new OpenAiEmbeddingModel(embeddingApi,MetadataMode.NONE,OpenAiEmbeddingOptions.builder().model(qsettings.getEmbeddingModel()).dimensions(qsettings.getEmbeddingDimensions()).encodingFormat("float").build());
        var chatApi=OpenAiApi.builder().baseUrl(setting(settings,"spring.ai.openai.base-url")).apiKey(setting(settings,"spring.ai.openai.api-key")).completionsPath("/chat/completions").build();
        var chat=OpenAiChatModel.builder().openAiApi(chatApi).defaultOptions(OpenAiChatOptions.builder().model(setting(settings,"app.ai.model")).reasoningEffort("none").maxTokens(4096).store(false).build()).build();
        var planner=new LlmToolRoutePlanner(chat,json,Duration.ofSeconds(60));planner.setPlanningReasoningEffort("none");
        String owner="knowledge-probe:"+UUID.randomUUID(),journey=UUID.randomUUID().toString();
        var journal=new FashionDecisionEvidenceStore(jdbc,json);var coordinator=new AgentExpertCoordinator(planner,json);coordinator.setJournal(journal);coordinator.configure(Mode.LLM_CHILDREN,true,Set.of(owner));
        var catalog=jdbc.query("""
            SELECT CONCAT('DATASET-',l.reference_code,'-',g.item_index) code,
                COALESCE(NULLIF(g.cutout_asset_id,''),l.image_asset_id) asset,
                IF(COALESCE(g.cutout_asset_id,'')='',l.image_asset_version,g.cutout_asset_version) version,
                l.sha256,g.category_code,g.color_primary,g.fit_code,g.pattern_code,g.style_tags_json,g.sub_category_code
            FROM fashion_reference_garments g JOIN fashion_reference_looks l ON l.id=g.reference_look_id
            WHERE l.reference_status='ACTIVE' AND g.category_code IN ('TOP','BOTTOM') ORDER BY g.id
            """,(rs,n)->new Candidate(rs.getString("code"),rs.getString("asset"),rs.getInt("version"),rs.getString("sha256"),rs.getString("category_code"),Map.of(
                "color",rs.getString("color_primary"),"fit",rs.getString("fit_code"),"pattern",rs.getString("pattern_code"),"style",rs.getString("style_tags_json"),"subCategory",rs.getString("sub_category_code"))));
        var rows=new ArrayList<Map<String,Object>>();
        try(var client=new QdrantClient(builder.build())){
            var kb=new StylingKnowledgeService(client,embedding,qsettings,json,null);kb.initialize();
            assertThat(kb.corpus().rules()).hasSize(22);
            var top=catalog.stream().filter(c->c.category().equals("TOP")&&Set.of("BLACK","NAVY").contains(c.visualFacts().get("color"))).findFirst().orElseThrow();
            var bottom=catalog.stream().filter(c->c.category().equals("BOTTOM")&&Set.of("BLACK","BEIGE").contains(c.visualFacts().get("color"))).findFirst().orElseThrow();
            for(String scene:List.of("DAILY","COMMUTE"))for(int scenario=0;scenario<3;scenario++){
                final int caseIndex=scenario;String target=scenario==0?"BOTTOM":"TOP";Candidate anchor=scenario==0?top:scenario==1?bottom:null;
                var excluded=catalog.stream().filter(c->c.category().equals(target)).limit(3).map(Candidate::candidateId).collect(java.util.stream.Collectors.toSet());
                var pool=catalog.stream().filter(c->c.category().equals(target)&&!excluded.contains(c.candidateId()))
                    .filter(c->!c.visualFacts().get("subCategory").equals("POLO") || caseIndex!=2 || !Set.of("WHITE","OFF_WHITE","BEIGE").contains(c.visualFacts().get("color")))
                    .limit(18).toList();assertThat(pool.size()).isGreaterThanOrEqualTo(6);
                var constraints=new LinkedHashMap<String,Object>();constraints.put("query",Map.of("category",target,"occasion",scene));
                constraints.put("allowRelaxation",false);
                constraints.put("preferences",scenario==2?List.of(Map.of("scopeType","CATEGORY","scopeCode","POLO","dimension","COLOR","value","WHITE","polarity","NEGATIVE")):List.of());
                var retrieval=kb.retrieve("搭配穿搭经验，目标"+target+"场景"+scene+"，保留衣物"+(anchor==null?"无":json.writeValueAsString(anchor.visualFacts())),target,scene,
                    anchor==null?StylingKnowledgeCorpus.Context.none():new StylingKnowledgeCorpus.Context(anchor.category(),anchor.visualFacts()));
                assertThat(retrieval.evidence()).isNotEmpty();
                var pair=new ArrayList<Map<String,Object>>();
                for(boolean rag:List.of(false,true)){
                    String request="case-"+scenario+"-"+scene+"-"+rag;
                    var data=new LinkedHashMap<>(constraints);data.put("knowledgeEvidence",rag?retrieval.evidence():List.of());
                    try(var scope=RecommendationPreferenceContext.open(owner,journey,request);
                        var budget=AgentExecutionBudgetHolder.open(new AgentExecutionBudget(8,8).limitDeadline(Instant.now().plusSeconds(160)))){
                        var intent=new Intent(anchor==null?"SEARCH":"COMPANION_SEARCH","EXTERNAL_CANDIDATE",target,json.valueToTree(data),Set.of(Capability.STYLIST));
                        var req=coordinator.request(owner,request,"ISOLATED_PROBE",intent,pool,anchor,excluded,6);
                        long start=System.nanoTime();var result=coordinator.evaluate(req);
                        assertThat(result.candidateIds()).containsExactlyInAnyOrderElementsOf(pool.stream().map(Candidate::candidateId).toList());
                        assertThat(result.modelCalls()).isPositive().isLessThanOrEqualTo(4);
                        assertThat(result.status()).isIn("PASS","REVISION_LIMIT","NO_PROGRESS","ABSTAIN","NEED_INFO","INVALID_OUTPUT","MODEL_UNAVAILABLE");
                        assertThat(result.candidateIds().subList(0,6)).doesNotContainAnyElementsOf(excluded);
                        if(!"PASS".equals(result.status()))assertThat(result.candidateIds()).containsExactlyElementsOf(pool.stream().map(Candidate::candidateId).toList());
                        pair.add(Map.of("rag",rag,"status",result.status(),"modelCalls",result.modelCalls(),"elapsedMs",(System.nanoTime()-start)/1_000_000,
                            "inputHash",result.inputHash(),"selected",result.candidateIds().subList(0,6),"expertRunId",result.runId()));
                    }
                }
                var row=new LinkedHashMap<String,Object>();row.put("scenario",scenario==0?"KEEP_TOP_REPLACE_BOTTOM":scenario==1?"KEEP_BOTTOM_REPLACE_TOP":"MEMBER_NEGATIVE_REFRESH");
                row.put("scene",scene);row.put("retained",anchor==null?Map.of():anchor);row.put("pool",pool);row.put("excludedShown",excluded);row.put("knowledge",retrieval);row.put("paired",pair);
                row.put("orderChanged",!pair.get(0).get("selected").equals(pair.get(1).get("selected")));row.put("humanQualityReviewed",false);rows.add(row);
                Files.writeString(Path.of("target/knowledge-paired-live.json"),json.writerWithDefaultPrettyPrinter().writeValueAsString(Map.of("corpusHash",kb.corpus().hash(),"caseCount",rows.size(),"cases",rows,"limitations","Same eligible catalog pool; independent human aesthetic labels unavailable; no statistical quality lift claim.")));
                System.out.println("KNOWLEDGE_PAIR_CONTRACT_PASS "+scene+" "+scenario);
            }
            assertThat(rows.stream().flatMap(r->((java.util.List<java.util.Map<String,Object>>)r.get("paired")).stream()).filter(p->Boolean.TRUE.equals(p.get("rag"))&&"PASS".equals(p.get("status"))).count()).isGreaterThanOrEqualTo(3);
        }finally{planner.shutdown();}
    }
    private static String setting(Properties settings,String key){
        return resolve(settings,settings.getProperty(key,""),new HashSet<>(Set.of(key)),0);
    }
    private static String resolve(Properties settings,String raw,Set<String> trail,int depth){
        if(depth>32)throw new IllegalArgumentException("Configuration nesting exceeded");
        var pattern=java.util.regex.Pattern.compile("\\$\\{([^{}]*)}");
        while(raw.contains("${")){
            var match=pattern.matcher(raw);String before=raw;
            raw=match.replaceAll(m->{String expression=m.group(1);int colon=expression.indexOf(':');
                String name=colon<0?expression:expression.substring(0,colon),fallback=colon<0?"":expression.substring(colon+1);
                if(trail.contains(name))throw new IllegalArgumentException("Configuration cycle");
                var nested=new HashSet<>(trail);nested.add(name);
                return java.util.regex.Matcher.quoteReplacement(resolve(settings,System.getenv().getOrDefault(name,settings.getProperty(name,fallback)),nested,depth+1));});
            if(raw.equals(before))throw new IllegalArgumentException("Unresolved configuration");
        }return raw;
    }
}
