# Clean Dataset Import Boundary

`CleanFashionDatasetAdapter` is the read-only boundary for importing
`D:\小红书\wet\纯净数据_20260801` into a later wardrobe or vector index.

## Usage

```java
CleanFashionDatasetAdapter.PreflightReport report = adapter.preflight(datasetRoot);
if (!report.ready()) {
    throw new CleanFashionDatasetAdapter.CleanDatasetPreflightException(report);
}
List<CleanFashionDatasetAdapter.CleanFashionItem> items = adapter.loadAcceptedItems(datasetRoot);
```

The importer must use `CleanFashionItem.sourcePath()` and
`CleanFashionItem.cutoutPath()` returned by the adapter. It must not read
`sourcePath`, `candidatePath` or `expectedCandidatePath` from the historical
`fashion-job-state-clean.jsonl` rows.

## Resolution Rules

- The source file is resolved below `原始套装图` using `sourceAsset` and the
  normalized three-digit source number from `jobId`.
- The cutout is resolved first as
  `规范分割图/<sourceNumber>/<jobId>.png`; `.jpg`, `.jpeg` and `.webp` are
  accepted as fallbacks.
- Absolute paths from old worktrees are treated as filename/history only and
  never used as filesystem roots.
- Every accepted item must have `datasetAssetStatus=ACCEPTED`, a matching
  `ACCEPTED` JSONL state row, and matching source/cutout SHA-256 values.
- Duplicate job IDs, duplicate cutout assignments, missing assets, source
  number mismatches and hash mismatches block import.

The adapter is deliberately not a cleaner: it does not generate, copy, rename,
delete, or rewrite any image or annotation. A failed preflight stops import and
returns structured issues for investigation.
