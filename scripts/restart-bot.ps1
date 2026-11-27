param(
    [switch]$SkipBuild,
    [switch]$EnableAcceptance,
    [switch]$EnableProductionAgent,
    [switch]$EnableLocalChat,
    [string]$IlinkInstanceAllowlist,
    [switch]$DisableReminders
)

$ErrorActionPreference = 'Stop'

$projectRoot = Split-Path -Parent $PSScriptRoot
$javaHome = 'D:\YOUKD\jdk-21.0.11'
$mavenHome = 'D:\YOUKD\maven\apache-maven-3.9.9'
$java = Join-Path $javaHome 'bin\java.exe'
$maven = Join-Path $mavenHome 'bin\mvn.cmd'
$jar = Join-Path $projectRoot 'target\ykd-summer-0.0.1-SNAPSHOT.jar'
$stdout = Join-Path $projectRoot 'target\runtime-bot.out.log'
$stderr = Join-Path $projectRoot 'target\runtime-bot.err.log'

foreach ($required in @($java, $maven)) {
    if (-not (Test-Path $required)) {
        throw "Required executable was not found: $required"
    }
}

# Only stop Java processes, so another local service on 8080 is never killed by this script.
$listeners = @(Get-NetTCPConnection -LocalPort 8080 -State Listen -ErrorAction SilentlyContinue)
foreach ($listener in $listeners) {
    $process = Get-Process -Id $listener.OwningProcess -ErrorAction SilentlyContinue
    if ($process -and $process.ProcessName -ieq 'java') {
        Stop-Process -Id $process.Id -Force
        Write-Host "Stopped Java process on port 8080 (PID $($process.Id))."
    } elseif ($process) {
        throw "Port 8080 is owned by $($process.ProcessName) (PID $($process.Id)); it was not stopped."
    }
}

if (-not $SkipBuild) {
    Write-Host 'Building the current project...'
    $previousJavaHome = $env:JAVA_HOME
    $env:JAVA_HOME = $javaHome
    try {
        & $maven '-DskipTests' 'package'
        if ($LASTEXITCODE -ne 0) {
            throw "Maven package failed with exit code $LASTEXITCODE."
        }
    } finally {
        $env:JAVA_HOME = $previousJavaHome
    }
}

if (-not (Test-Path $jar)) {
    throw "Runnable JAR was not found: $jar"
}

# Provider defaults are read from the Git-ignored local profile. Secrets are injected through
# environment variables so IntelliJ and script startup use the same configuration without storing keys in Git.
$arguments = @(
    '--add-opens', 'java.base/java.lang=ALL-UNNAMED',
    '--add-opens', 'java.base/java.util=ALL-UNNAMED',
    '--add-opens', 'java.base/java.io=ALL-UNNAMED',
    '--add-opens', 'java.base/java.util.zip=ALL-UNNAMED',
    '--add-opens', 'java.base/java.lang.reflect=ALL-UNNAMED',
    '--add-opens', 'java.desktop/java.awt.font=ALL-UNNAMED',
    '-jar', $jar,
    '--ilink.enabled=true'
)
if ($EnableAcceptance) {
    $arguments += '--app.ilink.acceptance.enabled=true'
    # The acceptance account must exercise the durable conversation-memory tools
    # as well as the wardrobe tools. Production defaults remain unchanged.
    $arguments += '--app.ai.memory.enabled=true'
}
if ($EnableLocalChat) {
    $arguments += '--app.local-chat.enabled=true'
}
if ($EnableProductionAgent) {
    $arguments += '--app.production-reliability.required=true'
    $arguments += '--oss.image.enabled=true'
    $arguments += '--oss.document.enabled=true'
    # The LLM RoutePlan handles semantic routing; backend policy enforces authorization.
    $arguments += '--app.ai.multi-agent-enabled=true'
    $arguments += '--app.ai.multi-agent-deterministic-children-enabled=true'
    $arguments += '--app.ai.recommendation-fast-path-enabled=true'
    $arguments += '--app.fashion.outfit-recommendation.llm-soft-critic-enabled=false'
    # Provider 503 is transient, but Spring AI's defaults can back off for minutes.
    # Keep one bounded retry so the Agent deadline remains authoritative.
    $arguments += '--spring.ai.retry.max-attempts=2'
    $arguments += '--spring.ai.retry.backoff.initial-interval=200ms'
    $arguments += '--spring.ai.retry.backoff.multiplier=2'
    $arguments += '--spring.ai.retry.backoff.max-interval=1s'
}
if (-not [string]::IsNullOrWhiteSpace($IlinkInstanceAllowlist)) {
    $arguments += "--ilink.instance-allowlist=$IlinkInstanceAllowlist"
}
if ($DisableReminders) {
    # Prevent startup recovery from delivering unrelated scheduled reminders
    # while a local acceptance run is in progress.
    $arguments += '--app.reminder.enabled=false'
}

$process = Start-Process -FilePath $java -ArgumentList $arguments -WorkingDirectory $projectRoot `
    -RedirectStandardOutput $stdout -RedirectStandardError $stderr -WindowStyle Hidden -PassThru

$deadline = (Get-Date).AddSeconds(90)
while ((Get-Date) -lt $deadline) {
    $listener = Get-NetTCPConnection -LocalPort 8080 -State Listen -ErrorAction SilentlyContinue | Select-Object -First 1
    $workbenchReady = $true
    if ($EnableLocalChat) {
        $workbenchListener = Get-NetTCPConnection -LocalPort 8082 -State Listen -ErrorAction SilentlyContinue | Select-Object -First 1
        $workbenchReady = $workbenchListener -and $workbenchListener.OwningProcess -eq $process.Id
    }
    if ($listener -and $listener.OwningProcess -eq $process.Id -and $workbenchReady) {
        Write-Host "Bot started on http://127.0.0.1:8080 (PID $($process.Id))."
        Write-Host 'Administrator site: http://127.0.0.1:8081/admin (when app.admin.enabled=true).'
        if ($EnableLocalChat) { Write-Host 'Local Agent workbench: http://127.0.0.1:8082/local-chat/.' }
        Write-Host 'Model: loaded from application-local.properties.'
        Write-Host "Logs: $stdout"
        exit 0
    }
    Start-Sleep -Seconds 1
}

throw "Bot did not listen on port 8080 within 90 seconds. See $stdout and $stderr."
