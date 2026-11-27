package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.ykdsummer.fashion.persistence.FashionReferenceConstructionBackfillRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FashionReferenceConstructionBackfillServiceTest {
    @TempDir Path directory;

    @Test
    void preflightsAppliesAndRerunsIdempotently() throws Exception {
        Path dataset = dataset();
        FakeRepository repository = new FakeRepository("", cutoutSha(dataset));
        FashionReferenceConstructionBackfillService service = service(repository);

        var preflight = service.preflight(dataset, "construction-v1");
        assertThat(preflight.ready()).as(preflight.issues().toString()).isTrue();
        assertThat(preflight.sourceCount()).isEqualTo(1);
        assertThat(preflight.targetCount()).isEqualTo(1);

        var applied = service.apply(dataset, "construction-v1");
        assertThat(applied.alreadyApplied()).isFalse();
        assertThat(repository.applied).hasSize(1);
        assertThat(repository.applied.getFirst().sleeveCode()).isEqualTo("SHORT_SLEEVE");
        assertThat(repository.applied.getFirst().legShapeCode()).isEqualTo("NOT_APPLICABLE");

        var rerun = service.apply(dataset, "construction-v1");
        assertThat(rerun.alreadyApplied()).isTrue();
        assertThat(repository.applyCalls).isEqualTo(1);
    }

    @Test
    void blocksAConflictingExistingValue() throws Exception {
        Path dataset = dataset();
        FashionReferenceConstructionBackfillService service = service(
                new FakeRepository("LONG_SLEEVE", cutoutSha(dataset)));

        var report = service.preflight(dataset, "construction-v1");

        assertThat(report.ready()).isFalse();
        assertThat(report.issues()).anyMatch(value -> value.startsWith("SLEEVE_VALUE_CONFLICT"));
    }

    private FashionReferenceConstructionBackfillService service(FakeRepository repository) {
        return new FashionReferenceConstructionBackfillService(
                new CleanFashionDatasetAdapter(new ObjectMapper()), repository);
    }

    private Path dataset() throws Exception {
        Path root = directory.resolve("dataset");
        Path metadata = Files.createDirectories(root.resolve("metadata"));
        Path sourceDirectory = Files.createDirectories(root.resolve("原始套装图"));
        Path cutoutDirectory = Files.createDirectories(root.resolve("规范分割图/001"));
        Path source = sourceDirectory.resolve("001_source.webp");
        Path cutout = cutoutDirectory.resolve("001_1_top.png");
        Files.write(source, new byte[]{1, 2, 3});
        Files.write(cutout, new byte[]{4, 5, 6});
        String sourceSha = sha(source);
        String cutoutSha = sha(cutout);
        Files.writeString(metadata.resolve("穿搭图片标准化标注_纯净单品.json"), """
                {"schemaVersion":"1.0.0","items":[{
                  "jobId":"001_1_top","sourceNumber":"001","itemIndex":1,
                  "categoryCode":"TOP","subCategoryCode":"T_SHIRT","datasetAssetStatus":"ACCEPTED",
                  "sourceAsset":"old/001_source.webp","datasetSourceAsset":"old/001_source.webp",
                  "datasetCutoutAsset":"规范分割图/001/001_1_top.png","datasetCutoutSha256":"%s",
                  "constructionDetails":{"sleeve":"SHORT_SLEEVE","collar":"CREW_NECK",
                    "closure":"PULLOVER","legShape":"NOT_APPLICABLE"}
                }]}
                """.formatted(cutoutSha));
        Files.writeString(metadata.resolve("fashion-job-state-clean.jsonl"),
                ("{\"jobId\":\"001_1_top\",\"sourceNumber\":\"001\",\"itemIndex\":1,"
                        + "\"category\":\"TOP\",\"state\":\"ACCEPTED\",\"sourceSha256\":\"%s\","
                        + "\"candidateSha256\":\"%s\"}%n").formatted(sourceSha, cutoutSha));
        return root;
    }

    private static String sha(Path file) throws Exception {
        return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(Files.readAllBytes(file)));
    }

    private static String cutoutSha(Path dataset) throws Exception {
        return sha(dataset.resolve("规范分割图/001/001_1_top.png"));
    }

    private static final class FakeRepository implements FashionReferenceConstructionBackfillRepository {
        private final String currentSleeve;
        private final String cutoutSha;
        private Optional<BatchState> batch = Optional.empty();
        private List<BackfillWrite> applied = new ArrayList<>();
        private int applyCalls;

        private FakeRepository(String currentSleeve, String cutoutSha) {
            this.currentSleeve = currentSleeve;
            this.cutoutSha = cutoutSha;
        }

        @Override public Optional<BatchState> findBatch(String batchCode) { return batch; }
        @Override public List<CurrentGarment> findByJobId(String jobId) {
            return List.of(new CurrentGarment(1L, jobId, 1, "TOP", cutoutSha,
                    currentSleeve, "", "", ""));
        }
        @Override public void apply(String batchCode, String manifestSha256, List<BackfillWrite> writes) {
            applyCalls++;
            applied = List.copyOf(writes);
            batch = Optional.of(new BatchState(manifestSha256, writes.size(), "VERIFIED"));
        }
    }
}
