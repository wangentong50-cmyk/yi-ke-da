[CmdletBinding()]
param(
    [string]$OutputDirectory = 'target/dual-recall-comparison',
    [string]$SettingsPath = (Join-Path $env:USERPROFILE '.m2/settings.xml'),
    [switch]$Online
)

$ErrorActionPreference = 'Stop'
$dualRoot = Split-Path $PSScriptRoot -Parent
$dualOutput = if ([IO.Path]::IsPathRooted($OutputDirectory)) {
    [IO.Path]::GetFullPath($OutputDirectory)
} else { [IO.Path]::GetFullPath((Join-Path $dualRoot $OutputDirectory)) }

function Get-DualRecallCredential([string]$PropertyName) {
    $dualValue = $null
    foreach ($dualFile in @('src/main/resources/application-local.properties', 'application-local.properties')) {
        $dualPath = Join-Path $dualRoot $dualFile
        if (-not (Test-Path -LiteralPath $dualPath)) { continue }
        foreach ($dualLine in [IO.File]::ReadLines($dualPath)) {
            if ($dualLine -match ('^\s*' + [regex]::Escape($PropertyName) + '\s*=(.*)$')) {
                $dualCandidate = $Matches[1].Trim()
                if ($dualCandidate -and -not $dualCandidate.StartsWith('${') -and $dualCandidate -ne 'not-configured') {
                    $dualValue = $dualCandidate
                }
            }
        }
    }
    return $dualValue
}

$dualPreviousJson = [Environment]::GetEnvironmentVariable('SPRING_APPLICATION_JSON', 'Process')
$dualPreviousEval = [Environment]::GetEnvironmentVariable('FASHION_DUAL_RECALL_EVAL', 'Process')
$dualOverrides = @{}
$dualKey = $null
try {
    if ($dualPreviousJson) { $dualOverrides = ConvertFrom-Json -InputObject $dualPreviousJson -AsHashtable }
    foreach ($dualVariable in @('FASHION_EMBEDDING_API_KEY', 'DASHSCOPE_API_KEY', 'TTS_API_KEY')) {
        $dualCandidate = [Environment]::GetEnvironmentVariable($dualVariable, 'Process')
        if ($dualCandidate -and $dualCandidate -ne 'not-configured') { $dualKey = $dualCandidate; break }
    }
    if (-not $dualKey) { $dualKey = Get-DualRecallCredential 'app.fashion.semantic.embedding-api-key' }
    if (-not $dualKey) { $dualKey = Get-DualRecallCredential 'app.tts.api-key' }
    if (-not $dualKey) { throw 'No existing Embedding credential found in the environment or ignored local configuration.' }

    $dualOverrides['app.fashion.semantic.embedding-api-key'] = $dualKey
    $env:SPRING_APPLICATION_JSON = ConvertTo-Json -InputObject $dualOverrides -Compress -Depth 20
    $env:FASHION_DUAL_RECALL_EVAL = 'true'
    New-Item -ItemType Directory -Path $dualOutput -Force | Out-Null
    $dualLog = Join-Path $dualOutput 'live-probe.log'
    $dualArgs = @('-s', $SettingsPath, '-q',
        '-Dtest=FashionDualRecallFusionExperimentTest,FashionDualRecallComparisonLiveProbeTest',
        ('-Dfashion.dualRecall.exportRoot=' + $dualOutput), 'test')
    if (-not $Online) { $dualArgs = @('-o') + $dualArgs }
    Push-Location $dualRoot
    try {
        & (Get-Command mvn -ErrorAction Stop).Source @dualArgs *> $dualLog
        $dualExit = $LASTEXITCODE
    } finally { Pop-Location }
    if ($dualExit -ne 0) { throw "Dual recall experiment failed (Maven exit $dualExit). See $dualLog" }
    $dualReport = Get-Content -LiteralPath (Join-Path $dualOutput 'paired-report.json') -Raw | ConvertFrom-Json
    [pscustomobject]@{
        Report = (Join-Path $dualOutput 'paired-report.json')
        Cases = $dualReport.caseCount
        TrimmedCandidateQueryPairs = $dualReport.summary.candidatesTrimmed
        CasesWithFinalSetChange = $dualReport.summary.casesWithFinalSetChange
        QualityStatus = $dualReport.qualityStatus
    }
} finally {
    [Environment]::SetEnvironmentVariable('SPRING_APPLICATION_JSON', $dualPreviousJson, 'Process')
    [Environment]::SetEnvironmentVariable('FASHION_DUAL_RECALL_EVAL', $dualPreviousEval, 'Process')
    $dualOverrides.Clear()
    $dualKey = $null
    $dualCandidate = $null
}
