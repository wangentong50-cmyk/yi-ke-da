param(
    [string]$PlanFile = (Join-Path $PSScriptRoot '..\docs\development\AGENT_FULL_FLOW_ACCEPTANCE_PLAN.md'),
    [string]$OutputFile = (Join-Path $PSScriptRoot 'agent-live-full.tsv')
)

$ErrorActionPreference = 'Stop'
$rows = @()
foreach ($line in Get-Content -LiteralPath $PlanFile -Encoding UTF8) {
    if ($line -match '^\|\s*(G\d{2}-\d{2})\s*\|\s*(.*?)\s*\|\s*(.*?)\s*\|\s*$') {
        $caseId = $Matches[1]
        $input = $Matches[2].Trim()
        $expectation = $Matches[3].Trim()
        $prompt = $input -replace '[\u201c\u201d]', ''
        $prompt = "$prompt. Execute against the current test account; do not guess or invent results."
        $rows += [pscustomobject]@{
            CaseId = $caseId
            Prompt = $prompt
            Expected = $expectation
        }
    }
}

$expectedIds = 1..12 | ForEach-Object {
    $group = '{0:D2}' -f $_
    1..10 | ForEach-Object { 'G{0}-{1:D2}' -f $group, $_ }
}
$actualIds = @($rows | ForEach-Object CaseId)
$duplicates = @($actualIds | Group-Object | Where-Object Count -gt 1)
$missing = @($expectedIds | Where-Object { $_ -notin $actualIds })
$unexpected = @($actualIds | Where-Object { $_ -notin $expectedIds })
if ($rows.Count -ne 120 -or $duplicates.Count -gt 0 -or $missing.Count -gt 0 -or $unexpected.Count -gt 0) {
    throw "Expected 120 unique plan rows; actual=$($rows.Count), duplicate=$($duplicates.Count), missing=$($missing.Count), unexpected=$($unexpected.Count)"
}

$lines = @('# caseId<TAB>clearMemory<TAB>prompt')
foreach ($row in $rows) {
    $safePrompt = $row.Prompt -replace '[\r\n\t]', ' '
    $lines += "$($row.CaseId)`ttrue`t$safePrompt"
}
Set-Content -LiteralPath $OutputFile -Value $lines -Encoding UTF8
Write-Output "generated=$($rows.Count), output=$((Resolve-Path $OutputFile).Path)"
