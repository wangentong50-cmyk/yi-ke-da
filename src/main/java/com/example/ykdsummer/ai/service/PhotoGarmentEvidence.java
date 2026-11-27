package com.example.ykdsummer.ai.service;

import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.util.List;

/** Immutable original observations; effective garment fields are stored separately. */
public record PhotoGarmentEvidence(String visionColor,String visionCategory,String visionFit,
        String subCategory,BigDecimal colorConfidence,BigDecimal categoryConfidence,
        List<List<Double>> polygon,String regionSource,JsonNode pixels,String state,String reason,String effectiveSource,
        String visionPrimaryColor,List<String> visionSecondaryColors,List<String> confirmationFields,JsonNode colorReview,JsonNode patternDetails) {
    public PhotoGarmentEvidence(String visionColor,String visionCategory,String visionFit,String subCategory,BigDecimal colorConfidence,BigDecimal categoryConfidence,List<List<Double>> polygon,String regionSource,JsonNode pixels,String state,String reason,String effectiveSource,String primary,List<String> secondary,List<String> fields,JsonNode review){this(visionColor,visionCategory,visionFit,subCategory,colorConfidence,categoryConfidence,polygon,regionSource,pixels,state,reason,effectiveSource,primary,secondary,fields,review,null);}
    public PhotoGarmentEvidence(String visionColor,String visionCategory,String visionFit,String subCategory,
            BigDecimal colorConfidence,BigDecimal categoryConfidence,List<List<Double>> polygon,String regionSource,
            JsonNode pixels,String state,String reason,String effectiveSource,String primary,List<String> secondary,List<String> fields){
        this(visionColor,visionCategory,visionFit,subCategory,colorConfidence,categoryConfidence,polygon,regionSource,pixels,state,reason,effectiveSource,primary,secondary,fields,null);
    }
    public PhotoGarmentEvidence(String visionColor,String visionCategory,String visionFit,String subCategory,
            BigDecimal colorConfidence,BigDecimal categoryConfidence,List<List<Double>> polygon,String regionSource,
            JsonNode pixels,String state,String reason,String effectiveSource) {
        this(visionColor,visionCategory,visionFit,subCategory,colorConfidence,categoryConfidence,polygon,regionSource,
                pixels,state,reason,effectiveSource,"MULTICOLOR".equals(visionColor)?"UNKNOWN":visionColor,List.of(),null);
    }
    public PhotoGarmentEvidence {
        polygon=polygon==null?List.of():polygon.stream().map(List::copyOf).toList();
        pixels=pixels==null?null:pixels.deepCopy();
        colorReview=colorReview==null?null:colorReview.deepCopy();
        patternDetails=patternDetails==null?null:patternDetails.deepCopy();
        visionPrimaryColor=visionPrimaryColor==null?"MULTICOLOR".equals(visionColor)?"UNKNOWN":visionColor:TemporaryGarmentImageAnalyzer.colorCode(visionPrimaryColor);
        visionSecondaryColors=visionSecondaryColors==null?List.of():visionSecondaryColors.stream().map(TemporaryGarmentImageAnalyzer::colorCode).filter(com.example.ykdsummer.fashion.domain.FashionColorTaxonomy::recognized).distinct().limit(8).toList();
        if(confirmationFields==null)confirmationFields=("NEEDS_CONFIRMATION".equals(state)||"NEEDS_RETAKE".equals(state))
                ?("UNKNOWN".equals(visionCategory)||categoryConfidence==null||categoryConfidence.compareTo(new BigDecimal(".85"))<0?List.of("COLOR","CATEGORY"):List.of("COLOR")):List.of();
        else confirmationFields=List.copyOf(confirmationFields);
    }
    public boolean pending(){return "NEEDS_CONFIRMATION".equals(state)||"NEEDS_RETAKE".equals(state);}
    public PhotoGarmentEvidence revised(List<List<Double>> region,String regionOrigin,JsonNode observation,String nextState,String note,String source,List<String> fields){return new PhotoGarmentEvidence(visionColor,visionCategory,visionFit,subCategory,colorConfidence,categoryConfidence,region,regionOrigin,observation,nextState,note,source,visionPrimaryColor,visionSecondaryColors,fields,colorReview,patternDetails);}
    public PhotoGarmentEvidence reviewed(JsonNode review){return new PhotoGarmentEvidence(visionColor,visionCategory,visionFit,subCategory,colorConfidence,categoryConfidence,polygon,regionSource,pixels,state,reason,effectiveSource,visionPrimaryColor,visionSecondaryColors,confirmationFields,review,patternDetails);}
    public PhotoGarmentEvidence patterns(JsonNode details){return new PhotoGarmentEvidence(visionColor,visionCategory,visionFit,subCategory,colorConfidence,categoryConfidence,polygon,regionSource,pixels,state,reason,effectiveSource,visionPrimaryColor,visionSecondaryColors,confirmationFields,colorReview,details);}
    public PhotoGarmentEvidence decided(String source,String note){return revised(polygon,regionSource,pixels,"READY",note,source,List.of());}
}
