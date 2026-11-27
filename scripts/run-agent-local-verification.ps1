[CmdletBinding()]
param(
    [switch]$SkipFull,
    [switch]$AllowDependencyDownload
)

$ErrorActionPreference = 'Stop'
$repoRoot = Split-Path -Parent $PSScriptRoot
Set-Location $repoRoot

$focusedTests = @(
    'FashionAgentMainFlowIntegrationTest',
    'FashionMultiAgentOrchestratorTest',
    'AgentExecutionBudgetTest',
    'BoundedToolCallingManagerTest',
    'AiChatConversationMemoryTest',
    'WardrobeConfirmationRecoveryChatTest'
) -join ','

$maven = (Get-Command mvn -ErrorAction Stop).Source
$targetDir = Join-Path $repoRoot 'target'
New-Item -ItemType Directory -Force -Path $targetDir | Out-Null

$runId = Get-Date -Format 'yyyyMMdd-HHmmss'
$results = [ordered]@{
    runId = $runId
    fullSuiteRequested = (-not $SkipFull)
    focused = $null
    full = $null
    diffCheck = $null
    acceptance = [ordered]@{}
}

function Invoke-MavenStage {
    param(
        [Parameter(Mandatory)] [string]$Name,
        [Parameter(Mandatory)] [string[]]$Arguments
    )

    $startedAt = Get-Date
    $logPath = Join-Path $targetDir ("agent-verification-{0}-{1}.log" -f $runId, $Name)
    Write-Host ("[agent-verification] Running {0}..." -f $Name)
    $previousErrorActionPreference = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    & $maven @Arguments *> $logPath
    $exitCode = $LASTEXITCODE
    $ErrorActionPreference = $previousErrorActionPreference
    if ($exitCode -ne 0) {
        Write-Host ("[agent-verification] {0} failed; tail of {1}:" -f $Name, $logPath) -ForegroundColor Red
        Get-Content $logPath -Tail 80
    }
    return [ordered]@{
        name = $Name
        exitCode = $exitCode
        log = $logPath
        startedAt = $startedAt
    }
}

function Get-TestCounts {
    param(
        [Parameter(Mandatory)] [string]$Name,
        [Parameter(Mandatory)] [datetime]$Since
    )

    $reports = @(Get-ChildItem (Join-Path $targetDir 'surefire-reports') -Filter 'TEST-*.xml' -ErrorAction SilentlyContinue |
        Where-Object { $_.LastWriteTime -ge $Since })
    $total = 0
    $failures = 0
    $errors = 0
    $skipped = 0
    foreach ($report in $reports) {
        $counts = Get-ReportHeaderCounts -Report $report
        $total += $counts.tests
        $failures += $counts.failures
        $errors += $counts.errors
        $skipped += $counts.skipped
    }
    return [ordered]@{
        name = $Name
        tests = $total
        passed = $total - $failures - $errors - $skipped
        failures = $failures
        errors = $errors
        skipped = $skipped
        reports = $reports.Count
    }
}

function Get-ReportHeaderCounts {
    param([Parameter(Mandatory)] [System.IO.FileInfo]$Report)

    # Surefire puts the aggregate counters on the testsuite opening tag. Read
    # only that line: some old reports contain invalid control characters in
    # system-out, which should not prevent result aggregation.
    $header = Get-Content -LiteralPath $Report.FullName |
        Where-Object { $_ -match '<testsuite\b' } |
        Select-Object -First 1
    if ([string]::IsNullOrWhiteSpace($header)) {
        throw ("Surefire report {0} has no testsuite header" -f $Report.Name)
    }
    $values = @{}
    foreach ($name in @('tests', 'failures', 'errors', 'skipped')) {
        if ($header -notmatch ('{0}="(?<value>\d+)"' -f $name)) {
            throw ("Surefire report {0} has no numeric {1} counter" -f $Report.Name, $name)
        }
        $values[$name] = [int]$Matches['value']
    }
    return [ordered]@{
        tests = $values['tests']
        failures = $values['failures']
        errors = $values['errors']
        skipped = $values['skipped']
    }
}

function Get-FocusedCounts {
    param([Parameter(Mandatory)] [datetime]$Since)
    $names = @(
        'FashionAgentMainFlowIntegrationTest',
        'FashionMultiAgentOrchestratorTest',
        'AgentExecutionBudgetTest',
        'BoundedToolCallingManagerTest',
        'AiChatConversationMemoryTest',
        'WardrobeConfirmationRecoveryChatTest'
    )
    $total = 0
    $failures = 0
    $errors = 0
    $skipped = 0
    foreach ($name in $names) {
        $report = Get-ChildItem (Join-Path $targetDir 'surefire-reports') -Filter ("TEST-*{0}.xml" -f $name) -ErrorAction SilentlyContinue |
            Where-Object { $_.LastWriteTime -ge $Since } |
            Select-Object -First 1
        if (-not $report) { continue }
        $counts = Get-ReportHeaderCounts -Report $report
        $total += $counts.tests
        $failures += $counts.failures
        $errors += $counts.errors
        $skipped += $counts.skipped
    }
    return [ordered]@{
        name = 'focused-six-class-suite'
        tests = $total
        passed = $total - $failures - $errors - $skipped
        failures = $failures
        errors = $errors
        skipped = $skipped
    }
}

$mavenPrefix = @()
if (-not $AllowDependencyDownload) { $mavenPrefix += '-o' }

$focusedArgs = @($mavenPrefix + @('-q', "-Dtest=$focusedTests", 'test'))
$focusedRun = Invoke-MavenStage -Name 'focused' -Arguments $focusedArgs
$focusedCounts = Get-FocusedCounts -Since $focusedRun.startedAt
$results.focused = [ordered]@{ run = $focusedRun; counts = $focusedCounts }

if (-not $SkipFull) {
    $fullArgs = @($mavenPrefix + @('-q', 'test'))
    $fullRun = Invoke-MavenStage -Name 'full' -Arguments $fullArgs
    $fullCounts = Get-TestCounts -Name 'full-suite' -Since $fullRun.startedAt
    $results.full = [ordered]@{ run = $fullRun; counts = $fullCounts }
}

Write-Host '[agent-verification] Checking git diff --check...'
$diffCheckLog = Join-Path $targetDir ("agent-verification-{0}-diff-check.log" -f $runId)
$previousErrorActionPreference = $ErrorActionPreference
try {
    # Git may write a harmless LF/CRLF normalization warning to stderr. Keep
    # that warning in the report without letting PowerShell Stop abort the run;
    # the native exit code remains the source of truth for whitespace errors.
    $ErrorActionPreference = 'Continue'
    git diff --check *> $diffCheckLog
    $diffExitCode = $LASTEXITCODE
} finally {
    $ErrorActionPreference = $previousErrorActionPreference
}
$results.diffCheck = [ordered]@{ exitCode = $diffExitCode }

$results.acceptance['focused_suite'] = ($focusedRun.exitCode -eq 0 -and $focusedCounts.tests -eq 39 -and $focusedCounts.failures -eq 0 -and $focusedCounts.errors -eq 0 -and $focusedCounts.skipped -eq 0)
if ($results.full) {
    $fullCounts = $results.full.counts
    $results.acceptance['full_suite'] = ($results.full.run.exitCode -eq 0 -and $fullCounts.tests -gt 0 -and $fullCounts.failures -eq 0 -and $fullCounts.errors -eq 0 -and $fullCounts.skipped -le 98)
} else {
    $results.acceptance['full_suite'] = $true
}
$results.acceptance['diff_check'] = ($diffExitCode -eq 0)
$results.acceptance['offline_only'] = (-not $AllowDependencyDownload)
$results.acceptance['all_passed'] = ($results.acceptance.Values | Where-Object { -not $_ }).Count -eq 0

$summaryPath = Join-Path $targetDir ("agent-verification-{0}.json" -f $runId)
$results | ConvertTo-Json -Depth 8 | Set-Content -Encoding UTF8 $summaryPath

Write-Host ''
Write-Host '=== Agent local verification summary ==='
$results.acceptance.GetEnumerator() | ForEach-Object {
    $color = if ($_.Value) { 'Green' } else { 'Red' }
    Write-Host ("{0}: {1}" -f $_.Key, $_.Value) -ForegroundColor $color
}
if ($results.full) {
    $c = $results.full.counts
    Write-Host ("full: tests={0}, passed={1}, failures={2}, errors={3}, skipped={4}" -f $c.tests, $c.passed, $c.failures, $c.errors, $c.skipped)
}
Write-Host ("summary: {0}" -f $summaryPath)

if (-not $results.acceptance['all_passed']) { exit 1 }
exit 0
