package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.fashion.domain.FashionExternalCandidate;
import com.example.ykdsummer.fashion.domain.FashionProductSearch;
import com.example.ykdsummer.fashion.domain.FashionSearchExclusions;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/** Exports real candidate rows and image files for the human evaluation workbook. */
@EnabledIfEnvironmentVariable(named = "FASHION_RECALL_EVAL", matches = "true")
@SpringBootTest(
        properties = {
                "ilink.enabled=false",
                "app.persistence.enabled=true",
                "app.persistence.redis.enabled=false",
                "app.admin.enabled=false",
                "app.fashion.semantic.enabled=true",
                "app.fashion.reference.enabled=true",
                "app.fashion.reference.import-enabled=false"
        },
        webEnvironment = SpringBootTest.WebEnvironment.NONE
)
class FashionDatasetManualEvaluationExportLiveProbeTest {
    private static final List<Case> CASES = List.of(
            new Case("裤子", "PANTS", Set.of("CASUAL_PANTS", "CARGO_PANTS", "TROUSERS", "JEANS", "SWEATPANTS"),
                    Set.of("SHORTS", "DENIM_SHORTS")),
            new Case("长裤", "PANTS", Set.of("CASUAL_PANTS", "CARGO_PANTS", "TROUSERS", "JEANS", "SWEATPANTS"),
                    Set.of("SHORTS", "DENIM_SHORTS")),
            new Case("宽松裤", "PANTS", Set.of("CASUAL_PANTS", "CARGO_PANTS", "TROUSERS", "JEANS", "SWEATPANTS"),
                    Set.of("SHORTS", "DENIM_SHORTS")),
            new Case("牛仔裤", "JEANS", Set.of("JEANS"), Set.of("SHORTS", "DENIM_SHORTS")),
            new Case("休闲裤", "CASUAL_PANTS", Set.of("CASUAL_PANTS"), Set.of("SHORTS", "DENIM_SHORTS")),
            new Case("短裤", "SHORTS", Set.of("SHORTS", "DENIM_SHORTS"),
                    Set.of("CASUAL_PANTS", "CARGO_PANTS", "TROUSERS", "JEANS", "SWEATPANTS")),
            new Case("牛仔短裤", "DENIM_SHORTS", Set.of("DENIM_SHORTS"),
                    Set.of("CASUAL_PANTS", "CARGO_PANTS", "TROUSERS", "JEANS", "SWEATPANTS")),
            new Case("不要短裤的下装", "BOTTOM", Set.of("BOTTOM"), Set.of("SHORTS", "DENIM_SHORTS")),
            new Case("不想要牛仔的裤子", "PANTS", Set.of("CASUAL_PANTS", "CARGO_PANTS", "TROUSERS", "SWEATPANTS"),
                    Set.of("JEANS", "DENIM_SHORTS")));

    @Autowired private FashionDatasetCandidateService candidates;
    @Autowired private ObjectMapper objectMapper;

    @Test
    void exportsRowsAndCandidateImagesForHumanReview() throws IOException {
        Path root = Path.of(System.getenv().getOrDefault(
                "FASHION_MANUAL_EVAL_OUTPUT", "target/fashion-manual-evaluation")).toAbsolutePath();
        Path images = Files.createDirectories(root.resolve("images"));
        List<Map<String, Object>> rows = new java.util.ArrayList<>();
        for (int index = 0; index < CASES.size(); index++) {
            Case testCase = CASES.get(index);
            FashionSearchExclusions exclusions = new FashionSearchExclusions(
                    testCase.forbidden().stream().filter(value -> value.endsWith("PANTS")
                            || value.equals("JEANS") || value.equals("SHORTS") || value.equals("DENIM_SHORTS"))
                            .collect(Collectors.toSet()), Set.of(), Set.of());
            List<FashionExternalCandidate> result = candidates.search(new FashionProductSearch(
                    testCase.query(), testCase.category(), null, null, null, null, null, null, null, 5, exclusions));
            for (int rank = 0; rank < result.size(); rank++) {
                FashionExternalCandidate candidate = result.get(rank);
                String imagePath = saveImage(images, index + 1, rank + 1, candidate,
                        candidates.image(candidate).orElseThrow());
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("caseNo", index + 1);
                row.put("query", testCase.query());
                row.put("expectedCategory", testCase.category());
                row.put("allowedSubCategories", testCase.allowed());
                row.put("forbiddenSubCategories", testCase.forbidden());
                row.put("rank", rank + 1);
                row.put("candidateCode", candidate.candidateCode());
                row.put("displayName", candidate.displayName());
                row.put("categoryCode", candidate.categoryCode());
                row.put("subCategoryCode", candidate.subCategoryCode());
                row.put("color", candidate.colorPrimary());
                row.put("styleTags", candidate.styleTags());
                row.put("sourceLookCode", candidate.sourceLookCode());
                row.put("imagePath", imagePath);
                row.put("retrievalMode", "QDRANT_SEMANTIC");
                rows.add(row);
            }
        }
        Files.createDirectories(root);
        objectMapper.writerWithDefaultPrettyPrinter().writeValue(root.resolve("candidates.json").toFile(), rows);
    }

    private static String saveImage(Path images, int caseNo, int rank, FashionExternalCandidate candidate,
            byte[] bytes) throws IOException {
        String extension = candidate.imageMediaType().toLowerCase(Locale.ROOT).contains("jpeg") ? ".jpg" : ".png";
        String fileName = String.format(Locale.ROOT, "%02d_%d_%s%s", caseNo, rank,
                candidate.candidateCode().replaceAll("[^A-Za-z0-9_-]", "_"), extension);
        Path target = images.resolve(fileName);
        // The live service already validates the asset reference; this export only copies the returned bytes.
        Files.write(target, bytes);
        return target.toAbsolutePath().toString();
    }

    private record Case(String query, String category, Set<String> allowed, Set<String> forbidden) { }
}
