package com.example.ykdsummer.ai.fashion.dataset;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CleanFashionDatasetAdapterTest {

    private static final String JOB_ID = "015_2_top";

    @Test
    void resolvesCurrentNestedAssetsInsteadOfStaleAbsoluteJsonlPaths(@TempDir Path tempDir) throws Exception {
        Path dataset = createDataset(tempDir, false);

        CleanFashionDatasetAdapter.PreflightReport report =
                new CleanFashionDatasetAdapter(new ObjectMapper()).preflight(dataset);

        assertTrue(report.ready(), () -> report.issues().toString());
        assertEquals(1, report.items().size());
        CleanFashionDatasetAdapter.CleanFashionItem item = report.items().getFirst();
        assertEquals(dataset.resolve("原始套装图/015_source.webp"), item.sourcePath());
        assertEquals(dataset.resolve("规范分割图/015/015_2_top.png"), item.cutoutPath());
        assertFalse(item.sourcePath().toString().contains("D:\\old-worktree"));
        assertFalse(item.cutoutPath().toString().contains("D:\\old-worktree"));
    }

    @Test
    void failsPreflightWhenCurrentCutoutHashDiffers(@TempDir Path tempDir) throws Exception {
        Path dataset = createDataset(tempDir, true);

        CleanFashionDatasetAdapter.PreflightReport report =
                new CleanFashionDatasetAdapter(new ObjectMapper()).preflight(dataset);

        assertFalse(report.ready());
        assertTrue(report.issues().stream().anyMatch(issue ->
                issue.code().equals("CUTOUT_SHA256_MISMATCH") && issue.jobId().equals(JOB_ID)));
    }

    private Path createDataset(Path tempDir, boolean corruptCutout) throws Exception {
        Path dataset = tempDir.resolve("纯净数据_20260801");
        Path metadata = Files.createDirectories(dataset.resolve("metadata"));
        Path sourceDir = Files.createDirectories(dataset.resolve("原始套装图"));
        Path cutoutDir = Files.createDirectories(dataset.resolve("规范分割图/015"));

        Path source = sourceDir.resolve("015_source.webp");
        Path cutout = cutoutDir.resolve("015_2_top.png");
        Files.writeString(source, "source-image", StandardCharsets.UTF_8);
        Files.writeString(cutout, corruptCutout ? "changed-cutout" : "cutout-image", StandardCharsets.UTF_8);

        String sourceSha = sha256(source);
        String cutoutSha = sha256(corruptCutout ? cutoutDir.resolve("015_2_top.png") : cutout);
        String expectedCutoutSha = corruptCutout ? "0".repeat(64) : cutoutSha;
        String oldSource = "D:\\old-worktree\\wet\\01_规范原图\\015_source.webp";
        String oldCutout = "D:\\old-worktree\\wet\\02_规范分割图\\015\\015_2_top.png";
        String oldSourceJson = oldSource.replace("\\", "\\\\");
        String oldCutoutJson = oldCutout.replace("\\", "\\\\");

        Files.writeString(metadata.resolve("穿搭图片标准化标注_纯净单品.json"), """
                {"items":[{
                  "jobId":"015_2_top",
                  "itemIndex":2,
                  "categoryCode":"TOP",
                  "datasetAssetStatus":"ACCEPTED",
                  "sourceAsset":"原始套装图/015_source.webp",
                  "cutoutAsset":"规范分割图/015/015_2_top.png",
                  "datasetCutoutSha256":"%s",
                  "sourcePath":"%s",
                  "candidatePath":"%s"
                }]}
                """.formatted(expectedCutoutSha, oldSourceJson, oldCutoutJson), StandardCharsets.UTF_8);
        Files.writeString(metadata.resolve("fashion-job-state-clean.jsonl"), """
                {"jobId":"015_2_top","state":"ACCEPTED","sourcePath":"%s","candidatePath":"%s","sourceSha256":"%s","candidateSha256":"%s"}
                """.formatted(oldSourceJson, oldCutoutJson, sourceSha, cutoutSha), StandardCharsets.UTF_8);
        return dataset;
    }

    private static String sha256(Path path) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(Files.readAllBytes(path)));
    }
}
