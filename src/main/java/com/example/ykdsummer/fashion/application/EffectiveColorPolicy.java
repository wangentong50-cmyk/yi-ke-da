package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.fashion.domain.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;

/** Immutable request policy; never inferred from a free-text search query. */
public record EffectiveColorPolicy(List<ColorConstraint> constraints) {
    private static final ObjectMapper JSON=new ObjectMapper();
    public EffectiveColorPolicy {
        constraints=constraints.stream().distinct().toList();
        var groups=constraints.stream().filter(c->!c.anyOfGroup().isBlank()).collect(java.util.stream.Collectors.groupingBy(ColorConstraint::anyOfGroup));
        var scopes=new java.util.HashSet<String>();
        for(var entry:groups.entrySet()){
            var group=entry.getValue();var first=group.getFirst();
            if(group.size()>4||group.stream().anyMatch(c->!c.category().equals(first.category())||c.lifetime()!=first.lifetime()))throw new IllegalArgumentException("Color alternatives must have the same category/lifetime and at most four branches");
            if(group.stream().anyMatch(c->c.strength()==ColorConstraint.Strength.SOFT)
                &&group.stream().anyMatch(c->c.strength()!=ColorConstraint.Strength.SOFT||c.requirement()!=ColorConstraint.Requirement.PREFERRED))
                throw new IllegalArgumentException("Soft color alternatives cannot bypass a required or hard branch");
            if(!scopes.add(first.category()+":"+first.lifetime()))throw new IllegalArgumentException("Use one anyOfGroup per garment category and lifetime");
        }
        for(var group:groups.values()){
            int expanded=1;for(var other:groups.values())if(overlaps(group.getFirst().category(),other.getFirst().category()))expanded*=other.size();
            if(expanded>8)throw new IllegalArgumentException("Overlapping color groups exceed the shared eight-branch limit");
        }
        for(var include:constraints)if(include.operation()==ColorConstraint.Operation.INCLUDE&&include.strength()==ColorConstraint.Strength.HARD)
            for(var exclude:constraints)if(exclude.operation()==ColorConstraint.Operation.EXCLUDE&&exclude.strength()==ColorConstraint.Strength.HARD
                &&include.category().equals(exclude.category())&&include.lifetime()==exclude.lifetime()&&exclude.matches(include.value()))
                throw new IllegalArgumentException("同一范围的颜色包含与排除条件冲突，请澄清");
    }
    public static EffectiveColorPolicy empty(){return new EffectiveColorPolicy(List.of());}
    public void verifyRequestedColor(String category,String color) {
        if(category==null||category.isBlank()||color==null||color.isBlank())return;
        String requested=FashionColorTaxonomy.code(color).replace("EXACT:","");
        var applicable=active().stream().filter(c->overlaps(c.category(),category)&&c.strength()==ColorConstraint.Strength.HARD).toList();
        if(applicable.stream().anyMatch(c->c.operation()==ColorConstraint.Operation.EXCLUDE&&c.matches(requested)))
            throw new IllegalArgumentException("工具颜色与已确认的硬排除条件冲突");
        var positive=applicable.stream().filter(c->c.operation()==ColorConstraint.Operation.INCLUDE&&c.coverage()==ColorConstraint.Coverage.PRIMARY).toList();
        if(positive.stream().anyMatch(c->!c.anyOfGroup().isBlank()))
            throw new IllegalArgumentException("已确认颜色含任选分支，工具color须留空；由后端执行完整OR条件，不能缩成一个颜色");
        if(!positive.isEmpty()&&positive.stream().noneMatch(c->c.targets().contains(requested)||c.matches(requested)))
            throw new IllegalArgumentException("工具参数不能改变已确认的目标颜色；近色由后端匹配，不改写用户目标");
    }
    private List<ColorConstraint> active(){return constraints.stream().filter(old->old.lifetime()!=ColorConstraint.Lifetime.JOURNEY
        ||constraints.stream().noneMatch(now->now.lifetime()==ColorConstraint.Lifetime.TARGET&&now.strength()==ColorConstraint.Strength.HARD
            &&now.operation()==ColorConstraint.Operation.INCLUDE&&old.operation()==ColorConstraint.Operation.EXCLUDE
            &&now.category().equals(old.category())&&old.matches(now.value()))).toList();}
    public boolean overrides(FashionUserPreference p){return "COLOR".equals(p.dimensionCode())&&"NEGATIVE".equals(p.polarity())
        &&constraints.stream().anyMatch(c->c.operation()==ColorConstraint.Operation.INCLUDE&&c.strength()==ColorConstraint.Strength.HARD
            &&"CATEGORY".equals(p.scopeType())&&FashionPreferenceScope.overlaps(p.scopeType(),p.scopeCode(),c.category())
            &&FashionColorTaxonomy.matches(p.valueCode(),c.value()));}
    private boolean evaluate(java.util.function.Function<ColorConstraint,ColorConstraint.Evaluation> evaluation){
        var all=active();
        if(all.stream().filter(c->c.anyOfGroup().isBlank()).anyMatch(c->evaluation.apply(c).verdict()!=ColorConstraint.Verdict.PASS))return false;
        return all.stream().filter(c->!c.anyOfGroup().isBlank()).collect(java.util.stream.Collectors.groupingBy(ColorConstraint::anyOfGroup)).values().stream()
            .allMatch(group->group.stream().anyMatch(c->evaluation.apply(c).verdict()==ColorConstraint.Verdict.PASS));
    }
    public boolean accepts(FashionReferenceGarment g){return evaluate(c->c.evaluate(g));}
    public boolean missingEvidence(FashionReferenceGarment g){
        var conditions=active();
        return conditions.stream().anyMatch(c->c.evaluate(g).verdict()==ColorConstraint.Verdict.UNKNOWN
            &&(c.anyOfGroup().isBlank()||conditions.stream().filter(other->c.anyOfGroup().equals(other.anyOfGroup()))
                .noneMatch(other->other.evaluate(g).verdict()==ColorConstraint.Verdict.PASS)));
    }
    public boolean accepts(WardrobeItem g){return evaluate(c->c.evaluate(g));}
    /** Only server-verified source facts; missing pixel/secondary evidence remains unknown, never synthesized. */
    public boolean acceptsVisualFacts(String parent,String sub,String primary,List<String> secondary,String attributes){
        return evaluate(c->c.evaluate(parent,sub,primary,secondary,attributes));
    }
    /** A branch changes only the active execution view. Persisted state and shared exclusions stay intact. */
    public List<EffectiveColorPolicy> searchBranches(String category){
        if(category==null||category.isBlank())return List.of(this);
        var group=active().stream().filter(c->!c.anyOfGroup().isBlank()&&overlaps(c.category(),category))
            .collect(java.util.stream.Collectors.groupingBy(ColorConstraint::anyOfGroup));
        var branches=new ArrayList<EffectiveColorPolicy>();branches.add(this);
        for(var entry:group.entrySet()){
            if(entry.getValue().size()<2)continue;
            var next=new ArrayList<EffectiveColorPolicy>();
            for(var branch:branches)for(var option:entry.getValue()){
                var conditions=new ArrayList<>(branch.constraints().stream().filter(c->!entry.getKey().equals(c.anyOfGroup())).toList());
                conditions.add(option);next.add(new EffectiveColorPolicy(conditions));
                if(next.size()>8)throw new IllegalArgumentException("Too many executable color branches");
            }
            branches=next;
        }
        return List.copyOf(branches);
    }
    public static boolean overlaps(String a,String b){return "ALL".equals(a)||"ALL".equals(b)||!Collections.disjoint(WardrobeSearchCriteria.categories(a),WardrobeSearchCriteria.categories(b));}
    public String searchColor(String category){return active().stream().filter(c->c.operation()==ColorConstraint.Operation.INCLUDE&&c.strength()==ColorConstraint.Strength.HARD&&overlaps(c.category(),category)).map(ColorConstraint::searchColor).findFirst().orElse("");}
    public Optional<FashionColorMatch> preferredMatch(String target,FashionReferenceGarment g,double maximumDeltaE){
        return active().stream().filter(c->c.applies(g.categoryCode(),g.subCategoryCode())&&c.operation()==ColorConstraint.Operation.INCLUDE
                &&c.coverage()==ColorConstraint.Coverage.PRIMARY&&c.requirement()==ColorConstraint.Requirement.PREFERRED
                &&c.value().equals(FashionColorTaxonomy.code(target).replace("EXACT:","")))
            .findFirst().flatMap(c->c.preferredMatch(g.colorPrimary(),g.secondaryColors(),g.attributesJson(),maximumDeltaE));
    }
    public boolean requiresExact(String target){return active().stream().anyMatch(c->c.operation()==ColorConstraint.Operation.INCLUDE
        &&c.requirement()==ColorConstraint.Requirement.REQUIRED&&c.targets().contains(FashionColorTaxonomy.code(target).replace("EXACT:","")));}
    public double adjustment(FashionReferenceGarment g){
        double score=0;var scoredGroups=new HashSet<String>();
        var applicable=active().stream().filter(c->c.applies(g.categoryCode(),g.subCategoryCode())).toList();
        for(var c:applicable){
            if(c.strength()==ColorConstraint.Strength.SOFT&&!c.anyOfGroup().isBlank()){
                // An OR group expresses one preference, even if family and shade both match.
                if(scoredGroups.add(c.anyOfGroup())&&applicable.stream().anyMatch(v->v.anyOfGroup().equals(c.anyOfGroup())&&v.matches(g.colorPrimary())))score+=.24;
                continue;
            }
            boolean hit=c.matches(g.colorPrimary())||FashionColorPolicy.secondaryColors(g).stream().anyMatch(c::matches);
            if(c.strength()==ColorConstraint.Strength.SOFT&&hit)score+=c.operation()==ColorConstraint.Operation.EXCLUDE?-.12:.12;
            if(c.operation()==ColorConstraint.Operation.INCLUDE&&c.requirement()==ColorConstraint.Requirement.PREFERRED&&hit)score+=.12;
            if(c.operation()==ColorConstraint.Operation.EXCLUDE&&c.strength()==ColorConstraint.Strength.HARD&&c.relatedPenalty()
                    &&c.matchScope()==ColorConstraint.MatchScope.SHADE&&!hit&&FashionColorTaxonomy.family(c.value()).equals(FashionColorTaxonomy.family(g.colorPrimary()))) {
                double distance=FashionColorDistance.deltaE(FashionColorTaxonomy.hex(c.value()),FashionColorTaxonomy.hex(g.colorPrimary()));
                score-=.04+.08*Math.max(0,1-distance/40);
            }
        }
        return Math.max(-.35,Math.min(.35,score));
    }
    /** On an outfit every applicable garment must pass; INCLUDE also requires the target to exist. */
    public boolean acceptsOutfit(List<FashionReferenceGarment> garments){return garments.stream().allMatch(this::accepts)
        &&constraints.stream().filter(c->c.strength()==ColorConstraint.Strength.HARD&&c.operation()==ColorConstraint.Operation.INCLUDE)
            .allMatch(c->garments.stream().anyMatch(g->c.applies(g.categoryCode(),g.subCategoryCode())));}
    public EffectiveColorPolicy merge(EffectiveColorPolicy other){var all=new ArrayList<>(constraints);all.addAll(other.constraints);return new EffectiveColorPolicy(all.stream().distinct().toList());}
    public String hash(){try{var rows=constraints.stream().map(c->{try{return JSON.writeValueAsString(c);}catch(Exception e){throw new IllegalStateException(e);}}).sorted().toList();
        return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest((FashionColorTaxonomy.version()+rows).getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        }catch(Exception e){throw new IllegalStateException(e);}}
    public static EffectiveColorPolicy fromQuery(Map<String,Object> query){
        var node=JSON.valueToTree(query);String category=node.path("category").asText("");
        if(category.isBlank())return empty(); var all=new ArrayList<ColorConstraint>();
        String positive=node.path("color").asText("");if(!positive.isBlank()&&EffectiveColorContext.current().constraints().stream().noneMatch(c->c.operation()==ColorConstraint.Operation.INCLUDE&&overlaps(c.category(),category)))all.add(condition(category,positive,ColorConstraint.Operation.INCLUDE));
        node.path("excluded").path("COLOR").forEach(c->{if(!covered(category,c.asText(),ColorConstraint.Operation.EXCLUDE))all.add(condition(category,c.asText(),ColorConstraint.Operation.EXCLUDE));});
        // Tool adapters use excludedColors; the persisted guide uses excluded.COLOR.
        node.path("excludedColors").forEach(c->{if(!covered(category,c.asText(),ColorConstraint.Operation.EXCLUDE))all.add(condition(category,c.asText(),ColorConstraint.Operation.EXCLUDE));});
        return new EffectiveColorPolicy(all);
    }
    private static boolean covered(String category,String color,ColorConstraint.Operation operation){return EffectiveColorContext.current().constraints().stream().anyMatch(c->c.operation()==operation&&PlannedColorPolicy.covers(c,category)&&c.value().equals(FashionColorTaxonomy.code(color).replace("EXACT:","")));}
    /** A typed parent contract covers its child query; legacy filters must not widen its coverage. */
    public boolean coversLegacyExclusion(String category,String color){return category!=null&&!category.isBlank()&&constraints.stream().anyMatch(c->c.operation()==ColorConstraint.Operation.EXCLUDE
        &&PlannedColorPolicy.covers(c,category)&&c.value().equals(FashionColorTaxonomy.code(color).replace("EXACT:","")));}
    public Set<String> remainingLegacyExclusions(String category,Collection<String> colors){return colors.stream()
        .filter(color->!coversLegacyExclusion(category,color)).collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new));}
    /** Execution-only projection; the persisted query and the complete typed contract stay unchanged. */
    public Map<String,Object> projectLegacyQuery(Map<String,Object> query){
        var node=(com.fasterxml.jackson.databind.node.ObjectNode)JSON.valueToTree(query);
        String category=node.path("category").asText("");boolean changed=false;
        for(String dimension:List.of("COLOR","COLOR_TONE")){
            var original=node.path("excluded").path(dimension);if(!original.isArray())continue;
            var retained=new ArrayList<String>();original.forEach(v->{if(!coversLegacyExclusion(category,v.asText()))retained.add(v.asText());});
            if(retained.size()==original.size())continue;changed=true;
            if(retained.isEmpty())((com.fasterxml.jackson.databind.node.ObjectNode)node.path("excluded")).remove(dimension);
            else ((com.fasterxml.jackson.databind.node.ObjectNode)node.path("excluded")).set(dimension,JSON.valueToTree(retained));
        }
        return changed?JSON.convertValue(node,new com.fasterxml.jackson.core.type.TypeReference<Map<String,Object>>(){}):query;
    }
    private static ColorConstraint condition(String category,String color,ColorConstraint.Operation op){
        String code=FashionColorTaxonomy.code(color);String raw=code.replace("EXACT:","");
        return new ColorConstraint(category,raw,op,ColorConstraint.Strength.HARD,
            !code.startsWith("EXACT:")&&raw.equals(FashionColorTaxonomy.family(raw))?ColorConstraint.MatchScope.FAMILY:ColorConstraint.MatchScope.SHADE,
            op==ColorConstraint.Operation.EXCLUDE?ColorConstraint.Coverage.SIGNIFICANT_COLORS:ColorConstraint.Coverage.PRIMARY,
            ColorConstraint.Lifetime.TARGET,"validated structured query",
            op==ColorConstraint.Operation.INCLUDE&&!code.startsWith("EXACT:")?ColorConstraint.Requirement.PREFERRED:ColorConstraint.Requirement.REQUIRED,true);
    }
}
