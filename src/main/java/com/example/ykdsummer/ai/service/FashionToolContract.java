package com.example.ykdsummer.ai.service;

import com.example.ykdsummer.fashion.domain.FashionAttributeCatalog;
import com.example.ykdsummer.fashion.application.EffectiveColorContext;
import com.example.ykdsummer.ai.orchestration.PipelineDiagnostics;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.metadata.ToolMetadata;
import java.util.*;

/** Exposes the shared enums on existing Java tools and checks arguments before invoking them. */
final class FashionToolContract implements ToolCallback {
    private static final ObjectMapper JSON=new ObjectMapper();
    private static final Set<String> SEARCH_TOOLS=Set.of("search_fashion_products","search_temporary_garment_candidates",
        "recommend_external_companion_garments","recommend_cross_source_companion","find_external_outfits","search_wardrobe","search_wardrobe_semantic","search_fashion_references");
    private static final Map<String,String> DIMENSIONS=Map.ofEntries(Map.entry("categoryCode","CATEGORY"),Map.entry("targetCategory","CATEGORY"),Map.entry("targetCategoryCode","CATEGORY"),
        Map.entry("color","COLOR"),Map.entry("fitCode","FIT"),Map.entry("styleTag","STYLE"),Map.entry("occasionTag","OCCASION"),Map.entry("seasonTag","SEASON"),
        Map.entry("excludedColors","COLOR"),Map.entry("excludedCategories","CATEGORY"),Map.entry("excludedPatterns","PATTERN"),
        Map.entry("patternCode","PATTERN"),Map.entry("lengthCode","LENGTH"),Map.entry("silhouetteCode","SILHOUETTE"),
        Map.entry("styleTags","STYLE"),Map.entry("seasonTags","SEASON"),Map.entry("occasionTags","OCCASION"));
    private final ToolCallback delegate;
    private FashionToolContract(ToolCallback delegate){this.delegate=delegate;}
    static ToolCallback wrap(ToolCallback tool){return SEARCH_TOOLS.contains(tool.getToolDefinition().name())?new FashionToolContract(tool):tool;}
    @Override public ToolDefinition getToolDefinition(){
        var original=delegate.getToolDefinition();
        try {
            var schema=(ObjectNode)JSON.readTree(original.inputSchema());var properties=schema.path("properties");
            for(var entry:DIMENSIONS.entrySet())if(properties.path(entry.getKey()).isObject()) {
                var property=(ObjectNode)properties.get(entry.getKey());
                var values=new TreeSet<>(FashionAttributeCatalog.allowed(entry.getValue()));
                if(!property.path("type").asText().equals("array"))values.add("");
                ObjectNode valueNode=property.path("type").asText().equals("array")?(ObjectNode)property.withObject("items"):property;
                valueNode.set("enum",JSON.valueToTree(values));
            }
            if(properties.path("searchMode").isObject())((ObjectNode)properties.get("searchMode")).set("enum",JSON.valueToTree(List.of("SIMILAR","COMPANION")));
            if(properties.path("limit").isObject())((ObjectNode)properties.get("limit")).put("minimum",1).put("maximum",maximumLimit());
            if(properties.path("sourceScope").isObject()&&original.name().equals("search_fashion_products"))
                ((ObjectNode)properties.get("sourceScope")).set("enum",JSON.valueToTree(List.of("EXTERNAL_CANDIDATE")));
            if(properties.has("filters"))((ObjectNode)properties).set("filters",filtersSchema());
            bindConfirmedPhotoSchema(original.name(),(ObjectNode)properties);
            return ToolDefinition.builder().name(original.name()).description(original.description()+" 属性合同版本："+FashionAttributeCatalog.VERSION).inputSchema(schema.toString()).build();
        }catch(Exception invalid){throw new IllegalStateException("Cannot build fashion tool contract: "+original.name(),invalid);}
    }
    @Override public ToolMetadata getToolMetadata(){return delegate.getToolMetadata();}
    private static void bindConfirmedPhotoSchema(String name,ObjectNode properties){
        var photo=com.example.ykdsummer.ai.orchestration.ConfirmedPhotoMatchContext.current();
        if(photo==null||!name.equals("search_temporary_garment_candidates"))return;
        fixedString(properties,"referenceId",photo.reference().id());
        fixedString(properties,"searchMode","COMPANION");
        fixedString(properties,"targetCategory",photo.targetCategory());
        var saved=JSON.valueToTree(com.example.ykdsummer.fashion.application.VisualRecommendationContext.facts().query());
        for(var e:Map.of("color","color","fitCode","fit","styleTag","style","patternCode","pattern").entrySet())
            fixedString(properties,e.getKey(),saved.path(e.getValue()).asText(""));
        var negative=new LinkedHashMap<String,Set<String>>();
        saved.path("excluded").properties().forEach(e->{var values=new LinkedHashSet<String>();e.getValue().forEach(v->values.add(v.asText()));negative.put(e.getKey(),values);});
        for(var c:EffectiveColorContext.current().constraints())if(c.operation()==com.example.ykdsummer.fashion.domain.ColorConstraint.Operation.EXCLUDE
                &&c.strength()==com.example.ykdsummer.fashion.domain.ColorConstraint.Strength.HARD
                &&com.example.ykdsummer.fashion.application.EffectiveColorPolicy.overlaps(c.category(),photo.targetCategory())
                &&c.matchScope()!=com.example.ykdsummer.fashion.domain.ColorConstraint.MatchScope.TONE)
            negative.computeIfAbsent("COLOR",k->new LinkedHashSet<>()).add(c.value());
        for(var e:Map.of("excludedColors","COLOR","excludedPatterns","PATTERN","excludedCategories","CATEGORY").entrySet())
            fixedArray(properties,e.getKey(),negative.getOrDefault(e.getValue(),Set.of()));
        var filters=properties.path("filters").path("properties");
        if(filters instanceof ObjectNode fields){
            FILTER_FIELDS.keySet().forEach(field->fixedString(fields,field,saved.path(field).asText("")));
            if(fields.path("excluded").path("properties") instanceof ObjectNode excluded)
                new ArrayList<>(excluded.properties()).forEach(e->fixedArray(excluded,e.getKey(),negative.getOrDefault(e.getKey(),Set.of())));
            if(fields.path("shape").path("properties") instanceof ObjectNode shape)
                new ArrayList<>(shape.properties()).forEach(e->fixedString(shape,e.getKey(),saved.path("shape").path(e.getKey()).asText("")));
        }
    }
    private static void fixedString(ObjectNode properties,String field,String value){
        if(properties.path(field) instanceof ObjectNode node){
            node.set("enum",JSON.valueToTree(List.of(value)));
            node.put("description","本轮后台已确认值："+value+"。可选字段可省略，不能自行新增或改写条件。");
        }
    }
    private static void fixedArray(ObjectNode properties,String field,Set<String> values){
        if(properties.path(field) instanceof ObjectNode node){
            node.put("maxItems",values.size());node.put("uniqueItems",true);
            var item=node.putObject("items").put("type","string");
            if(!values.isEmpty())item.set("enum",JSON.valueToTree(new TreeSet<>(values)));
            node.put("description","仅可复制本轮已确认的取值："+new TreeSet<>(values)+"；可省略，由后台执行完整条件。不要扩写同色系或新增排除。");
        }
    }
    @Override public String call(String input){return execute(input,null);}
    @Override public String call(String input,ToolContext context){return execute(input,context);}
    private String execute(String input,ToolContext context){
        String checked;
        try{checked=validated(input);}catch(IllegalArgumentException invalid){
            return com.example.ykdsummer.ai.orchestration.AgentRecovery.error("INVALID_FASHION_ARGUMENTS","arguments",Objects.toString(invalid.getMessage(),"参数不合法"),"REPAIR_ARGUMENTS");
        }
        return context==null?delegate.call(checked):delegate.call(checked,context);
    }
    private String validated(String input){
        try {
            var arguments=JSON.readTree(input);
            if(!arguments.isObject())throw new IllegalArgumentException("Tool arguments must be an object");
            var schema=JSON.readTree(delegate.getToolDefinition().inputSchema());
            for(var field:arguments.properties())if(!schema.path("properties").has(field.getKey()))throw new IllegalArgumentException("Unknown tool argument: "+field.getKey());
            for(var required:schema.path("required"))if(!arguments.hasNonNull(required.asText()))throw new IllegalArgumentException("Missing required tool argument: "+required.asText());
            String category=arguments.path("targetCategory").asText(arguments.path("targetCategoryCode").asText(arguments.path("categoryCode").asText("")));
            normalizeBoundTone((ObjectNode)arguments,"color",category);
            if(arguments.path("filters") instanceof ObjectNode filters)normalizeBoundTone(filters,"color",category);
            for(var entry:DIMENSIONS.entrySet())if(arguments.has(entry.getKey())&&!arguments.get(entry.getKey()).isNull()) {
                var node=arguments.get(entry.getKey());
                if(schema.path("properties").path(entry.getKey()).path("type").asText().equals("array")) {
                    if(!node.isArray()||node.size()>24)throw new IllegalArgumentException(entry.getKey()+" must be an array of at most 24 values");
                    var normalized=new ArrayList<String>();for(var value:node){if(!value.isTextual())throw new IllegalArgumentException(entry.getKey()+" requires strings");normalized.add(FashionAttributeCatalog.normalize(entry.getValue(),category,value.asText()));}
                    ((ObjectNode)arguments).set(entry.getKey(),JSON.valueToTree(normalized));
                }else {
                    if(!node.isTextual())throw new IllegalArgumentException(entry.getKey()+" must be a string");
                    ((ObjectNode)arguments).put(entry.getKey(),FashionAttributeCatalog.normalize(entry.getValue(),category,node.asText()));
                }
            }
            if(arguments.hasNonNull("filters"))validateFilters((ObjectNode)arguments,category);
            if(arguments.hasNonNull("searchMode")&&!Set.of("SIMILAR","COMPANION").contains(arguments.path("searchMode").asText()))throw new IllegalArgumentException("Unknown searchMode");
            if(delegate.getToolDefinition().name().equals("search_fashion_products")&&!arguments.path("sourceScope").asText().equals("EXTERNAL_CANDIDATE"))throw new IllegalArgumentException("sourceScope must be EXTERNAL_CANDIDATE");
            if(arguments.hasNonNull("limit")&&(!arguments.path("limit").isIntegralNumber()||arguments.path("limit").asInt()<1||arguments.path("limit").asInt()>maximumLimit()))throw new IllegalArgumentException("limit must be an integer from 1 to "+maximumLimit());
            String effectiveCategory=arguments.path("targetCategory").asText(arguments.path("targetCategoryCode").asText(arguments.path("categoryCode").asText("")));
            EffectiveColorContext.effective().verifyRequestedColor(effectiveCategory,arguments.path("color").asText(""));
            if(arguments.hasNonNull("filters"))EffectiveColorContext.effective().verifyRequestedColor(effectiveCategory,arguments.path("filters").path("color").asText(""));
            var quote=com.example.ykdsummer.ai.orchestration.QuotedImageContext.current();
            if(quote!=null&&delegate.getToolDefinition().name().equals("search_temporary_garment_candidates")){
                var plan=com.example.ykdsummer.ai.orchestration.AgentSessionContext.currentRoutePlan();
                if(plan==null||plan.references().stream().noneMatch(r->r.type().equals("TEMPORARY_GARMENT")&&r.id().equals(arguments.path("referenceId").asText())&&com.example.ykdsummer.ai.orchestration.QuotedImageContext.ownSource(r.assetId(),r.version())))
                    throw new IllegalArgumentException("只能使用明确引用照片里已校验的衣物，不能使用另一张照片的旧引用");
            }
            verifySavedConditions(arguments,effectiveCategory);
            var photo=com.example.ykdsummer.ai.orchestration.ConfirmedPhotoMatchContext.current();
            if(photo!=null) {
                if(!delegate.getToolDefinition().name().equals("search_temporary_garment_candidates")
                        ||!photo.reference().id().equals(arguments.path("referenceId").asText())
                        ||!photo.targetCategory().equals(effectiveCategory)||!"COMPANION".equals(arguments.path("searchMode").asText()))
                    throw new IllegalArgumentException("保留已确认的本人衣物引用及目标类别，使用COMPANION搭配检索");
            }
            PipelineDiagnostics.record("TOOL_ARGUMENTS_VALIDATED",Map.of("tool",delegate.getToolDefinition().name(),"attributeVersion",FashionAttributeCatalog.VERSION,"arguments",arguments));
            return arguments.toString();
        }catch(Exception invalid){
            PipelineDiagnostics.record("TOOL_ARGUMENTS_REJECTED",Map.of("tool",delegate.getToolDefinition().name(),"reason",Objects.toString(invalid.getMessage(),"Invalid tool arguments")));
            throw invalid instanceof IllegalArgumentException argument?argument:new IllegalArgumentException("Invalid fashion tool arguments",invalid);
        }
    }
    /** DARK/LIGHT are policy tones, never invented color codes or an extra scalar filter. */
    private static void normalizeBoundTone(ObjectNode arguments,String field,String category){
        var node=arguments.path(field);if(!node.isTextual()||!Set.of("DARK","LIGHT").contains(node.asText()))return;
        String value=node.asText();
        boolean bound=EffectiveColorContext.effective().constraints().stream().anyMatch(c->
            c.operation()==com.example.ykdsummer.fashion.domain.ColorConstraint.Operation.INCLUDE
            &&c.matchScope()==com.example.ykdsummer.fashion.domain.ColorConstraint.MatchScope.TONE&&c.value().equals(value)
            &&com.example.ykdsummer.fashion.application.EffectiveColorPolicy.overlaps(c.category(),category));
        if(!bound)return; // The ordinary color enum check rejects unbound or conflicting tones.
        arguments.put(field,"");
        PipelineDiagnostics.record("TOOL_COLOR_POLICY_BOUND",Map.of("field",field,"tone",value,"category",category,"authority","effectiveColorPolicy"));
    }
    private void verifySavedConditions(JsonNode arguments,String category){
        if(delegate.getToolDefinition().name().equals("find_external_outfits"))return;
        var facts=com.example.ykdsummer.fashion.application.VisualRecommendationContext.facts().query();
        if(facts.isEmpty())return;
        var saved=JSON.valueToTree(facts);
        var expectedCategories=new HashSet<>(com.example.ykdsummer.fashion.domain.WardrobeSearchCriteria.categories(saved.path("category").asText()));
        if(saved.path("categories").isArray()&&!saved.path("categories").isEmpty()){expectedCategories.clear();for(var c:saved.path("categories"))expectedCategories.addAll(com.example.ykdsummer.fashion.domain.WardrobeSearchCriteria.categories(c.asText()));}
        if(!category.isBlank()&&!expectedCategories.isEmpty()&&!com.example.ykdsummer.fashion.domain.WardrobeSearchCriteria.categories(category).containsAll(expectedCategories))
            throw new IllegalArgumentException("category与当前已确认的目标部位不一致，应为"+saved.path("category").asText());
        var filters=arguments.path("filters");
        for(var entry:FILTER_FIELDS.entrySet()){
            String field=entry.getKey(),actual=filters.path(field).asText("");
            if(actual.isBlank())actual=arguments.path(switch(field){case "fit"->"fitCode";case "style"->"styleTag";case "pattern"->"patternCode";default->field;}).asText("");
            if(actual.isBlank())continue;
            // Color OR/alternatives are validated against the complete effective color policy above.
            if(field.equals("color")&&!EffectiveColorContext.current().constraints().isEmpty())continue;
            String expected=FashionAttributeCatalog.normalize(entry.getValue(),category,saved.path(field).asText(""));
            if(!actual.equals(expected))throw new IllegalArgumentException("filters."+field+"="+actual+"不是当前已确认的硬条件；当前值="+expected+"。偏好只能影响排序，浅色不代表MINIMAL风格");
        }
        for(var field:filters.path("shape").properties())if(!field.getValue().asText().isBlank()&&!field.getValue().equals(saved.path("shape").path(field.getKey())))
            throw new IllegalArgumentException("filters.shape."+field.getKey()+"改变了已确认条件");
        for(var entry:Map.of("lengthCode","LENGTH","silhouetteCode","SILHOUETTE").entrySet())if(!arguments.path(entry.getKey()).asText().isBlank()&&!arguments.path(entry.getKey()).asText().equals(saved.path("shape").path(entry.getValue()).asText()))
            throw new IllegalArgumentException(entry.getKey()+"改变了已确认的版型条件");
        var excluded=filters.path("excluded").isObject()?(ObjectNode)filters.path("excluded").deepCopy():JSON.createObjectNode();
        for(var entry:Map.of("excludedColors","COLOR","excludedPatterns","PATTERN","excludedCategories","CATEGORY").entrySet())if(arguments.path(entry.getKey()).isArray())excluded.set(entry.getValue(),arguments.path(entry.getKey()));
        for(var field:excluded.properties())for(var value:field.getValue()){
            boolean exists=false;for(var expected:saved.path("excluded").path(field.getKey()))if(expected.equals(value))exists=true;
            if(!exists&&field.getKey().equals("COLOR"))exists=EffectiveColorContext.current().constraints().stream().anyMatch(c->c.operation()==com.example.ykdsummer.fashion.domain.ColorConstraint.Operation.EXCLUDE&&c.value().equals(value.asText()));
            if(!exists)throw new IllegalArgumentException("filters.excluded."+field.getKey()+"增加了未确认的排除条件："+value.asText());
        }
    }
    private static final Map<String,String> FILTER_FIELDS=Map.of("color","COLOR","fit","FIT","style","STYLE","pattern","PATTERN","appearance","FABRIC_APPEARANCE");
    private static ObjectNode enumSchema(String dimension) {
        var result=JSON.createObjectNode().put("type","string");var values=new TreeSet<>(FashionAttributeCatalog.allowed(dimension));values.add("");result.set("enum",JSON.valueToTree(values));return result;
    }
    private static ObjectNode filtersSchema() {
        var schema=JSON.createObjectNode().put("type","object").put("additionalProperties",false);
        schema.put("description","用户明确的可见属性。color只填标准色码；浅色/深色是明度条件，不能填入color，也不代表MINIMAL风格；已保存的明度和排除要求由后端执行。");
        var props=schema.putObject("properties");FILTER_FIELDS.forEach((field,dimension)->props.set(field,enumSchema(dimension)));
        var excluded=props.putObject("excluded").put("type","object").put("additionalProperties",false).putObject("properties");
        for(String dimension:com.example.ykdsummer.fashion.domain.FashionVisualFeatures.DIMENSIONS)if(!FashionAttributeCatalog.allowed(dimension).isEmpty()&&!dimension.equals("FIT_DIRECTION"))
            excluded.putObject(dimension).put("type","array").put("maxItems",6).set("items",enumSchema(dimension));
        var shape=props.putObject("shape").put("type","object").put("additionalProperties",false).putObject("properties");
        for(String dimension:com.example.ykdsummer.fashion.domain.FashionVisualFeatures.SHAPE_DIMENSIONS)shape.set(dimension,enumSchema(dimension));
        return schema;
    }
    private static void validateFilters(ObjectNode arguments,String category) {
        var filters=arguments.get("filters");if(!filters.isObject())throw new IllegalArgumentException("filters must be an object");
        for(var field:filters.properties()) {
            String key=field.getKey();var value=field.getValue();
            if(FILTER_FIELDS.containsKey(key)) {
                if(!value.isTextual())throw new IllegalArgumentException("filters."+key+" must be a string");
                ((ObjectNode)filters).put(key,FashionAttributeCatalog.normalize(FILTER_FIELDS.get(key),category,value.asText()));
            } else if(!Set.of("excluded","shape").contains(key))throw new IllegalArgumentException("Unknown filters field: "+key);
        }
        for(String key:List.of("excluded","shape"))if(filters.has(key)&&!filters.path(key).isObject())throw new IllegalArgumentException("filters."+key+" must be an object");
        var checked=JSON.convertValue(filters,com.example.ykdsummer.fashion.domain.FashionCompanionFilters.class);
        var shape=FashionAttributeCatalog.shape(category,checked.shape());
        var canonical=(ObjectNode)JSON.valueToTree(checked);canonical.set("shape",JSON.valueToTree(shape));arguments.set("filters",canonical);
    }
    private int maximumLimit(){return delegate.getToolDefinition().name().equals("search_temporary_garment_candidates")?8:delegate.getToolDefinition().name().equals("search_fashion_products")?12:24;}
}
