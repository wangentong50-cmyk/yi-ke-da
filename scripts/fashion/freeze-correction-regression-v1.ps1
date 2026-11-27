param(
    [Parameter(Mandatory = $true)] [string] $DecisionFile,
    [Parameter(Mandatory = $true)] [string] $OutputFile
)

$ErrorActionPreference = 'Stop'
$decisionPath = [IO.Path]::GetFullPath($DecisionFile)
$outputPath = [IO.Path]::GetFullPath($OutputFile)
$decisionBytes = [IO.File]::ReadAllBytes($decisionPath)
$decisionJson = [Text.Encoding]::UTF8.GetString($decisionBytes) | ConvertFrom-Json

$items = @($decisionJson.items | ForEach-Object {
    [pscustomobject][ordered]@{
        reviewId = $_.reviewId
        candidateCode = $_.candidateCode
        jobId = $_.jobId
        itemIndex = $_.itemIndex
        categoryCode = $_.categoryCode
        sourceLookCode = $_.sourceLookCode
        cutoutSha256 = $_.cutoutSha256
        identityCheck = $_.identityCheck
        decision = $_.decision
        decisionLabel = $_.decisionLabel
        issueTypes = $_.issueTypes
        affectedResultCount = $_.affectedResultCount
        affectedQueries = $_.affectedQueries
        evidence = $_.evidence
        oldValues = [ordered]@{
            displayName = $_.currentDisplayName
            subCategoryCode = $_.currentSubCategoryCode
            colorPrimary = $_.currentColorPrimary
        }
        newValues = [ordered]@{
            displayName = $_.proposed.newDisplayName
            subCategoryCode = $_.proposed.newSubCategoryCode
            colorPrimary = $_.proposed.newColorPrimary
            fitOrLength = $_.proposed.fitOrLength
        }
        reviewerNote = $_.reviewerNote
    }
})

if ($items.Count -ne 34) {
    throw "Expected exactly 34 frozen review items, got $($items.Count)."
}
if (@($items | Where-Object { $_.identityCheck -ne 'READY' }).Count -ne 0) {
    throw 'Freeze refused: at least one review item is not identity READY.'
}
if ((@($items | Select-Object -ExpandProperty reviewId -Unique)).Count -ne 34) {
    throw 'Freeze refused: duplicate reviewId found.'
}
if ((@($items | Select-Object -ExpandProperty candidateCode -Unique)).Count -ne 34) {
    throw 'Freeze refused: duplicate candidateCode found.'
}

$hash = [Security.Cryptography.SHA256]::Create().ComputeHash($decisionBytes)
$sourceSha256 = ([BitConverter]::ToString($hash)).Replace('-', '').ToLowerInvariant()
$result = [ordered]@{
    schemaVersion = 'correction-regression-v1'
    frozenAt = (Get-Date).ToUniversalTime().ToString('o')
    sourceDecisionFile = $decisionPath
    sourceDecisionFileSha256 = $sourceSha256
    sourceBatchId = $decisionJson.batchId
    policy = 'Frozen regression evidence only. Never apply corrections from this file; use an APPROVED correction manifest and preflight.'
    itemCount = $items.Count
    decisionCounts = [ordered]@{
        APPROVED = @($items | Where-Object decision -eq 'APPROVED').Count
        NEEDS_SECOND_REVIEW = @($items | Where-Object decision -eq 'NEEDS_SECOND_REVIEW').Count
        REJECTED = @($items | Where-Object decision -eq 'REJECTED').Count
        RERANK_ONLY = @($items | Where-Object decision -eq 'RERANK_ONLY').Count
    }
    items = $items
}

$parent = Split-Path -Parent $outputPath
if ($parent) { New-Item -ItemType Directory -Force -Path $parent | Out-Null }
$json = $result | ConvertTo-Json -Depth 12
[IO.File]::WriteAllText($outputPath, $json, [Text.UTF8Encoding]::new($false))
Write-Output "frozen=$outputPath items=$($items.Count) sourceSha256=$sourceSha256"
