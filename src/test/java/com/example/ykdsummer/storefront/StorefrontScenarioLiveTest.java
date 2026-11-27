package com.example.ykdsummer.storefront;

import com.example.ykdsummer.ai.service.*;
import com.example.ykdsummer.fashion.application.*;
import com.example.ykdsummer.fashion.domain.*;
import com.fasterxml.jackson.databind.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.ai.openai.*;
import org.springframework.ai.openai.api.OpenAiApi;
import org.springframework.test.util.ReflectionTestUtils;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

/** Actual text model -> actual guide -> actual buttons; all writes/media providers are fixtures. */
@EnabledIfEnvironmentVariable(named="FASHION_SCENARIOS_LIVE",matches="true")
class StorefrontScenarioLiveTest {
    record Scenario(String id,String kind,String anchor,String message,String category,
                    Map<String,String> fields,String answer) {}
    static List<Scenario> scenarios() {
        var cases=new ArrayList<Scenario>();
        String[][] shopping={
            {"白色POLO衫","POLO","WHITE"},{"黑色T恤","T_SHIRT","BLACK"},
            {"蓝色衬衫","SHIRT","BLUE"},{"酒红色毛衣","KNITWEAR","BURGUNDY"},
            {"樱花粉无帽卫衣","SWEATSHIRT","CHERRY_BLOSSOM_PINK"},{"青色夹克","JACKET","CYAN"},
            {"灰色休闲裤","CASUAL_PANTS","GRAY"},{"藏蓝色西裤","TROUSERS","NAVY"},
            {"蓝色牛仔裤","JEANS","BLUE"},{"黑色工装裤","CARGO_PANTS","BLACK"},
            {"白色短裤","SHORTS","WHITE"},{"粉色裙子","SKIRT","PINK"},
            {"米色大衣","COAT","BEIGE"},{"黑色羽绒服","DOWN_JACKET","BLACK"},
            {"蓝色牛仔夹克","DENIM_JACKET","BLUE"},{"紫色连衣裙","DRESS","PURPLE"}
        };
        for(int i=0;i<shopping.length;i++) {
            var s=shopping[i];cases.add(new Scenario("buy-"+i,"BUY","","我要买一件"+s[0]+"，先单独挑。",s[1],Map.of("color",s[2]),""));
        }
        for(String anchor:List.of("TOP","BOTTOM","OUTERWEAR")) {
            String target=anchor.equals("BOTTOM")?"TOP":"BOTTOM";
            String item=target.equals("TOP")?"上衣":"裤子";
            int variant=0;
            for(String message:List.of("给我挑个"+item+"吧","想再看看"+item,"来个"+item+"，宽松的，不要灰色","帮我选个"+item+"，通勤穿")) {
                String answer=List.of("BUTTON_CATALOG","BUTTON_PHOTO","BUTTON_INDEPENDENT").get(variant++%3);
                cases.add(new Scenario("vague-"+cases.size(),"AMBIGUOUS",anchor,message,target,Map.of(),answer));
            }
        }
        for(String answer:List.of("搭刚选的那件","搭照片里的那件","单独挑就好","搭照片里的，黑色宽松的","搭刚选的那件，换成白色","单独挑，不要灰色"))
            cases.add(new Scenario("answer-"+cases.size(),"ANSWER","TOP","挑条裤子吧","BOTTOM",Map.of(),answer));
        for(String anchor:List.of("TOP","BOTTOM")) {
            String target=anchor.equals("TOP")?"BOTTOM":"TOP",item=target.equals("TOP")?"上衣":"裤子";
            for(String message:List.of("单独挑个"+item,"不用搭配，我想买个"+item,"这次单独买"+item))
                cases.add(new Scenario("independent-"+cases.size(),"INDEPENDENT",anchor,message,target,Map.of(),""));
        }
        cases.add(new Scenario("buy-alternatives","BUY","","POLO或者衬衫都可以，通勤穿，别的上衣不要","TOP",Map.of("occasion","COMMUTE"),""));
        cases.add(new Scenario("physical-property","UNVERIFIABLE","","找一件纯棉、不扎人的衬衫","SHIRT",Map.of(),""));
        for(String text:List.of("把选好的这套试穿到我身上","选第二件","先别试穿，只看选中的衣服"))
            cases.add(new Scenario("handoff-"+cases.size(),"HANDOFF","",text,"",Map.of(),""));
        return cases;
    }
    @Test void actualTextToWorkflowMatrix()throws Exception {
        var json=new ObjectMapper().findAndRegisterModules();
        var api=OpenAiApi.builder().baseUrl(System.getenv("SCENARIO_TEXT_BASE"))
            .apiKey(System.getenv("SCENARIO_TEXT_KEY")).completionsPath("/chat/completions").build();
        var model=OpenAiChatModel.builder().openAiApi(api).defaultOptions(OpenAiChatOptions.builder()
            .model(System.getenv("SCENARIO_TEXT_MODEL")).store(false).build()).build();
        var real=new LlmToolRoutePlanner(model,json,Duration.ofSeconds(45));
        ReflectionTestUtils.invokeMethod(real,"setPlanningReasoningEffort",System.getenv().getOrDefault("SCENARIO_TEXT_REASONING",""));
        ReflectionTestUtils.invokeMethod(real,"setJsonMode",System.getenv().getOrDefault("SCENARIO_TEXT_JSON_MODE","JSON_OBJECT"));
        int concurrency=Integer.parseInt(System.getenv().getOrDefault("SCENARIO_CONCURRENCY","1"));
        var pool=Executors.newFixedThreadPool(Math.max(1,Math.min(4,concurrency)));var results=Collections.synchronizedList(new ArrayList<Map<String,Object>>());
        String filter=System.getenv().getOrDefault("SCENARIO_CASE_FILTER","");
        var cases=scenarios().stream().filter(c->filter.isBlank()||c.id().matches(filter)).toList();
        try {
            var futures=new ArrayList<Future<?>>();
            for(var c:cases)futures.add(pool.submit(()->{
                long start=System.nanoTime();var trace=new ArrayList<Map<String,Object>>();var errors=new ArrayList<String>();
                try{execute(c,real,trace);}catch(Throwable failure){errors.add(failure.getClass().getSimpleName()+": "+String.valueOf(failure.getMessage()));}
                results.add(Map.of("id",c.id(),"kind",c.kind(),"input",c.message(),"answer",c.answer(),"passed",errors.isEmpty(),"errors",errors,
                    "elapsedMs",(System.nanoTime()-start)/1_000_000,"trace",trace));
                synchronized(json) {try{writeReport(json,results);}catch(Exception failure){throw new RuntimeException(failure);}}
                System.out.println("SCENARIO "+c.id()+" "+(errors.isEmpty()?"PASS":"FAIL"));
            }));
            for(var future:futures)future.get();
        } finally {pool.shutdownNow();ReflectionTestUtils.invokeMethod(real,"shutdown");writeReport(json,results);}
        assertThat(results).hasSize(cases.size());
        assertThat(results.stream().filter(r->!Boolean.TRUE.equals(r.get("passed"))).map(r->r.get("id")).toList())
            .as("See target/storefront-scenarios-live.json; actual workflow contracts, not human quality labels").isEmpty();
    }
    static void writeReport(ObjectMapper json,List<Map<String,Object>> results)throws Exception {
        List<Map<String,Object>> snapshot; synchronized(results){snapshot=new ArrayList<>(results);}
        snapshot.sort(Comparator.comparing(r->r.get("id").toString()));
        json.writerWithDefaultPrettyPrinter().writeValue(Path.of("target/storefront-scenarios-live.json").toFile(),Map.of(
            "model",System.getenv().getOrDefault("SCENARIO_TEXT_MODEL",""),"source","ENGINEERED_WORKFLOW_CONTRACT",
            "humanGold",false,"mediaProviders","MOCKED","customerStateWrites",0,"total",snapshot.size(),
            "passed",snapshot.stream().filter(r->Boolean.TRUE.equals(r.get("passed"))).count(),"cases",snapshot));
    }
    static void execute(Scenario c,LlmToolRoutePlanner real,List<Map<String,Object>> trace)throws Exception {
        var f=new StorefrontVisualGuideServiceTest();f.setup();
        when(f.planner.proposeGuideJson(any(JsonOutputContract.class),anyString(),anyString())).thenAnswer(a->{
            var result=real.proposeGuideJson(a.getArgument(0),a.getArgument(1),a.getArgument(2));
            trace.add(Map.of("stage","MODEL","contract",a.getArgument(0).toString(),"proposal",result.orElse(f.json.createObjectNode()),
                "usage",real.lastGuideUsage(),"jsonOutcome",real.lastJsonFailure()));return result;});
        when(f.candidates.searchWithSemanticQuery(any(),anyString(),anyList())).thenAnswer(a->{
            trace.add(Map.of("stage","SEARCH","query",f.state.get()==null?Map.of():f.state.get().query()));
            return new FashionDatasetSearchResult(List.of(),"","",0,0,0,0,0,0,false);});
        if(!c.anchor().isBlank()) {
            var retained=f.retainedAnchor(c.anchor());f.photoForClarification(c.anchor());
            var companions=mock(FashionExternalCompanionRecommendationService.class);f.service.setCompanions(companions);
            when(companions.qualifiedPool(anyString(),anyString(),any(),anyInt(),anySet(),any(),anyList())).thenAnswer(a->{
                trace.add(Map.of("stage","COMPANION","target",a.getArgument(1),"anchor",retained.candidateCode()));
                return new FashionExternalCompanionRecommendationResult("batch",retained,a.getArgument(1),null,"",List.of(),0,0);});
            var own=mock(StorefrontOwnClothesService.class);f.service.setOwnClothes(own);
            when(own.recommendConfirmedReference(anyString(),any(),anyString(),anyString())).thenAnswer(a->{
                trace.add(Map.of("stage","PHOTO","query",a.getArgument(3)));
                return new com.example.ykdsummer.localchat.LocalChatWorkflowActionService.Result(true,"ok",
                    new com.example.ykdsummer.bot.service.ILinkReply.Text("已按照片找搭配"),200);});
            f.state.set(new StorefrontVisualGuideService.State("previous",new StorefrontVisualGuideService.Query(
                c.category(),"","","","","","DAILY",false,false,""),null,true,List.of(),List.of(),Set.of(),List.of(),"kept"));
        }
        var result=f.run(c.message());recordResult(f,result,trace);
        switch(c.kind()) {
            case "BUY","INDEPENDENT" -> {
                assertThat(trace).anyMatch(r->"SEARCH".equals(r.get("stage")));
                assertThat(f.state.get().query().category()).isEqualTo(c.category());
                assertThat(f.state.get().anchorCode()).isEmpty();
                var q=f.json.valueToTree(f.state.get().query());
                for(var e:c.fields().entrySet())assertThat(q.path(e.getKey()).asText()).as(e.getKey()).isEqualTo(e.getValue());
                if(c.id().equals("buy-alternatives"))assertThat(f.state.get().query().categories()).containsExactlyInAnyOrder("POLO","SHIRT");
            }
            case "UNVERIFIABLE" -> {
                assertThat(result).isNotNull();assertThat(result.reply().text()).contains("无法");
                assertThat(trace).noneMatch(r->Set.of("SEARCH","COMPANION","PHOTO").contains(r.get("stage")));
                assertThat(result.reply().actions()).isNotEmpty();
            }
            case "HANDOFF" -> assertThat(trace).noneMatch(r->Set.of("SEARCH","COMPANION","PHOTO").contains(r.get("stage")));
            case "AMBIGUOUS","ANSWER" -> {
                assertThat(result).isNotNull();assertThat(result.reply().actions()).hasSize(3);
                assertThat(f.state.get().proposals()).extracting(p->p.dimension()).containsExactly("ANCHOR_CATALOG","ANCHOR_PHOTO","ANCHOR_INDEPENDENT");
                assertThat(trace).noneMatch(r->Set.of("SEARCH","COMPANION","PHOTO").contains(r.get("stage")));
                String dimension;
                if(c.kind().equals("AMBIGUOUS")) {
                    int index=switch(c.answer()){case "BUTTON_CATALOG"->0;case "BUTTON_PHOTO"->1;default->2;};
                    result=press(f,result.reply().actions().get(index).id());
                    dimension=switch(index){case 0->"COMPANION";case 1->"PHOTO";default->"SEARCH";};
                }else {
                    result=f.run(c.answer());dimension=c.answer().contains("照片")?"PHOTO":c.answer().contains("单独")?"SEARCH":"COMPANION";
                }
                recordResult(f,result,trace);assertThat(trace).anyMatch(r->dimension.equals(r.get("stage")));
                assertThat(f.state.get().query().category()).isEqualTo(c.category());
                if(c.message().contains("不要灰色")||c.answer().contains("不要灰色"))assertThat(f.state.get().query().excluded()).containsEntry("COLOR",List.of("GRAY"));
                if(c.message().contains("宽松")||c.answer().contains("宽松"))assertThat(f.state.get().query().fit()).isEqualTo("LOOSE");
                if(c.message().contains("通勤"))assertThat(f.state.get().query().occasion()).isEqualTo("COMMUTE");
                if(c.answer().contains("黑色"))assertThat(f.state.get().query().color()).isEqualTo("BLACK");
                if(c.answer().contains("白色"))assertThat(f.state.get().query().color()).isEqualTo("WHITE");
            }
            default -> throw new IllegalArgumentException(c.kind());
        }
        verify(f.memory,never()).transition(any(),any(),any(),any(),any(),any(),any());
    }
    static StorefrontVisualGuideService.Result press(StorefrontVisualGuideServiceTest f,String id) {
        try(var scope=RecommendationPreferenceContext.open("user","journey","next")) {
            return f.service.button(new StorefrontTurnStore.Operation("journey","next","WORKFLOW","{}","user"),id);
        }
    }
    static void recordResult(StorefrontVisualGuideServiceTest f,StorefrontVisualGuideService.Result result,List<Map<String,Object>> trace) {
        trace.add(Map.of("stage","RESULT","text",result==null?"HANDOFF":result.reply().text(),"buttons",result==null?List.of():result.reply().actions(),
            "state",f.state.get()==null?Map.of():f.state.get()));
    }
}
