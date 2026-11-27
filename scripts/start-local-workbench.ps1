param(
    [switch]$NoBrowser
)

$ErrorActionPreference = 'Stop'

$projectRoot = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$propertiesPath = Join-Path $projectRoot 'src/main/resources/application-local.properties'
$jarPath = Join-Path $projectRoot 'target/ykd-summer-0.0.1-SNAPSHOT.jar'
$logDirectory = Join-Path $projectRoot 'target'
$stdoutPath = Join-Path $logDirectory 'workbench.out.log'
$stderrPath = Join-Path $logDirectory 'workbench.err.log'

if (-not (Test-Path -LiteralPath $propertiesPath)) {
    throw 'The local application properties file is required for the OSS-backed workbench.'
}
if (-not (Test-Path -LiteralPath $jarPath)) {
    throw 'The application jar is missing. Run: mvn -q -DskipTests package'
}

$oss = @{}
foreach ($line in Get-Content -LiteralPath $propertiesPath) {
    if ($line -match '^\s*(oss\.image\.(endpoint|access-key-id|access-key-secret|bucket-name))\s*[=:]\s*(.*)$') {
        $oss[$Matches[1]] = $Matches[3].Trim()
    }
}

foreach ($name in @('endpoint', 'access-key-id', 'access-key-secret', 'bucket-name')) {
    if ([string]::IsNullOrWhiteSpace($oss["oss.image.$name"])) {
        throw "OSS image configuration is missing: oss.image.$name"
    }
}

# Keep credentials out of the Java command line and process listings.
$env:ALIOSS_ENDPOINT = $oss['oss.image.endpoint']
$env:ALIOSS_ACCESS_KEY_ID = $oss['oss.image.access-key-id']
$env:ALIOSS_ACCESS_KEY_SECRET = $oss['oss.image.access-key-secret']
$env:ALIOSS_BUCKET_NAME = $oss['oss.image.bucket-name']

$java = (Get-Command java.exe -ErrorAction Stop).Source
$arguments = @(
    '-jar', $jarPath,
    '--spring.config.additional-location=file:src/main/resources/',
    '--server.port=8090',
    '--server.address=127.0.0.1',
    '--app.local-chat.enabled=true',
    '--app.local-chat.port=8083',
    '--app.local-chat.session-persistence-required=false',
    '--app.local-chat.secure-cookie=false',
    '--app.persistence.enabled=true',
    '--app.production-reliability.required=false',
    '--app.admin.enabled=false',
    '--app.reminder.enabled=false',
    '--ilink.enabled=false',
    '--oss.image.enabled=true'
)

$process = Start-Process -FilePath $java -ArgumentList $arguments -WorkingDirectory $projectRoot `
    -WindowStyle Hidden -RedirectStandardOutput $stdoutPath -RedirectStandardError $stderrPath -PassThru

Write-Output "Local workbench starting (PID $($process.Id)): http://127.0.0.1:8083/local-chat/"
Write-Output 'iLink is disabled. Image storage uses OSS; MySQL persistence is enabled for local sessions.'

if (-not $NoBrowser) {
    Start-Process 'http://127.0.0.1:8083/local-chat/'
}
