package com.example.ykdsummer.fashion.application;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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
import org.springframework.stereotype.Component;

/**
 * Read-only import boundary for the exported clean fashion dataset.
 *
 * <p>Historical JSONL rows contain absolute paths from older worktrees. They
 * are never used for resolution. Current files are found below the supplied
 * dataset root using sourceAsset, the normalized source number and jobId, then
 * verified against the recorded SHA-256 values.</p>
 */
@Component
public class CleanFashionDatasetAdapter {
    private static final Pattern JOB_ID_PATTERN = Pattern.compile("^(\\d{1,3})_(\\d+)_([A-Za-z][A-Za-z0-9]*)$");
    private static final Set<String> CUTOUT_EXTENSIONS = Set.of(".png", ".jpg", ".jpeg", ".webp");
    private final ObjectMapper objectMapper;

    public CleanFashionDatasetAdapter(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    /**
     * Run preflight for a clean dataset root. This method is read-only and
     * never generates, copies, renames, deletes or rewrites assets.
     */
    public PreflightReport preflight(Path datasetRoot) {
        Path root = normalizeRoot(datasetRoot);
        List<PreflightIssue> issues = new ArrayList<>();
        if (!Files.isDirectory(root)) {
            return report(root, List.of(issue("DATASET_ROOT_MISSING", "", "dataset root is missing: " + root)), List.of());
        }
        try {
            JsonNode singleDocument = requiredJson(root.resolve("metadata/穿搭图片标准化标注_纯净单品.json"));
            Map<String, JsonNode> state = readState(root.resolve("metadata/fashion-job-state-clean.jsonl"), issues);
            List<ResolvedAsset> assets = new ArrayList<>();
            Set<String> jobIds = new HashSet<>();
            Map<Path, String> cutoutOwners = new HashMap<>();

            if (!singleDocument.path("items").isArray()) {
                issues.add(issue("SINGLE_ITEMS_MISSING", "", "metadata.items must be an array"));
                return report(root, issues, assets);
            }
            for (JsonNode item : singleDocument.path("items")) {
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
                if (key == null) continue;

                JsonNode stateRow = state.get(jobId);
                if (!"ACCEPTED".equalsIgnoreCase(text(item, "datasetAssetStatus"))
                        || !"ACCEPTED".equalsIgnoreCase(text(stateRow, "state"))) {
                    issues.add(issue("ITEM_NOT_ACCEPTED", jobId,
                            "only datasetAssetStatus=ACCEPTED and state=ACCEPTED can be imported"));
                    continue;
                }

                String sourceNumber = normalizeSourceNumber(firstNonBlank(
                        text(item, "sourceNumber"), text(stateRow, "sourceNumber"), key.sourceNumber()),
                        jobId, issues);
                if (sourceNumber == null) continue;
                if (!key.sourceNumber().equals(sourceNumber)) {
                    issues.add(issue("JOB_SOURCE_NUMBER_MISMATCH", jobId,
                            "jobId source number is " + key.sourceNumber() + " but current metadata says " + sourceNumber));
                }
                int declaredItemIndex = item.path("itemIndex").asInt(key.itemIndex());
                if (declaredItemIndex != key.itemIndex()) {
                    issues.add(issue("JOB_ITEM_INDEX_MISMATCH", jobId,
                            "jobId item index is " + key.itemIndex() + " but current metadata says " + declaredItemIndex));
                }
                String declaredCategory = firstNonBlank(text(item, "categoryCode"), text(stateRow, "category"));
                if (declaredCategory != null && !key.category().equalsIgnoreCase(declaredCategory)) {
                    issues.add(issue("JOB_CATEGORY_MISMATCH", jobId,
                            "jobId category is " + key.category() + " but current metadata says " + declaredCategory));
                }

                String sourceAsset = firstNonBlank(text(item, "sourceAsset"), text(item, "datasetSourceAsset"));
                String cutoutAsset = firstNonBlank(text(item, "cutoutAsset"), text(item, "datasetCutoutAsset"));
                String sourceName = fileName(sourceAsset);
                if (!sourceName.isBlank() && !sameSourceNumber(sourceName, sourceNumber)) {
                    issues.add(issue("SOURCE_ASSET_NUMBER_MISMATCH", jobId,
                            "sourceAsset does not match sourceNumber " + sourceNumber));
                }

                JobKey resolvedKey = new JobKey(key.jobId(), sourceNumber, key.itemIndex(), key.category());
                Path sourcePath = resolveSource(root, sourceAsset, sourceNumber);
                Path cutoutPath = resolveCutout(root, cutoutAsset, resolvedKey);
                requireFile(sourcePath, "SOURCE_NOT_FOUND", jobId, issues);
                requireFile(cutoutPath, "CUTOUT_NOT_FOUND", jobId, issues);
                if (cutoutPath != null) {
                    String previous = cutoutOwners.putIfAbsent(cutoutPath, jobId);
                    if (previous != null && !previous.equals(jobId)) {
                        issues.add(issue("DUPLICATE_CUTOUT_PATH", jobId,
                                "cutout is also assigned to " + previous));
                    }
                }

                String sourceSha = firstNonBlank(text(item, "sourceSha256"), text(stateRow, "sourceSha256"));
                String cutoutSha = firstNonBlank(text(item, "datasetCutoutSha256"),
                        text(item, "cutoutSha256"), text(stateRow, "candidateSha256"));
                verifySha(sourcePath, sourceSha, "SOURCE_SHA256_MISMATCH", jobId, issues);
                verifySha(cutoutPath, cutoutSha, "CUTOUT_SHA256_MISMATCH", jobId, issues);
                if (sourcePath != null && cutoutPath != null && sourceSha != null && cutoutSha != null) {
                    assets.add(new ResolvedAsset(jobId, sourceNumber, key.itemIndex(), key.category(),
                            sourceAsset, cutoutAsset, sourcePath, cutoutPath, sourceSha, cutoutSha,
                            item.deepCopy()));
                }
            }
            return report(root, issues, assets);
        } catch (IOException failure) {
            issues.add(issue("PREFLIGHT_READ_FAILED", "", failure.getMessage()));
            return report(root, issues, List.of());
        }
    }

    /**
     * Detect the clean export from the configured import paths and fail closed
     * when the caller explicitly supplied a clean dataset root.
     */
    public PreflightReport preflightForImport(Path explicitRoot, Path annotationFile) {
        Path root = explicitRoot == null ? inferRoot(annotationFile) : normalizeRoot(explicitRoot);
        if (root == null) return null;
        return preflight(root);
    }

    public Snapshot requireForImport(Path explicitRoot, Path annotationFile) {
        PreflightReport report = preflightForImport(explicitRoot, annotationFile);
        if (report == null) return null;
        if (!report.ready()) throw new CleanDatasetPreflightException(report);
        return new Snapshot(report.datasetRoot(), report.items());
    }

    private PreflightReport report(Path root, List<PreflightIssue> issues, List<ResolvedAsset> assets) {
        return new PreflightReport(root, assets, issues);
    }

    private JsonNode requiredJson(Path path) throws IOException {
        if (!Files.isRegularFile(path)) throw new IOException("required metadata file is missing: " + path);
        return objectMapper.readTree(Files.readString(path, StandardCharsets.UTF_8));
    }

    private Map<String, JsonNode> readState(Path path, List<PreflightIssue> issues) throws IOException {
        if (!Files.isRegularFile(path)) {
            issues.add(issue("STATE_FILE_MISSING", "", "state file is missing: " + path));
            return Map.of();
        }
        Map<String, JsonNode> result = new LinkedHashMap<>();
        int line = 0;
        for (String value : Files.readAllLines(path, StandardCharsets.UTF_8)) {
            line++;
            if (value.isBlank()) continue;
            try {
                JsonNode row = objectMapper.readTree(value);
                String jobId = text(row, "jobId");
                if (jobId.isBlank()) {
                    issues.add(issue("STATE_JOB_ID_MISSING", "", "state line " + line + " has no jobId"));
                    continue;
                }
                if (result.put(jobId, row) != null) {
                    issues.add(issue("DUPLICATE_STATE_JOB_ID", jobId,
                            "multiple state rows found; latest row was selected"));
                }
            } catch (Exception failure) {
                issues.add(issue("STATE_JSON_INVALID", "", "state line " + line + ": " + failure.getMessage()));
            }
        }
        return result;
    }

    private Path resolveSource(Path root, String assetRef, String sourceNumber) throws IOException {
        List<Path> candidates = new ArrayList<>();
        String name = fileName(assetRef);
        if (!name.isBlank()) candidates.add(root.resolve("原始套装图").resolve(name));
        Path directory = root.resolve("原始套装图");
        if (Files.isDirectory(directory)) {
            try (Stream<Path> files = Files.list(directory)) {
                files.filter(Files::isRegularFile)
                        .filter(path -> sameSourceNumber(path.getFileName().toString(), sourceNumber))
                        .sorted().forEach(candidates::add);
            }
        }
        return firstExisting(root, candidates);
    }

    private Path resolveCutout(Path root, String assetRef, JobKey key) {
        Path directory = root.resolve("规范分割图").resolve(key.sourceNumber());
        List<Path> candidates = new ArrayList<>();
        for (String extension : CUTOUT_EXTENSIONS) candidates.add(directory.resolve(key.jobId() + extension));
        String name = fileName(assetRef);
        if (!name.isBlank()) {
            candidates.add(directory.resolve(name));
            Path relative = safeRelative(root, assetRef);
            if (relative != null) candidates.add(root.resolve(relative));
        }
        return firstExisting(root, candidates);
    }

    private static Path firstExisting(Path root, List<Path> candidates) {
        Path normalizedRoot = root.toAbsolutePath().normalize();
        for (Path candidate : candidates) {
            if (candidate == null) continue;
            Path normalized = candidate.toAbsolutePath().normalize();
            if (normalized.startsWith(normalizedRoot) && Files.isRegularFile(normalized)) return normalized;
        }
        return null;
    }

    private static Path safeRelative(Path root, String assetRef) {
        if (assetRef == null || assetRef.isBlank()) return null;
        String value = assetRef.replace('\\', '/');
        if (value.matches("^[A-Za-z]:/.*") || value.startsWith("/")) return null;
        Path relative = Paths.get(value).normalize();
        if (relative.isAbsolute() || relative.startsWith("..")) return null;
        return relative;
    }

    private static Path inferRoot(Path annotationFile) {
        if (annotationFile == null) return null;
        Path file = annotationFile.toAbsolutePath().normalize();
        Path metadata = file.getParent();
        if (metadata == null || !"metadata".equalsIgnoreCase(String.valueOf(metadata.getFileName()))) return null;
        Path root = metadata.getParent();
        if (root == null) return null;
        boolean cleanName = file.getFileName().toString().contains("纯净套装");
        boolean cleanFiles = Files.isRegularFile(metadata.resolve("穿搭图片标准化标注_纯净单品.json"))
                && Files.isRegularFile(metadata.resolve("fashion-job-state-clean.jsonl"));
        return cleanName && cleanFiles ? root : null;
    }

    private static void requireFile(Path path, String code, String jobId, List<PreflightIssue> issues) {
        if (path == null) issues.add(issue(code, jobId, "current asset could not be resolved"));
    }

    private static void verifySha(Path path, String expected, String code, String jobId, List<PreflightIssue> issues) {
        if (path == null) return;
        if (expected == null || expected.isBlank()) {
            issues.add(issue(code, jobId, "expected SHA-256 is missing"));
            return;
        }
        try {
            String actual = sha256(path);
            if (!actual.equalsIgnoreCase(expected.strip())) {
                issues.add(issue(code, jobId, "expected=" + expected.strip() + ", actual=" + actual));
            }
        } catch (IOException failure) {
            issues.add(issue(code, jobId, "failed to hash current asset: " + failure.getMessage()));
        }
    }

    private static JobKey parseJobId(String jobId, List<PreflightIssue> issues) {
        Matcher matcher = JOB_ID_PATTERN.matcher(jobId);
        if (!matcher.matches()) {
            issues.add(issue("JOB_ID_INVALID", jobId, "expected <sourceNumber>_<itemIndex>_<category>"));
            return null;
        }
        try {
            return new JobKey(jobId, "%03d".formatted(Integer.parseInt(matcher.group(1))),
                    Integer.parseInt(matcher.group(2)), matcher.group(3).toUpperCase(Locale.ROOT));
        } catch (NumberFormatException failure) {
            issues.add(issue("JOB_ID_INVALID", jobId, "numeric component is invalid"));
            return null;
        }
    }

    private static String normalizeSourceNumber(String value, String jobId, List<PreflightIssue> issues) {
        if (value == null || value.isBlank() || !value.strip().matches("\\d{1,3}")) {
            issues.add(issue("SOURCE_NUMBER_INVALID", jobId, "sourceNumber is missing or invalid: " + value));
            return null;
        }
        try {
            return "%03d".formatted(Integer.parseInt(value.strip()));
        } catch (NumberFormatException failure) {
            issues.add(issue("SOURCE_NUMBER_INVALID", jobId, "sourceNumber is invalid: " + value));
            return null;
        }
    }

    private static boolean sameSourceNumber(String fileName, String sourceNumber) {
        Matcher matcher = Pattern.compile("^(\\d+)_.*$").matcher(fileName);
        return matcher.matches() && "%03d".formatted(Integer.parseInt(matcher.group(1))).equals(sourceNumber);
    }

    private static String fileName(String value) {
        if (value == null || value.isBlank()) return "";
        String normalized = value.replace('\\', '/');
        int slash = normalized.lastIndexOf('/');
        return slash < 0 ? normalized : normalized.substring(slash + 1);
    }

    private static String text(JsonNode node, String field) {
        return node == null || node.get(field) == null || node.get(field).isNull()
                ? "" : node.get(field).asText("");
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) if (value != null && !value.isBlank()) return value;
        return null;
    }

    private static String sha256(Path path) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (var input = Files.newInputStream(path)) {
                byte[] buffer = new byte[8192];
                int read;
                while ((read = input.read(buffer)) >= 0) if (read > 0) digest.update(buffer, 0, read);
            }
            StringBuilder result = new StringBuilder(64);
            for (byte value : digest.digest()) result.append("%02x".formatted(value));
            return result.toString();
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }

    private static Path normalizeRoot(Path value) {
        if (value == null) throw new IllegalArgumentException("datasetRoot must not be null");
        return value.toAbsolutePath().normalize();
    }

    private static PreflightIssue issue(String code, String jobId, String message) {
        return new PreflightIssue(code, jobId == null ? "" : jobId, message == null ? "" : message);
    }

    public record Snapshot(Path datasetRoot, List<ResolvedAsset> items) {
        public Snapshot {
            datasetRoot = datasetRoot.toAbsolutePath().normalize();
            items = List.copyOf(items);
        }

        public ResolvedAsset find(String sourceNumber, int itemIndex, String category) {
            String normalized = "%03d".formatted(Integer.parseInt(sourceNumber));
            return items.stream().filter(item -> item.sourceNumber().equals(normalized)
                    && item.itemIndex() == itemIndex
                    && item.category().equalsIgnoreCase(category)).findFirst().orElse(null);
        }

        public Path sourceFor(String sourceNumber) {
            String normalized = "%03d".formatted(Integer.parseInt(sourceNumber));
            return items.stream().filter(item -> item.sourceNumber().equals(normalized))
                    .map(ResolvedAsset::sourcePath).findFirst().orElse(null);
        }
    }

    public record ResolvedAsset(String jobId, String sourceNumber, int itemIndex, String category,
                                String sourceAsset, String cutoutAsset, Path sourcePath, Path cutoutPath,
                                String sourceSha256, String cutoutSha256, JsonNode metadata) { }

    public record PreflightIssue(String code, String jobId, String message) { }

    public record PreflightReport(Path datasetRoot, List<ResolvedAsset> items, List<PreflightIssue> issues) {
        public PreflightReport {
            items = List.copyOf(items);
            issues = List.copyOf(issues);
        }

        public boolean ready() { return issues.isEmpty(); }
    }

    public static final class CleanDatasetPreflightException extends RuntimeException {
        private final PreflightReport report;

        public CleanDatasetPreflightException(PreflightReport report) {
            super("clean fashion dataset preflight failed: " + report.issues().size() + " issue(s)");
            this.report = report;
        }

        public PreflightReport report() { return report; }
    }

    private record JobKey(String jobId, String sourceNumber, int itemIndex, String category) { }
}
