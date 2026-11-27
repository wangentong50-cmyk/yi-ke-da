package com.example.ykdsummer.fashion.domain;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;

/** Ordinary positive wishes only. Estimates never authorize REQUIRED or EXCLUDE conditions. */
public final class FashionPreferredColorMatching {
    private static final ObjectMapper JSON = new ObjectMapper();
    private FashionPreferredColorMatching() { }

    public static boolean usable(String primary, String attributes) {
        if (!FashionColorTaxonomy.recognized(primary)) return false;
        try {
            var root = JSON.readTree(attributes == null || attributes.isBlank() ? "{}" : attributes);
            var profile = root.path("colorProfile");
            // A rejected or pending new review must not be bypassed through old labels.
            if (!profile.isMissingNode()) return FashionColorPolicy.strictEvidenceUsable(attributes, false);
            for (var field : root.path("uncertainFields"))
                if (Set.of("colors", "color", "colors.primaryCode").contains(field.asText())) return false;
            String recorded = root.path("colors").path("primaryCode").asText();
            return recorded.isBlank() || FashionColorTaxonomy.code(recorded).equals(FashionColorTaxonomy.code(primary));
        } catch (Exception invalid) { return false; }
    }

    public static Optional<FashionColorMatch> match(String target, String primary, List<String> secondary,
            String attributes, double maximumDeltaE, boolean supplementSecondary) {
        if(!Double.isFinite(maximumDeltaE)||maximumDeltaE<=0||maximumDeltaE>50)
            throw new IllegalArgumentException("Invalid color distance limit");
        if (!FashionColorTaxonomy.recognized(target) || !usable(primary, attributes)) return Optional.empty();
        String basis = "CATALOG_LABEL_ESTIMATE";
        String hex = FashionColorTaxonomy.hex(primary);
        try {
            var root = JSON.readTree(attributes == null || attributes.isBlank() ? "{}" : attributes);
            var p = root.path("colorProfile");
            if (FashionColorPolicy.strictEvidenceUsable(attributes, false)) {
                basis = "REVIEWED_CATALOG_LABEL";
                if ("ORIGINAL_REGION_PIXELS".equals(p.path("sourceType").asText())
                        && "sRGB_D65".equals(p.path("colorSpace").asText())
                        && p.path("primaryHex").asText().matches("#[0-9a-fA-F]{6}")) {
                    hex = p.path("primaryHex").asText(); basis = "ORIGINAL_REGION_PIXELS_TO_PALETTE_REFERENCE";
                }
            } else {
                String estimate = root.path("colors").path("estimatedHex").asText();
                boolean uncertain = false;
                for (var f : root.path("uncertainFields")) uncertain |= "colors.estimatedHex".equals(f.asText());
                if (!uncertain && estimate.matches("#[0-9a-fA-F]{6}")) {
                    hex = estimate; basis = "VISUAL_ANNOTATION_ESTIMATE";
                }
            }
        } catch (Exception invalid) { return Optional.empty(); }
        String mode;
        Double delta = null;
        if (FashionColorTaxonomy.matches(target, primary)) mode = "EXACT";
        else {
            delta = FashionColorDistance.deltaE(FashionColorTaxonomy.hex(target), hex);
            if (FashionColorTaxonomy.comparableFamily(target, primary) && delta <= maximumDeltaE) mode = "APPROXIMATE";
            else if (FashionColorTaxonomy.family(target).equals(FashionColorTaxonomy.family(primary))) mode = "SAME_FAMILY";
            else if (supplementSecondary && secondary != null && secondary.stream().anyMatch(c -> FashionColorTaxonomy.matches(target,c))) mode = "SECONDARY";
            else return Optional.empty();
        }
        String description = "实际主色：" + FashionColorTaxonomy.label(primary);
        if ("SECONDARY".equals(mode)) description += "；辅色含" + FashionColorTaxonomy.label(target) + "，不是目标主色";
        if (basis.endsWith("ESTIMATE")) description += "；目录估计，未经实物校准";
        return Optional.of(new FashionColorMatch(mode, FashionColorTaxonomy.code(target), FashionColorTaxonomy.code(primary),
                basis, delta, description, FashionColorTaxonomy.version()));
    }
}
