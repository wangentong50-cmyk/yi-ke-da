param(
    [string]$InputDirectory = "target/agent-full-acceptance/20260919-full120"
)

$ErrorActionPreference = 'Stop'

function Read-JsonLines([string]$Path) {
    if (-not (Test-Path -LiteralPath $Path)) {
        return @()
    }
    $items = [System.Collections.Generic.List[object]]::new()
    $lineNumber = 0
    $contents = [System.IO.File]::ReadAllText((Resolve-Path -LiteralPath $Path).Path)
    foreach ($line in [regex]::Split($contents, "`r?`n")) {
        $lineNumber++
        $line = $line.TrimStart([char]0xFEFF)
        if ([string]::IsNullOrWhiteSpace($line)) { continue }
        try {
            $row = ConvertFrom-Json -InputObject ([string]$line)
        } catch {
            throw "Could not parse JSONL $Path at line $lineNumber. Prefix: $($line.Substring(0, [Math]::Min(80, $line.Length)))"
        }
        $body = $null
        try { $body = $row.body | ConvertFrom-Json } catch { }
        $items.Add([pscustomobject]@{
            caseId = [string]$row.caseId
            status = [int]$row.status
            ok = [bool]$row.ok
            text = if ($null -ne $body) { [string]$body.text } else { '' }
        })
    }
    return @($items)
}

function Get-Classification([string]$Text) {
    if ($Text -match '\u4F60\u5E0C\u671B\u6211\u67E5\u8863\u67DC\u3001\u627E\u5916\u90E8\u8863\u670D\u3001\u642D\u914D\u7A7F\u642D\uFF0C\u8FD8\u662F\u5904\u7406\u5F53\u524D\u56FE\u7247') {
        return 'CLARIFICATION_OR_UNEXECUTABLE_PROMPT'
    }
    if ($Text -match '\u6CA1\u6709\u53EF\u7528\u7684\u5C55\u793A\u56FE|\u6CA1\u6709\u6B63\u5728\u5904\u7406|\u6CA1\u6709\u68C0\u6D4B\u5230|\u6CA1\u6709\u6210\u529F\u63D0\u4EA4\u56FE\u7247\u5904\u7406|\u6CA1\u6709\u62FF\u5230\u53EF\u53D1\u9001\u7684\u771F\u5B9E\u56FE\u7247') {
        return 'ENV_OR_ASSET_BLOCKED'
    }
    if ($Text -match '\u6682\u65F6\u65E0\u6CD5\u786E\u8BA4\u672C\u8F6E\u8863\u7269\u662F\u5426\u5165\u5E93|\u5C1A\u672A\u53D6\u5F97\u8BB0\u5FC6\u64CD\u4F5C\u7684\u6210\u529F\u56DE\u6267|\u5DF2\u4FDD\u5B58|\u5DF2\u5220\u9664|\u672A\u4FDD\u5B58|\u4E0D\u4FDD\u5B58|\u8BB0\u4F4F|\u8BB0\u5FC6') {
        return 'MEMORY_OR_RECEIPT_SIGNAL'
    }
    if ($Text -match '\u63A8\u8350|\u7A7F\u642D') {
        return 'RECOMMENDATION_SIGNAL'
    }
    return 'OTHER_OBSERVATION'
}

$root = (Resolve-Path -LiteralPath $InputDirectory).Path
$main = Read-JsonLines (Join-Path $root 'case-results.jsonl')
$multi = Read-JsonLines (Join-Path $root 'multiturn.jsonl')
$recommendation = Read-JsonLines (Join-Path $root 'recommendation-full.jsonl')
$recovery = Read-JsonLines (Join-Path $root 'recovery.jsonl')

$classificationCounts = @{}
foreach ($row in $main) {
    $key = Get-Classification $row.text
    if (-not $classificationCounts.ContainsKey($key)) { $classificationCounts[$key] = 0 }
    $classificationCounts[$key]++
}

$summary = [ordered]@{
    suite = 'agent-full-acceptance-20260919'
    logicalCasesPlanned = 120
    logicalCasesExecuted = @($main).Count
    httpNon200 = @($main | Where-Object { $_.status -ne 200 }).Count
    httpOk = @($main | Where-Object { $_.status -eq 200 }).Count
    multiTurnCasesExecuted = @($multi).Count
    recommendationFollowupCasesExecuted = @($recommendation).Count
    recoveryCasesExecuted = @($recovery).Count
    classification = $classificationCounts
    interpretation = [ordered]@{
        http200IsNotBusinessPass = $true
        logicalRowsWereExecuted = ($main.Count -eq 120)
        businessPassRate = 'Not calculated automatically: the manifest contains abstract, fault-injection and L3 cases that require fixtures or a real WeChat inbound event.'
        liveGaps = @(
            'weather-then-outfit multi-turn returned a raw weather object instead of continuing to outfit routing'
            'memory save follow-up lost the durable receipt/context and fell back to an inability-to-confirm response'
            'history/precise/excerpt recovery prompts fell into the same inability-to-confirm fallback'
            'image, draft, template and try-on routes were mostly blocked by missing current image/provider state or generic clarification'
            'scheduled-plan prompts were misrouted to outfit handling or reported unsupported'
            'one multi-turn case hit AgentRoundLimit'
            'seeded readable garment images could not be prepared because the reference garment image asset was unavailable'
        )
    }
}

$summaryPath = Join-Path $root 'summary.json'
$summary | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath $summaryPath -Encoding utf8

$lines = [System.Collections.Generic.List[string]]::new()
$lines.Add('# Agent full acceptance results (2026-09-19)')
$lines.Add('')
$lines.Add('## Conclusion')
$lines.Add('')
$lines.Add("- Planned logical cases: $($summary.logicalCasesPlanned)")
$lines.Add("- Executed logical cases: $($summary.logicalCasesExecuted)")
$lines.Add("- HTTP 200: $($summary.httpOk); non-200: $($summary.httpNon200)")
$lines.Add("- Multi-turn follow-up: $($summary.multiTurnCasesExecuted); recommendation follow-up: $($summary.recommendationFollowupCasesExecuted); recovery: $($summary.recoveryCasesExecuted)")
$lines.Add('- HTTP 200 is not a business pass. Abstract, fault-injection and L3 cases were not auto-counted as passed.')
$lines.Add('')
$lines.Add('## Main matrix classifications')
$lines.Add('')
foreach ($entry in ($classificationCounts.GetEnumerator() | Sort-Object Name)) {
    $lines.Add("- $($entry.Key): $($entry.Value)")
}
$lines.Add('')
$lines.Add('## Positive paths observed')
$lines.Add('')
$lines.Add('- Weather, China time, profile read, public reference, wardrobe search and personal outfit responses were observed.')
$lines.Add('- Explicit long-term preference save, temporary non-save and forget actions produced corresponding receipt signals.')
$lines.Add('- The fixed manual-add path wrote once in the core run; the test account now has 6 wardrobe rows including 1 intentional test item.')
$lines.Add('')
$lines.Add('## Paths needing fixes or fixtures')
$lines.Add('')
foreach ($gap in $summary.interpretation.liveGaps) { $lines.Add("- $gap") }
$lines.Add('')
$lines.Add('## Raw evidence')
$lines.Add('')
$lines.Add('- `case-results.jsonl`: 120 main-matrix results')
$lines.Add('- `multiturn.jsonl`: 47 multi-turn results')
$lines.Add('- `recommendation-full.jsonl`: 4 recommendation follow-up results')
$lines.Add('- `recovery.jsonl`: 1 recovery result')
$lines.Add('')
$lines.Add('No new batch wardrobe writes were created. The reminder table remains at 7 pre-existing rows and the confirmation-operation table is 0. Image seeding failed because the reference garment image asset was unavailable.')
$lines | Set-Content -LiteralPath (Join-Path $root 'summary.md') -Encoding utf8

Write-Output ("summaryJson={0}" -f $summaryPath)
Write-Output ("summaryMarkdown={0}" -f (Join-Path $root 'summary.md'))
