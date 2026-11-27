package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import com.example.ykdsummer.ai.service.LocalImageAssetStore.StoredImage;
import com.example.ykdsummer.fashion.config.FashionReferenceImportOptions;
import com.example.ykdsummer.fashion.domain.FashionReferenceGarment;
import com.example.ykdsummer.fashion.domain.FashionReferenceLook;
import com.example.ykdsummer.fashion.persistence.FashionReferenceRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/** Idempotent bridge from the versioned annotation JSON into OSS/MySQL and the semantic outbox. */
@Service
@ConditionalOnProperty(prefix = "app.persistence", name = "enabled", havingValue = "true")
public class FashionReferenceImportService {
    private FashionAnnotationRevisionStore revisions;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void setRevisions(FashionAnnotationRevisionStore revisions){this.revisions=revisions;}
    public static final String PUBLIC_ASSET_OWNER = "fashion:public-reference-library";
    private static final String SUPPORTED_SCHEMA = "1.0.0";
    private final FashionReferenceRepository repository;
    private final LocalImageAssetStore images;
    private final ObjectMapper objectMapper;
    private final CleanFashionDatasetAdapter cleanDatasetAdapter;

    public FashionReferenceImportService(
            FashionReferenceRepository repository, LocalImageAssetStore images, ObjectMapper objectMapper
    ) {
        this(repository, images, objectMapper, new CleanFashionDatasetAdapter(objectMapper));
    }

    @Autowired
    public FashionReferenceImportService(
            FashionReferenceRepository repository, LocalImageAssetStore images, ObjectMapper objectMapper,
            CleanFashionDatasetAdapter cleanDatasetAdapter
    ) {
        this.repository = repository;
        this.images = images;
        this.objectMapper = objectMapper;
        this.cleanDatasetAdapter = cleanDatasetAdapter;
    }

    public ImportReport importFile(Path annotationFile, Path imageDirectory, int limit, boolean publish) {
        return importFile(annotationFile, imageDirectory, limit, publish, FashionReferenceImportOptions.defaults());
    }

    public ImportReport importFile(Path annotationFile, Path imageDirectory, int limit, boolean publish,
            FashionReferenceImportOptions importOptions) {
        return importFile(annotationFile, imageDirectory, limit, publish, importOptions, null);
    }

    /**
     * Import a reference dataset after a fail-closed clean-dataset preflight.
     * The preflight runs before the cutout catalog is read and before any
     * image-store or repository call can occur.
     */
    public ImportReport importFile(Path annotationFile, Path imageDirectory, int limit, boolean publish,
            FashionReferenceImportOptions importOptions, Path cleanDatasetRoot) {
        Path json = requireFile(annotationFile, "annotationFile");
        Path directory = imageDirectory == null ? null : imageDirectory.toAbsolutePath().normalize();
        if (directory == null || !Files.isDirectory(directory)) throw new IllegalArgumentException("imageDirectory is invalid");
        FashionReferenceImportOptions options = importOptions == null
                ? FashionReferenceImportOptions.defaults() : importOptions;
        CleanFashionDatasetAdapter.Snapshot cleanDataset =
                cleanDatasetAdapter.requireForImport(cleanDatasetRoot, json);
        FashionReferenceCutoutCatalog cutouts = FashionReferenceCutoutCatalog.load(objectMapper, options);
        JsonNode root = read(json);
        JsonNode annotations = root.path("annotations");
        List<JsonNode> source = new ArrayList<>();
        if (annotations.isArray()) annotations.forEach(source::add); else if (root.isObject()) source.add(root);
        int imported = 0;
        int skipped = 0;
        List<String> failures = new ArrayList<>();
        for (int sourceIndex = 0; sourceIndex < source.size(); sourceIndex++) {
            JsonNode annotation = source.get(sourceIndex);
            if (imported >= Math.max(1, limit)) break;
            String imageId = text(annotation.path("imageId").asText(), 255);
            try {
                if (!SUPPORTED_SCHEMA.equals(annotation.path("schemaVersion").asText())) {
                    throw new IllegalArgumentException("unsupported schemaVersion");
                }
                var issues=FashionAnnotationGovernance.issues(annotation);
                if(revisions!=null)revisions.capture(imageId,annotation,issues,publish);
                if(publish&&!issues.isEmpty())throw new IllegalArgumentException("Annotation requires review: "+String.join(",",issues));
                boolean annotatedUsable = annotation.path("imageAssessment").path("usable").asBoolean(false);
                boolean cleanDatasetEligible = cleanDataset != null
                        && annotation.path("recompositionEligible").asBoolean(false);
                if (!annotatedUsable && !cleanDatasetEligible) {
                    skipped++;
                    continue;
                }
                JsonNode garmentNodes = annotation.path("garments");
                if (!garmentNodes.isArray() || garmentNodes.isEmpty()) {
                    skipped++;
                    continue;
                }
                String sourceNumber = sourceNumber(imageId, sourceIndex + 1);
                Path imageFile = cleanDataset == null
                        ? safeImagePath(directory, imageId)
                        : requireCleanSource(cleanDataset, sourceNumber, imageId);
                byte[] bytes = Files.readAllBytes(imageFile);
                String sha256 = sha256(bytes);
                Optional<FashionReferenceLook> existing = repository.findByReferenceCode(imageId);
                Optional<FashionReferenceLook> duplicate = repository.findBySha256(sha256);
                if (duplicate.isPresent() && existing.stream().noneMatch(value -> value.id() == duplicate.get().id())) {
                    if (cleanDataset == null) {
                        skipped++;
                        continue;
                    }
                    // A legacy import may use a different filename for the same clean source image.
                    // Reuse that canonical Look row so the clean cutouts can repair/upgrade it without
                    // violating the unique source-image hash constraint.
                    existing = duplicate;
                }
                String referenceCode = existing.map(FashionReferenceLook::referenceCode).orElse(imageId);
                StoredImage stored = existing.filter(value -> sha256.equals(value.sha256()))
                        .flatMap(value -> images.find(PUBLIC_ASSET_OWNER, value.imageAssetId(), value.imageAssetVersion()))
                        .orElseGet(() -> images.saveIncoming(PUBLIC_ASSET_OWNER,
                                "公共穿搭参考：" + imageId, bytes, mediaType(imageFile)));
                List<FashionReferenceGarment> garments = garments(imageId, sourceIndex + 1, sourceNumber, garmentNodes,
                        options, cutouts, cleanDataset, existing.orElse(null),bytes,sha256);
                FashionReferenceLook look = new FashionReferenceLook(0L, referenceCode, lookName(garments),
                        stored.assetId(), stored.version(), mediaType(imageFile), imageId, "", "LOCAL_IMPORT",
                        publish ? "LOCAL_DEVELOPMENT_ONLY" : "UNVERIFIED", sha256, "", SUPPORTED_SCHEMA,
                        objectMapper.writeValueAsString(annotation), publish ? "ACTIVE" : "DRAFT", garments,
                        Instant.now(), Instant.now());
                repository.upsert(look);
                imported++;
            } catch (RuntimeException | IOException failure) {
                skipped++;
                failures.add((imageId.isBlank() ? "<unknown>" : imageId) + ": " + rootMessage(failure));
            }
        }
        return new ImportReport(imported, skipped, List.copyOf(failures));
    }

    private List<FashionReferenceGarment> garments(String imageId, int sourceOrdinal, String sourceNumber, JsonNode nodes,
            FashionReferenceImportOptions options, FashionReferenceCutoutCatalog cutouts,
            CleanFashionDatasetAdapter.Snapshot cleanDataset,
            FashionReferenceLook existingLook,byte[] originalBytes,String sourceSha256) {
        List<FashionReferenceGarment> values = new ArrayList<>();
        nodes.forEach(node -> {
            String displayName = text(node.path("displayName").asText(), 128);
            String category = code(node.path("categoryCode").asText(), "UNKNOWN");
            String subCategory = com.example.ykdsummer.fashion.domain.FashionPreferenceScope.category(code(node.path("subCategoryCode").asText(), "UNKNOWN"));
            if (displayName.isBlank() || "UNKNOWN".equals(subCategory) || !options.includes(category)) return;
            JsonNode colors = node.path("colors");
            JsonNode visibility = node.path("visibility");
            JsonNode confidence = node.path("confidence");
            JsonNode construction = node.path("constructionDetails");
            JsonNode fabric = node.path("fabricProperties");
            int itemIndex = Math.max(1, node.path("itemIndex").asInt(1));
            FashionReferenceGarment existing = existingLook == null ? null : existingLook.garments().stream()
                    .filter(value -> value.itemIndex() == itemIndex).findFirst().orElse(null);
            CleanFashionDatasetAdapter.ResolvedAsset cleanAsset = cleanDataset == null
                    ? null : cleanDataset.find(sourceNumber, itemIndex, category);
            if (cleanDataset != null && cleanAsset == null) return;
            CutoutAsset cutout = cleanDataset == null
                    ? cutoutAsset(cutouts.find(imageId, itemIndex, sourceOrdinal, category), existing, displayName)
                    : cleanCutoutAsset(cleanAsset, existing, displayName);
            values.add(new FashionReferenceGarment(0L, 0L, itemIndex,
                    displayName, category, subCategory, code(node.path("targetGender").asText(), "UNISEX"),
                    code(colors.path("primaryCode").asText(), ""), strings(colors.path("secondaryCodes")),
                    strings(colors.path("accentCodes")), strings(node.path("styleCodes")),
                    code(node.path("fitCode").asText(), ""), code(node.path("patternCode").asText(), ""),
                    code(node.path("silhouetteCode").asText(), ""), code(node.path("lengthCode").asText(), ""),
                    code(construction.path("sleeve").asText(), ""),
                    code(construction.path("collar").asText(), ""),
                    code(construction.path("closure").asText(), ""),
                    code(construction.path("legShape").asText(), ""),
                    code(fabric.path("thickness").asText(), ""),
                    code(fabric.path("breathability").asText(), ""),
                    strings(node.path("materialCodes")), strings(node.path("seasonCodes")),
                    strings(node.path("occasionCodes")), node.path("formalityLevel").asInt(0),
                    code(visibility.path("visibilityStatus").asText(), "UNKNOWN"),
                    decimal(visibility.path("visibleRatio").asDouble(0d)),
                    decimal(confidence.path("overall").asDouble(0d)), FashionOriginalColorSampler.observe(originalBytes,sourceSha256,node).toString(), cutout.assetId(),
                    cutout.assetVersion(), cutout.mediaType(), cutout.status(), cutout.sourceFileName(),
                    cutout.sha256(), cutout.model(), cutout.durationSeconds(), cutout.error(),
                    cleanAsset == null ? "" : cleanAsset.sourceNumber(),
                    cleanAsset == null ? "" : cleanAsset.jobId(), "{}"));
        });
        if (values.isEmpty()) throw new IllegalArgumentException("no valid garments");
        return List.copyOf(values);
    }

    private CutoutAsset cleanCutoutAsset(CleanFashionDatasetAdapter.ResolvedAsset asset,
            FashionReferenceGarment existing, String displayName) {
        try {
            byte[] bytes = Files.readAllBytes(asset.cutoutPath());
            String hash = sha256(bytes);
            StoredImage stored = reusableCutout(existing, hash).orElseGet(() -> images.saveIncoming(
                    PUBLIC_ASSET_OWNER, "Public garment cutout: " + displayName, bytes,
                    mediaType(asset.cutoutPath())));
            return new CutoutAsset(stored.assetId(), stored.version(), mediaType(asset.cutoutPath()), "READY",
                    asset.cutoutPath().getFileName().toString(), hash, "clean-dataset-preflight", BigDecimal.ZERO, "");
        } catch (IOException failure) {
            return new CutoutAsset("", 0, "image/png", "FAILED", asset.cutoutPath().getFileName().toString(), "",
                    "clean-dataset-preflight", BigDecimal.ZERO, rootMessage(failure));
        }
    }

    private CutoutAsset cutoutAsset(FashionReferenceCutoutCatalog.Entry entry,
            FashionReferenceGarment existing, String displayName) {
        if (entry.outputFile() != null) {
            try {
                byte[] bytes = Files.readAllBytes(entry.outputFile());
                String hash = sha256(bytes);
                StoredImage stored = reusableCutout(existing, hash).orElseGet(() -> images.saveIncoming(
                        PUBLIC_ASSET_OWNER, "Public garment cutout: " + displayName, bytes, mediaType(entry.outputFile())));
                return new CutoutAsset(stored.assetId(), stored.version(), mediaType(entry.outputFile()), "READY",
                        entry.outputFile().getFileName().toString(), hash, entry.model(), entry.durationSeconds(), "");
            } catch (IOException failure) {
                return new CutoutAsset("", 0, "image/png", "FAILED", entry.outputFileName(), "", entry.model(),
                        entry.durationSeconds(), rootMessage(failure));
            }
        }
        Optional<StoredImage> reusable = existing == null || !"READY".equals(existing.cutoutStatus())
                ? Optional.empty() : images.find(PUBLIC_ASSET_OWNER, existing.cutoutAssetId(), existing.cutoutAssetVersion());
        if (existing != null && reusable.isPresent()) {
            return new CutoutAsset(existing.cutoutAssetId(), existing.cutoutAssetVersion(),
                    existing.cutoutAssetMediaType(), "READY", existing.cutoutSourcePath(), existing.cutoutSha256(),
                    existing.cutoutModel(), existing.cutoutDurationSeconds(), "");
        }
        return new CutoutAsset("", 0, "image/png", entry.status(), entry.outputFileName(), "", entry.model(),
                entry.durationSeconds(), text(entry.error(), 512));
    }

    private Optional<StoredImage> reusableCutout(FashionReferenceGarment existing, String hash) {
        if (existing == null || !"READY".equals(existing.cutoutStatus()) || !hash.equals(existing.cutoutSha256())) {
            return Optional.empty();
        }
        return images.find(PUBLIC_ASSET_OWNER, existing.cutoutAssetId(), existing.cutoutAssetVersion());
    }

    private static Path safeImagePath(Path directory, String imageId) {
        if (imageId.isBlank() || !Path.of(imageId).getFileName().toString().equals(imageId)) {
            throw new IllegalArgumentException("invalid imageId");
        }
        Path file = directory.resolve(imageId).normalize();
        if (!file.getParent().equals(directory) || !Files.isRegularFile(file)) {
            throw new IllegalArgumentException("image file is missing");
        }
        return file;
    }

    private static Path requireCleanSource(CleanFashionDatasetAdapter.Snapshot dataset,
            String sourceNumber, String imageId) {
        Path file = dataset.sourceFor(sourceNumber);
        if (file == null || !Files.isRegularFile(file)) {
            throw new IllegalArgumentException("clean dataset source is missing for " + imageId
                    + " (sourceNumber=" + sourceNumber + ")");
        }
        return file;
    }

    private static String sourceNumber(String imageId, int fallback) {
        java.util.regex.Matcher matcher = java.util.regex.Pattern.compile("^(\\d+)_").matcher(imageId == null ? "" : imageId);
        if (!matcher.find()) return "%03d".formatted(Math.max(1, fallback));
        return "%03d".formatted(Integer.parseInt(matcher.group(1)));
    }

    private JsonNode read(Path file) {
        try { return objectMapper.readTree(Files.readString(file)); }
        catch (IOException failure) { throw new IllegalArgumentException("cannot read annotation JSON", failure); }
    }

    private static List<String> strings(JsonNode node) {
        if (node == null || !node.isArray()) return List.of();
        List<String> result = new ArrayList<>();
        node.forEach(value -> { if (value.isTextual() && !value.asText().isBlank()) result.add(code(value.asText(), "")); });
        return result.stream().filter(value -> !value.isBlank()).distinct().toList();
    }

    private static String lookName(List<FashionReferenceGarment> garments) {
        return garments.stream().map(FashionReferenceGarment::displayName).limit(3)
                .reduce((left, right) -> left + " + " + right).orElse("穿搭参考");
    }
    private static Path requireFile(Path value, String field) {
        if (value == null || !Files.isRegularFile(value.toAbsolutePath().normalize())) {
            throw new IllegalArgumentException(field + " is invalid");
        }
        return value.toAbsolutePath().normalize();
    }
    private static String mediaType(Path file) {
        String name = file.getFileName().toString().toLowerCase(java.util.Locale.ROOT);
        if (name.endsWith(".webp")) return "image/webp";
        if (name.endsWith(".jpg") || name.endsWith(".jpeg")) return "image/jpeg";
        return "image/png";
    }
    private static String sha256(byte[] bytes) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (Exception impossible) { throw new IllegalStateException("SHA-256 is unavailable", impossible); }
    }
    private static BigDecimal decimal(double value) {
        return BigDecimal.valueOf(Math.max(0d, Math.min(1d, value)));
    }
    private static String code(String value, String fallback) {
        String cleaned = text(value, 64).toUpperCase(java.util.Locale.ROOT).replace(' ', '_').replace('-', '_');
        return cleaned.matches("[A-Z0-9_]*") && !cleaned.isBlank() ? cleaned : fallback;
    }
    private static String text(String value, int limit) {
        String cleaned = value == null ? "" : value.replace('\0', ' ').strip();
        return cleaned.length() <= limit ? cleaned : cleaned.substring(0, limit);
    }
    private static String rootMessage(Throwable failure) {
        Throwable current = failure; while (current.getCause() != null) current = current.getCause();
        return current.getClass().getSimpleName() + ": " + String.valueOf(current.getMessage());
    }

    public record ImportReport(int imported, int skipped, List<String> failures) { }

    private record CutoutAsset(String assetId, int assetVersion, String mediaType, String status,
                               String sourceFileName, String sha256, String model,
                               BigDecimal durationSeconds, String error) { }
}
