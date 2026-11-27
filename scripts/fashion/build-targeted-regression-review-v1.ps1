param(
    [Parameter(Mandatory = $true)] [string] $CandidatesFile,
    [Parameter(Mandatory = $true)] [string] $FrozenFile,
    [Parameter(Mandatory = $true)] [string] $OutputFile
)

$ErrorActionPreference = 'Stop'
$candidates = @(Get-Content -Raw -Encoding UTF8 $CandidatesFile | ConvertFrom-Json)
$frozen = Get-Content -Raw -Encoding UTF8 $FrozenFile | ConvertFrom-Json
$frozenCodes = @($frozen.items | Select-Object -ExpandProperty candidateCode)
$chosenCodes = [Collections.Generic.HashSet[string]]::new()
$chosen = [Collections.Generic.List[object]]::new()

function Add-Target($row) {
    if ($chosen.Count -ge 20) { return }
    if (-not $chosenCodes.Add([string]$row.candidateCode)) { return }
    $chosen.Add([ordered]@{
        reviewKey = ('R9C-{0:d3}' -f ($chosen.Count + 1))
        caseNo = $row.caseNo
        query = $row.query
        expectedCategory = $row.expectedCategory
        rank = $row.rank
        candidateCode = $row.candidateCode
        displayName = $row.displayName
        categoryCode = $row.categoryCode
        subCategoryCode = $row.subCategoryCode
        color = $row.color
        styleTags = $row.styleTags
        sourceLookCode = $row.sourceLookCode
        sourceLookId = $row.sourceLookId
        sourceItemIndex = $row.sourceItemIndex
        imageFile = $row.imageFile
        imageSha256 = $row.imageSha256
    })
}

foreach ($row in ($candidates | Sort-Object caseNo, rank)) {
    if ($frozenCodes -contains $row.candidateCode) { Add-Target $row }
}
foreach ($group in ($candidates | Group-Object candidateCode | Sort-Object @{Expression = 'Count'; Descending = $true}, Name)) {
    if ($chosen.Count -ge 20) { break }
    if ($frozenCodes -notcontains $group.Name) { Add-Target $group.Group[0] }
}
if ($chosen.Count -ne 20) { throw "Expected 20 targeted review rows, got $($chosen.Count)." }

$outputPath = [IO.Path]::GetFullPath($OutputFile)
$parent = Split-Path -Parent $outputPath
if ($parent) { New-Item -ItemType Directory -Force -Path $parent | Out-Null }
$result = [ordered]@{
    schemaVersion = 'fashion-recall-targeted-blind-review-v1'
    generatedAt = (Get-Date).ToUniversalTime().ToString('o')
    policy = 'Blind review only. Do not use this file as a correction manifest; judge image against query first.'
    itemCount = $chosen.Count
    fields = @('relevance', 'categoryColorFit', 'boundaryType', 'satisfaction1to5', 'willingToChoose', 'note')
    items = @($chosen | ForEach-Object { [pscustomobject]$_ })
}
$result | ConvertTo-Json -Depth 12 | Set-Content -Encoding UTF8 $outputPath
Write-Output "generated=$outputPath items=$($chosen.Count)"
