param(
    [Parameter(Mandatory = $true)][string]$PendingFile,
    [Parameter(Mandatory = $true)][string]$ApprovedFile,
    [Parameter(Mandatory = $true)][string]$CleanFile,
    [Parameter(Mandatory = $true)][string]$OutputFile
)

function ReadJson([string]$file) {
    return [System.IO.File]::ReadAllText($file, [System.Text.Encoding]::UTF8) | ConvertFrom-Json
}

$pending = ReadJson $PendingFile
$approved = ReadJson $ApprovedFile
$alreadyApplied = @($approved.items | ForEach-Object { $_.jobId })
$clean = ReadJson $CleanFile
$byJob = @{}
foreach ($item in @($clean.items)) { $byJob[$item.jobId] = $item }

function Safe([object]$value) {
    if ($null -eq $value) { return '' }
    return ([string]$value).Trim()
}

function FitChange([string]$reviewId, [object]$cleanItem) {
    $result = @{}
    switch ($reviewId) {
        'AUDIT-003' { $result['oldFitCode'] = Safe $cleanItem.fitCode; $result['newFitCode'] = 'REGULAR' }
        'AUDIT-004' { $result['oldFitCode'] = Safe $cleanItem.fitCode; $result['newFitCode'] = 'SLIM' }
        'AUDIT-005' { $result['oldSilhouetteCode'] = Safe $cleanItem.silhouetteCode; $result['newSilhouetteCode'] = 'WIDE_LEG' }
        'AUDIT-006' { $result['oldLengthCode'] = Safe $cleanItem.lengthCode; $result['newLengthCode'] = 'LONG_SLEEVE' }
        'AUDIT-019' { $result['oldFitCode'] = Safe $cleanItem.fitCode; $result['newFitCode'] = 'SLIM'; $result['oldSilhouetteCode'] = Safe $cleanItem.silhouetteCode; $result['newSilhouetteCode'] = 'STRAIGHT' }
        'AUDIT-021' { $result['oldSilhouetteCode'] = Safe $cleanItem.silhouetteCode; $result['newSilhouetteCode'] = 'FLARE' }
        'AUDIT-023' { $result['oldSilhouetteCode'] = Safe $cleanItem.silhouetteCode; $result['newSilhouetteCode'] = 'WIDE_LEG' }
    }
    return $result
}

$items = @()
foreach ($review in @($pending.items | Where-Object { $_.decision -eq 'APPROVED' -and $alreadyApplied -notcontains $_.jobId })) {
    $cleanItem = $byJob[$review.jobId]
    if ($null -eq $cleanItem) { throw "clean item missing: $($review.jobId)" }
    $fit = FitChange (Safe $review.reviewId) $cleanItem
    $newName = Safe $review.proposed.newDisplayName
    if ([string]::IsNullOrWhiteSpace($newName)) { $newName = Safe $review.currentDisplayName }
    $items += [ordered]@{
        correctionId = "VISUAL-20260804-$($review.reviewId)"
        reviewId = Safe $review.reviewId
        jobId = Safe $review.jobId
        itemIndex = [int]$review.itemIndex
        categoryCode = Safe $review.categoryCode
        cutoutSha256 = Safe $review.cutoutSha256
        oldDisplayName = Safe $review.currentDisplayName
        newDisplayName = $newName
        oldSubCategoryCode = Safe $review.currentSubCategoryCode
        newSubCategoryCode = Safe $review.proposed.newSubCategoryCode
        oldColorPrimary = Safe $review.currentColorPrimary
        newColorPrimary = Safe $review.proposed.newColorPrimary
        oldFitCode = if ($fit.ContainsKey('oldFitCode')) { $fit['oldFitCode'] } else { '' }
        newFitCode = if ($fit.ContainsKey('newFitCode')) { $fit['newFitCode'] } else { '' }
        oldPatternCode = Safe $cleanItem.patternCode
        newPatternCode = ''
        oldSilhouetteCode = if ($fit.ContainsKey('oldSilhouetteCode')) { $fit['oldSilhouetteCode'] } else { '' }
        newSilhouetteCode = if ($fit.ContainsKey('newSilhouetteCode')) { $fit['newSilhouetteCode'] } else { '' }
        oldLengthCode = if ($fit.ContainsKey('oldLengthCode')) { $fit['oldLengthCode'] } else { '' }
        newLengthCode = if ($fit.ContainsKey('newLengthCode')) { $fit['newLengthCode'] } else { '' }
        oldMaterialTags = @($cleanItem.materialCodes)
        newMaterialTags = @()
        confidence = 'HIGH'
        evidence = Safe $review.reviewerNote
        status = 'APPROVED'
    }
}

$manifest = [ordered]@{
    batchId = 'fashion-visual-review-20260804-approved-remaining-20'
    status = 'APPROVED'
    sourceFile = Safe $pending.sourceFile
    sourceSheet = Safe $pending.sourceSheet
    sourceRange = Safe $pending.sourceRange
    approval = [ordered]@{
        approvedAt = (Get-Date).ToUniversalTime().ToString('o')
        approvedBy = 'user-confirmed-in-thread'
        decisionSource = Safe $pending.sourceFile
        scope = 'APPROVED remaining items only; excludes applied, second-review, rejected and rerank items'
    }
    items = $items
}
$parent = Split-Path -Parent $OutputFile
New-Item -ItemType Directory -Force -Path $parent | Out-Null
$manifest | ConvertTo-Json -Depth 12 | Set-Content -LiteralPath $OutputFile -Encoding UTF8
Write-Output ("generated=$OutputFile items=$($items.Count)")
