package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.ykdsummer.fashion.domain.FashionReferenceCorrectionTarget;
import com.example.ykdsummer.fashion.persistence.FashionReferenceCorrectionRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FashionReferenceCorrectionServiceTest {
    @TempDir Path directory;

    @Test
    void requiresCleanDatasetAndDbOldValuesBeforeItIsReady() throws Exception {
        Path dataset = createDataset();
        Path manifest = writeManifest(dataset, "高");
        FashionReferenceCorrectionRepository repository = mock(FashionReferenceCorrectionRepository.class);
        when(repository.findBatchStatus(anyString(), anyString())).thenReturn(Optional.empty());
        when(repository.findTarget(any())).thenAnswer(invocation -> {
            var item = invocation.<com.example.ykdsummer.fashion.domain.FashionReferenceCorrectionItem>getArgument(0);
            return Optional.of(target(item));
        });
        FashionReferenceCorrectionService service = new FashionReferenceCorrectionService(repository,
                new CleanFashionDatasetAdapter(new ObjectMapper()), new ObjectMapper());

        var report = service.preflight(manifest, dataset);

        assertThat(report.issues()).as("preflight issues").isEmpty();
        assertThat(report.ready()).isTrue();
        assertThat(report.targets()).hasSize(4);
        assertThat(report.issues()).isEmpty();
    }

    @Test
    void refusesMediumConfidenceItemWithoutCallingApply() throws Exception {
        Path dataset = createDataset();
        Path manifest = writeManifest(dataset, "中");
        FashionReferenceCorrectionRepository repository = mock(FashionReferenceCorrectionRepository.class);
        when(repository.findBatchStatus(anyString(), anyString())).thenReturn(Optional.empty());
        when(repository.findTarget(any())).thenAnswer(invocation -> Optional.of(target(
                invocation.getArgument(0))));
        FashionReferenceCorrectionService service = new FashionReferenceCorrectionService(repository,
                new CleanFashionDatasetAdapter(new ObjectMapper()), new ObjectMapper());

        var report = service.preflight(manifest, dataset);

        assertThat(report.ready()).isFalse();
        assertThat(report.issues()).anyMatch(value -> value.startsWith("ITEM_NOT_HIGH_CONFIDENCE"));
        verify(repository, never()).apply(any(), any());
    }

    @Test
    void acceptsASeparateCleanBaselineAndDatabaseBaseline() throws Exception {
        Path dataset = createDataset();
        Path manifest = writeManifest(dataset, "高");
        ObjectMapper mapper = new ObjectMapper();
        var root = mapper.readTree(manifest.toFile());
        var first = (com.fasterxml.jackson.databind.node.ObjectNode) root.path("items").get(0);
        first.put("oldDisplayName", "数据库旧展示名");
        first.put("cleanOldDisplayName", "深灰色宽松阔腿休闲裤");
        mapper.writeValue(manifest.toFile(), root);

        FashionReferenceCorrectionRepository repository = mock(FashionReferenceCorrectionRepository.class);
        when(repository.findBatchStatus(anyString(), anyString())).thenReturn(Optional.empty());
        when(repository.findTarget(any())).thenAnswer(invocation -> {
            var item = invocation.<com.example.ykdsummer.fashion.domain.FashionReferenceCorrectionItem>getArgument(0);
            if ("003_2_bottom".equals(item.jobId())) {
                return Optional.of(new FashionReferenceCorrectionTarget(item.correctionId(), 10, 20, "003.png",
                        item.itemIndex(), item.categoryCode(), item.cutoutSha256(), "数据库旧展示名",
                        item.oldSubCategoryCode(), item.oldColorPrimary(), item.oldFitCode(), item.oldPatternCode(),
                        item.oldSilhouetteCode(), item.oldLengthCode(), item.oldSleeveCode(), item.oldCollarCode(),
                        item.oldClosureCode(), item.oldLegShapeCode(), item.oldMaterialTags(), "{}"));
            }
            return Optional.of(target(item));
        });
        FashionReferenceCorrectionService service = new FashionReferenceCorrectionService(repository,
                new CleanFashionDatasetAdapter(new ObjectMapper()), new ObjectMapper());

        var report = service.preflight(manifest, dataset);

        assertThat(report.ready()).as("preflight issues").isTrue();
        assertThat(report.targets()).hasSize(4);
    }

    @Test
    void treatsAnAlreadyAppliedManifestAsIdempotent() throws Exception {
        Path dataset = createDataset();
        Path manifest = writeManifest(dataset, "高");
        FashionReferenceCorrectionRepository repository = mock(FashionReferenceCorrectionRepository.class);
        when(repository.findBatchStatus(anyString(), anyString())).thenReturn(Optional.of("APPLIED"));
        FashionReferenceCorrectionService service = new FashionReferenceCorrectionService(repository,
                new CleanFashionDatasetAdapter(new ObjectMapper()), new ObjectMapper());

        var result = service.apply(manifest, dataset);

        assertThat(result.alreadyApplied()).isTrue();
        assertThat(result.targetCount()).isZero();
        verify(repository, never()).apply(any(), any());
    }

    @Test
    void acceptsOuterwearThroughTheSameIdentityAndOldValueGates() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        Path root = Files.createDirectories(directory.resolve("outerwear-dataset"));
        Path metadata = Files.createDirectories(root.resolve("metadata"));
        Path sourceDirectory = Files.createDirectories(root.resolve("原始套装图"));
        Path cutoutDirectory = Files.createDirectories(root.resolve("规范分割图/184"));
        Path source = sourceDirectory.resolve("184_source.webp");
        Path cutout = cutoutDirectory.resolve("184_1_outerwear.png");
        Files.write(source, new byte[]{1, 8, 4});
        Files.write(cutout, new byte[]{9, 3, 8});
        String sourceSha = sha(source);
        String cutoutSha = sha(cutout);

        Map<String, Object> cleanItem = new LinkedHashMap<>();
        cleanItem.put("jobId", "184_1_outerwear");
        cleanItem.put("sourceNumber", "184");
        cleanItem.put("itemIndex", 1);
        cleanItem.put("displayName", "灰色牛仔夹克");
        cleanItem.put("categoryCode", "OUTERWEAR");
        cleanItem.put("subCategoryCode", "DENIM_JACKET");
        cleanItem.put("datasetAssetStatus", "ACCEPTED");
        cleanItem.put("datasetSourceAsset", "原始套装图/184_source.webp");
        cleanItem.put("datasetCutoutAsset", "规范分割图/184/184_1_outerwear.png");
        cleanItem.put("datasetCutoutSha256", cutoutSha);
        cleanItem.put("colors", Map.of("primaryCode", "GRAY"));
        cleanItem.put("constructionDetails", Map.of("sleeve", "LONG_SLEEVE", "collar", "SHIRT_COLLAR",
                "closure", "UNKNOWN", "legShape", "NOT_APPLICABLE"));
        cleanItem.put("materialCodes", List.of("DENIM"));
        mapper.writeValue(metadata.resolve("穿搭图片标准化标注_纯净单品.json").toFile(),
                Map.of("schemaVersion", "1.0.0", "items", List.of(cleanItem)));
        Files.writeString(metadata.resolve("fashion-job-state-clean.jsonl"), mapper.writeValueAsString(Map.of(
                "jobId", "184_1_outerwear", "sourceNumber", "184", "itemIndex", 1,
                "category", "OUTERWEAR", "state", "ACCEPTED", "sourceSha256", sourceSha,
                "candidateSha256", cutoutSha)));

        Map<String, Object> item = new LinkedHashMap<>();
        item.put("correctionId", "OUTERWEAR-184-GRAY-TO-NAVY");
        item.put("reviewId", "outerwear-test");
        item.put("jobId", "184_1_outerwear");
        item.put("itemIndex", 1);
        item.put("categoryCode", "OUTERWEAR");
        item.put("cutoutSha256", cutoutSha);
        item.put("oldDisplayName", "灰色牛仔夹克");
        item.put("newDisplayName", "藏青色牛仔夹克");
        item.put("oldSubCategoryCode", "DENIM_JACKET");
        item.put("oldColorPrimary", "GRAY");
        item.put("newColorPrimary", "NAVY");
        item.put("oldSleeveCode", "LONG_SLEEVE");
        item.put("oldCollarCode", "SHIRT_COLLAR");
        item.put("oldClosureCode", "UNKNOWN");
        item.put("oldLegShapeCode", "NOT_APPLICABLE");
        item.put("oldMaterialTags", List.of("DENIM"));
        item.put("confidence", "HIGH");
        item.put("evidence", "SHA-matched visual review");
        item.put("status", "APPROVED");
        Path manifest = directory.resolve("outerwear-correction.json");
        mapper.writeValue(manifest.toFile(), Map.of("batchId", "outerwear-test-batch", "status", "APPROVED",
                "sourceFile", "visual-review", "sourceSheet", "review", "sourceRange", "184",
                "items", List.of(item)));

        FashionReferenceCorrectionRepository repository = mock(FashionReferenceCorrectionRepository.class);
        when(repository.findBatchStatus(anyString(), anyString())).thenReturn(Optional.empty());
        when(repository.findTarget(any())).thenAnswer(invocation -> Optional.of(target(invocation.getArgument(0))));
        FashionReferenceCorrectionService service = new FashionReferenceCorrectionService(repository,
                new CleanFashionDatasetAdapter(mapper), mapper);

        var report = service.preflight(manifest, root);

        assertThat(report.ready()).as(report.issues().toString()).isTrue();
        assertThat(report.targets()).hasSize(1);
    }

    private Path createDataset() throws Exception {
        Path metadata = Files.createDirectories(directory.resolve("dataset/metadata"));
        Path sources = Files.createDirectories(directory.resolve("dataset/原始套装图"));
        Map<String, String> hashes = new LinkedHashMap<>();
        StringBuilder state = new StringBuilder();
        StringBuilder items = new StringBuilder("{\"schemaVersion\":\"1.0.0\",\"items\":[");
        String[] jobs = {"003_2_bottom", "055_2_bottom", "066_2_bottom", "028_2_bottom"};
        String[] oldNames = {"深灰色宽松阔腿休闲裤", "黑色宽松休闲裤", "白色宽松休闲裤", "黑色短裤"};
        String[] oldSubcategories = {"CASUAL_PANTS", "CASUAL_PANTS", "CASUAL_PANTS", "SHORTS"};
        String[] colors = {"DARK_GRAY", "BLACK", "WHITE", "BLACK"};
        for (int index = 0; index < jobs.length; index++) {
            String job = jobs[index];
            String sourceNumber = job.substring(0, 3);
            Path source = sources.resolve(sourceNumber + "_source.webp");
            Files.write(source, new byte[]{(byte) (index + 1), 4, 8});
            Path cutoutDirectory = Files.createDirectories(directory.resolve("dataset/规范分割图").resolve(sourceNumber));
            Path cutout = cutoutDirectory.resolve(job + ".png");
            Files.write(cutout, new byte[]{(byte) (index + 11), 2, 7});
            String sourceSha = sha(source);
            String cutoutSha = sha(cutout);
            hashes.put(job, cutoutSha);
            if (index > 0) items.append(',');
            items.append("{\"jobId\":\"").append(job).append("\",\"itemIndex\":2,\"displayName\":\"").append(oldNames[index])
                    .append("\",\"categoryCode\":\"BOTTOM\",\"subCategoryCode\":\"")
                    .append(oldSubcategories[index]).append("\",\"sourceNumber\":\"").append(sourceNumber)
                    .append("\",\"datasetAssetStatus\":\"ACCEPTED\",\"sourceAsset\":\"old/")
                    .append(source.getFileName()).append("\",\"datasetSourceAsset\":\"old/")
                    .append(source.getFileName()).append("\",\"datasetCutoutAsset\":\"规范分割图/")
                    .append(sourceNumber).append('/').append(cutout.getFileName())
                    .append("\",\"datasetCutoutSha256\":\"").append(cutoutSha)
                    .append("\",\"colors\":{\"primaryCode\":\"").append(colors[index])
                    .append("\"},\"constructionDetails\":{\"sleeve\":\"NOT_APPLICABLE\",\"collar\":\"NOT_APPLICABLE\",\"closure\":\"NOT_APPLICABLE\",\"legShape\":\"WIDE_LEG\"},\"materialCodes\":[\"SYNTHETIC_BLEND\"]}");
            if (index > 0) state.append('\n');
            state.append("{\"jobId\":\"").append(job).append("\",\"sourceNumber\":\"")
                    .append(sourceNumber).append("\",\"itemIndex\":2,\"category\":\"BOTTOM\",\"state\":\"ACCEPTED\",\"sourceSha256\":\"")
                    .append(sourceSha).append("\",\"candidateSha256\":\"").append(cutoutSha).append("\"}");
        }
        items.append("]}");
        Files.writeString(metadata.resolve("穿搭图片标准化标注_纯净单品.json"), items);
        Files.writeString(metadata.resolve("fashion-job-state-clean.jsonl"), state);
        return metadata.getParent();
    }

    private Path writeManifest(Path dataset, String confidence) throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        Path file = directory.resolve("corrections.json");
        String source = "D:/review.xlsx";
        String[] jobs = {"003_2_bottom", "055_2_bottom", "066_2_bottom", "028_2_bottom"};
        String[] names = {"深灰色宽松阔腿休闲裤", "黑色宽松休闲裤", "白色宽松休闲裤", "黑色短裤"};
        String[] subcategories = {"CASUAL_PANTS", "CASUAL_PANTS", "CASUAL_PANTS", "SHORTS"};
        String[] newSubcategories = {"TROUSERS", "JEANS", "JEANS", "DENIM_SHORTS"};
        String[] colors = {"DARK_GRAY", "BLACK", "WHITE", "BLACK"};
        List<Map<String, Object>> items = new java.util.ArrayList<>();
        for (int index = 0; index < jobs.length; index++) {
            String job = jobs[index];
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("correctionId", "V" + (index + 1) + "-" + job);
            item.put("reviewId", "V" + (index + 1));
            item.put("jobId", job);
            item.put("itemIndex", 2);
            item.put("categoryCode", "BOTTOM");
            item.put("cutoutSha256", sha(dataset.resolve("规范分割图").resolve(job.substring(0, 3)).resolve(job + ".png")));
            item.put("oldDisplayName", names[index]);
            item.put("oldSubCategoryCode", subcategories[index]);
            item.put("newSubCategoryCode", newSubcategories[index]);
            item.put("oldColorPrimary", colors[index]);
            item.put("oldSleeveCode", "NOT_APPLICABLE");
            item.put("oldCollarCode", "NOT_APPLICABLE");
            item.put("oldClosureCode", "NOT_APPLICABLE");
            item.put("oldLegShapeCode", "WIDE_LEG");
            if (index == 0) item.put("newLegShapeCode", "STRAIGHT");
            item.put("oldMaterialTags", List.of("SYNTHETIC_BLEND"));
            item.put("newMaterialTags", index == 0 ? List.of() : List.of("DENIM"));
            item.put("confidence", confidence);
            item.put("evidence", "人工高置信度核验");
            item.put("status", "APPROVED");
            items.add(item);
        }
        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put("batchId", "test-correction-batch");
        manifest.put("status", "APPROVED");
        manifest.put("sourceFile", source);
        manifest.put("sourceSheet", "人工核验");
        manifest.put("sourceRange", "A8:H11");
        manifest.put("items", items);
        mapper.writeValue(file.toFile(), manifest);
        return file;
    }

    private static FashionReferenceCorrectionTarget target(
            com.example.ykdsummer.fashion.domain.FashionReferenceCorrectionItem item) {
        return new FashionReferenceCorrectionTarget(item.correctionId(), 10, 20, "003.png", item.itemIndex(),
                item.categoryCode(), item.cutoutSha256(), item.oldDisplayName(), item.oldSubCategoryCode(),
                item.oldColorPrimary(), item.oldFitCode(), item.oldPatternCode(), item.oldSilhouetteCode(),
                item.oldLengthCode(), item.oldSleeveCode(), item.oldCollarCode(), item.oldClosureCode(),
                item.oldLegShapeCode(), item.oldMaterialTags(), "{}");
    }

    private static String sha(Path file) throws Exception {
        return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)));
    }
}
