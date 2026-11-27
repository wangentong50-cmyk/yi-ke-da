package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.ai.model.AiImage;
import com.example.ykdsummer.ai.service.ChatCompletionsVisionGateway;
import com.example.ykdsummer.fashion.domain.*;
import com.example.ykdsummer.storefront.StorefrontCandidateFeedbackService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import static org.assertj.core.api.Assertions.assertThat;

/** Read-only, opt-in real vector/hybrid retrieval and blind visual audit. No customer images or edits. */
@EnabledIfEnvironmentVariable(named="FASHION_GUIDE_QUALITY",matches="true")
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.NONE,properties={
    "spring.config.additional-location=file:src/main/resources/",
    "ilink.enabled=false","app.storefront.enabled=false","app.persistence.enabled=true",
    "app.persistence.redis.enabled=false","app.admin.enabled=false","app.production-reliability.required=false",
    "app.fashion.semantic.enabled=true","app.fashion.reference.enabled=true",
    "app.fashion.reference.import-enabled=false","oss.image.enabled=true"})
class FashionGuideQualityLiveProbeTest {
    @Autowired FashionReferenceService references;
    @Autowired FashionDatasetCandidateService candidates;
    @Autowired ChatCompletionsVisionGateway vision;
    @Autowired ObjectMapper json;
    final Path root=Path.of("target/fashion-guide-quality-20261001");
    record Query(String category,String color,String fit,String style,String season,String occasion,String excludedColor) {
        FashionProductSearch request() {return new FashionProductSearch(null,category,color,style,season,occasion,fit,null,null,4,
            excludedColor==null?FashionSearchExclusions.empty():new FashionSearchExclusions(Set.of(),Set.of(excludedColor),Set.of()));}
        String text() {return "帮我挑选"+label(category)+part(color)+part(fit)+part(style)+part(season)+part(occasion)
            +(excludedColor==null?"":"，不要"+label(excludedColor))+"，只推荐符合这些条件的衣服";}
        boolean matches(FashionExternalCandidate c) {return category.equals(c.categoryCode())
            && (color==null||color.equals(c.colorPrimary())) && (fit==null||fit.equals(c.fitCode()))
            && (style==null||c.styleTags().contains(style)) && (season==null||c.seasonTags().contains(season))
            && (occasion==null||c.occasionTags().contains(occasion))
            && (excludedColor==null||!excludedColor.equals(c.colorPrimary())&&!c.secondaryColors().contains(excludedColor));}
    }
    static String label(String s) {if("OUTERWEAR".equals(s))return "外套";String label=StorefrontCandidateFeedbackService.label("",s);return "其他偏好".equals(label)?s:label;}
    static String part(String s) {return s==null?"":"、"+label(s);}
    @Test void evaluatesRealLibraryAndIndependentlyInspectsPixels() throws Exception {
        Files.createDirectories(root.resolve("images"));
        var looks=references.search(null,2000);
        var catalog=new ArrayList<FashionExternalCandidate>();
        for(var look:looks) for(var g:look.garments()) candidates.findByCandidateCode("DATASET-"+look.referenceCode()+"-"+g.itemIndex()).ifPresent(catalog::add);
        assertThat(catalog).isNotEmpty();
        // Deterministic catalog-derived combinations: not human relevance labels, no natural-language keyword resolver input.
        var queries=new LinkedHashSet<Query>();
        for(var c:catalog) {
            if(!Set.of("TOP","BOTTOM","OUTERWEAR").contains(c.categoryCode()))continue;
            String color=known(c.colorPrimary()),fit=known(c.fitCode());
            queries.add(new Query(c.categoryCode(),null,null,null,null,null,null));
            queries.add(new Query(c.categoryCode(),color,null,null,null,null,null));
            queries.add(new Query(c.categoryCode(),null,fit,null,null,null,null));
            queries.add(new Query(c.categoryCode(),color,fit,null,null,null,null));
            for(var style:c.styleTags()) {
                queries.add(new Query(c.categoryCode(),null,null,style,null,null,null));
                queries.add(new Query(c.categoryCode(),color,null,style,null,null,null));
                queries.add(new Query(c.categoryCode(),color,fit,style,null,null,null));
            }
            for(var season:c.seasonTags()) {
                queries.add(new Query(c.categoryCode(),color,fit,null,season,null,null));
                for(var occasion:c.occasionTags())queries.add(new Query(c.categoryCode(),color,fit,null,season,occasion,null));
            }
            for(var occasion:c.occasionTags())queries.add(new Query(c.categoryCode(),color,null,null,null,occasion,null));
            for(String unwanted:List.of("BLACK","WHITE","BLUE","GRAY"))
                if(!unwanted.equals(color))queries.add(new Query(c.categoryCode(),null,fit,null,null,null,unwanted));
        }
        var shuffled=new ArrayList<>(queries);Collections.shuffle(shuffled,new Random(20261001));
        Set<String> acceptedCatalogIds=catalog.stream().map(FashionExternalCandidate::candidateCode).collect(java.util.stream.Collectors.toSet());
        var cases=shuffled.stream().filter(q->catalog.stream().anyMatch(q::matches)).limit(160).toList();
        var rows=new ArrayList<Map<String,Object>>();var sampled=new LinkedHashMap<String,FashionExternalCandidate>();
        var visualQueries=new ArrayList<Map.Entry<Query,List<FashionExternalCandidate>>>();
        for(var q:cases) {
            long start=System.nanoTime();var result=candidates.searchWithSemanticQuery(q.request(),q.text());
            var relevant=catalog.stream().filter(q::matches).map(FashionExternalCandidate::candidateCode).collect(java.util.stream.Collectors.toSet());
            var resolved=FashionQueryIntentResolver.resolve(q.request(),FashionSearchScope.EXTERNAL_CANDIDATE);
            var hardIds=new HashSet<String>();var preferredIds=new HashSet<String>();
            for(var look:looks)for(var garment:look.garments()) {
                String id="DATASET-"+look.referenceCode()+"-"+garment.itemIndex();
                if(!acceptedCatalogIds.contains(id))continue;
                // Expanded subtype vocabularies overlap (e.g. cardigan). The requested
                // parent boundary is independently enforced by production retrieval.
                if(!q.category().equals(garment.categoryCode()))continue;
                if(resolved.matches(garment))hardIds.add(id);
                if(resolved.matches(garment)&&resolved.criteria().matches(garment))preferredIds.add(id);
            }
            long matched=result.candidates().stream().filter(c->relevant.contains(c.candidateCode())).count();
            long hardMatched=result.candidates().stream().filter(c->hardIds.contains(c.candidateCode())).count();
            long preferredMatched=result.candidates().stream().filter(c->preferredIds.contains(c.candidateCode())).count();
            var row=new LinkedHashMap<String,Object>();row.put("query",q.text());row.put("constraints",q);
            row.put("relevantCatalogCount",relevant.size());row.put("returned",result.candidates().size());row.put("matched",matched);
            row.put("recallAt4",(double)matched/relevant.size());row.put("semanticAvailable",result.semanticAvailable());
            row.put("hardContractMatched",hardMatched);row.put("preferredCriteriaMatched",preferredMatched);
            row.put("availablePreferredSlots",Math.min(4,preferredIds.size()));
            if(preferredMatched<Math.min(4,preferredIds.size())) {
                row.put("preferredCandidateIds",preferredIds);row.put("retrievalEvidence",result.retrievalEvidence());
            }
            row.put("semanticHits",result.semanticHits());row.put("semanticHardMatched",result.semanticHardMatched());
            row.put("usedStructuredPool",result.usedStructuredPool());row.put("elapsedMs",(System.nanoTime()-start)/1_000_000);
            row.put("candidates",result.candidates());rows.add(row);
            result.candidates().forEach(c->sampled.putIfAbsent(c.candidateCode(),c));
            if(visualQueries.size()<12&&!result.candidates().isEmpty())visualQueries.add(Map.entry(q,result.candidates()));
            json.writerWithDefaultPrettyPrinter().writeValue(root.resolve("retrieval.json").toFile(),rows);
            System.out.println("QUALITY_RETRIEVAL "+rows.size()+"/"+cases.size()+" candidates="+result.candidates().size()+" vector="+result.semanticAvailable());
        }
        var audits=new ArrayList<Callable<Map<String,Object>>>();
        // Round-robin categories ensures the blind audit is not dominated by one common type.
        var auditCandidates=new ArrayList<FashionExternalCandidate>();
        for(String cat:List.of("TOP","BOTTOM","OUTERWEAR"))sampled.values().stream().filter(c->cat.equals(c.categoryCode())).limit(16).forEach(auditCandidates::add);
        for(var c:auditCandidates)audits.add(()->auditImage(c));
        for(var entry:visualQueries)audits.add(()->auditQuery(entry.getKey(),entry.getValue()));
        var visual=new ArrayList<Map<String,Object>>();
        boolean reuseVision="true".equals(System.getenv("FASHION_GUIDE_QUALITY_REUSE_VISION"));
        if(reuseVision) {
            visual.addAll(json.readValue(root.resolve("visual.json").toFile(),new com.fasterxml.jackson.core.type.TypeReference<List<Map<String,Object>>>(){}));
            // Reuse only when the sampled identities and complete query pages are identical.
            assertThat(visual.stream().filter(v->"BLIND_IMAGE".equals(v.get("type"))).map(v->String.valueOf(((Map<?,?>)v.get("candidate")).get("candidateCode"))).toList())
                .containsExactlyElementsOf(auditCandidates.stream().map(FashionExternalCandidate::candidateCode).toList());
            var priorQueryPages=visual.stream().filter(v->"QUERY_IMAGES".equals(v.get("type"))).toList();
            assertThat(priorQueryPages).hasSize(visualQueries.size());
            for(int i=0;i<visualQueries.size();i++) {
                assertThat(priorQueryPages.get(i).get("query")).isEqualTo(visualQueries.get(i).getKey().text());
                assertThat(priorQueryPages.get(i).get("candidateIds")).isEqualTo(visualQueries.get(i).getValue().stream().map(FashionExternalCandidate::candidateCode).toList());
            }
        } else try(var executor=Executors.newFixedThreadPool(3)) {
            var tasks=audits.stream().map(executor::submit).toList();
            for(var task:tasks) {visual.add(task.get());json.writerWithDefaultPrettyPrinter().writeValue(root.resolve("visual.json").toFile(),visual);
                System.out.println("QUALITY_VISION "+visual.size()+"/"+tasks.size());}
        }
        long returned=rows.stream().mapToLong(r->((Number)r.get("returned")).longValue()).sum();
        long matched=rows.stream().mapToLong(r->((Number)r.get("matched")).longValue()).sum();
        var summary=new LinkedHashMap<String,Object>();summary.put("looks",looks.size());summary.put("acceptedGarments",catalog.size());
        summary.put("distinctQueries",rows.size());summary.put("nonEmptyQueries",rows.stream().filter(r->((Number)r.get("returned")).intValue()>0).count());
        summary.put("returnedCandidates",returned);summary.put("allExactCodeAttributeHitShare",returned==0?0:(double)matched/returned);
        summary.put("hardContractPrecisionAt4",returned==0?0:rows.stream().mapToLong(r->((Number)r.get("hardContractMatched")).longValue()).sum()/(double)returned);
        summary.put("preferredCriteriaHitShare",returned==0?0:rows.stream().mapToLong(r->((Number)r.get("preferredCriteriaMatched")).longValue()).sum()/(double)returned);
        summary.put("missedAvailablePreferenceSlots",rows.stream().mapToLong(r->Math.max(0,((Number)r.get("availablePreferredSlots")).longValue()-((Number)r.get("preferredCriteriaMatched")).longValue())).sum());
        summary.put("macroCatalogRecallAt4",rows.stream().mapToDouble(r->((Number)r.get("recallAt4")).doubleValue()).average().orElse(0));
        summary.put("vectorAvailableQueries",rows.stream().filter(r->Boolean.TRUE.equals(r.get("semanticAvailable"))).count());
        summary.put("vectorProducedHitsQueries",rows.stream().filter(r->((Number)r.get("semanticHits")).intValue()>0).count());
        summary.put("structuredPoolQueries",rows.stream().filter(r->Boolean.TRUE.equals(r.get("usedStructuredPool"))).count());
        summary.put("returnedVectorCandidates",rows.stream().flatMap(r->((List<FashionExternalCandidate>)r.get("candidates")).stream()).filter(FashionExternalCandidate::hasSemanticScore).count());
        summary.put("blindImages",auditCandidates.size());summary.put("visualQueryReviews",visualQueries.size());summary.put("visionModel",vision.visionModelName());
        summary.put("visionErrors",visual.stream().filter(v->v.containsKey("error")).count());
        summary.put("blindCategoryMatches",visual.stream().filter(v->"BLIND_IMAGE".equals(v.get("type"))&&Boolean.TRUE.equals(v.get("categoryMatch"))).count());
        summary.put("reusedUnchangedVisualAssessments",reuseVision);
        Set<String> acceptedIds=catalog.stream().map(FashionExternalCandidate::candidateCode).collect(java.util.stream.Collectors.toSet());
        var acceptedGarments=new ArrayList<FashionReferenceGarment>();
        for(var look:looks)for(var g:look.garments())if(acceptedIds.contains("DATASET-"+look.referenceCode()+"-"+g.itemIndex()))acceptedGarments.add(g);
        var inventory=new LinkedHashMap<String,Object>();
        Set<String> fields=Set.of("categoryCode","subCategoryCode","targetGender","colorPrimary","secondaryColors","accentColors",
            "styleTags","fitCode","patternCode","silhouetteCode","lengthCode","sleeveCode","collarCode","closureCode","legShapeCode",
            "thicknessCode","breathabilityCode","materialTags","seasonTags","occasionTags","formalityLevel",
            "visibilityStatus","visibleRatio","confidence");
        for(var field:FashionReferenceGarment.class.getRecordComponents())if(fields.contains(field.getName())) {
            int populated=0;var values=new TreeSet<String>();
            for(var g:acceptedGarments) {
                Object raw=field.getAccessor().invoke(g);
                List<String> tokens=raw instanceof List<?> list?list.stream().map(String::valueOf).toList():raw==null?List.of():List.of(String.valueOf(raw));
                var valid=tokens.stream().filter(v->!v.isBlank()&&!Set.of("UNKNOWN","UNSPECIFIED","NOT_APPLICABLE").contains(v)).toList();
                if(!valid.isEmpty()){populated++;values.addAll(valid);}
            }
            inventory.put(field.getName(),Map.of("populated",populated,"distinctValues",values.size(),"examples",values.stream().limit(12).toList()));
        }
        summary.put("attributeInventory",inventory);
        summary.put("limitations","Catalog-derived constraints, not human relevance labels. Recall denominator is the accepted local catalog. Vision judgment is model opinion; UNKNOWN is not a match. This evaluates retrieval, not LLM intent planning or virtual try-on fidelity.");
        json.writerWithDefaultPrettyPrinter().writeValue(root.resolve("summary.json").toFile(),summary);
        System.out.println("QUALITY_SUMMARY "+json.writeValueAsString(summary));
        assertThat(rows).hasSizeGreaterThanOrEqualTo(100);
        assertThat(summary.get("hardContractPrecisionAt4")).isEqualTo(1d);
        assertThat(summary.get("missedAvailablePreferenceSlots")).isEqualTo(0L);
        assertThat(summary.get("vectorProducedHitsQueries")).isNotEqualTo(0L);
        assertThat(visual).hasSizeGreaterThanOrEqualTo(20);
    }
    Map<String,Object> auditImage(FashionExternalCandidate c) {
        var row=new LinkedHashMap<String,Object>();row.put("type","BLIND_IMAGE");row.put("candidate",c);
        try {byte[] bytes=candidates.image(c).orElseThrow();String name=UUID.nameUUIDFromBytes(c.candidateCode().getBytes(java.nio.charset.StandardCharsets.UTF_8))+".webp";
            Files.write(root.resolve("images").resolve(name),bytes);row.put("image","images/"+name);
            JsonNode assessment=inspectJson("只根据图片独立识别这件衣服，不提供或猜测数据库描述。输出 JSON: {category:TOP或BOTTOM或OUTERWEAR或UNKNOWN,color:中文可见主色,fit:宽松或合身或紧身或无法判断,pattern:可见图案,confidence:0到1}。上衣和外套需区分，颜色请按实际可见颜色回答，不推测材质。",List.of(new AiImage(c.imageMediaType(),bytes)));row.put("assessment",assessment);row.put("categoryMatch",c.categoryCode().equals(assessment.path("category").asText()));
        }catch(Exception ex){row.put("error",ex.getClass().getSimpleName());}return row;
    }
    Map<String,Object> auditQuery(Query q,List<FashionExternalCandidate> found) {
        var row=new LinkedHashMap<String,Object>();row.put("type","QUERY_IMAGES");row.put("query",q.text());row.put("candidateIds",found.stream().map(FashionExternalCandidate::candidateCode).toList());
        try {var images=new ArrayList<AiImage>();for(var c:found)images.add(new AiImage(c.imageMediaType(),candidates.image(c).orElseThrow()));
            row.put("assessment",inspectJson("作为独立穿搭质检员，用户要求："+q.text()+"。按图片顺序逐张判断，不提供数据库标签。仅输出JSON {items:[{index:1,matches:true或false或null,reason:简短中文,confidence:0到1}]}。只评价图片可见的类别、颜色、松紧、图案等；季节、场合或风格无法可靠判断时写null，不把不确定当错误。",images));
        }catch(Exception ex){row.put("error",ex.getClass().getSimpleName());}return row;
    }
    JsonNode parse(String text) throws Exception {int first=text.indexOf('{'),last=text.lastIndexOf('}');if(first<0||last<first)throw new IllegalArgumentException("No JSON");return json.readTree(text.substring(first,last+1));}
    JsonNode inspectJson(String prompt,List<AiImage> images) throws Exception {
        for(int attempt=0;;attempt++)try{return parse(vision.inspectWithReferences(prompt+" 所有字段名和字符串值都用双引号，严格合法JSON，不要注释或解释文字。",images));}
            catch(Exception failure){if(attempt>=1)throw failure;}
    }
    static String known(String value) {return value==null||value.isBlank()||"UNKNOWN".equals(value)?null:value;}
}
