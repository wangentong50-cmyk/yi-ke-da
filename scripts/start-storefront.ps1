param([switch]$NoBrowser)

$ErrorActionPreference = 'Stop'
$projectRoot = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$propertiesPath = Join-Path $projectRoot 'src/main/resources/application-local.properties'
$jarPath = Join-Path $projectRoot 'target/ykd-summer-0.0.1-SNAPSHOT.jar'
$stdoutPath = Join-Path $projectRoot 'target/storefront.out.log'
$stderrPath = Join-Path $projectRoot 'target/storefront.err.log'

if (-not (Test-Path -LiteralPath $propertiesPath)) {
    throw 'application-local.properties is required for the local MySQL and OSS configuration.'
}
if (-not (Test-Path -LiteralPath $jarPath)) {
    throw 'Build the application first: mvn -q -DskipTests package'
}
if (-not [string]::IsNullOrWhiteSpace($env:STOREFRONT_DEVICE_ACTIVATION_TOKEN) -and
    $env:STOREFRONT_DEVICE_ACTIVATION_TOKEN.Length -lt 32) {
    throw 'Set STOREFRONT_DEVICE_ACTIVATION_TOKEN to a random value of at least 32 characters.'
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
$env:ALIOSS_ENDPOINT = $oss['oss.image.endpoint']
$env:ALIOSS_ACCESS_KEY_ID = $oss['oss.image.access-key-id']
$env:ALIOSS_ACCESS_KEY_SECRET = $oss['oss.image.access-key-secret']
$env:ALIOSS_BUCKET_NAME = $oss['oss.image.bucket-name']

$java = (Get-Command java.exe -ErrorAction Stop).Source
$arguments = @(
    '-jar', $jarPath,
    '--spring.config.additional-location=file:src/main/resources/',
    '--server.port=8092',
    '--server.address=127.0.0.1',
    '--app.storefront.enabled=true',
    '--app.storefront.secure-cookie=false',
    '--app.persistence.enabled=true',
    '--app.production-reliability.required=false',
    '--app.local-chat.enabled=false',
    '--app.admin.enabled=false',
    '--app.reminder.enabled=false',
    '--ilink.enabled=false',
    '--oss.image.enabled=true'
)
$process = Start-Process -FilePath $java -ArgumentList $arguments -WorkingDirectory $projectRoot `
    -WindowStyle Hidden -RedirectStandardOutput $stdoutPath -RedirectStandardError $stderrPath -PassThru
Write-Output "Storefront starting (PID $($process.Id)): http://127.0.0.1:8092/storefront/"
if (-not [string]::IsNullOrWhiteSpace($env:STOREFRONT_DEVICE_ACTIVATION_TOKEN)) {
    Write-Output 'A new local activation code was provisioned from STOREFRONT_DEVICE_ACTIVATION_TOKEN.'
} else {
    Write-Output 'The app will reuse the already-provisioned local device. For a fresh device, set STOREFRONT_DEVICE_ACTIVATION_TOKEN (at least 32 characters) before starting.'
}
if (-not $NoBrowser) { Start-Process 'http://127.0.0.1:8092/storefront/' }
