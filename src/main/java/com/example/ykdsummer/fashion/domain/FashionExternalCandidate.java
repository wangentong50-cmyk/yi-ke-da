package com.example.ykdsummer.fashion.domain;

import java.util.List;

/**
 * A product-like candidate backed by the imported clean fashion image dataset.
 *
 * <p>It intentionally has no price, stock or purchase URL.  Until a legal
 * supplier feed is connected, this type is only a visual matching candidate,
 * not proof that a purchasable product exists.</p>
 */
public record FashionExternalCandidate(
        String candidateCode,
        String displayName,
        String categoryCode,
        String subCategoryCode,
        String targetGender,
        String colorPrimary,
        List<String> secondaryColors,
        List<String> styleTags,
        List<String> seasonTags,
        List<String> occasionTags,
        String fitCode,
        String patternCode,
        int formalityLevel,
        String sourceLookCode,
        long sourceLookId,
        int sourceItemIndex,
        double relevanceScore,
        String imageAssetId,
        int imageAssetVersion,
        String imageMediaType,
        String imageSourcePath,
        String imageSha256,
        List<String> fabricAppearanceTags,
        java.util.Map<String,String> visibleShapeFacts,
        java.util.Map<String,Object> visualColorEvidence,
        FashionColorMatch colorMatch
) {
    /** Backwards-compatible construction for snapshots predating color match provenance. */
    public FashionExternalCandidate(String candidateCode,String displayName,String categoryCode,String subCategoryCode,
            String targetGender,String colorPrimary,List<String> secondaryColors,List<String> styleTags,List<String> seasonTags,
            List<String> occasionTags,String fitCode,String patternCode,int formalityLevel,String sourceLookCode,long sourceLookId,
            int sourceItemIndex,double relevanceScore,String imageAssetId,int imageAssetVersion,String imageMediaType,
            String imageSourcePath,String imageSha256,List<String> fabricAppearanceTags,java.util.Map<String,String> visibleShapeFacts,
            java.util.Map<String,Object> visualColorEvidence) {
        this(candidateCode,displayName,categoryCode,subCategoryCode,targetGender,colorPrimary,secondaryColors,styleTags,seasonTags,
            occasionTags,fitCode,patternCode,formalityLevel,sourceLookCode,sourceLookId,sourceItemIndex,relevanceScore,imageAssetId,
            imageAssetVersion,imageMediaType,imageSourcePath,imageSha256,fabricAppearanceTags,visibleShapeFacts,visualColorEvidence,FashionColorMatch.unspecified());
    }
    public FashionExternalCandidate withColorMatch(FashionColorMatch match) {
        return new FashionExternalCandidate(candidateCode,displayName,categoryCode,subCategoryCode,targetGender,colorPrimary,
            secondaryColors,styleTags,seasonTags,occasionTags,fitCode,patternCode,formalityLevel,sourceLookCode,sourceLookId,
            sourceItemIndex,relevanceScore,imageAssetId,imageAssetVersion,imageMediaType,imageSourcePath,imageSha256,
            fabricAppearanceTags,visibleShapeFacts,visualColorEvidence,match);
    }
    public boolean approximateColor(){return colorMatch.approximate();}
    public String displayLabel(){
        if("UNSPECIFIED".equals(colorMatch.mode()))return displayName;
        String label=switch(colorMatch.mode()){case "EXACT"->"颜色标签匹配";case "INTERPRETED"->"按颜色解释匹配";
            case "APPROXIMATE"->"近似色";case "SAME_FAMILY"->"同色系补充";default->"含目标辅色／点缀";};
        return displayName+"（"+label+"；"+(colorMatch.difference().isBlank()?"实际主色："+FashionColorTaxonomy.label(colorPrimary):colorMatch.difference())+"）";
    }
    public FashionExternalCandidate(String candidateCode,String displayName,String categoryCode,String subCategoryCode,
            String targetGender,String colorPrimary,List<String> secondaryColors,List<String> styleTags,List<String> seasonTags,
            List<String> occasionTags,String fitCode,String patternCode,int formalityLevel,String sourceLookCode,long sourceLookId,
            int sourceItemIndex,double relevanceScore,String imageAssetId,int imageAssetVersion,String imageMediaType,
            String imageSourcePath,String imageSha256,List<String> fabricAppearanceTags,java.util.Map<String,String> visibleShapeFacts) {
        this(candidateCode,displayName,categoryCode,subCategoryCode,targetGender,colorPrimary,secondaryColors,styleTags,seasonTags,
            occasionTags,fitCode,patternCode,formalityLevel,sourceLookCode,sourceLookId,sourceItemIndex,relevanceScore,imageAssetId,
            imageAssetVersion,imageMediaType,imageSourcePath,imageSha256,fabricAppearanceTags,visibleShapeFacts,java.util.Map.of());
    }
    public FashionExternalCandidate(String candidateCode, String displayName, String categoryCode,
            String subCategoryCode, String targetGender, String colorPrimary, List<String> secondaryColors,
            List<String> styleTags, List<String> seasonTags, List<String> occasionTags, String fitCode,
            String patternCode, int formalityLevel, String sourceLookCode, long sourceLookId,
            int sourceItemIndex, double relevanceScore, String imageAssetId, int imageAssetVersion,
            String imageMediaType, String imageSourcePath, String imageSha256,List<String> fabricAppearanceTags) {
        this(candidateCode,displayName,categoryCode,subCategoryCode,targetGender,colorPrimary,secondaryColors,
            styleTags,seasonTags,occasionTags,fitCode,patternCode,formalityLevel,sourceLookCode,sourceLookId,sourceItemIndex,
            relevanceScore,imageAssetId,imageAssetVersion,imageMediaType,imageSourcePath,imageSha256,fabricAppearanceTags,java.util.Map.of());
    }
    public FashionExternalCandidate(String candidateCode, String displayName, String categoryCode,
            String subCategoryCode, String targetGender, String colorPrimary, List<String> secondaryColors,
            List<String> styleTags, List<String> seasonTags, List<String> occasionTags, String fitCode,
            String patternCode, int formalityLevel, String sourceLookCode, long sourceLookId,
            int sourceItemIndex, double relevanceScore, String imageAssetId, int imageAssetVersion,
            String imageMediaType, String imageSourcePath, String imageSha256) {
        this(candidateCode, displayName, categoryCode, subCategoryCode, targetGender, colorPrimary,
                secondaryColors, styleTags, seasonTags, occasionTags, fitCode, patternCode, formalityLevel,
                sourceLookCode, sourceLookId, sourceItemIndex, relevanceScore, imageAssetId, imageAssetVersion,
                imageMediaType, imageSourcePath, imageSha256, List.of());
    }
    public FashionExternalCandidate {
        candidateCode = safe(candidateCode);
        displayName = safe(displayName);
        categoryCode = safe(categoryCode);
        subCategoryCode = safe(subCategoryCode);
        targetGender = safe(targetGender);
        colorPrimary = safe(colorPrimary);
        secondaryColors = copy(secondaryColors);
        styleTags = copy(styleTags);
        seasonTags = copy(seasonTags);
        occasionTags = copy(occasionTags);
        fitCode = safe(fitCode);
        patternCode = safe(patternCode);
        sourceLookCode = safe(sourceLookCode);
        relevanceScore = Double.isFinite(relevanceScore) ? relevanceScore : 0d;
        imageAssetId = safe(imageAssetId);
        imageMediaType = safe(imageMediaType);
        imageSourcePath = safe(imageSourcePath);
        imageSha256 = safe(imageSha256);
        fabricAppearanceTags = copy(fabricAppearanceTags).stream().filter(FashionVisualFeatures.APPEARANCE::contains).toList();
        visibleShapeFacts=visibleShapeFacts==null?java.util.Map.of():java.util.Map.copyOf(visibleShapeFacts);
        visualColorEvidence=visualColorEvidence==null?java.util.Map.of():java.util.Map.copyOf(visualColorEvidence);
        colorMatch=colorMatch==null?FashionColorMatch.unspecified():colorMatch;
    }

    /** Explains which retrieval lane produced this returned candidate. */
    public String retrievalChannel() {
        return relevanceScore < 0d ? "STRUCTURED_FALLBACK" : "SEMANTIC_VECTOR";
    }

    /** Whether this candidate has a score from the semantic vector lane. */
    public boolean hasSemanticScore() {
        return relevanceScore >= 0d;
    }

    private static List<String> copy(List<String> values) {
        return values == null ? List.of() : values.stream().filter(value -> value != null && !value.isBlank()).toList();
    }

    private static String safe(String value) {
        return value == null ? "" : value.replace('\u0000', ' ').strip();
    }
}
