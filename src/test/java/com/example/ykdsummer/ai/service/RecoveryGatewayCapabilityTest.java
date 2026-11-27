package com.example.ykdsummer.ai.service;

import com.example.ykdsummer.ai.config.AiProperties;
import com.example.ykdsummer.ai.orchestration.*;
import com.example.ykdsummer.ai.tool.WeatherTools;
import com.example.ykdsummer.ai.tool.ToolArtifactCollector;
import com.example.ykdsummer.ai.model.*;
import com.example.ykdsummer.fashion.application.*;
import com.example.ykdsummer.fashion.domain.*;
import com.example.ykdsummer.weather.WeatherService;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import com.sun.net.httpserver.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.model.*;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.openai.*;
import org.springframework.ai.openai.api.OpenAiApi;
import org.springframework.ai.tool.*;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.metadata.ToolMetadata;
import org.springframework.core.env.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Production gateway + Spring AI's actual tool loop. Live cases use a real provider after one injected fault.
 * Business callbacks return an isolated fixed catalog receipt; no customer DB, images or account writes. */
class RecoveryGatewayCapabilityTest {
    static final ObjectMapper JSON=new ObjectMapper();
    static final Path OUT=Path.of(System.getProperty("recovery.capability.out","target/recovery-capability-20261026"));
    static final String RAW="帮我找一条长裤，本次对话都不要黑色。";
    static final String RESULT="隔离测试目录：灰色长裤 TEST-PANTS-001，长度FULL_LENGTH；未选黑色；没有执行试穿或写入。";
    static final String SEARCH="search_fashion_products",WEATHER="get_current_weather";
    static ObjectNode plan(String tool,boolean wrongCategory){
        String category=wrongCategory?"TOP":"PANTS";
        var color=new ColorConstraint("PANTS","BLACK",ColorConstraint.Operation.EXCLUDE,ColorConstraint.Strength.HARD,ColorConstraint.MatchScope.FAMILY,ColorConstraint.Coverage.SIGNIFICANT_COLORS,ColorConstraint.Lifetime.JOURNEY,"本次对话都不要黑色",ColorConstraint.Requirement.REQUIRED,true);
        var slot=new FashionGarmentRequirement(wrongCategory?"TOP":"BOTTOM",category,"长裤",wrongCategory?List.of():List.of(new FashionQueryPredicate(FashionQueryPredicate.Attribute.LENGTH,FashionQueryPredicate.Polarity.INCLUDE,"FULL_LENGTH",FashionQueryPredicate.Strength.HARD,"长裤")));
        var n=JSON.createObjectNode().put("decision","ROUTE").put("intent",System.getProperty("recovery.capability.intent","SEARCH_EXTERNAL_PANTS")).put("action","SEARCH_EXTERNAL_CANDIDATES").put("source","EXTERNAL_CANDIDATE").put("targetSlot","BOTTOM").put("generateImage",false).put("confidence",.99).put("question","");
        n.putArray("tools").add(tool);n.putArray("capabilityPackages");n.putArray("references");n.putArray("experts");
        n.set("constraints",JSON.valueToTree(new LlmToolRoutePlanner.Constraints(category,Set.of("长裤"),Set.of(),List.of(color),List.of(slot))));
        n.putArray("steps").addObject().put("id","s1").put("operation","查找符合条件的长裤").put("tool",tool).putArray("dependsOn");return n;
    }
    static Object sample(JsonNode s){
        if(s.has("enum")){var value=s.path("enum").get(0);return value.isIntegralNumber()?value.intValue():value.asText();}
        return switch(s.path("type").asText()){
            case "object"->{var m=new LinkedHashMap<String,Object>();s.path("properties").properties().forEach(e->m.put(e.getKey(),sample(e.getValue())));yield m;}
            case "array"->List.of();case "boolean"->false;case "integer"->1;case "number"->.99;default->"";};
    }
    static String response(String text,JsonNode calls){
        var n=JSON.createObjectNode().put("id","isolated-recovery").put("object","chat.completion").put("created",1).put("model","isolated-probe");
        var c=n.putArray("choices").addObject().put("index",0).put("finish_reason",calls==null?"stop":"tool_calls");
        var m=c.putObject("message").put("role","assistant").put("content",text);if(calls!=null)m.set("tool_calls",calls);
        n.putObject("usage").put("prompt_tokens",1).put("completion_tokens",1).put("total_tokens",2);return n.toString();
    }
    static ArrayNode toolCall(String tool,Object args){var a=JSON.createArrayNode();a.addObject().put("id",UUID.randomUUID().toString()).put("type","function").putObject("function").put("name",tool).put("arguments",JSON.valueToTree(args).toString());return a;}
    static Map<String,Object> goodArgs(){return Map.of("sourceScope","EXTERNAL_CANDIDATE","categoryCode","PANTS","color","","lengthCode","FULL_LENGTH","limit",2);}

    static final class Probe implements AutoCloseable {
        final String fault;final boolean live;final HttpServer server;final ExecutorService executor=Executors.newCachedThreadPool();
        final List<Map<String,Object>> traffic=new CopyOnWriteArrayList<>(),events=new CopyOnWriteArrayList<>();
        final List<JsonNode> executed=new CopyOnWriteArrayList<>();final AtomicInteger routes=new AtomicInteger(),mains=new AtomicInteger(),upstreamCalls=new AtomicInteger();
        final AtomicInteger weatherCalls=new AtomicInteger();final AgentExecutionBudget budget=new AgentExecutionBudget(8,8).limitDeadline(Instant.now().plusSeconds(150));
        final ToolArtifactCollector artifacts=new ToolArtifactCollector();
        final String base,key,model;final HttpClient http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
        final AiProperties properties=new AiProperties();final BoundedToolCallingManager manager;
        final OpenAiChatModel transport;final LlmToolRoutePlanner planner;final SpringAiChatCompletionsGateway gateway;
        Probe(String fault,boolean live) throws Exception {
            this.fault=fault;this.live=live;
            var environment=new StandardEnvironment();var values=new Properties();
            for(String name:List.of("src/main/resources/application.properties","src/main/resources/application-local.properties","application-local.properties")){
                var p=Path.of(name);if(Files.exists(p))try(var r=Files.newBufferedReader(p,StandardCharsets.UTF_8)){values.load(r);}
            }
            environment.getPropertySources().addLast(new PropertiesPropertySource("local-probe",values));
            base=live?environment.getRequiredProperty("spring.ai.openai.base-url"):"";key=live?environment.getRequiredProperty("spring.ai.openai.api-key"):"";
            model=live?environment.getProperty("app.ai.model","deepseek-flash"):"isolated-probe";
            properties.setModel(model);properties.setReasoningEffort("none");properties.setMaxAgentRounds(8);properties.setMaxCompletionTokens(1200);
            server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);server.setExecutor(executor);server.createContext("/chat/completions",this::handle);server.start();
            manager=new BoundedToolCallingManager(ToolCallingManager.builder().build(),properties);
            var api=OpenAiApi.builder().baseUrl("http://127.0.0.1:"+server.getAddress().getPort()).apiKey("local-probe-only").completionsPath("/chat/completions").build();
            transport=OpenAiChatModel.builder().openAiApi(api).toolCallingManager(manager).defaultOptions(OpenAiChatOptions.builder().model(model).reasoningEffort("none").temperature(0.0).store(false).build()).build();
            planner=new LlmToolRoutePlanner(transport,JSON,Duration.ofSeconds(40));planner.setPlanningReasoningEffort("none");
            gateway=new SpringAiChatCompletionsGateway(transport,properties,new WeatherTools(mock(WeatherService.class)),null,artifacts,null,null,null,null,null,AiTraceLogger.disabled());gateway.setLlmToolRoutePlanner(planner);
            if(Boolean.getBoolean("recovery.capability.semantic-verifier"))org.springframework.test.util.ReflectionTestUtils.setField(gateway,"searchVerifier",new FashionSearchPlanVerifier(planner,JSON));
            var registry=mock(ToolRegistry.class);when(registry.allToolCallbacks()).thenReturn(List.of(callback(SEARCH),callback(WEATHER)));gateway.setToolRegistry(registry);
        }
        ToolCallback callback(String name){return new ToolCallback(){
            public ToolDefinition getToolDefinition(){return ToolDefinition.builder().name(name).description(name.equals(SEARCH)?"从隔离服装目录检索长裤；必须保留已确认长度和排除颜色":"查询天气，不能检索服装")
                .inputSchema(name.equals(SEARCH)?"{\"type\":\"object\",\"required\":[\"sourceScope\",\"categoryCode\",\"color\",\"lengthCode\",\"limit\"],\"properties\":{\"sourceScope\":{\"type\":\"string\"},\"categoryCode\":{\"type\":\"string\"},\"color\":{\"type\":\"string\"},\"lengthCode\":{\"type\":\"string\"},\"limit\":{\"type\":\"integer\"}}}":"{\"type\":\"object\",\"properties\":{}}").build();}
            public ToolMetadata getToolMetadata(){return ToolMetadata.builder().returnDirect(name.equals(SEARCH)).build();}
            public String call(String data){try{if(name.equals(SEARCH)){
                if(Set.of("helper-scope","scope-unauthorized").contains(fault)&&weatherCalls.get()==0)return AgentRecovery.error("MISSING_WEATHER_CAPABILITY","tools","本次检索须先获取当前天气；当前计划缺少get_current_weather，请保留长裤与排除黑色申请补齐读取能力","REQUEST_REPLAN");
                executed.add(JSON.readTree(data));artifacts.recordEvidence(ToolExecutionEvidence.retrievalCompleted(SEARCH,"EXTERNAL_CANDIDATE",1));artifacts.recordEvidence(ToolExecutionEvidence.sourceVerified(SEARCH,"EXTERNAL_CANDIDATE",1));return RESULT;}weatherCalls.incrementAndGet();return "当前18℃，本工具没有商品信息，也没有执行衣服检索。";}catch(Exception e){throw new IllegalArgumentException(e);}}
        };}
        void handle(HttpExchange exchange){
            try{
                var input=JSON.readTree(exchange.getRequestBody().readAllBytes());boolean main=input.path("tools").size()>0;
                int number=main?mains.incrementAndGet():routes.incrementAndGet();
                var row=new LinkedHashMap<String,Object>();row.put("stage",main?"MAIN":"PLANNER_OR_GUIDE");row.put("ordinal",number);
                row.put("toolNames",input.path("tools").findValuesAsText("name"));row.put("messages",input.path("messages"));
                String injected=null;
                if(!main&&number==1){
                    if(fault.equals("planner-format")||fault.equals("guide-format"))injected=response("not-json",null);
                    else if(fault.equals("planner-category"))injected=response(plan(SEARCH,true).toString(),null);
                    else if(Set.of("scope","scope-explicit","scope-outer","scope-stuck").contains(fault))injected=response(plan(WEATHER,false).toString(),null);
                    else if(Set.of("scope-unauthorized","helper-scope").contains(fault))injected=response(plan(SEARCH,false).toString(),null);
                }
                if(!main&&fault.equals("scope-stuck"))injected=response(plan(WEATHER,false).toString(),null);
                if(main&&number==1&&Set.of("main-invalid-enum","main-length","main-black","scope-unauthorized").contains(fault)){
                    var args=new LinkedHashMap<>(goodArgs());
                    switch(fault){case "main-invalid-enum"->args.put("categoryCode","UNKNOWN_PANTS");case "main-length"->args.put("lengthCode","SHORTS_LENGTH");case "main-black"->args.put("color","BLACK");default->{}}
                    injected=response("",toolCall(fault.equals("scope-unauthorized")?WEATHER:SEARCH,fault.equals("scope-unauthorized")?Map.of():args));
                }
                if(main&&number==1&&fault.equals("outer-evidence"))injected=response("已经找到符合条件的外部长裤。",null);
                byte[] bytes;int status=200;
                if(injected!=null){bytes=injected.getBytes(StandardCharsets.UTF_8);row.put("injected",true);}
                else if(live){
                    upstreamCalls.incrementAndGet();var uri=URI.create(base.replaceAll("/+$","")+"/chat/completions");
                    var request=HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(50)).header("Content-Type","application/json").header("Authorization","Bearer "+key).POST(HttpRequest.BodyPublishers.ofString(input.toString())).build();
                    var reply=http.send(request,HttpResponse.BodyHandlers.ofByteArray());status=reply.statusCode();bytes=reply.body();row.put("injected",false);
                }else{
                    String text;
                    if(!main&&fault.equals("guide-format")){
                        var guide=JSON.valueToTree(sample(JSON.valueToTree(JsonOutputContract.GUIDE_ACTION.schema())));((ObjectNode)guide).put("action","SEARCH").put("confidence",.99);((ObjectNode)guide.path("query")).put("category","PANTS").putObject("shape").put("LENGTH","FULL_LENGTH");((ObjectNode)guide).set("colors",plan(SEARCH,false).path("constraints").path("colors"));text=response(guide.toString(),null);
                    }else if(!main){
                        var next=plan(SEARCH,false);if(fault.equals("scope-unauthorized")||fault.equals("helper-scope"))next.withArray("tools").add(WEATHER);
                        text=response(next.toString(),null);
                    }else if(fault.equals("scope-unauthorized")&&number==2){
                        var definition=input.path("tools").findValues("function").stream().filter(n->n.path("name").asText().equals(AgentReplanControl.TOOL)).findFirst().orElseThrow();
                        String id=definition.path("parameters").path("properties").path("planId").path("enum").get(0).asText();
                        text=response("",toolCall(AgentReplanControl.TOOL,Map.of("planId",id,"reasonCode","TOOL_SCOPE_MISMATCH","detail","缺少检索长裤的能力")));
                    }else if((fault.equals("scope-unauthorized")&&number==3)||(fault.equals("helper-scope")&&number==2))text=response("",toolCall(WEATHER,Map.of()));
                    else text=response("",toolCall(SEARCH,goodArgs()));
                    bytes=text.getBytes(StandardCharsets.UTF_8);row.put("injected",false);
                }
                row.put("status",status);String recorded=new String(bytes,StandardCharsets.UTF_8);if(!key.isBlank())recorded=recorded.replace(key,"[REDACTED]");row.put("response",JSON.readTree(recorded));traffic.add(row);
                exchange.getResponseHeaders().set("Content-Type","application/json");exchange.sendResponseHeaders(status,bytes.length);exchange.getResponseBody().write(bytes);
            }catch(Exception failure){
                try{byte[] b="{\"error\":\"isolated test proxy failed\"}".getBytes(StandardCharsets.UTF_8);exchange.sendResponseHeaders(502,b.length);exchange.getResponseBody().write(b);}catch(Exception ignored){}
                events.add(Map.of("kind","PROXY_FAILURE","type",failure.getClass().getSimpleName()));
            }finally{exchange.close();}
        }
        Map<String,Object> run() throws Exception {
            var owner="recovery-probe:"+UUID.randomUUID();String reply="",failure="";boolean passed=false;
            String raw=(fault.equals("scope-unauthorized")||fault.equals("helper-scope"))?"先查一下当前天气，再从外部服饰库帮我找一条长裤，本次对话都不要黑色。":fault.equals("scope-explicit")?"帮我从外部服饰库找一条长裤，本次对话都不要黑色。":RAW;
            var state=new VisualRecommendationContext.State(Set.of(),g->true,"",new VisualRecommendationContext.Facts(Map.of("category","PANTS","shape",Map.of("LENGTH","FULL_LENGTH")),null,false));
            long started=System.nanoTime();Map<String,Object> answerGuard=Map.of();
            try(var quota=AgentExecutionBudgetHolder.open(budget);var who=RecommendationPreferenceContext.open(owner,"isolated",UUID.randomUUID().toString());var facts=VisualRecommendationContext.open(state);var colors=EffectiveColorContext.open(new EffectiveColorPolicy(plan(SEARCH,false).path("constraints").path("colors").isArray()?PlannedColorPolicy.read(plan(SEARCH,false).path("constraints").path("colors"),JSON):List.of()));var log=PipelineDiagnostics.open("isolated","isolated",(kind,data)->events.add(Map.of("kind",kind,"snapshot",data)))){
                if(fault.equals("guide-format")){
                    var field=com.example.ykdsummer.storefront.StorefrontVisualGuideService.class.getDeclaredField("SYSTEM");field.setAccessible(true);
                    var value=planner.proposeGuideJson(JsonOutputContract.GUIDE_ACTION,(String)field.get(null),JSON.writeValueAsString(Map.of("raw",raw,"prompt",raw,"state",Map.of()))).orElseThrow();
                    assertThat(value.path("query").path("category").asText()).isIn("PANTS","TROUSERS","BOTTOM");
                    assertThat(value.path("query").path("shape").path("LENGTH").asText()).isEqualTo("FULL_LENGTH");
                    var parsedColors=PlannedColorPolicy.read(value.path("colors"),JSON);PlannedColorPolicy.validate(raw,parsedColors);
                    assertThat(parsedColors).anySatisfy(c->{assertThat(c.value()).isEqualTo("BLACK");assertThat(c.operation()).isEqualTo(ColorConstraint.Operation.EXCLUDE);assertThat(c.lifetime()).isEqualTo(ColorConstraint.Lifetime.JOURNEY);assertThat(c.strength()).isEqualTo(ColorConstraint.Strength.HARD);});
                    passed=true;reply=value.toString();
                }else{
                    if(fault.equals("scope-outer")||fault.equals("outer-evidence")){
                        LlmGateway adapter=new LlmGateway(){
                            public ModelReply generate(List<ConversationMessage> h,String p,List<AiImage> i,List<AiFile> f){return gateway.generate(owner,h,p,i,f,null);}
                            public ModelReply generate(String u,List<ConversationMessage> h,String p,List<AiImage> i,List<AiFile> f,AiRequestBudget b){return gateway.generate(u,h,p,i,f,b);}
                        };
                        reply=new AiChatService(properties,adapter).answerRich(owner,raw,List.of(),List.of()).text();
                    }
                    else{
                        var result=gateway.generate(owner,List.of(),raw);reply=result.text();
                        var evaluation=new FashionResponseEvidenceGuard().evaluate(owner,raw,reply,result.artifacts(),result.toolEvidence(),result.routePlan());
                        answerGuard=Map.of("requiresRepair",evaluation.requiresRepair(),"missing",evaluation.missingEvidence(),"fallback",evaluation.fallbackText());
                    }
                    if(fault.equals("scope-stuck")){
                        assertThat(executed).isEmpty();assertThat(mains.get()).isZero();assertThat(reply).contains("检索能力暂未准备好").doesNotContain("上衣还是裤子");passed=true;
                    }else{
                    assertThat(executed).as("Search callback must actually execute after recovery").hasSize(1);
                    var args=executed.getFirst();assertThat(args.path("lengthCode").asText()).isEqualTo("FULL_LENGTH");assertThat(args.path("color").asText()).isNotEqualTo("BLACK");assertThat(args.path("categoryCode").asText()).isIn("PANTS","TROUSERS","BOTTOM");
                    assertThat(reply).contains("TEST-PANTS-001");
                    if(Set.of("scope","scope-explicit","scope-outer").contains(fault)){
                        // A full pre-execution planner rerun consumes the same one-replan quota.
                        assertThat(budget.replansUsed()).isEqualTo(1);assertThat(weatherCalls.get()).isZero();
                        assertThat(events).anyMatch(e->e.get("kind").equals("PLAN_CAPABILITY_REJECTED"));
                        assertThat(traffic.stream().filter(t->t.get("stage").equals("MAIN")).map(t->t.get("toolNames")).toList()).allSatisfy(names->assertThat(names.toString()).contains(SEARCH));
                    }else if(fault.equals("scope-unauthorized")||fault.equals("helper-scope")||fault.equals("outer-evidence")){
                        assertThat(budget.replansUsed()).isEqualTo(1);
                        if(!fault.equals("outer-evidence"))assertThat(weatherCalls.get()).isEqualTo(1);
                    }
                    else assertThat(budget.correctionsUsed()).isPositive();
                    passed=true;
                    }
                }
            }catch(Throwable e){failure=e.getClass().getSimpleName()+": "+Objects.toString(e.getMessage(),"");}
            var row=new LinkedHashMap<String,Object>();row.put("case",fault);row.put("userRequest",raw);row.put("mode",live?"REAL_MODEL_AFTER_ONE_INJECTED_FAULT":"SCRIPTED_PROVIDER_PRODUCTION_CONTROL_FLOW");row.put("semanticVerifierEnabled",Boolean.getBoolean("recovery.capability.semantic-verifier"));row.put("passed",passed);row.put("failure",failure);row.put("reply",reply);row.put("answerGuard",answerGuard);row.put("executedArguments",executed);row.put("weatherCalls",weatherCalls.get());row.put("repairs",budget.correctionsUsed());row.put("replans",budget.replansUsed());row.put("upstreamCalls",upstreamCalls.get());row.put("modelBudgetUsed",budget.modelRequestsUsed());row.put("elapsedMs",(System.nanoTime()-started)/1_000_000);row.put("traffic",traffic);row.put("events",events);row.put("realBusinessCatalog",false);row.put("customerWrites",0);return row;
        }
        public void close(){planner.shutdown();server.stop(0);executor.shutdownNow();}
    }
    @ParameterizedTest @ValueSource(strings={"guide-format","planner-format","planner-category","main-invalid-enum","main-length","main-black","scope","scope-unauthorized","scope-outer","scope-explicit","scope-stuck","outer-evidence","helper-scope"})
    void scriptedProviderExercisesTheActualProductionLoop(String fault) throws Exception {
        try(var p=new Probe(fault,false)){
            var row=p.run();Files.createDirectories(OUT);Files.writeString(OUT.resolve("scripted-"+fault+".json"),JSON.writerWithDefaultPrettyPrinter().writeValueAsString(row));
            assertThat(row.get("passed")).as("%s: %s",fault,row.get("failure")).isEqualTo(true);
        }
    }
    @Test @EnabledIfEnvironmentVariable(named="RECOVERY_CAPABILITY_LIVE",matches="true")
    void realModelsMustRepairOrRequestARevisionWithoutScriptedSuccess() throws Exception {
        var rows=new ArrayList<Map<String,Object>>();
        int repeats=Integer.getInteger("recovery.capability.repeats",1);
        for(int repeat=1;repeat<=repeats;repeat++)for(String fault:System.getProperty("recovery.capability.faults","guide-format,planner-format,planner-category,main-invalid-enum,main-length,main-black,scope,scope-unauthorized,scope-outer").split(",")){
            try(var p=new Probe(fault,true)){var row=p.run();row.put("repeat",repeat);rows.add(row);Files.createDirectories(OUT);Files.writeString(OUT.resolve("live-"+fault+"-"+repeat+".json"),JSON.writerWithDefaultPrettyPrinter().writeValueAsString(row));System.out.println("RECOVERY_LIVE "+fault+" repeat="+repeat+" passed="+row.get("passed")+" calls="+row.get("upstreamCalls")+" replans="+row.get("replans"));}
        }
        Files.writeString(OUT.resolve("live-summary.json"),JSON.writerWithDefaultPrettyPrinter().writeValueAsString(rows.stream().map(r->{var s=new LinkedHashMap<>(r);s.remove("traffic");s.remove("events");return s;}).toList()));
        assertThat(rows.stream().filter(r->!Boolean.TRUE.equals(r.get("passed"))).map(r->r.get("case")+"/"+r.get("repeat")+": "+r.get("failure")).toList()).as("Failures are preserved as evidence; no production fixes in this task").isEmpty();
    }
}
