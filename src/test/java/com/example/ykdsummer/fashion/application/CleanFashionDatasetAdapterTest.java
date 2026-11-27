package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CleanFashionDatasetAdapterTest {
    @TempDir Path directory;

    @Test
    void resolvesCurrentAssetsFromNestedPathsAndIgnoresStaleAbsoluteJsonlPaths() throws Exception {
        Fixture fixture = fixture("015_2_top", false);

        CleanFashionDatasetAdapter.PreflightReport report = new CleanFashionDatasetAdapter(new ObjectMapper())
                .preflight(fixture.root());

        assertThat(report.ready()).as("preflight issues: %s", report.issues()).isTrue();
        assertThat(report.items()).singleElement().satisfies(asset -> {
            assertThat(asset.jobId()).isEqualTo("015_2_top");
            assertThat(asset.sourceNumber()).isEqualTo("015");
            assertThat(asset.cutoutPath()).isEqualTo(fixture.cutout());
            assertThat(asset.sourcePath()).isEqualTo(fixture.source());
            assertThat(asset.sourcePath().toString()).doesNotContain("old-worktree");
        });
    }

    @Test
    void failsClosedWhenCurrentCutoutShaDoesNotMatchMetadata() throws Exception {
        Fixture fixture = fixture("015_2_top", true);

        CleanFashionDatasetAdapter.PreflightReport report = new CleanFashionDatasetAdapter(new ObjectMapper())
                .preflight(fixture.root());

        assertThat(report.ready()).isFalse();
        assertThat(report.issues()).anySatisfy(issue -> {
            assertThat(issue.code()).isEqualTo("CUTOUT_SHA256_MISMATCH");
            assertThat(issue.jobId()).isEqualTo("015_2_top");
        });
    }

    private Fixture fixture(String jobId, boolean corruptCutoutSha) throws Exception {
        Path root = Files.createDirectory(directory.resolve("dataset-" + jobId));
        Path metadata = Files.createDirectories(root.resolve("metadata"));
        Path sourceDirectory = Files.createDirectories(root.resolve("原始套装图"));
        Path cutoutDirectory = Files.createDirectories(root.resolve("规范分割图").resolve("015"));
        Path source = sourceDirectory.resolve("015_source.webp");
        Path cutout = cutoutDirectory.resolve(jobId + ".png");
        Files.write(source, new byte[]{1, 2, 3, 4});
        Files.write(cutout, new byte[]{5, 6, 7, 8});
        String sourceSha = sha256(source);
        String cutoutSha = corruptCutoutSha ? "0".repeat(64) : sha256(cutout);
        Files.writeString(metadata.resolve("穿搭图片标准化标注_纯净单品.json"), """
                {
                  "schemaVersion":"1.0.0",
                  "items":[{
                    "itemIndex":2,"categoryCode":"TOP","datasetAssetStatus":"ACCEPTED",
                    "jobId":"015_2_top",
                    "sourceNumber":"15",
                    "sourceAsset":"D:/old-worktree/01_规范原图/015_source.webp",
                    "cutoutAsset":"D:/old-worktree/02_规范分割图/015/015_2_top.png",
                    "datasetCutoutSha256":"%s"
                  }]
                }
                """.formatted(cutoutSha));
        Files.writeString(metadata.resolve("fashion-job-state-clean.jsonl"), String.format(
                "{\"jobId\":\"015_2_top\",\"sourceNumber\":\"15\",\"itemIndex\":2,"
                        + "\"category\":\"TOP\",\"state\":\"ACCEPTED\",\"sourceSha256\":\"%s\","
                        + "\"candidateSha256\":\"%s\",\"sourcePath\":\"D:/old-worktree/01_规范原图/015_source.webp\","
                        + "\"candidatePath\":\"D:/old-worktree/02_规范分割图/015/015_2_top.png\"}%n",
                sourceSha, sha256(cutout)));
        return new Fixture(root, source, cutout);
    }

    private static String sha256(Path path) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(Files.readAllBytes(path)));
    }

    private record Fixture(Path root, Path source, Path cutout) { }
}
