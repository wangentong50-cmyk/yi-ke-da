package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import com.example.ykdsummer.fashion.config.FashionReferenceImportOptions;
import com.example.ykdsummer.fashion.FashionReferenceFixtures;
import com.example.ykdsummer.fashion.domain.FashionReferenceLook;
import com.example.ykdsummer.fashion.persistence.FashionReferenceRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

class FashionReferenceImportServiceTest {
    @TempDir Path directory;

    @Test
    void importsOneLookWithMultipleGarmentsAndKeepsTheFullAnnotation() throws Exception {
        Path images = Files.createDirectory(directory.resolve("images"));
        Files.write(images.resolve("look.png"), new byte[]{1, 2, 3, 4});
        Path json = directory.resolve("annotations.json");
        Files.writeString(json, """
                {"schemaVersion":"1.0.0","annotations":[{
                  "schemaVersion":"1.0.0","imageId":"look.png",
                  "imageAssessment":{"usable":true},
                  "garments":[
                    {"itemIndex":1,"displayName":"浅灰色宽松短袖T恤","categoryCode":"TOP",
                     "subCategoryCode":"T_SHIRT","targetGender":"UNISEX",
                     "colors":{"primaryCode":"LIGHT_GRAY","secondaryCodes":["WHITE"],"accentCodes":[]},
                     "patternCode":"SOLID","fitCode":"RELAXED","silhouetteCode":"H_LINE",
                     "lengthCode":"REGULAR","materialCodes":["COTTON_BLEND"],
                     "constructionDetails":{"sleeve":"SHORT_SLEEVE","collar":"CREW_NECK","closure":"PULLOVER","legShape":"NOT_APPLICABLE"},
                     "styleCodes":["MINIMAL","CASUAL"],"seasonCodes":["SUMMER"],
                     "occasionCodes":["DAILY"],"formalityLevel":1,
                     "fabricProperties":{"thickness":"LIGHT","breathability":"MEDIUM"},
                     "visibility":{"visibilityStatus":"FULL","visibleRatio":0.95},
                     "confidence":{"overall":0.91}},
                    {"itemIndex":2,"displayName":"深蓝色直筒牛仔裤","categoryCode":"BOTTOM",
                     "subCategoryCode":"JEANS","targetGender":"UNISEX",
                     "colors":{"primaryCode":"DENIM_BLUE","secondaryCodes":[],"accentCodes":[]},
                     "patternCode":"SOLID","fitCode":"STRAIGHT","silhouetteCode":"STRAIGHT",
                     "lengthCode":"FULL_LENGTH","materialCodes":["DENIM"],
                     "constructionDetails":{"sleeve":"NOT_APPLICABLE","collar":"NOT_APPLICABLE","closure":"NOT_APPLICABLE","legShape":"STRAIGHT"},
                     "styleCodes":["CASUAL"],"seasonCodes":["ALL_SEASON"],
                     "occasionCodes":["DAILY"],"formalityLevel":1,
                     "fabricProperties":{"thickness":"MEDIUM","breathability":"MEDIUM"},
                     "visibility":{"visibilityStatus":"FULL","visibleRatio":0.90},
                     "confidence":{"overall":0.94}}
                  ]}
                ]}
                """);
        FashionReferenceRepository repository = mock(FashionReferenceRepository.class);
        when(repository.findByReferenceCode("look.png")).thenReturn(Optional.empty());
        when(repository.findBySha256(any())).thenReturn(Optional.empty());
        when(repository.upsert(any())).thenAnswer(invocation -> invocation.getArgument(0));
        FashionReferenceImportService service = new FashionReferenceImportService(repository,
                new LocalImageAssetStore(directory.resolve("assets")), new ObjectMapper());

        var report = service.importFile(json, images, 3, true);

        assertThat(report.imported()).isEqualTo(1);
        assertThat(report.failures()).isEmpty();
        ArgumentCaptor<FashionReferenceLook> saved = ArgumentCaptor.forClass(FashionReferenceLook.class);
        verify(repository).upsert(saved.capture());
        assertThat(saved.getValue().status()).isEqualTo("ACTIVE");
        assertThat(saved.getValue().usageRights()).isEqualTo("LOCAL_DEVELOPMENT_ONLY");
        assertThat(saved.getValue().garments()).hasSize(2);
        assertThat(saved.getValue().garments().getFirst().subCategoryCode()).isEqualTo("T_SHIRT");
        assertThat(saved.getValue().garments().getFirst().sleeveCode()).isEqualTo("SHORT_SLEEVE");
        assertThat(saved.getValue().garments().getFirst().collarCode()).isEqualTo("CREW_NECK");
        assertThat(saved.getValue().garments().getFirst().closureCode()).isEqualTo("PULLOVER");
        assertThat(saved.getValue().garments().getFirst().thicknessCode()).isEqualTo("LIGHT");
        assertThat(saved.getValue().garments().getFirst().breathabilityCode()).isEqualTo("MEDIUM");
        assertThat(saved.getValue().garments().get(1).legShapeCode()).isEqualTo("STRAIGHT");
        assertThat(saved.getValue().garments().get(1).materialTags()).containsExactly("DENIM");
        assertThat(saved.getValue().annotationJson()).contains("visibleRatio", "COTTON_BLEND");
        assertThat(saved.getValue().imageAssetId()).startsWith("img_");
        assertThat(saved.getValue().sha256()).hasSize(64);
    }

    @Test
    void rejectsUnsupportedSchemaWithoutWriting() throws Exception {
        Path images = Files.createDirectory(directory.resolve("images-invalid"));
        Files.write(images.resolve("look.png"), new byte[]{1});
        Path json = directory.resolve("invalid.json");
        Files.writeString(json, """
                {"annotations":[{"schemaVersion":"9.0.0","imageId":"look.png",
                "imageAssessment":{"usable":true},"garments":[{"displayName":"测试","subCategoryCode":"T_SHIRT"}]}]}
                """);
        FashionReferenceRepository repository = mock(FashionReferenceRepository.class);
        FashionReferenceImportService service = new FashionReferenceImportService(repository,
                new LocalImageAssetStore(directory.resolve("assets-invalid")), new ObjectMapper());

        var report = service.importFile(json, images, 3, true);

        assertThat(report.imported()).isZero();
        assertThat(report.failures()).singleElement().asString().contains("unsupported schemaVersion");
    }

    @Test
    void skipsTheSameImageWhenItAlreadyExistsUnderAnotherReferenceCode() throws Exception {
        Path images = Files.createDirectory(directory.resolve("images-duplicate"));
        Files.write(images.resolve("duplicate.png"), new byte[]{9, 8, 7});
        Path json = directory.resolve("duplicate.json");
        Files.writeString(json, """
                {"schemaVersion":"1.0.0","imageId":"duplicate.png",
                 "imageAssessment":{"usable":true},
                 "garments":[{"itemIndex":1,"displayName":"灰色短袖","categoryCode":"TOP",
                 "subCategoryCode":"T_SHIRT","colors":{"primaryCode":"GRAY"}}]}
                """);
        FashionReferenceRepository repository = mock(FashionReferenceRepository.class);
        when(repository.findByReferenceCode("duplicate.png")).thenReturn(Optional.empty());
        when(repository.findBySha256(any())).thenReturn(Optional.of(FashionReferenceFixtures.look()));
        FashionReferenceImportService service = new FashionReferenceImportService(repository,
                new LocalImageAssetStore(directory.resolve("assets-duplicate")), new ObjectMapper());

        var report = service.importFile(json, images, 3, true);

        assertThat(report.imported()).isZero();
        assertThat(report.skipped()).isEqualTo(1);
        assertThat(report.failures()).isEmpty();
        verify(repository, org.mockito.Mockito.never()).upsert(any());
    }

    @Test
    void importsExistingTopAndBottomCutoutsButKeepsShoesOnlyInTheRawAnnotation() throws Exception {
        Path images = Files.createDirectory(directory.resolve("look-images"));
        Files.write(images.resolve("look.webp"), new byte[]{9, 7, 5});
        Path cutouts = Files.createDirectory(directory.resolve("cutouts"));
        Files.write(cutouts.resolve("wet_001_1_top.png"), new byte[]{1, 1, 1});
        Files.write(cutouts.resolve("wet_001_2_bottom.png"), new byte[]{2, 2, 2});
        Path jobs = directory.resolve("jobs.jsonl");
        Files.writeString(jobs, String.join(System.lineSeparator(),
                "{\"jobId\":\"wet_001_1_top\",\"imageId\":\"look.webp\",\"itemIndex\":1,\"category\":\"TOP\","
                        + "\"outputPath\":\"D:/source/wet_001_1_top.png\",\"status\":\"PENDING\","
                        + "\"model\":\"qwen-image-edit-max\"}",
                "{\"jobId\":\"wet_001_2_bottom\",\"imageId\":\"look.webp\",\"itemIndex\":2,\"category\":\"BOTTOM\","
                        + "\"outputPath\":\"D:/source/wet_001_2_bottom.png\",\"status\":\"PENDING\","
                        + "\"model\":\"qwen-image-edit-max\"}"));
        Path json = directory.resolve("look.json");
        Files.writeString(json, """
                {"schemaVersion":"1.0.0","annotations":[{
                  "schemaVersion":"1.0.0","imageId":"look.webp","imageAssessment":{"usable":true},
                  "garments":[
                    {"itemIndex":1,"displayName":"灰色短袖T恤","categoryCode":"TOP","subCategoryCode":"T_SHIRT",
                     "colors":{"primaryCode":"GRAY"},"confidence":{"overall":0.9}},
                    {"itemIndex":2,"displayName":"黑色阔腿裤","categoryCode":"BOTTOM","subCategoryCode":"CASUAL_PANTS",
                     "colors":{"primaryCode":"BLACK"},"confidence":{"overall":0.9}},
                    {"itemIndex":3,"displayName":"白色运动鞋","categoryCode":"SHOES","subCategoryCode":"SNEAKERS",
                     "colors":{"primaryCode":"WHITE"},"confidence":{"overall":0.9}}
                  ]}]}
                """);
        FashionReferenceRepository repository = mock(FashionReferenceRepository.class);
        when(repository.findByReferenceCode("look.webp")).thenReturn(Optional.empty());
        when(repository.findBySha256(any())).thenReturn(Optional.empty());
        when(repository.upsert(any())).thenAnswer(invocation -> invocation.getArgument(0));
        FashionReferenceImportService service = new FashionReferenceImportService(repository,
                new LocalImageAssetStore(directory.resolve("assets-with-cutouts")), new ObjectMapper());
        FashionReferenceImportOptions options = new FashionReferenceImportOptions(
                Set.of("TOP", "BOTTOM", "OUTERWEAR"), jobs, null, cutouts);

        var report = service.importFile(json, images, 12, true, options);

        assertThat(report.imported()).isEqualTo(1);
        ArgumentCaptor<FashionReferenceLook> saved = ArgumentCaptor.forClass(FashionReferenceLook.class);
        verify(repository).upsert(saved.capture());
        assertThat(saved.getValue().garments()).hasSize(2);
        assertThat(saved.getValue().garments()).allSatisfy(garment -> {
            assertThat(garment.cutoutStatus()).isEqualTo("READY");
            assertThat(garment.cutoutAssetId()).startsWith("img_");
            assertThat(garment.cutoutSha256()).hasSize(64);
            assertThat(garment.cutoutModel()).isEqualTo("qwen-image-edit-max");
        });
        assertThat(saved.getValue().annotationJson()).contains("白色运动鞋");
    }

    @Test
    void stopsBeforeOssOrMysqlWhenCleanDatasetPreflightFails() throws Exception {
        Path dataset = Files.createDirectory(directory.resolve("clean-dataset"));
        Path metadata = Files.createDirectories(dataset.resolve("metadata"));
        Path sourceDirectory = Files.createDirectories(dataset.resolve("原始套装图"));
        Path cutoutDirectory = Files.createDirectories(dataset.resolve("规范分割图").resolve("015"));
        Path source = sourceDirectory.resolve("015_source.webp");
        Path cutout = cutoutDirectory.resolve("015_2_top.png");
        Files.write(source, new byte[]{1, 2, 3});
        Files.write(cutout, new byte[]{4, 5, 6});
        String sourceSha = sha256(source);
        Files.writeString(metadata.resolve("穿搭图片标准化标注_纯净单品.json"), """
                {"schemaVersion":"1.0.0","items":[{
                  "itemIndex":2,"categoryCode":"TOP","datasetAssetStatus":"ACCEPTED",
                  "jobId":"015_2_top","sourceNumber":"15",
                  "sourceAsset":"old-worktree/015_source.webp",
                  "cutoutAsset":"规范分割图/015/015_2_top.png",
                  "datasetCutoutSha256":"%s"}]}
                """.formatted("0".repeat(64)));
        Files.writeString(metadata.resolve("fashion-job-state-clean.jsonl"), String.format(
                "{\"jobId\":\"015_2_top\",\"sourceNumber\":\"15\",\"itemIndex\":2,"
                        + "\"category\":\"TOP\",\"state\":\"ACCEPTED\",\"sourceSha256\":\"%s\","
                        + "\"candidateSha256\":\"0\"}%n", sourceSha));
        Path annotation = metadata.resolve("穿搭图片标准化标注_纯净套装.json");
        Files.writeString(annotation, """
                {"schemaVersion":"1.0.0","annotations":[{
                  "schemaVersion":"1.0.0","imageId":"015_source.webp",
                  "imageAssessment":{"usable":true},
                  "garments":[{"itemIndex":2,"displayName":"黑色短袖","categoryCode":"TOP",
                  "subCategoryCode":"T_SHIRT","colors":{"primaryCode":"BLACK"}}]}]}
                """);
        Path legacyImageDirectory = Files.createDirectories(directory.resolve("legacy-images"));
        FashionReferenceRepository repository = mock(FashionReferenceRepository.class);
        LocalImageAssetStore images = mock(LocalImageAssetStore.class);
        FashionReferenceImportService service = new FashionReferenceImportService(repository, images,
                new ObjectMapper());

        assertThrows(CleanFashionDatasetAdapter.CleanDatasetPreflightException.class,
                () -> service.importFile(annotation, legacyImageDirectory, 3, true,
                        FashionReferenceImportOptions.defaults(), dataset));

        verifyNoInteractions(repository, images);
    }

    private static String sha256(Path path) throws Exception {
        return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                .digest(Files.readAllBytes(path)));
    }
}
