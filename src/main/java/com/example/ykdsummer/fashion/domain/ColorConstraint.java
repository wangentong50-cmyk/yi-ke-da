package com.example.ykdsummer.fashion.domain;

import java.util.*;

/** Validated color semantics. Ownership and provenance are bound by the caller. */
public record ColorConstraint(String category, String value, Operation operation, Strength strength,
        MatchScope matchScope, Coverage coverage, Lifetime lifetime, String evidence, Requirement requirement, Boolean relatedPenalty,
        List<String> interpretedAlternatives, String interpretationFamily, String anyOfGroup) {
    public ColorConstraint(String category,String value,Operation operation,Strength strength,MatchScope matchScope,Coverage coverage,Lifetime lifetime,String evidence,Requirement requirement,Boolean relatedPenalty,List<String> interpretedAlternatives,String interpretationFamily){
        this(category,value,operation,strength,matchScope,coverage,lifetime,evidence,requirement,relatedPenalty,interpretedAlternatives,interpretationFamily,"");
    }
    public ColorConstraint(String category,String value,Operation operation,Strength strength,MatchScope matchScope,Coverage coverage,Lifetime lifetime,String evidence,Requirement requirement,Boolean relatedPenalty,List<String> interpretedAlternatives){
        this(category,value,operation,strength,matchScope,coverage,lifetime,evidence,requirement,relatedPenalty,interpretedAlternatives,"");
    }
    public ColorConstraint(String category,String value,Operation operation,Strength strength,MatchScope matchScope,Coverage coverage,Lifetime lifetime,String evidence,Requirement requirement,Boolean relatedPenalty){
        this(category,value,operation,strength,matchScope,coverage,lifetime,evidence,requirement,relatedPenalty,List.of());
    }
    public enum Requirement { REQUIRED, PREFERRED }
    public ColorConstraint(String category,String value,Operation operation,Strength strength,MatchScope matchScope,Coverage coverage,Lifetime lifetime,String evidence){
        this(category,value,operation,strength,matchScope,coverage,lifetime,evidence,Requirement.REQUIRED,true);
    }
    public enum Operation { INCLUDE, EXCLUDE, REMOVE }
    public enum Strength { HARD, SOFT }
    public enum MatchScope { SHADE, FAMILY, TONE }
    public enum Coverage { PRIMARY, SIGNIFICANT_COLORS }
    public enum Lifetime { TARGET, JOURNEY }
    public ColorConstraint {
        anyOfGroup=anyOfGroup==null?"":anyOfGroup.strip();
        if(!anyOfGroup.isEmpty()&&(!anyOfGroup.matches("[A-Za-z][A-Za-z0-9_]{0,31}")||operation!=Operation.INCLUDE&&operation!=Operation.REMOVE
                ||strength!=Strength.HARD&&!(strength==Strength.SOFT&&requirement==Requirement.PREFERRED)||coverage!=Coverage.PRIMARY))
            throw new IllegalArgumentException("anyOfGroup requires positive PRIMARY conditions; SOFT alternatives must be PREFERRED");
        interpretationFamily=interpretationFamily==null?"":FashionColorTaxonomy.code(interpretationFamily);
        interpretedAlternatives=interpretedAlternatives==null?List.of():interpretedAlternatives.stream().map(FashionColorTaxonomy::code).distinct().toList();
        if(interpretedAlternatives.size()>ColorConditionSchema.MAX_INTERPRETATIONS||interpretedAlternatives.stream().anyMatch(c->!FashionColorTaxonomy.recognized(c))
                ||!interpretedAlternatives.isEmpty()&&(operation!=Operation.INCLUDE||requirement!=Requirement.PREFERRED))
            throw new IllegalArgumentException("Only ordinary positive wishes may use interpreted colors");
        requirement=requirement==null?Requirement.REQUIRED:requirement;relatedPenalty=relatedPenalty==null?true:relatedPenalty;
        category=FashionAttributeNormalizer.token(category);
        value=FashionColorTaxonomy.code(value).replace("EXACT:", "");
        if (matchScope==MatchScope.TONE?!Set.of("DARK","LIGHT").contains(value):!FashionColorTaxonomy.recognized(value)) throw new IllegalArgumentException("Unknown color code");
        String valueFamily=FashionColorTaxonomy.family(value);
        if(!interpretationFamily.isBlank()&&(!interpretationFamily.equals(FashionColorTaxonomy.family(interpretationFamily))
            ||operation!=Operation.INCLUDE||requirement!=Requirement.PREFERRED||!interpretationFamily.equals(valueFamily)
            ||interpretedAlternatives.stream().anyMatch(c->!FashionColorTaxonomy.family(c).equals(valueFamily))))
            throw new IllegalArgumentException("Interpreted colors must preserve one source family");
        if (!Set.of("KNIT_TOP","JUMPSUIT","ROMPER","DENIM_JACKET","LEATHER_JACKET","PUFFER_JACKET","OVERSHIRT","TANK_TOP","CAMISOLE","LEGGINGS","DENIM_SHORTS","ALL","TOP","BOTTOM","OUTERWEAR","ONE_PIECE","SHIRT","BLOUSE","T_SHIRT","POLO","POLO_SHIRT","POLO_FAMILY","SWEATSHIRT_FAMILY","KNITWEAR","SWEATER","CARDIGAN","HOODIE","SWEATSHIRT","VEST","JACKET","COAT","BLAZER","TRENCH_COAT","DOWN_JACKET","WINDBREAKER","PANTS","JEANS","TROUSERS","CASUAL_PANTS","CARGO_PANTS","STRAIGHT_PANTS","SWEATPANTS","SHORTS","SKIRT","DRESS","SHOES","BAG").contains(category))
            throw new IllegalArgumentException("Explicit color category required");
        Objects.requireNonNull(operation); Objects.requireNonNull(strength); Objects.requireNonNull(matchScope);
        Objects.requireNonNull(coverage); Objects.requireNonNull(lifetime);
        if(matchScope==MatchScope.TONE&&(!interpretedAlternatives.isEmpty()||!interpretationFamily.isBlank()||coverage!=Coverage.PRIMARY))throw new IllegalArgumentException("Tone conditions use DARK/LIGHT on primary colors, without hue interpretation");
        if (matchScope==MatchScope.FAMILY && !value.equals(FashionColorTaxonomy.family(value)))
            throw new IllegalArgumentException("Family constraint requires a family code");
        evidence=evidence==null?"":evidence.strip();
        if(evidence.isBlank()||evidence.length()>240) throw new IllegalArgumentException("Color evidence required");
    }
    public ColorConstraint withoutGroup(){return new ColorConstraint(category,value,operation,strength,matchScope,coverage,lifetime,evidence,requirement,relatedPenalty,interpretedAlternatives,interpretationFamily,"");}
    public String searchColor(){return matchScope==MatchScope.TONE?"":requirement==Requirement.REQUIRED&&matchScope==MatchScope.SHADE?"EXACT:"+value:value;}
    public boolean applies(String parent, String sub) {
        if("ALL".equals(category))return true;
        var allowed=WardrobeSearchCriteria.categories(category);
        return allowed.contains(FashionAttributeNormalizer.token(parent)) || allowed.contains(FashionAttributeNormalizer.token(sub));
    }
    public boolean matches(String actual) {
        if(matchScope==MatchScope.TONE)return value.equals(FashionVisualFeatures.colorTone(actual));
        return FashionColorTaxonomy.matches(matchScope==MatchScope.SHADE?"EXACT:"+value:value,actual);
    }
    public enum Verdict { PASS, REJECT, UNKNOWN }
    public record Evaluation(Verdict verdict,String reason) { }
    public Evaluation evaluate(FashionReferenceGarment g) {
        return evaluate(g.categoryCode(),g.subCategoryCode(),g.colorPrimary(),g.secondaryColors(),g.attributesJson());
    }
    public Evaluation evaluate(WardrobeItem g){return evaluate(g.parentCategoryCode(),g.categoryCode(),g.colorPrimary(),g.secondaryColors(),g.attributesJson());}
    public List<String> targets(){return interpretedAlternatives.isEmpty()?List.of(value):interpretedAlternatives;}
    public boolean interpreted(){return !interpretationFamily.isBlank()||!interpretedAlternatives.isEmpty();}
    public Optional<FashionColorMatch> preferredMatch(String primary,List<String> secondary,String attributes,double maximumDeltaE){
        if(matchScope==MatchScope.TONE)return Optional.empty();
        if(operation!=Operation.INCLUDE||requirement!=Requirement.PREFERRED)return Optional.empty();
        if(!interpretationFamily.isBlank()&&!interpretationFamily.equals(FashionColorTaxonomy.family(primary)))
            return familySupplement(primary,secondary,attributes,maximumDeltaE).filter(m->"SECONDARY".equals(m.mode()));
        if(!interpretationFamily.isBlank()&&interpretedAlternatives.isEmpty())return familySupplement(primary,secondary,attributes,maximumDeltaE);
        var result=targets().stream().map(target->FashionPreferredColorMatching.match(target,primary,secondary,attributes,maximumDeltaE,coverage==Coverage.PRIMARY))
            .flatMap(Optional::stream).map(m->!interpreted()?m:new FashionColorMatch("EXACT".equals(m.mode())?"INTERPRETED":m.mode(),m.targetColor(),m.actualColor(),m.basis(),m.deltaE2000(),
                "按原词的候选解释“"+FashionColorTaxonomy.label(m.targetColor())+"”匹配；"+m.difference(),m.policyVersion()))
            .min(Comparator.comparingInt(FashionColorMatch::priority).thenComparingDouble(m->m.deltaE2000()==null?0:m.deltaE2000()));
        return result.or(()->familySupplement(primary,secondary,attributes,maximumDeltaE));
    }
    private Optional<FashionColorMatch> familySupplement(String primary,List<String> secondary,String attributes,double maximumDeltaE){
        if(interpretationFamily.isBlank())return Optional.empty();
        return FashionPreferredColorMatching.match(interpretationFamily,primary,secondary,attributes,maximumDeltaE,coverage==Coverage.PRIMARY)
            .map(m->new FashionColorMatch("SECONDARY".equals(m.mode())?"SECONDARY":"SAME_FAMILY",value,m.actualColor(),m.basis(),m.deltaE2000(),
                "按原词的"+FashionColorTaxonomy.label(interpretationFamily)+"系补充，未命中原词细色；"+m.difference(),m.policyVersion()));
    }
    public Evaluation evaluate(String parent,String sub,String primary,List<String> secondary,String attributes) {
        if(operation==Operation.REMOVE||!applies(parent,sub)||strength==Strength.SOFT)return new Evaluation(Verdict.PASS,"NOT_APPLICABLE");
        if(matchScope==MatchScope.TONE){
            boolean usable=FashionColorTaxonomy.recognized(primary)&&(operation==Operation.INCLUDE&&requirement==Requirement.PREFERRED?FashionPreferredColorMatching.usable(primary,attributes):usableEvidence(primary,attributes));
            if(!usable)return new Evaluation(Verdict.UNKNOWN,"TONE_EVIDENCE_INCOMPLETE");
            boolean hit=matches(primary);return new Evaluation((operation==Operation.EXCLUDE?!hit:hit)?Verdict.PASS:Verdict.REJECT,"COLOR_TONE_CONDITION");
        }
        if(operation==Operation.INCLUDE&&requirement==Requirement.PREFERRED&&coverage==Coverage.PRIMARY)
            return new Evaluation(preferredMatch(primary,secondary,attributes,30).isPresent()?Verdict.PASS:Verdict.REJECT,"PREFERRED_COLOR_RETRIEVAL");
        if(!usableEvidence(primary,attributes)
                ||!FashionColorTaxonomy.recognized(primary))return new Evaluation(Verdict.UNKNOWN,"COLOR_EVIDENCE_INCOMPLETE");
        var colors=new ArrayList<String>(); colors.add(primary);
        if(coverage==Coverage.SIGNIFICANT_COLORS){if(secondary!=null)colors.addAll(secondary);colors.addAll(FashionColorPolicy.extraColors(attributes));}
        if(colors.stream().anyMatch(c->!FashionColorTaxonomy.recognized(c)))return new Evaluation(Verdict.UNKNOWN,"UNKNOWN_COLOR_LABEL");
        if(matchScope==MatchScope.SHADE && colors.stream().anyMatch(actual->!FashionColorPolicy.fineEvidenceUsable(value,actual,attributes)))return new Evaluation(Verdict.UNKNOWN,"FINE_COLOR_UNVERIFIED");
        boolean hit=colors.stream().anyMatch(this::matches);
        if(operation==Operation.INCLUDE&&!hit&&requirement==Requirement.PREFERRED)
            hit=FashionColorPolicy.approximate(value,primary,attributes,30).isPresent();
        boolean ok=operation==Operation.INCLUDE?hit:!hit;
        return new Evaluation(ok?Verdict.PASS:Verdict.REJECT,ok?"COLOR_ACCEPTED":"COLOR_CONSTRAINT_VIOLATION");
    }
    private boolean usableEvidence(String primary,String attributes) {
        if(operation==Operation.INCLUDE&&coverage==Coverage.PRIMARY
                &&(matchScope==MatchScope.FAMILY||matchScope==MatchScope.TONE))
            return FashionColorPolicy.catalogPrimaryEvidenceUsable(primary,attributes);
        // PRIMARY exclusion uses a known catalog primary; it does not need a complete
        // secondary palette or sampled pixels. Fine-shade certainty is checked separately.
        return operation==Operation.EXCLUDE&&coverage==Coverage.PRIMARY
                ?FashionColorPolicy.evidenceUsable(attributes)
                :FashionColorPolicy.strictEvidenceUsable(attributes,coverage==Coverage.SIGNIFICANT_COLORS);
    }
}
