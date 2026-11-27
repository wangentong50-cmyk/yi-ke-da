package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.ykdsummer.fashion.persistence.FashionReferenceFabricBackfillRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FashionReferenceFabricBackfillServiceTest {
    @TempDir Path directory;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void preservesCleanOnlyPreflightApplyAndIdempotency() throws Exception {
        Path dataset = dataset();
        FakeRepository repository = repository(dataset, "", "");
        FashionReferenceFabricBackfillService service = service(repository);

        var preflight = service.preflight(dataset, "fabric-v1");
        assertThat(preflight.ready()).as(preflight.issues().toString()).isTrue();
        assertThat(preflight.sourceCount()).isEqualTo(1);
        assertThat(preflight.targetCount()).isEqualTo(1);

        assertThat(service.apply(dataset, "fabric-v1").alreadyApplied()).isFalse();
        assertThat(repository.applied).singleElement().satisfies(value -> {
            assertThat(value.thicknessCode()).isEqualTo("LIGHT");
            assertThat(value.breathabilityCode()).isEqualTo("UNKNOWN");
        });
        assertThat(service.apply(dataset, "fabric-v1").alreadyApplied()).isTrue();
        assertThat(repository.applyCalls).isEqualTo(1);
    }

    @Test
    void overlaysUnknownBreathabilityAndAllowsDatabaseOldValue() throws Exception {
        Path dataset = dataset();
        Path overlay = overlay(dataset, "APPROVED_PENDING_PREFLIGHT", false,
                row(dataset, "001_1_top", 1, "TOP", "LIGHT", "UNKNOWN", "LIGHT", "MEDIUM",
                        List.of("breathabilityCode")));

        var report = service(repository(dataset, "LIGHT", "UNKNOWN"))
                .preflight(dataset, overlay, "fabric-overlay-v1");

        assertThat(report.ready()).as(report.issues().toString()).isTrue();
        assertThat(report.writes()).singleElement().satisfies(value -> {
            assertThat(value.thicknessCode()).isEqualTo("LIGHT");
            assertThat(value.breathabilityCode()).isEqualTo("MEDIUM");
        });
    }

    @Test
    void overlaysThicknessAndBreathabilityTogether() throws Exception {
        Path dataset = dataset();
        Path overlay = overlay(dataset, "APPROVED_PENDING_PREFLIGHT", false,
                row(dataset, "001_1_top", 1, "TOP", "LIGHT", "UNKNOWN", "HEAVY", "LOW",
                        List.of("thicknessCode", "breathabilityCode")));

        var report = service(repository(dataset, "LIGHT", "UNKNOWN"))
                .preflight(dataset, overlay, "fabric-overlay-v1");

        assertThat(report.ready()).as(report.issues().toString()).isTrue();
        assertThat(report.writes().getFirst().thicknessCode()).isEqualTo("HEAVY");
        assertThat(report.writes().getFirst().breathabilityCode()).isEqualTo("LOW");
    }

    @Test
    void allowsDatabaseNewValuesForIdempotentOverlayPreflight() throws Exception {
        Path dataset = dataset();
        Path overlay = overlay(dataset, "APPROVED_PENDING_PREFLIGHT", false,
                row(dataset, "001_1_top", 1, "TOP", "LIGHT", "UNKNOWN", "HEAVY", "LOW",
                        List.of("thicknessCode", "breathabilityCode")));

        var report = service(repository(dataset, "HEAVY", "LOW"))
                .preflight(dataset, overlay, "fabric-overlay-v1");

        assertThat(report.ready()).as(report.issues().toString()).isTrue();
    }

    @Test
    void blocksThirdPartyDatabaseValue() throws Exception {
        Path dataset = dataset();
        Path overlay = overlay(dataset, "APPROVED_PENDING_PREFLIGHT", false,
                row(dataset, "001_1_top", 1, "TOP", "LIGHT", "UNKNOWN", "HEAVY", "LOW",
                        List.of("thicknessCode", "breathabilityCode")));

        var report = service(repository(dataset, "MEDIUM", "LOW"))
                .preflight(dataset, overlay, "fabric-overlay-v1");

        assertThat(report.ready()).isFalse();
        assertThat(report.issues()).anyMatch(value -> value.startsWith("THICKNESS_VALUE_CONFLICT"));
    }

    @Test
    void blocksDuplicateOverlayJobId() throws Exception {
        Path dataset = dataset();
        OverlayRow row = row(dataset, "001_1_top", 1, "TOP", "LIGHT", "UNKNOWN", "LIGHT", "MEDIUM",
                List.of("breathabilityCode"));
        Path overlay = overlay(dataset, "APPROVED_PENDING_PREFLIGHT", false, row, row);

        var report = service(repository(dataset, "", ""))
                .preflight(dataset, overlay, "fabric-overlay-v1");

        assertThat(report.ready()).isFalse();
        assertThat(report.issues()).anyMatch(value -> value.startsWith("OVERLAY_DUPLICATE_JOB_ID"));
    }

    @Test
    void blocksIdentityAndShaMismatch() throws Exception {
        Path dataset = dataset();
        OverlayRow row = new OverlayRow("001_1_top", 2, "BOTTOM", "0".repeat(64),
                "LIGHT", "UNKNOWN", "LIGHT", "MEDIUM", List.of("breathabilityCode"));
        Path overlay = overlay(dataset, "APPROVED_PENDING_PREFLIGHT", false, row);

        var report = service(repository(dataset, "", ""))
                .preflight(dataset, overlay, "fabric-overlay-v1");

        assertThat(report.ready()).isFalse();
        assertThat(report.issues()).anyMatch(value -> value.startsWith("OVERLAY_ITEM_INDEX_CONFLICT"));
        assertThat(report.issues()).anyMatch(value -> value.startsWith("OVERLAY_CATEGORY_CONFLICT"));
        assertThat(report.issues()).anyMatch(value -> value.startsWith("OVERLAY_CUTOUT_SHA_CONFLICT"));
    }

    @Test
    void blocksOldValueMismatch() throws Exception {
        Path dataset = dataset();
        Path overlay = overlay(dataset, "APPROVED_PENDING_PREFLIGHT", false,
                row(dataset, "001_1_top", 1, "TOP", "MEDIUM", "UNKNOWN", "HEAVY", "LOW",
                        List.of("thicknessCode", "breathabilityCode")));

        var report = service(repository(dataset, "", ""))
                .preflight(dataset, overlay, "fabric-overlay-v1");

        assertThat(report.ready()).isFalse();
        assertThat(report.issues()).anyMatch(value -> value.contains("OVERLAY_OLD_VALUE_CONFLICT")
                && value.contains("thicknessCode"));
    }

    @Test
    void blocksNonApprovedOrPreviouslyWrittenOverlay() throws Exception {
        Path dataset = dataset();
        Path overlay = overlay(dataset, "AUTO_PENDING_AUDIT", true,
                row(dataset, "001_1_top", 1, "TOP", "LIGHT", "UNKNOWN", "LIGHT", "MEDIUM",
                        List.of("breathabilityCode")));

        var report = service(repository(dataset, "", ""))
                .preflight(dataset, overlay, "fabric-overlay-v1");

        assertThat(report.ready()).isFalse();
        assertThat(report.issues()).contains("OVERLAY_STATUS_INVALID: AUTO_PENDING_AUDIT",
                "OVERLAY_WRITES_ALREADY_PERFORMED");
    }

    @Test
    void combinedFingerprintChangesWhenOverlayContentChanges() throws Exception {
        Path dataset = dataset();
        OverlayRow first = row(dataset, "001_1_top", 1, "TOP", "LIGHT", "UNKNOWN", "LIGHT", "MEDIUM",
                List.of("breathabilityCode"));
        OverlayRow second = row(dataset, "001_1_top", 1, "TOP", "LIGHT", "UNKNOWN", "LIGHT", "LOW",
                List.of("breathabilityCode"));
        Path overlayOne = overlay(dataset, "APPROVED_PENDING_PREFLIGHT", false, first);
        Path overlayTwo = overlay(dataset, "APPROVED_PENDING_PREFLIGHT", false, second);
        FashionReferenceFabricBackfillService service = service(repository(dataset, "", ""));

        String cleanFingerprint = service.preflight(dataset, "clean-v1").manifestSha256();
        String firstFingerprint = service.preflight(dataset, overlayOne, "overlay-v1").manifestSha256();
        String secondFingerprint = service.preflight(dataset, overlayTwo, "overlay-v2").manifestSha256();

        assertThat(firstFingerprint).hasSize(64).isNotEqualTo(cleanFingerprint).isNotEqualTo(secondFingerprint);
    }

    private FashionReferenceFabricBackfillService service(FakeRepository repository) {
        return new FashionReferenceFabricBackfillService(
                new CleanFashionDatasetAdapter(objectMapper), repository, objectMapper);
    }

    private FakeRepository repository(Path dataset, String thickness, String breathability) throws Exception {
        return new FakeRepository(cutoutSha(dataset), thickness, breathability);
    }

    private Path dataset() throws Exception {
        Path root = directory.resolve("dataset");
        Files.createDirectories(root.resolve("metadata"));
        Files.createDirectories(root.resolve("原始套装图"));
        Files.createDirectories(root.resolve("规范分割图/001"));
        Path source = root.resolve("原始套装图/001_source.webp");
        Path cutout = root.resolve("规范分割图/001/001_1_top.png");
        Files.write(source, new byte[]{1, 2, 3});
        Files.write(cutout, new byte[]{4, 5, 6});
        String sourceSha = sha(source);
        String cutoutSha = sha(cutout);
        Files.writeString(root.resolve("metadata/穿搭图片标准化标注_纯净单品.json"), """
                {"schemaVersion":"1.0.0","items":[{
                  "jobId":"001_1_top","sourceNumber":"001","itemIndex":1,
                  "categoryCode":"TOP","subCategoryCode":"T_SHIRT","datasetAssetStatus":"ACCEPTED",
                  "sourceAsset":"old/001_source.webp","datasetSourceAsset":"old/001_source.webp",
                  "datasetCutoutAsset":"规范分割图/001/001_1_top.png","datasetCutoutSha256":"%s",
                  "fabricProperties":{"thickness":"LIGHT","breathability":"UNKNOWN"}
                }]}
                """.formatted(cutoutSha));
        Files.writeString(root.resolve("metadata/fashion-job-state-clean.jsonl"),
                ("{\"jobId\":\"001_1_top\",\"sourceNumber\":\"001\",\"itemIndex\":1,"
                        + "\"category\":\"TOP\",\"state\":\"ACCEPTED\",\"sourceSha256\":\"%s\","
                        + "\"candidateSha256\":\"%s\"}%n").formatted(sourceSha, cutoutSha));
        return root;
    }

    private Path overlay(Path dataset, String status, boolean writesPerformed, OverlayRow... rows) throws Exception {
        ObjectNode root = objectMapper.createObjectNode();
        root.put("version", "test-overlay-v1");
        root.put("status", status);
        root.put("correctionCount", rows.length);
        root.put("writesPerformed", writesPerformed);
        ArrayNode items = root.putArray("items");
        for (OverlayRow row : rows) {
            ObjectNode item = items.addObject();
            item.put("jobId", row.jobId());
            item.put("itemIndex", row.itemIndex());
            item.put("categoryCode", row.categoryCode());
            item.put("cutoutSha256", row.cutoutSha256());
            item.putObject("oldValues").put("thicknessCode", row.oldThickness())
                    .put("breathabilityCode", row.oldBreathability());
            item.putObject("newValues").put("thicknessCode", row.newThickness())
                    .put("breathabilityCode", row.newBreathability());
            ArrayNode fields = item.putArray("trackedFields");
            row.trackedFields().forEach(fields::add);
            item.put("status", "APPROVED_PENDING_PREFLIGHT");
        }
        Path path = directory.resolve("overlay-" + System.nanoTime() + ".json");
        objectMapper.writerWithDefaultPrettyPrinter().writeValue(path.toFile(), root);
        return path;
    }

    private OverlayRow row(Path dataset, String jobId, int itemIndex, String category, String oldThickness,
            String oldBreathability, String newThickness, String newBreathability, List<String> trackedFields)
            throws Exception {
        return new OverlayRow(jobId, itemIndex, category, cutoutSha(dataset), oldThickness, oldBreathability,
                newThickness, newBreathability, trackedFields);
    }

    private static String cutoutSha(Path dataset) throws Exception {
        return sha(dataset.resolve("规范分割图/001/001_1_top.png"));
    }
    private static String sha(Path file) throws Exception {
        return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(Files.readAllBytes(file)));
    }

    private record OverlayRow(String jobId, int itemIndex, String categoryCode, String cutoutSha256,
            String oldThickness, String oldBreathability, String newThickness, String newBreathability,
            List<String> trackedFields) { }

    private static final class FakeRepository implements FashionReferenceFabricBackfillRepository {
        private final String cutoutSha;
        private final String currentThickness;
        private final String currentBreathability;
        private Optional<BatchState> batch = Optional.empty();
        private List<BackfillWrite> applied = new ArrayList<>();
        private int applyCalls;

        private FakeRepository(String cutoutSha, String currentThickness, String currentBreathability) {
            this.cutoutSha = cutoutSha;
            this.currentThickness = currentThickness;
            this.currentBreathability = currentBreathability;
        }
        @Override public Optional<BatchState> findBatch(String batchCode) { return batch; }
        @Override public List<CurrentGarment> findByJobId(String jobId) {
            return List.of(new CurrentGarment(1L, jobId, 1, "TOP", cutoutSha,
                    currentThickness, currentBreathability));
        }
        @Override public void apply(String batchCode, String manifestSha256, List<BackfillWrite> writes) {
            applyCalls++;
            applied = List.copyOf(writes);
            batch = Optional.of(new BatchState(manifestSha256, writes.size(), "VERIFIED"));
        }
    }
}
