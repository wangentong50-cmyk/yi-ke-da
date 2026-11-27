package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.fashion.domain.*;
import com.fasterxml.jackson.databind.*;
import java.util.*;

/** Validates a model's typed color plan. Never splits, rewrites or classifies the customer's sentence. */
@org.springframework.stereotype.Service
public final class PlannedColorPolicy {
    private final org.springframework.beans.factory.ObjectProvider<org.springframework.jdbc.core.JdbcTemplate> database;
    public PlannedColorPolicy(org.springframework.beans.factory.ObjectProvider<org.springframework.jdbc.core.JdbcTemplate> database){this.database=database;}
    public String currentRaw(String fallback){
        var owner=RecommendationPreferenceContext.current();var jdbc=database.getIfAvailable();
        if(owner==null||jdbc==null||owner.journeyId()==null||owner.journeyId().isBlank()||owner.requestId()==null||owner.requestId().isBlank())return fallback;
        var rows=jdbc.query("SELECT r.payload_json FROM storefront_web_request r JOIN storefront_journeys j ON j.id=r.journey_id WHERE r.journey_id=? AND r.request_id=? AND j.scoped_user_id=? AND r.request_kind='MESSAGE'",
            (rs,n)->rs.getString(1),owner.journeyId(),owner.requestId(),owner.userId());
        if(rows.isEmpty())return fallback;
        try{String raw=new ObjectMapper().readTree(rows.getFirst()).path("prompt").asText("");return raw.isBlank()?fallback:raw;}
        catch(Exception invalid){throw new IllegalStateException("当前原话记录不可读",invalid);}
    }
    public static final String INSTRUCTIONS="""
        颜色语义由你结合完整原话、当前目标和上下文理解，后端不预先切词或改写原话。colors是可执行颜色条件数组，无当前新增/更改条件时为空。
        每项完整格式：{"category":"T_SHIRT","value":"BLACK","operation":"INCLUDE","strength":"HARD","matchScope":"FAMILY","coverage":"PRIMARY","lifetime":"TARGET","evidence":"黑色","requirement":"PREFERRED","relatedPenalty":true,"interpretedAlternatives":[],"interpretationFamily":"","anyOfGroup":""}。
        operation只能INCLUDE/EXCLUDE/REMOVE，strength为HARD/SOFT，requirement为PREFERRED/REQUIRED，matchScope为SHADE/FAMILY/TONE，coverage为PRIMARY/SIGNIFICANT_COLORS，lifetime为TARGET/JOURNEY。
        matchScope只能填SHADE/FAMILY/TONE，SIGNIFICANT_COLORS属于coverage，不能填进matchScope。EXCLUDE和REMOVE的interpretedAlternatives必须为[]、interpretationFamily必须为""，不能把BLACK等value或父色系复制到interpretationFamily；未知色的硬排除先澄清。
        evidence逐字引用本轮原话中支持本项的短句；value及候选色只能从colorCatalog/颜色代码字典选择，category使用实际适用品类。不得引用历史原话伪造本轮新增条件；历史条件由后端保留。
        “换成/改成/改为黑色”是换款动作加BLACK，不存在“成黑色”这个颜色。“白色的不太好看，换成黑色T恤，裤子配黑色牛仔裤”：不要把被否定的白色列为INCLUDE；输出T_SHIRT INCLUDE BLACK和JEANS INCLUDE BLACK，两个部位分别PRIMARY+PREFERRED，不能变成一件衣服必须同时含白、黑。
        “白色不太好看，换黑色”是这次改选黑色；除非用户明确要求今后禁止白色，不自动写长期排除。当前明确不要白色可在对应品类输出EXCLUDE HARD REQUIRED SIGNIFICANT_COLORS。
        普通想要某色用INCLUDE HARD PREFERRED PRIMARY；必须/只能/不接受替代才REQUIRED。不要为EXCLUDE HARD REQUIRED，少推荐为EXCLUDE SOFT REQUIRED；少推荐不能变成硬过滤。仅当前挑选TARGET，本次对话持续限制JOURNEY，长期偏好交记忆工具核验。
        普通“灰色或棕色裤子”“浅色上衣”也是有边界的颜色检索，用HARD+PREFERRED，而不是SOFT；PREFERRED允许后端按已公布的近色/同系/辅色策略补充，不等于不限颜色。只有本轮明确表达“最好/优先/尽量/其他颜色也可以”等可选倾向，才用INCLUDE SOFT PREFERRED，且evidence必须包含该可选限定。普通浅色用TONE LIGHT、HARD、PREFERRED；不要将颜色或明度藏入query.preferred或只写intent。
        INCLUDE HARD REQUIRED PRIMARY必须在evidence逐字引用明确坚持颜色、不接受替代的原句（含必须/只能/只要/不接受替代等限定），不能只引用“深色”“红色”就升级严格。普通“搭配深色的牛仔裤”只能PREFERRED；不要把保留本人衣物或必须牛仔裤的品类要求误当严格颜色要求。
        同一颜色在多个部位重复，不代表同一件多色AND。只有明确要求一件同时带几种色时，各项才REQUIRED+SIGNIFICANT_COLORS。同一部位“白色或宝石蓝都可以”是明确任选，不要澄清：两项都写相同anyOfGroup（如TOP_COLOR），不同部位用不同组。组内OR、组间及未分组条件AND。不要把白色、蓝色塞进interpretedAlternatives，也不要将任选当多色同时出现；各项仍逐字引用对应原话。最多4个分支，同组category/lifetime相同，anyOfGroup用于INCLUDE PRIMARY。用户明确“最好蓝色或白色，其他颜色也可以”时各分支用SOFT+PREFERRED，仅加分不排除其他颜色；不能混入HARD或REQUIRED分支来绕过限制。无OR时anyOfGroup=""。
        明度条件独立于色名：用户说深色/浅色时可用matchScope=TONE、value=DARK/LIGHT，其余字段正常，interpretedAlternatives=[]、interpretationFamily=""。深色不能臆造一个DARK色码再当SHADE；“黑色或者深色牛仔裤”可以用BLACK与TONE DARK两个同组分支。不确定指代才澄清。
        未知细色也由你在当前规划内解释：保留原词色系、浅淡深暗程度，最多0至3个同色系候选，不凑数、不跨系，不生成RGB/Lab或新色码。普通正向可把候选写interpretedAlternatives，interpretationFamily写原色系，value取第一个候选。
        没有合适细色但基础色系明确时，普通正向可用value=原色系、interpretedAlternatives=[]、interpretationFamily=原色系，作为同系补充而非准确命中。比如本字典无浅红参考色时，淡红不能硬变成深红或橙粉；按RED同系补充并简短说明。靛蓝属于BLUE，不能因缺词而要求重说整个需求。
        已知准确色的interpretedAlternatives=[]且interpretationFamily=""。必须某个未知细色、硬排除未知细色或“一点点红”无法区分浅红与点缀面积时澄清，不用候选解释代替硬条件。
        对于后端已保存的条件只作历史参考，本轮换目标时重新列当前条件；取消条件用REMOVE。不从没有颜色意图的选款、试穿、换批、闲聊中编造颜色更新。
        """;
    private static final Set<String> FIELDS=Set.of("category","value","operation","strength","matchScope","coverage","lifetime","evidence","requirement","relatedPenalty","interpretedAlternatives","interpretationFamily","anyOfGroup");
    public static List<ColorConstraint> read(JsonNode node,ObjectMapper json){
        if(node==null||!node.isArray()||node.size()>com.example.ykdsummer.fashion.domain.ColorConditionSchema.MAX_CONDITIONS)throw field("colors","EXPECTED_ARRAY","colors must be an array of at most 24 complete conditions; use [] when empty");
        var result=new ArrayList<ColorConstraint>();int index=0;
        var enums=Map.of("operation",Set.of("INCLUDE","EXCLUDE","REMOVE"),"strength",Set.of("HARD","SOFT"),"requirement",Set.of("PREFERRED","REQUIRED"),
            "matchScope",Set.of("SHADE","FAMILY","TONE"),"coverage",Set.of("PRIMARY","SIGNIFICANT_COLORS"),"lifetime",Set.of("TARGET","JOURNEY"));
        for(var item:node){
            String path="colors["+index+"]";
            if(!item.isObject())throw field(path,"EXPECTED_OBJECT","Color condition must be an object");
            for(String name:FIELDS){
                if(!item.has(name))throw field(path+"."+name,"MISSING_FIELD","Required field is missing: "+name);
                if(!Set.of("relatedPenalty","interpretedAlternatives").contains(name)&&!item.path(name).isTextual())throw field(path+"."+name,"EXPECTED_STRING","Expected string, received "+item.path(name).getNodeType());
            }
            if(item.size()!=FIELDS.size())throw field(path,"UNKNOWN_FIELD","Only these color fields are allowed: "+FIELDS);
            for(var e:enums.entrySet())if(!e.getValue().contains(item.path(e.getKey()).asText()))throw field(path+"."+e.getKey(),"INVALID_ENUM","Expected "+e.getValue()+", received "+item.path(e.getKey()));
            if(!item.path("relatedPenalty").isBoolean())throw field(path+".relatedPenalty","EXPECTED_BOOLEAN","relatedPenalty must be boolean");
            if(!item.path("interpretedAlternatives").isArray())throw field(path+".interpretedAlternatives","EXPECTED_ARRAY","interpretedAlternatives must be a color-code array");
            if(item.path("interpretedAlternatives").size()>com.example.ykdsummer.fashion.domain.ColorConditionSchema.MAX_INTERPRETATIONS)throw field(path+".interpretedAlternatives","TOO_MANY_COLORS","Use at most three interpretations; brightness LIGHT/DARK uses no hue alternatives");
            String code=FashionColorTaxonomy.code(item.path("value").asText());String scope=item.path("matchScope").asText();
            if("TONE".equals(scope)&&!Set.of("DARK","LIGHT").contains(code))throw field(path+".value","TONE_VALUE_MISMATCH","TONE requires LIGHT or DARK, not a named shade; shallow/light brightness is LIGHT, not LIGHT_GRAY. Keep the original meaning and all non-color fields");
            if(!"TONE".equals(scope)&&!FashionColorTaxonomy.recognized(code))throw field(path+".value","UNKNOWN_COLOR_CODE","Use a known palette code for SHADE/FAMILY; received "+item.path("value"));
            if("FAMILY".equals(scope)&&!code.equals(FashionColorTaxonomy.family(code)))throw field(path+".matchScope","SHADE_AS_FAMILY","Named shade "+code+" requires SHADE; FAMILY requires its parent family code");
            var normalized=item.deepCopy();
            String family=item.path("interpretationFamily").asText();
            if(!"INCLUDE".equals(item.path("operation").asText())&&(!family.isBlank()||!item.path("interpretedAlternatives").isEmpty()))
                throw field(path+".interpretationFamily","INTERPRETATION_ON_NON_INCLUDE",
                    "EXCLUDE/REMOVE不能采用候选色解释：interpretationFamily必须是空字符串，interpretedAlternatives必须为[]，不要复制value或父色系到解释字段。原颜色未知则澄清，不得猜色后硬排除。保持operation/value/category/coverage原义。");
            if("INCLUDE".equals(item.path("operation").asText())&&"PREFERRED".equals(item.path("requirement").asText())
                    &&!family.isBlank()&&family.equals(FashionColorTaxonomy.family(family))&&family.equals(FashionColorTaxonomy.family(code))) {
                // Interpretations are model suggestions, not explicit OR branches. Keep the declared
                // family boundary; dropping a cross-family suggestion never changes a hard condition.
                var kept=json.createArrayNode();var removed=new ArrayList<String>();
                for(var candidate:item.path("interpretedAlternatives")) {
                    String alternative=candidate.asText();
                    if(!candidate.isTextual()||!FashionColorTaxonomy.recognized(alternative))throw field(path+".interpretedAlternatives","UNKNOWN_COLOR_CODE","Use known palette color codes");
                    if(family.equals(FashionColorTaxonomy.family(alternative)))kept.add(FashionColorTaxonomy.code(alternative));else removed.add(alternative);
                }
                ((com.fasterxml.jackson.databind.node.ObjectNode)normalized).set("interpretedAlternatives",kept);
                if(!removed.isEmpty())com.example.ykdsummer.ai.orchestration.PipelineDiagnostics.record("COLOR_INTERPRETATION_NORMALIZED",Map.of("family",family,"removedCrossFamily",removed,"retained",kept));
            }
            try{result.add(json.convertValue(normalized,ColorConstraint.class));}
            catch(IllegalArgumentException invalid){throw new com.example.ykdsummer.ai.orchestration.PipelineDiagnostics.PlanFieldException(path,invalid);}
            index++;
        }
        return List.copyOf(result);
    }
    private static com.example.ykdsummer.ai.orchestration.PipelineDiagnostics.PlanFieldException field(String path,String code,String reason){return new com.example.ykdsummer.ai.orchestration.PipelineDiagnostics.PlanFieldException(path,code,reason);}
    public static EffectiveColorPolicy validate(String raw,List<ColorConstraint> conditions){
        String request=raw==null?"":raw;
        for(var c:conditions){
            if(!request.contains(c.evidence())&&!SearchEvidenceContext.color(c))throw new IllegalArgumentException("颜色证据不在本轮原话或同一会话未改变的已存条件中："+c.evidence());
            if(c.operation()==ColorConstraint.Operation.INCLUDE&&c.strength()==ColorConstraint.Strength.SOFT
                    &&!explicitOptionalColorEvidence(c.evidence()))
                throw field("colors.strength","MISSING_OPTIONAL_COLOR_EVIDENCE",
                    "普通颜色/深浅检索必须HARD+PREFERRED，近色和辅色由后端有界补充；只有用户明确允许颜色仅作排序倾向时才SOFT，并在evidence逐字引用最好/优先/其他也可以等限定。不要把普通颜色要求降为不限颜色。");
            if(c.operation()==ColorConstraint.Operation.INCLUDE&&c.strength()==ColorConstraint.Strength.HARD
                    &&c.requirement()==ColorConstraint.Requirement.REQUIRED&&c.coverage()==ColorConstraint.Coverage.PRIMARY
                    &&!explicitStrictColorEvidence(c.evidence()))
                throw field("colors.requirement","MISSING_EXPLICIT_STRICT_COLOR_EVIDENCE",
                    "普通正向颜色或明度必须为PREFERRED，不能因保留本人衣物或明确品类就升级为REQUIRED；若顾客确实必须该色，在evidence逐字引用明确坚持颜色且不接受替代的短句，再由语义核验检查其作用对象");
            if(c.operation()==ColorConstraint.Operation.EXCLUDE&&c.requirement()!=ColorConstraint.Requirement.REQUIRED)throw new IllegalArgumentException("排除条件必须明确是否禁止或少推荐");
            if(c.operation()==ColorConstraint.Operation.INCLUDE&&c.coverage()==ColorConstraint.Coverage.SIGNIFICANT_COLORS&&c.requirement()!=ColorConstraint.Requirement.REQUIRED)throw new IllegalArgumentException("多色同时出现必须是明确合同");
            String literal=c.matchScope()==ColorConstraint.MatchScope.TONE?null:FashionColorTaxonomy.aliases().get(c.evidence());
            if(literal!=null&&(!literal.equals(c.value())||c.interpreted()))throw new IllegalArgumentException("明确色名与规划色码不一致");
        }
        // Scope, enums, known IDs, candidate family consistency and conflict checks are typed validations.
        return new EffectiveColorPolicy(conditions);
    }
    private static boolean explicitStrictColorEvidence(String evidence){
        if(List.of("不必","不用","无需","不一定","不是必须","不需要").stream().anyMatch(evidence::contains))return false;
        return List.of("必须","只能","只要","仅限","仅要","只接受","仅接受","只推荐","仅推荐","不接受替代","不要替代","不要近似","不考虑其他","不考虑其它",
            "不要其他颜色","不要其它颜色","别的颜色不要","其他颜色不要","只找","只想要","就要","一定要","务必","严格","非它不可").stream().anyMatch(evidence::contains);
    }
    private static boolean explicitOptionalColorEvidence(String evidence){
        return List.of("最好","优先","尽量","偏好","倾向","更喜欢","也可以","也行","都行","不限","不限定","不限制","不强求","不必","不一定","非必须","非必需").stream().anyMatch(evidence::contains);
    }
    public static boolean covers(ColorConstraint c,String category){return "ALL".equals(c.category())||WardrobeSearchCriteria.categories(c.category()).containsAll(WardrobeSearchCriteria.categories(category));}
    public static boolean matchesQuery(ColorConstraint c,String color){return c.value().equals(FashionColorTaxonomy.code(color).replace("EXACT:",""));}
    public static FashionProductSearch bindSearchColor(FashionProductSearch request){
        if(request.categoryCode()==null||request.categoryCode().isBlank())return request;
        String savedCategory=Objects.toString(VisualRecommendationContext.facts().query().get("category"),"");
        String category=!savedCategory.isBlank()&&WardrobeSearchCriteria.categories(request.categoryCode()).containsAll(WardrobeSearchCriteria.categories(savedCategory))
            ?savedCategory:request.categoryCode();
        if(!category.equals(request.categoryCode()))com.example.ykdsummer.ai.orchestration.PipelineDiagnostics.record("SEARCH_CATEGORY_BOUND",Map.of(
            "toolCategory",request.categoryCode(),"effectiveCategory",category,"authority","confirmedSearchSheet"));
        var conditions=EffectiveColorContext.effective().constraints().stream().filter(c->c.operation()==ColorConstraint.Operation.INCLUDE
            &&c.strength()==ColorConstraint.Strength.HARD&&c.coverage()==ColorConstraint.Coverage.PRIMARY&&covers(c,category)).toList();
        String color=conditions.size()==1?conditions.getFirst().searchColor():request.color();
        var old=request.exclusions();var remaining=EffectiveColorContext.current().remainingLegacyExclusions(category,old.colors());
        var exclusions=new FashionSearchExclusions(old.categoryCodes(),remaining,old.materials(),old.patterns(),old.sleeveCodes(),old.collarCodes(),old.closureCodes(),old.legShapeCodes());
        if(!remaining.equals(old.colors()))com.example.ykdsummer.ai.orchestration.PipelineDiagnostics.record("COLOR_FILTER_DELEGATED",Map.of(
            "category",request.categoryCode(),"legacyColors",old.colors(),"remaining",remaining,"authority","effectiveColorPolicy","constraints",EffectiveColorContext.current().constraints()));
        if(category.equals(request.categoryCode())&&Objects.equals(color,request.color())&&exclusions.equals(old))return request;
        return new FashionProductSearch(request.keyword(),category,color,request.styleTag(),request.seasonTag(),request.occasionTag(),request.fitCode(),request.minPrice(),request.maxPrice(),request.limit(),exclusions,request.allowedRelaxations());
    }
    public static String notice(List<ColorConstraint> conditions){
        return conditions.stream().filter(ColorConstraint::interpreted).map(c->"按"+FashionColorTaxonomy.label(c.interpretationFamily().isBlank()?c.value():c.interpretationFamily())+"系为你选替代款。").distinct().collect(java.util.stream.Collectors.joining());
    }
}
