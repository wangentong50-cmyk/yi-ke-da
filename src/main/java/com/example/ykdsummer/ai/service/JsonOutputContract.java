package com.example.ykdsummer.ai.service;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Versioned API contracts. Business authorization remains in each task's validator. */
public enum JsonOutputContract {
    GENERIC, COLOR_INTERPRETATION, ROUTE, GUIDE_ACTION, PHOTO_REQUIREMENTS, RECOVERY,
    MEMORY_VERIFY, MEMORY_POLICY_VERIFY, EXPERT_PROPOSAL, EXPERT_REVIEW, FILTER_VERIFY, PLAN_FILTER_VERIFY, QUOTED_PAID_ACTION, COLOR_CONDITION_REPAIR;

    private static Map<String,Object> preservedReference(){return object("role",enumeration("TOP","BOTTOM","OUTERWEAR"),"origin",enumeration(new java.util.TreeSet<>(com.example.ykdsummer.fashion.domain.FashionPreservedGarment.ORIGINS).toArray(String[]::new)),"id",type("string"),"evidence",type("string"));}
    public String version() { return this==ROUTE?"v9":this==GUIDE_ACTION?"v11":this==FILTER_VERIFY?"v2":"v1"; }
    public String schemaName() { return name().toLowerCase(java.util.Locale.ROOT) + "_" + version(); }

    /** Only these small, closed contracts are eligible for the first strict-schema rollout. */
    public boolean supportsStrictSchema() {
        return Set.of(COLOR_INTERPRETATION, ROUTE, RECOVERY, MEMORY_VERIFY, MEMORY_POLICY_VERIFY, EXPERT_PROPOSAL, EXPERT_REVIEW,FILTER_VERIFY,PLAN_FILTER_VERIFY,QUOTED_PAID_ACTION,COLOR_CONDITION_REPAIR).contains(this);
    }

    public Map<String, Object> schema() {
        return switch (this) {
            case COLOR_CONDITION_REPAIR -> object("colors",com.example.ykdsummer.fashion.domain.ColorConditionSchema.conditions());
            case QUOTED_PAID_ACTION -> object("allowed",type("boolean"),"evidence",type("string"));
            case FILTER_VERIFY -> object("allowed",type("boolean"),"problem",type("string"),
                "updateMode",enumeration("NEW_TARGET","REFINE","CONTINUE"),
                "changedFields",array(enumeration(com.example.ykdsummer.fashion.application.FashionSearchPlanVerifier.FIELDS.toArray(String[]::new))),
                "clearedFields",array(enumeration(com.example.ykdsummer.fashion.application.FashionSearchPlanVerifier.FIELDS.toArray(String[]::new))));
            case PLAN_FILTER_VERIFY -> object("allowed",type("boolean"),"problem",type("string"),
                "updateMode",enumeration("NEW_TARGET","REFINE","CONTINUE"),
                "changedFields",array(enumeration(com.example.ykdsummer.fashion.application.FashionSearchPlanVerifier.PLAN_FIELDS.toArray(String[]::new))),
                "clearedFields",array(enumeration(com.example.ykdsummer.fashion.application.FashionSearchPlanVerifier.PLAN_FIELDS.toArray(String[]::new))));
            case GUIDE_ACTION -> withOptional(withOptional(withOptional(photoAnchorFields(withOptional(withOptional(object("action",enumeration("SEARCH","COMPANION_SEARCH","PHOTO_CONTINUE","NEXT_BATCH","APPROVE","CANCEL","MEMORY_SOFT","MEMORY_SCENARIO","MEMORY_CHANGED","FEEDBACK","SINGLE_TRY_ON","CLARIFY","OTHER"),
                "searchScope",enumeration("SINGLE_ITEM","COMPANION","FULL_OUTFIT","NONE"),"colors",com.example.ykdsummer.fashion.domain.ColorConditionSchema.conditions(),
                "confidence",type("number"),"anchorIntent",enumeration("EXPLICIT","INDEPENDENT","UNSPECIFIED"),"anchorEvidence",type("string"),
                "experts",array(enumeration("RETRIEVAL_DIAGNOSTIC","STYLIST","CRITIC")),"clearOccasion",type("boolean"),"sharedRequirementsChanged",type("boolean"),
                "query",guideQuery(false),"excludedSource",enumeration("NONE","CURRENT_MESSAGE","SAVED_QUERY"),"negativeEvidence",type("string"),
                "proposalIndex",type("integer"),"proposalQueryPatch",guideQuery(true),"conflictKey",type("string"),"candidateId",type("string"),
                "anchorCandidateId",type("string"),"reasons",array(type("string")),"question",type("string")),"anchorReferenceId",type("string")),"queryUpdateMode",enumeration("NEW_TARGET","REFINE","CONTINUE"))),"preserved",array(preservedReference())),"includeSeen",type("boolean")),"includeSeenEvidence",type("string"));
            case PHOTO_REQUIREMENTS -> object("changed",type("boolean"),"confidence",type("number"),"query",guideQuery(true));
            case COLOR_INTERPRETATION -> object("candidateColors",array(type("string")),"ambiguous",type("boolean"));
            case ROUTE -> object(
                "decision", enumeration("ROUTE", "CLARIFY", "ABSTAIN"),
                "intent", type("string"), "action", type("string"),
                "capabilityPackages", array(type("string")), "tools", array(type("string")),
                "references", array(object("type", type("string"), "id", type("string"),
                    "assetId", type("string"), "version", type("integer"))),
                "source", enumeration("UNSPECIFIED", "PERSONAL_WARDROBE", "EXTERNAL_CANDIDATE",
                    "PUBLIC_REFERENCE", "CROSS_SOURCE", "TEMPORARY_IMAGE"),
                "targetSlot", type("string"),
                "constraints", object("category", attribute("CATEGORY",true), "hard", array(type("string")),
                    "soft", array(type("string")), "colors",com.example.ykdsummer.fashion.domain.ColorConditionSchema.conditions(),
                    "preserved",array(preservedReference()),
                    "garments",array(object("role",enumeration("TOP","BOTTOM","OUTERWEAR"),"category",attribute("CATEGORY",false),"evidence",type("string"),
                        "predicates",array(object("attribute",enumeration("CATEGORY","STYLE","FIT","PATTERN","SILHOUETTE","LENGTH","SLEEVE","COLLAR","CLOSURE","LEG_SHAPE","THICKNESS"),
                            "polarity",enumeration("INCLUDE","EXCLUDE"),"value",type("string"),"strength",enumeration("HARD","SOFT","SOFT_FAMILY"),"evidence",type("string")))))),
                "steps", array(object("id", type("string"), "operation", type("string"),
                    "tool", type("string"), "dependsOn", array(type("string")))),
                "generateImage", type("boolean"), "confidence", type("number"),
                "question", type("string"), "experts", array(enumeration("RETRIEVAL_DIAGNOSTIC", "STYLIST", "CRITIC")));
            case RECOVERY -> object("action", enumeration("CONTINUE_PLAN", "STATUS_PLAN", "OTHER"),
                "confidence", type("number"));
            case MEMORY_VERIFY -> object("allowed", type("boolean"), "confidence", type("number"),
                "dimension", type("string"), "value", type("string"), "polarity", type("string"),
                "category", type("string"));
            case MEMORY_POLICY_VERIFY -> object("allowed", type("boolean"), "confidence", type("number"),
                "dimension", type("string"), "value", type("string"), "polarity", type("string"),
                "category", type("string"), "strength", enumeration("PREFER", "SOFT", "EXCLUDE"));
            case EXPERT_REVIEW -> object("decision", expertDecision(),
                "approvedProposalHash", type("string"), "issues", array(issue()));
            case EXPERT_PROPOSAL -> object("decision", expertDecision(), "rankedCandidates",
                array(object("candidateId", type("string"), "assetVersion", type("integer"))),
                "issues", array(issue()));
            default -> throw new IllegalStateException("No strict API schema for " + this);
        };
    }

    /** Validates our deliberately limited schema vocabulary, not arbitrary user-supplied JSON Schema. */
    boolean matches(JsonNode value, com.fasterxml.jackson.databind.ObjectMapper mapper) {
        return (supportsStrictSchema()||this==GUIDE_ACTION||this==PHOTO_REQUIREMENTS) && matches(value, mapper.valueToTree(schema()));
    }
    String problem(JsonNode value,com.fasterxml.jackson.databind.ObjectMapper mapper){return problem(value,mapper.valueToTree(schema()),"$");}
    List<String> problems(JsonNode value,com.fasterxml.jackson.databind.ObjectMapper mapper){
        var result=new java.util.ArrayList<String>();collectProblems(value,mapper.valueToTree(schema()),"$",result);return List.copyOf(result);
    }
    private static void collectProblems(JsonNode value,JsonNode schema,String path,List<String> result){
        if(result.size()>=12||matches(value,schema))return;
        if(schema.has("anyOf")){
            if(value!=null)for(var branch:schema.path("anyOf"))if(branch.path("properties").path("matchScope").path("enum").has(0)
                    &&branch.path("properties").path("matchScope").path("enum").get(0).equals(value.path("matchScope"))){collectProblems(value,branch,path,result);return;}
        }else if(value!=null&&value.isObject()&&schema.path("type").asText().equals("object")){
            var properties=schema.path("properties");
            for(var required:schema.path("required"))if(!value.has(required.asText()))result.add(path+"."+required.asText()+": missing required field");
            for(var field:value.properties())if(!properties.has(field.getKey()))result.add(path+"."+field.getKey()+": unknown field");else collectProblems(field.getValue(),properties.get(field.getKey()),path+"."+field.getKey(),result);
            return;
        }else if(value!=null&&value.isArray()&&schema.path("type").asText().equals("array")){
            if(schema.has("maxItems")&&value.size()>schema.path("maxItems").asInt())result.add(path+": at most "+schema.path("maxItems").asInt()+" items; received "+value.size());
            for(int i=0;i<value.size()&&result.size()<12;i++)collectProblems(value.get(i),schema.path("items"),path+"["+i+"]",result);
            return;
        }
        result.add(problem(value,schema,path));
    }
    private static String problem(JsonNode value,JsonNode schema,String path){
        if(value==null)return path+": missing required field";
        if(schema.has("anyOf")){
            for(var branch:schema.path("anyOf"))if(matches(value,branch))return "";
            for(var branch:schema.path("anyOf"))if(branch.path("properties").path("matchScope").path("enum").has(0)
                    &&branch.path("properties").path("matchScope").path("enum").get(0).equals(value.path("matchScope")))return problem(value,branch,path);
            return path+": matchScope must select one valid TONE/SHADE/FAMILY representation";
        }
        if(schema.has("enum")&&!java.util.stream.StreamSupport.stream(schema.path("enum").spliterator(),false).anyMatch(value::equals))
            return path+": unsupported value "+value+"; allowed="+schema.path("enum");
        if(value.isObject()&&schema.path("type").asText().equals("object")){
            var properties=schema.path("properties");
            for(var required:schema.path("required"))if(!value.has(required.asText()))return path+"."+required.asText()+": missing required field";
            for(var field:value.properties()){
                if(!properties.has(field.getKey()))return path+"."+field.getKey()+": unknown field";
                if(!matches(field.getValue(),properties.get(field.getKey())))return problem(field.getValue(),properties.get(field.getKey()),path+"."+field.getKey());
            }
        }else if(value.isArray()&&schema.path("type").asText().equals("array")){
            if(schema.has("maxItems")&&value.size()>schema.path("maxItems").asInt())return path+": at most "+schema.path("maxItems").asInt()+" items; received "+value.size();
            for(int i=0;i<value.size();i++)if(!matches(value.get(i),schema.path("items")))return problem(value.get(i),schema.path("items"),path+"["+i+"]");
        }
        return path+": expected "+schema.path("type").asText()+", received "+value.getNodeType();
    }

    private static boolean matches(JsonNode value, JsonNode schema) {
        if (value == null) return false;
        if(schema.has("anyOf")){for(var branch:schema.path("anyOf"))if(matches(value,branch))return true;return false;}
        boolean correctType = switch (schema.path("type").asText()) {
            case "object" -> value.isObject();
            case "array" -> value.isArray();
            case "string" -> value.isTextual();
            case "boolean" -> value.isBoolean();
            case "number" -> value.isNumber() && Double.isFinite(value.asDouble());
            case "integer" -> value.isIntegralNumber();
            default -> false;
        };
        if (!correctType) return false;
        if (schema.has("enum")) {
            boolean found = false;
            for (JsonNode option : schema.get("enum")) if (option.equals(value)) found = true;
            if (!found) return false;
        }
        if (value.isObject()) {
            JsonNode properties = schema.path("properties");
            for(var key:schema.path("required"))if(!value.has(key.asText()))return false;
            if(!schema.path("additionalProperties").asBoolean(false))for(var key:value.properties())if(!properties.has(key.getKey()))return false;
            var fields = value.properties().iterator();
            while (fields.hasNext()) {
                var field = fields.next();
                if (properties.has(field.getKey())&&!matches(field.getValue(), properties.get(field.getKey()))) return false;
            }
        } else if (value.isArray()) {
            if(schema.has("maxItems")&&value.size()>schema.path("maxItems").asInt())return false;
            for (JsonNode item : value) if (!matches(item, schema.path("items"))) return false;
        }
        return true;
    }

    private static Map<String, Object> expertDecision() {
        return enumeration("PASS", "REVISE", "NEED_INFO", "ABSTAIN");
    }
    private static Map<String, Object> issue() {
        return enumeration("NO_MATCH", "INSUFFICIENT_NEW_CANDIDATES", "STYLE_CONFLICT", "COLOR_HARMONY",
            "PROPORTION", "EVIDENCE_MISSING", "CONSTRAINT_CONFLICT");
    }
    private static Map<String, Object> type(String type) { return Map.of("type", type); }
    private static Map<String,Object> attribute(String dimension,boolean blank) {
        var values=new java.util.TreeSet<>(com.example.ykdsummer.fashion.domain.FashionAttributeCatalog.allowed(dimension));
        if(dimension.equals("COLOR"))for(String color:List.copyOf(values))values.add("EXACT_"+color);
        if(blank)values.add("");return enumeration(values.toArray(String[]::new));
    }
    private static Map<String,Object> optionalObject(Map<String,Object> properties) {
        return Map.of("type","object","properties",properties,"required",List.of(),"additionalProperties",false);
    }
    private static Map<String,Object> withOptional(Map<String,Object> schema,String key,Map<String,Object> property){
        var result=new LinkedHashMap<String,Object>(schema);
        @SuppressWarnings("unchecked") var original=(Map<String,Object>)schema.get("properties");
        var properties=new LinkedHashMap<String,Object>(original);properties.put(key,property);result.put("properties",properties);return result;
    }
    private static Map<String,Object> photoAnchorFields(Map<String,Object> schema){
        return withOptional(withOptional(withOptional(schema,"anchorSource",enumeration("PHOTO","CATALOG","INDEPENDENT","NONE")),"anchorPhotoId",type("string")),"anchorGarmentId",type("string"));
    }
    private static Map<String,Object> guideQuery(boolean patch) {
        var shape=new LinkedHashMap<String,Object>();var excluded=new LinkedHashMap<String,Object>();var preferred=new LinkedHashMap<String,Object>();
        for(String d:com.example.ykdsummer.fashion.domain.FashionVisualFeatures.DIMENSIONS)if(!d.equals("FIT_DIRECTION")){
            excluded.put(d,array(attribute(d,false)));
            if(!Set.of("COLOR","COLOR_TONE").contains(d))preferred.put(d,attribute(d,true));
            if(com.example.ykdsummer.fashion.domain.FashionVisualFeatures.SHAPE_DIMENSIONS.contains(d))shape.put(d,attribute(d,true));
        }
        var q=object("category",attribute("CATEGORY",true),"color",attribute("COLOR",true),"fit",attribute("FIT",true),
            "style",attribute("STYLE",true),"pattern",attribute("PATTERN",true),"appearance",attribute("FABRIC_APPEARANCE",true),
            "occasion",attribute("OCCASION",true),"offSeason",type("boolean"),"layering",type("boolean"),"unverifiable",type("string"),
            "excluded",optionalObject(excluded),"shape",optionalObject(shape),"categories",array(attribute("CATEGORY",false)),
            "preferred",optionalObject(preferred),"palette",attribute("PALETTE",true),"intent",type("string"));
        q=withOptional(q,"outfitCount",Map.of("type","integer","enum",List.of(0,1,2,3,4,5,6)));
        q=withOptional(q,"predicates",array(object("attribute",enumeration("CATEGORY","STYLE","FIT","PATTERN","SILHOUETTE","LENGTH","SLEEVE","COLLAR","CLOSURE","LEG_SHAPE","THICKNESS"),
            "polarity",enumeration("INCLUDE","EXCLUDE"),"value",type("string"),"strength",enumeration("HARD","SOFT","SOFT_FAMILY"),"evidence",type("string"))));
        if(!patch)return q;
        var result=new LinkedHashMap<String,Object>(q);result.put("required",List.of());return result;
    }
    private static Map<String, Object> enumeration(String... values) {
        return Map.of("type", "string", "enum", List.of(values));
    }
    private static Map<String, Object> array(Map<String, Object> items) {
        return Map.of("type", "array", "items", items);
    }
    private static Map<String, Object> object(Object... pairs) {
        Map<String, Object> properties = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) properties.put((String) pairs[i], pairs[i + 1]);
        return Map.of("type", "object", "properties", properties,
            "required", List.copyOf(properties.keySet()), "additionalProperties", false);
    }
}
