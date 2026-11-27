[CmdletBinding()]
param(
    [string]$SourceFile = (Join-Path $PSScriptRoot 'agent-acceptance-120-semantic.tsv'),
    [string]$OutputFile = (Join-Path $PSScriptRoot 'agent-acceptance-300-natural.tsv')
)

$ErrorActionPreference = 'Stop'
$sourceRows = @(
    Get-Content -LiteralPath $SourceFile -Encoding UTF8 |
        Where-Object { $_ -and -not $_.StartsWith('#') } |
        ForEach-Object {
            $fields = $_ -split "`t", 3
            if ($fields.Count -ne 3) { throw "Invalid source row: $_" }
            [pscustomobject]@{ CaseId = $fields[0]; Clear = $fields[1]; Prompt = $fields[2] }
        }
)
if ($sourceRows.Count -ne 120) { throw "Expected 120 source rows, got $($sourceRows.Count)" }

$rows = [System.Collections.Generic.List[object]]::new()
foreach ($row in $sourceRows) {
    $rows.Add([pscustomobject]@{
        CaseId = "$($row.CaseId)-N0"
        Clear = $row.Clear
        Prompt = $row.Prompt
    })
}

# Add two meaning-preserving natural-language rewrites to the first 60 cases and
# one rewrite to the remaining 60. The source wording and intent stay visible;
# only conversational framing changes, so this tests routing generalization.
foreach ($index in 0..59) {
    $row = $sourceRows[$index]
    $rows.Add([pscustomobject]@{
        CaseId = "$($row.CaseId)-N1"
        Clear = $row.Clear
        Prompt = "麻烦你帮我处理一下：$($row.Prompt)"
    })
    $rows.Add([pscustomobject]@{
        CaseId = "$($row.CaseId)-N2"
        Clear = $row.Clear
        Prompt = "我现在的需求是，$($row.Prompt)"
    })
}
foreach ($index in 60..119) {
    $row = $sourceRows[$index]
    $rows.Add([pscustomobject]@{
        CaseId = "$($row.CaseId)-N1"
        Clear = $row.Clear
        Prompt = "请按我的意思完成：$($row.Prompt)"
    })
}

if ($rows.Count -ne 300) { throw "Expected 300 natural-language rows, got $($rows.Count)" }
$duplicates = @($rows | Group-Object CaseId | Where-Object Count -gt 1)
if ($duplicates.Count -gt 0) { throw 'Duplicate case IDs detected' }

$output = @('# caseId<TAB>clearMemory<TAB>natural-language prompt')
foreach ($row in $rows) {
    $safePrompt = $row.Prompt -replace '[\r\n\t]', ' '
    $output += "$($row.CaseId)`t$($row.Clear.ToLowerInvariant())`t$safePrompt"
}
Set-Content -LiteralPath $OutputFile -Value $output -Encoding UTF8
Write-Output "generated=$($rows.Count), output=$((Resolve-Path $OutputFile).Path)"
