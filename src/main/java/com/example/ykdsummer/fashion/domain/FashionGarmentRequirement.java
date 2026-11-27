package com.example.ykdsummer.fashion.domain;

import java.util.*;

/** One executable outfit slot. Colors stay in the shared color policy, scoped to their own garment. */
public record FashionGarmentRequirement(String role,String category,String evidence,List<FashionQueryPredicate> predicates) {
    private static final Set<String> TOP=Set.of("TOP","SHIRT","BLOUSE","T_SHIRT","POLO","POLO_SHIRT","POLO_FAMILY","KNITWEAR","KNIT_TOP","SWEATER","CARDIGAN","HOODIE","SWEATSHIRT","SWEATSHIRT_FAMILY","VEST","TANK_TOP","CAMISOLE","OVERSHIRT");
    private static final Set<String> BOTTOM=Set.of("BOTTOM","PANTS","JEANS","TROUSERS","STRAIGHT_PANTS","CASUAL_PANTS","CARGO_PANTS","SWEATPANTS","LEGGINGS","SHORTS","DENIM_SHORTS","SKIRT");
    private static final Set<String> OUTER=Set.of("OUTERWEAR","JACKET","DENIM_JACKET","LEATHER_JACKET","BLAZER","COAT","TRENCH_COAT","DOWN_JACKET","PUFFER_JACKET","WINDBREAKER");
    public FashionGarmentRequirement {
        role=FashionAttributeNormalizer.token(role);category=FashionAttributeNormalizer.token(category);
        evidence=evidence==null?"":evidence.strip();
        String targetCategory=category;
        predicates=predicates==null?List.of():predicates.stream().map(p->new FashionQueryPredicate(p.attribute(),p.polarity(),
            FashionAttributeCatalog.normalize(p.attribute().name(),targetCategory,p.value()),p.strength(),p.evidence())).toList();
        Set<String> allowed=switch(role){case "TOP"->TOP;case "BOTTOM"->BOTTOM;case "OUTERWEAR"->OUTER;default->Set.of();};
        if(!allowed.contains(category)||evidence.length()>240||predicates.size()>16)throw new IllegalArgumentException("Invalid outfit garment requirement");
        if(!role.equals(category)&&evidence.isBlank())throw new IllegalArgumentException("Specific garment category requires quoted evidence");
        for(var p:predicates)if(p.evidence().isBlank()||p.evidence().length()>240
                ||Set.of(FashionQueryPredicate.Attribute.COLOR,FashionQueryPredicate.Attribute.MATERIAL,FashionQueryPredicate.Attribute.BREATHABILITY).contains(p.attribute())
                ||p.attribute()==FashionQueryPredicate.Attribute.CATEGORY&&p.polarity()==FashionQueryPredicate.Polarity.INCLUDE)
            throw new IllegalArgumentException("Unsupported outfit predicate; clarify physical attributes and use shared color policy");
        if(!FashionQueryPredicateParser.conflicts(predicates).isEmpty())throw new IllegalArgumentException("Conflicting outfit predicates");
    }
    public WardrobeSearchCriteria criteria(){
        var all=new ArrayList<FashionQueryPredicate>();
        all.add(new FashionQueryPredicate(FashionQueryPredicate.Attribute.CATEGORY,FashionQueryPredicate.Polarity.INCLUDE,category,FashionQueryPredicate.Strength.HARD,evidence));
        all.addAll(predicates);
        return new WardrobeSearchCriteria(WardrobeSearchCriteria.categories(category),"",Set.of(),"","",Set.of(),Set.of(),"","","",Set.of(),Set.of(),Set.of(),all);
    }
    public boolean accepts(FashionReferenceGarment g){return g!=null&&role.equals(FashionAttributeNormalizer.token(g.categoryCode()))&&criteria().matchesHard(g);}
    public boolean applies(ColorConstraint c){return "ALL".equals(c.category())||!Collections.disjoint(WardrobeSearchCriteria.categories(c.category()),WardrobeSearchCriteria.categories(category));}
    public void validateEvidence(String raw){
        validateEvidence(raw,s->false,(s,p)->false);
    }
    public void validateEvidence(String raw,java.util.function.Predicate<FashionGarmentRequirement> inheritedCategory,
            java.util.function.BiPredicate<FashionGarmentRequirement,FashionQueryPredicate> inheritedPredicate){
        if(!evidence.isBlank()&&!raw.contains(evidence)&&!inheritedCategory.test(this))throw new IllegalArgumentException("Outfit category evidence is not in current request or an owned unchanged search condition");
        for(var p:predicates)if(!raw.contains(p.evidence())&&!inheritedPredicate.test(this,p))throw new IllegalArgumentException("Outfit attribute evidence is not in current request or an owned unchanged search condition");
        if(!evidence.isBlank()){
            var resolved=FashionQueryIntentResolver.resolve(new FashionProductSearch(evidence,null,null,null,null,null,null,null,null,1),FashionSearchScope.EXTERNAL_CANDIDATE);
            var quoted=resolved.criteria().categoryCodes();
            if(!quoted.isEmpty()&&!quoted.containsAll(WardrobeSearchCriteria.categories(category)))
                throw new IllegalArgumentException("Outfit category does not preserve the quoted category: "+quoted);
        }
    }
    public static void validateSlots(List<FashionGarmentRequirement> slots){
        var roles=slots.stream().map(FashionGarmentRequirement::role).toList();
        if(slots.size()<2||slots.size()>3||new HashSet<>(roles).size()!=roles.size()||!roles.contains("BOTTOM")
                ||!roles.contains("TOP")&&!roles.contains("OUTERWEAR"))throw new IllegalArgumentException("An outfit needs distinct upper and bottom requirements");
    }
    public static void validateContract(String raw,List<FashionGarmentRequirement> slots,Set<String> hard,List<ColorConstraint> colors){
        validateContract(raw,slots,hard,colors,s->false,(s,p)->false);
    }
    public static void validateContract(String raw,List<FashionGarmentRequirement> slots,Set<String> hard,List<ColorConstraint> colors,
            java.util.function.Predicate<FashionGarmentRequirement> inheritedCategory,
            java.util.function.BiPredicate<FashionGarmentRequirement,FashionQueryPredicate> inheritedPredicate){
        validateSlots(slots);for(var slot:slots)slot.validateEvidence(raw,inheritedCategory,inheritedPredicate);
        for(var c:colors)if(c.operation()==ColorConstraint.Operation.INCLUDE
                &&slots.stream().noneMatch(s->s.applies(c)))
            throw new IllegalArgumentException("Color requirement is missing its corresponding outfit garment");
        // Validate the planner's own quoted hard clauses with the existing single-item category vocabulary.
        // This rejects dropping JEANS into a generic BOTTOM slot; it does not infer routes from user keywords.
        var clauses=new LinkedHashSet<>(hard);clauses.add(raw);
        for(String clause:clauses){
            var quoted=FashionQueryIntentResolver.resolve(new FashionProductSearch(clause,null,null,null,null,null,null,null,null,1),FashionSearchScope.EXTERNAL_CANDIDATE).criteria();
            if(!quoted.categoryCodes().isEmpty()&&slots.stream().noneMatch(s->quoted.categoryCodes().containsAll(WardrobeSearchCriteria.categories(s.category()))))
                throw new IllegalArgumentException("Explicit garment category was omitted or broadened: "+clause);
            for(String excluded:quoted.excludedCategoryCodes())if(slots.stream().anyMatch(s->!Collections.disjoint(WardrobeSearchCriteria.categories(s.category()),WardrobeSearchCriteria.categories(excluded)))
                &&slots.stream().flatMap(s->s.predicates().stream()).noneMatch(p->p.attribute()==FashionQueryPredicate.Attribute.CATEGORY
                    &&p.polarity()==FashionQueryPredicate.Polarity.EXCLUDE&&p.strength()==FashionQueryPredicate.Strength.HARD&&p.value().equals(excluded)))
                throw new IllegalArgumentException("Explicit excluded garment category was omitted");
        }
    }
}
