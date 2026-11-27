package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.fashion.domain.*;
import com.example.ykdsummer.fashion.persistence.FashionCoreRepository;
import com.example.ykdsummer.fashion.persistence.FashionReferenceRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/** Reads optional existing facts only. Failure or missing data never starts recognition or blocks fitting. */
@Service
public class FashionTryOnContractService {
    private final FashionReferenceRepository references;
    private final FashionCoreRepository wardrobe;
    private final ObjectMapper json;
    @Autowired public FashionTryOnContractService(ObjectProvider<FashionReferenceRepository> references,
            ObjectProvider<FashionCoreRepository> wardrobe, ObjectMapper json) {
        this(references.getIfAvailable(), wardrobe.getIfAvailable(), json);
    }
    public FashionTryOnContractService(FashionReferenceRepository references, FashionCoreRepository wardrobe, ObjectMapper json) {
        this.references = references; this.wardrobe = wardrobe; this.json = json;
    }
    public FashionTryOnContract single(String user, FashionExternalCandidate c) {
        if (c == null) return FashionTryOnContract.empty();
        return contract(user, List.of(new FashionSelectedOutfitStore.Garment("EXTERNAL_CANDIDATE", 0, c.candidateCode(),
                c.displayName(), c.categoryCode(), c.categoryCode(), c.colorPrimary(), FashionReferenceImportService.PUBLIC_ASSET_OWNER,
                c.imageAssetId(), c.imageAssetVersion())));
    }
    public FashionTryOnContract contract(String user, List<FashionSelectedOutfitStore.Garment> garments) {
        if (user == null || user.isBlank() || garments == null) return FashionTryOnContract.empty();
        var result = new java.util.ArrayList<FashionTryOnContract.Garment>();
        for (var g : garments) {
            if (g == null) continue;
            try {
                if ("EXTERNAL_CANDIDATE".equals(g.scope()) && references != null
                        && (FashionReferenceImportService.PUBLIC_ASSET_OWNER.equals(g.assetOwner())||g.origin()!=null
                            &&FashionReferenceImportService.PUBLIC_ASSET_OWNER.equals(g.origin().sourceOwner()))) {
                    String sourceAsset=g.origin()==null?g.assetId():g.origin().sourceAssetId();
                    int sourceVersion=g.origin()==null?g.assetVersion():g.origin().sourceVersion();
                    int split = g.candidateCode().lastIndexOf('-');
                    if (!g.candidateCode().startsWith("DATASET-") || split <= 8) continue;
                    int index = Integer.parseInt(g.candidateCode().substring(split + 1));
                    var look = references.findByReferenceCode(g.candidateCode().substring(8, split)).filter(l -> "ACTIVE".equals(l.status()));
                    var source = look.flatMap(l -> l.garments().stream().filter(item -> item.itemIndex() == index
                            && sourceAsset.equals(item.cutoutAssetId()) && sourceVersion == item.cutoutAssetVersion()).findFirst());
                    source.ifPresent(item -> result.add(reference(g, item)));
                } else if ("PERSONAL_WARDROBE".equals(g.scope()) && wardrobe != null && user.equals(g.assetOwner())) {
                    var image = wardrobe.primaryWardrobeImage(user, g.wardrobeItemId());
                    if (image.isEmpty() || !g.assetId().equals(image.get().assetId()) || g.assetVersion() != image.get().version()) continue;
                    wardrobe.findOwnedWardrobeItem(user, g.wardrobeItemId()).ifPresent(item -> result.add(owned(g, item)));
                }
            } catch (RuntimeException unavailable) { /* Optional metadata is not a prerequisite for the original flow. */ }
        }
        return new FashionTryOnContract(1, result);
    }
    private FashionTryOnContract.Garment reference(FashionSelectedOutfitStore.Garment g, FashionReferenceGarment item) {
        var values = new LinkedHashMap<String, String>();
        values.put("LENGTH", item.lengthCode()); values.put("SLEEVE", item.sleeveCode()); values.put("FIT", item.fitCode());
        values.put("SILHOUETTE", item.silhouetteCode()); values.put("COLLAR", item.collarCode());
        values.put("CLOSURE", item.closureCode()); values.put("LEG_SHAPE", item.legShapeCode());
        return build(g, values, item.attributesJson(), "CATALOG_ANNOTATION", item.confidence() == null ? 0 : item.confidence().doubleValue());
    }
    private FashionTryOnContract.Garment owned(FashionSelectedOutfitStore.Garment g, WardrobeItem item) {
        return build(g, Map.of("FIT", item.fitCode() == null ? "" : item.fitCode()), item.attributesJson(),
                "WARDROBE_ANNOTATION", item.attributeConfidence() == null ? 0 : item.attributeConfidence().doubleValue());
    }
    private FashionTryOnContract.Garment build(FashionSelectedOutfitStore.Garment g, Map<String, String> values,
            String attributes, String source, double overallConfidence) {
        JsonNode root;
        try { root = json.readTree(attributes == null || attributes.isBlank() ? "{}" : attributes); }
        catch (Exception malformed) { root = json.createObjectNode(); }
        if (root == null) root = json.createObjectNode();
        var facts = new LinkedHashMap<String, FashionTryOnContract.Fact>();
        for (String field : List.of("LENGTH", "SLEEVE", "FIT", "SILHOUETTE", "COLLAR", "CLOSURE", "LEG_SHAPE", "SHOULDER", "HEM_SHAPE", "WEARING_MODE")) {
            String key = switch (field) { case "LEG_SHAPE" -> "legShape"; case "HEM_SHAPE" -> "hemShape"; case "WEARING_MODE" -> "wearingMode"; default -> field.toLowerCase(java.util.Locale.ROOT); };
            var explicit = root.path("tryOnAttributes").path(key);
            String value = explicit.isObject() ? explicit.path("value").asText("") : values.getOrDefault(field, "");
            var score = explicit.isObject() ? explicit.path("confidence") : root.path("confidence").path(key);
            // Field confidence takes precedence, even when low. Legacy aggregate confidence is conservative.
            double confidence = score.isNumber() ? score.asDouble() : !score.isMissingNode() || explicit.isObject() || overallConfidence < .90 ? 0 : overallConfidence;
            facts.put(field, new FashionTryOnContract.Fact(value, source, confidence));
        }
        return new FashionTryOnContract.Garment(g.role(), g.assetId(), g.assetVersion(), facts);
    }
}
