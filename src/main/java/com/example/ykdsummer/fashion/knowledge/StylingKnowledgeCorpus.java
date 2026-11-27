package com.example.ykdsummer.fashion.knowledge;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.regex.Pattern;
import org.springframework.ai.document.Document;

/** Strict curated Markdown format: metadata, conditions and exceptions stay in the same chunk. */
public final class StylingKnowledgeCorpus {
    public static final String POLICY = "structured-applicability-v2";
    private static final Pattern RULE = Pattern.compile("(?m)^## (R[0-9]{3}) ([^\\r\\n]+)\\r?\\n<!-- scope: (\\{[^\\r\\n]+}) -->\\r?\\n");
    public record Context(String anchorCategory, Map<String,Object> anchorFacts) {
        public Context { anchorCategory=anchorCategory==null?"":anchorCategory; anchorFacts=anchorFacts==null?Map.of():Map.copyOf(anchorFacts); }
        public static Context none(){return new Context("",Map.of());}
        public String fact(String key){Object value=anchorFacts.get(key);return value instanceof String s?s.toUpperCase(Locale.ROOT):"";}
    }
    public record Applicability(boolean anchorRequired,List<String> categories,List<String> colors,List<String> fits,List<String> patterns) {
        public String rejection(Context c) {
            if(anchorRequired&&c.anchorCategory().isBlank())return "ANCHOR_REQUIRED";
            if(!categories.isEmpty()&&!categories.contains(c.anchorCategory()))return "ANCHOR_CATEGORY_MISMATCH";
            if(!colors.isEmpty()&&c.anchorFacts().get("confidence") instanceof Number n&&n.doubleValue()<.85)return "ANCHOR_COLOR_UNCERTAIN";
            if(!colors.isEmpty()&&!colors.contains(c.fact("color")))return "ANCHOR_COLOR_MISMATCH_OR_UNKNOWN";
            if(!fits.isEmpty()&&!fits.contains(c.fact("fit")))return "ANCHOR_FIT_MISMATCH_OR_UNKNOWN";
            if(!patterns.isEmpty()&&!patterns.contains(c.fact("pattern")))return "ANCHOR_PATTERN_MISMATCH_OR_UNKNOWN";
            return "";
        }
    }
    public record Rule(String id, String title, List<String> targets, List<String> occasions, String source, String text,
                       Applicability applicability, String retrievalHint) {
        public boolean applies(String target, String occasion) {
            return targets.contains(target) && (occasion.isBlank()?occasions.size()==2:occasions.contains(occasion));
        }
        public String rejection(String target,String occasion,Context context) {
            if(!targets.contains(target))return "TARGET_MISMATCH";
            if(!applies(target,occasion))return "SCENE_MISMATCH_OR_UNKNOWN";
            return applicability.rejection(context);
        }
    }
    private final String hash;
    private final List<Rule> rules;
    public StylingKnowledgeCorpus(String markdown, ObjectMapper json) {
        if(markdown == null || markdown.length() > 100_000 || !markdown.contains("status: CURATED_ADVISORY"))
            throw new IllegalArgumentException("Knowledge needs a curated bounded manifest");
        hash = digest(markdown); var matcher = RULE.matcher(markdown); var starts = new ArrayList<Integer>();
        var ends = new ArrayList<Integer>(); var ids = new ArrayList<String>(); var titles = new ArrayList<String>();
        var metadata = new ArrayList<String>();
        while(matcher.find()){starts.add(matcher.start());ends.add(matcher.end());ids.add(matcher.group(1));titles.add(matcher.group(2));metadata.add(matcher.group(3));}
        var parsed = new ArrayList<Rule>(); var unique = new HashSet<String>();
        try {
            for(int n=0;n<ids.size();n++){
                var m=json.readTree(metadata.get(n));
                var targets=new ArrayList<String>();m.path("targets").forEach(v->targets.add(v.asText()));
                var occasions=new ArrayList<String>();m.path("occasions").forEach(v->occasions.add(v.asText()));
                String body=markdown.substring(ends.get(n),n+1<ids.size()?starts.get(n+1):markdown.length()).strip();
                if(!unique.add(ids.get(n)) || targets.isEmpty() || !Set.of("TOP","BOTTOM","OUTERWEAR").containsAll(targets)
                    || occasions.isEmpty() || !Set.of("DAILY","COMMUTE").containsAll(occasions)
                    || !Set.of("S1","S2","S3","EDITORIAL").contains(m.path("source").asText())
                    || body.length()>700 || !body.contains("适用：") || !body.contains("建议：") || !body.contains("例外与边界："))
                    throw new IllegalArgumentException("Incomplete or unsafe rule " + ids.get(n));
                var a=m.path("anchor");
                var categories=values(a,"categories");var colors=values(a,"colors");var fits=values(a,"fits");var patterns=values(a,"patterns");
                String hint=m.path("retrievalHint").asText("").strip();
                if(!a.isObject()||!a.path("required").isBoolean()||!Set.of("TOP","BOTTOM","OUTERWEAR").containsAll(categories)
                    ||java.util.stream.Stream.of(colors,fits,patterns).flatMap(List::stream).anyMatch(v->!v.matches("[A-Z_]{1,40}"))
                    ||(!categories.isEmpty()||!colors.isEmpty()||!fits.isEmpty()||!patterns.isEmpty())&&!a.path("required").asBoolean()
                    ||hint.length()>100||hint.chars().anyMatch(Character::isISOControl))
                    throw new IllegalArgumentException("Invalid applicability "+ids.get(n));
                parsed.add(new Rule(ids.get(n),titles.get(n),List.copyOf(targets),List.copyOf(occasions),m.path("source").asText(),body,
                    new Applicability(a.path("required").asBoolean(),categories,colors,fits,patterns),hint));
            }
        }catch(java.io.IOException invalid){throw new IllegalArgumentException("Invalid rule metadata",invalid);}
        if(parsed.isEmpty() || parsed.size()>100)throw new IllegalArgumentException("Knowledge rule count invalid");
        rules=List.copyOf(parsed);
    }
    public String hash(){return hash;}
    private static List<String> values(com.fasterxml.jackson.databind.JsonNode node,String key){
        if(!node.has(key))return List.of();
        if(!node.path(key).isArray())throw new IllegalArgumentException("Applicability must be an array");
        var out=new ArrayList<String>();node.path(key).forEach(v->out.add(v.asText()));return List.copyOf(out);
    }
    public List<Rule> rules(){return rules;}
    public String collection(String model, int dimensions){return "ykd_styling_kb_"+digest(hash+"|"+model+"|"+dimensions+"|"+POLICY).substring(0,20);}
    public List<Document> documents(){
        return rules.stream().map(r->new Document(UUID.nameUUIDFromBytes((hash+":"+r.id()).getBytes(StandardCharsets.UTF_8)).toString(),
            r.title()+"\n目标品类："+String.join(",",r.targets())+"\n场景："+String.join(",",r.occasions())+"\n"+r.text(),
            Map.of("scope","PUBLIC_STYLING_KNOWLEDGE","corpusHash",hash,"ruleId",r.id(),"policyVersion",POLICY,"source",r.source()))).toList();
    }
    public static String digest(String value){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));}
        catch(Exception impossible){throw new IllegalStateException(impossible);}}
}
