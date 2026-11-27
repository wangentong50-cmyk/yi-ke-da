package com.example.ykdsummer.ai.fashion.dataset;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Read-only boundary for the exported clean fashion dataset.
 *
 * <p>The job JSONL contains historical absolute paths. Those paths are
 * deliberately never used for import. Current assets are resolved under the
 * supplied dataset root using the stable asset references, source number and
 * job id, then verified against the recorded SHA-256 values.</p>
 *
 * <p>This class does not generate, copy, rename or modify any dataset file.
 * Callers must run {@link #preflight(Path)} before importing and use
 * {@link #loadAcceptedItems(Path)} as the import input.</p>
 */
@Component("legacyCleanFashionDatasetAdapter")
public class CleanFashionDatasetAdapter {

    private static final Pattern JOB_ID_PATTERN = Pattern.compile("^(\\d{1,3})_(\\d+)_([a-zA-Z][a-zA-Z0-9]*)$");
    private static final Set<String> CUTOUT_EXTENSIONS = Set.of(".png", ".jpg", ".jpeg", ".webp");

    private final ObjectMapper objectMapper;

    public CleanFashionDatasetAdapter(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    /**
     * Resolve and validate the current dataset without changing it.
     *
     * @param datasetRoot current clean dataset directory
     * @return a report containing importable accepted items and all blocking issues
     */
    public PreflightReport preflight(Path datasetRoot) {
        Path root = normalizeRoot(datasetRoot);
        List<PreflightIssue> issues = new ArrayList<>();
        if (!Files.isDirectory(root)) {
            return new PreflightReport(root, List.of(), List.of(issue(
                    "DATASET_ROOT_MISSING", "", "clean dataset root does not exist: " + root)), List.of());
        }

        try {
            JsonNode singleDocument = readRequiredJson(root.resolve("metadata/穿搭图片标准化标注_纯净单品.json"));
            Map<String, JsonNode> stateByJob = readState(root.resolve("metadata/fashion-job-state-clean.jsonl"), issues);
            List<CleanFashionItem> items = new ArrayList<>();
            Set<String> jobIds = new HashSet<>();
            Map<Path, String> cutoutOwners = new HashMap<>();

            JsonNode itemNodes = singleDocument.path("items");
            if (!itemNodes.isArray()) {
                issues.add(issue("SINGLE_ITEMS_MISSING", "", "metadata.items must be an array"));
                return new PreflightReport(root, List.of(), issues, List.of());
            }

            for (JsonNode item : itemNodes) {
                String jobId = text(item, "jobId");
                if (jobId.isBlank()) {
                    issues.add(issue("JOB_ID_MISSING", "", "single item has no jobId"));
                    continue;
                }
                if (!jobIds.add(jobId)) {
                    issues.add(issue("DUPLICATE_JOB_ID", jobId, "jobId appears more than once"));
                    continue;
                }

                JobKey key = parseJobId(jobId, issues);
                if (key == null) {
                    continue;
                }
                String state = text(stateByJob.get(jobId), "state");
                if (!"ACCEPTED".equalsIgnoreCase(text(item, "datasetAssetStatus"))
                        || !"ACCEPTED".equalsIgnoreCase(state)) {
                    issues.add(issue("ITEM_NOT_ACCEPTED", jobId,
                            "only datasetAssetStatus=ACCEPTED and state=ACCEPTED can be imported"));
                    continue;
                }

                String sourceAsset = firstNonBlank(text(item, "sourceAsset"), text(item, "datasetSourceAsset"));
                String cutoutAsset = firstNonBlank(text(item, "cutoutAsset"), text(item, "datasetCutoutAsset"));
                String sourceFileName = fileName(sourceAsset);
                if (!sourceFileName.isBlank() && !sameSourceNumber(sourceFileName, key.sourceNumber())) {
                    issues.add(issue("SOURCE_ASSET_NUMBER_MISMATCH", jobId,
                            "sourceAsset does not belong to sourceNumber " + key.sourceNumber() + ": " + sourceAsset));
                }
                Path sourcePath = resolveSource(root, sourceAsset, key.sourceNumber());
                Path cutoutPath = resolveCutout(root, cutoutAsset, key);
                requireFile(sourcePath, "SOURCE_NOT_FOUND", jobId, issues);
                requireFile(cutoutPath, "CUTOUT_NOT_FOUND", jobId, issues);

                if (sourcePath != null && cutoutPath != null) {
                    String previousOwner = cutoutOwners.putIfAbsent(cutoutPath, jobId);
                    if (previousOwner != null && !previousOwner.equals(jobId)) {
                        issues.add(issue("DUPLICATE_CUTOUT_PATH", jobId,
                                "cutout is also assigned to " + previousOwner + ": " + cutoutPath));
                    }
                }

                JsonNode stateNode = stateByJob.get(jobId);
                String expectedSourceSha = firstNonBlank(
                        text(item, "sourceSha256"), text(stateNode, "sourceSha256"));
                String expectedCutoutSha = firstNonBlank(
                        text(item, "datasetCutoutSha256"), text(item, "cutoutSha256"),
                        text(stateNode, "candidateSha256"));
                verifySha(sourcePath, expectedSourceSha, "SOURCE_SHA256_MISMATCH", jobId, issues);
                verifySha(cutoutPath, expectedCutoutSha, "CUTOUT_SHA256_MISMATCH", jobId, issues);

                if (sourcePath != null && cutoutPath != null
                        && expectedSourceSha != null && expectedCutoutSha != null) {
                    items.add(new CleanFashionItem(
                            jobId,
                            key.sourceNumber(),
                            key.itemIndex(),
                            key.category(),
                            sourceAsset,
                            cutoutAsset,
                            sourcePath,
                            cutoutPath,
                            expectedSourceSha,
                            expectedCutoutSha,
                            item.deepCopy()));
                }
            }

            return new PreflightReport(root, List.copyOf(items), List.copyOf(issues),
                    stateByJob.values().stream().filter(node -> "EXCLUDED".equalsIgnoreCase(text(node, "state"))).toList());
        } catch (IOException e) {
            issues.add(issue("PREFLIGHT_READ_FAILED", "", e.getMessage()));
            return new PreflightReport(root, List.of(), List.copyOf(issues), List.of());
        }
    }

    /**
     * Return accepted items only after a successful preflight.
     *
     * @throws CleanDatasetPreflightException when any blocking issue exists
     */
    public List<CleanFashionItem> loadAcceptedItems(Path datasetRoot) {
        PreflightReport report = preflight(datasetRoot);
        if (!report.ready()) {
            throw new CleanDatasetPreflightException(report);
        }
        return report.items();
    }

    private JsonNode readRequiredJson(Path path) throws IOException {
        if (!Files.isRegularFile(path)) {
            throw new IOException("required metadata file does not exist: " + path);
        }
        return objectMapper.readTree(Files.readString(path, StandardCharsets.UTF_8));
    }

    private Map<String, JsonNode> readState(Path path, List<PreflightIssue> issues) throws IOException {
        if (!Files.isRegularFile(path)) {
            issues.add(issue("STATE_FILE_MISSING", "", "state file does not exist: " + path));
            return Map.of();
        }
        Map<String, JsonNode> stateByJob = new LinkedHashMap<>();
        int lineNumber = 0;
        for (String line : Files.readAllLines(path, StandardCharsets.UTF_8)) {
            lineNumber++;
            if (line.isBlank()) {
                continue;
            }
            try {
                JsonNode node = objectMapper.readTree(line);
                String jobId = text(node, "jobId");
                if (jobId.isBlank()) {
                    issues.add(issue("STATE_JOB_ID_MISSING", "", "state line " + lineNumber + " has no jobId"));
                    continue;
                }
                if (stateByJob.put(jobId, node) != null) {
                    issues.add(issue("DUPLICATE_STATE_JOB_ID", jobId,
                            "multiple state rows found; latest row was selected"));
                }
            } catch (Exception e) {
                issues.add(issue("STATE_JSON_INVALID", "", "state line " + lineNumber + ": " + e.getMessage()));
            }
        }
        return stateByJob;
    }

    private Path resolveSource(Path root, String assetRef, String sourceNumber) throws IOException {
        String fileName = fileName(assetRef);
        List<Path> candidates = new ArrayList<>();
        if (!fileName.isBlank()) {
            candidates.add(root.resolve("原始套装图").resolve(fileName));
        }
        Path sourceDir = root.resolve("原始套装图");
        if (Files.isDirectory(sourceDir)) {
            try (Stream<Path> stream = Files.list(sourceDir)) {
                stream.filter(Files::isRegularFile)
                        .filter(path -> sameSourceNumber(path.getFileName().toString(), sourceNumber))
                        .sorted()
                        .forEach(candidates::add);
            }
        }
        return firstExistingInsideRoot(root, candidates);
    }

    private Path resolveCutout(Path root, String assetRef, JobKey key) {
        String normalizedNumber = key.sourceNumber();
        Path nestedDir = root.resolve("规范分割图").resolve(normalizedNumber);
        List<Path> candidates = new ArrayList<>();
        for (String extension : CUTOUT_EXTENSIONS) {
            candidates.add(nestedDir.resolve(key.jobId() + extension));
        }
        String fileName = fileName(assetRef);
        if (!fileName.isBlank()) {
            candidates.add(nestedDir.resolve(fileName));
            Path relative = safeRelativePath(root, assetRef);
            if (relative != null) {
                candidates.add(root.resolve(relative));
            }
        }
        return firstExistingInsideRoot(root, candidates);
    }

    private Path firstExistingInsideRoot(Path root, List<Path> candidates) {
        Path normalizedRoot = root.toAbsolutePath().normalize();
        for (Path candidate : candidates) {
            if (candidate == null) {
                continue;
            }
            Path normalized = candidate.toAbsolutePath().normalize();
            if (normalized.startsWith(normalizedRoot) && Files.isRegularFile(normalized)) {
                return normalized;
            }
        }
        return null;
    }

    private Path safeRelativePath(Path root, String assetRef) {
        if (assetRef == null || assetRef.isBlank()) {
            return null;
        }
        String normalized = assetRef.replace('\\', '/');
        if (normalized.matches("^[A-Za-z]:/.*") || normalized.startsWith("/")) {
            return null;
        }
        Path relative = Paths.get(normalized).normalize();
        if (relative.isAbsolute() || relative.startsWith("..")) {
            return null;
        }
        return relative;
    }

    private void requireFile(Path path, String code, String jobId, List<PreflightIssue> issues) {
        if (path == null) {
            issues.add(issue(code, jobId, "current clean dataset asset could not be resolved"));
        }
    }

    private void verifySha(Path path, String expected, String code, String jobId, List<PreflightIssue> issues) {
        if (path == null || expected == null || expected.isBlank()) {
            if (expected == null || expected.isBlank()) {
                issues.add(issue(code, jobId, "expected SHA-256 is missing"));
            }
            return;
        }
        try {
            String actual = sha256(path);
            if (!actual.equalsIgnoreCase(expected.trim())) {
                issues.add(issue(code, jobId,
                        "expected=" + expected.trim().toLowerCase(Locale.ROOT) + ", actual=" + actual));
            }
        } catch (IOException e) {
            issues.add(issue(code, jobId, "failed to hash current asset: " + e.getMessage()));
        }
    }

    private JobKey parseJobId(String jobId, List<PreflightIssue> issues) {
        Matcher matcher = JOB_ID_PATTERN.matcher(jobId);
        if (!matcher.matches()) {
            issues.add(issue("JOB_ID_INVALID", jobId, "expected <sourceNumber>_<itemIndex>_<category>"));
            return null;
        }
        try {
            return new JobKey(jobId, String.format(Locale.ROOT, "%03d", Integer.parseInt(matcher.group(1))),
                    Integer.parseInt(matcher.group(2)), matcher.group(3).toUpperCase(Locale.ROOT));
        } catch (NumberFormatException e) {
            issues.add(issue("JOB_ID_INVALID", jobId, "numeric component is invalid"));
            return null;
        }
    }

    private static boolean sameSourceNumber(String fileName, String sourceNumber) {
        Matcher matcher = Pattern.compile("^(\\d+)_.*$").matcher(fileName);
        return matcher.matches() && String.format(Locale.ROOT, "%03d", Integer.parseInt(matcher.group(1)))
                .equals(sourceNumber);
    }

    private static String fileName(String assetRef) {
        if (assetRef == null || assetRef.isBlank()) {
            return "";
        }
        String normalized = assetRef.replace('\\', '/');
        int slash = normalized.lastIndexOf('/');
        return slash >= 0 ? normalized.substring(slash + 1) : normalized;
    }

    private static String text(JsonNode node, String field) {
        if (node == null || node.get(field) == null || node.get(field).isNull()) {
            return "";
        }
        return node.get(field).asText("");
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return null;
    }

    private static String sha256(Path path) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (var input = Files.newInputStream(path)) {
                byte[] buffer = new byte[8192];
                int read;
                while ((read = input.read(buffer)) >= 0) {
                    if (read > 0) {
                        digest.update(buffer, 0, read);
                    }
                }
            }
            StringBuilder result = new StringBuilder(64);
            for (byte value : digest.digest()) {
                result.append(String.format(Locale.ROOT, "%02x", value));
            }
            return result.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is unavailable", e);
        }
    }

    private static Path normalizeRoot(Path root) {
        if (root == null) {
            throw new IllegalArgumentException("datasetRoot must not be null");
        }
        return root.toAbsolutePath().normalize();
    }

    private static PreflightIssue issue(String code, String jobId, String message) {
        return new PreflightIssue(code, jobId == null ? "" : jobId, message == null ? "" : message);
    }

    private record JobKey(String jobId, String sourceNumber, int itemIndex, String category) {}

    public record CleanFashionItem(
            String jobId,
            String sourceNumber,
            int itemIndex,
            String category,
            String sourceAsset,
            String cutoutAsset,
            Path sourcePath,
            Path cutoutPath,
            String sourceSha256,
            String cutoutSha256,
            JsonNode metadata
    ) {}

    public record PreflightIssue(String code, String jobId, String message) {}

    public record PreflightReport(
            Path datasetRoot,
            List<CleanFashionItem> items,
            List<PreflightIssue> issues,
            List<JsonNode> excludedStateRows
    ) {
        public PreflightReport {
            items = List.copyOf(items);
            issues = List.copyOf(issues);
            excludedStateRows = List.copyOf(excludedStateRows);
        }

        public boolean ready() {
            return issues.isEmpty();
        }
    }

    public static final class CleanDatasetPreflightException extends RuntimeException {
        private final PreflightReport report;

        public CleanDatasetPreflightException(PreflightReport report) {
            super("clean fashion dataset preflight failed: " + report.issues().size() + " issue(s)");
            this.report = report;
        }

        public PreflightReport report() {
            return report;
        }
    }
}
