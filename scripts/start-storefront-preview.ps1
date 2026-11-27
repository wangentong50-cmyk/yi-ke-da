param(
    [ValidateRange(1024,65535)][int]$Port=8092,
    [string]$JarPath,
    [switch]$Restart,
    [switch]$Showcase
)
$ErrorActionPreference='Stop'
$root=Split-Path -Parent $PSScriptRoot
if([string]::IsNullOrWhiteSpace($JarPath)){$JarPath=Join-Path $root 'target\ykd-summer-0.0.1-SNAPSHOT.jar'}
$source=(Resolve-Path -LiteralPath $JarPath).Path
$java=Join-Path 'D:\YOUKD\jdk-21.0.11' 'bin\java.exe'
if(-not (Test-Path -LiteralPath $java)){throw 'Configured JDK 21 executable is missing.'}
Add-Type -AssemblyName System.IO.Compression.FileSystem
$archive=[System.IO.Compression.ZipFile]::OpenRead($source)
try {
    if(-not $archive.GetEntry('BOOT-INF/classes/com/example/ykdsummer/storefront/StorefrontController.class')) {
        throw 'A repackaged storefront Spring Boot JAR is required.'
    }
}finally{$archive.Dispose()}
$hash=(Get-FileHash -LiteralPath $source -Algorithm SHA256).Hash.ToLowerInvariant()
$runtimeDirectory=Join-Path $root 'target\runtime'
New-Item -ItemType Directory -Path $runtimeDirectory -Force | Out-Null
$runtimeJar=Join-Path $runtimeDirectory ('ykd-storefront-'+$hash.Substring(0,12)+'.jar')
if(-not (Test-Path -LiteralPath $runtimeJar)){Copy-Item -LiteralPath $source -Destination $runtimeJar}
elseif((Get-FileHash -LiteralPath $runtimeJar -Algorithm SHA256).Hash.ToLowerInvariant() -ne $hash){throw 'Runtime artifact fingerprint mismatch.'}
$listeners=@(Get-NetTCPConnection -LocalPort $Port -State Listen -ErrorAction SilentlyContinue)
foreach($listener in $listeners){
    if(-not $Restart){throw 'Preview is already running. Use -Restart only after local test work has drained.'}
    $processInfo=Get-CimInstance Win32_Process -Filter ('ProcessId = '+$listener.OwningProcess)
    $match=[System.Text.RegularExpressions.Regex]::Match($processInfo.CommandLine,'-jar\s+("[^"]+"|\S+)')
    $ownedJar=$match.Groups[1].Value.Trim('"')
    $targetRoot=[System.IO.Path]::GetFullPath((Join-Path $root 'target'))+[System.IO.Path]::DirectorySeparatorChar
    if($processInfo.Name -notin @('java.exe','javaw.exe') -or -not $ownedJar.StartsWith($targetRoot,[System.StringComparison]::OrdinalIgnoreCase)){
        throw 'Port belongs to another application; it was not stopped.'
    }
    Stop-Process -Id $listener.OwningProcess -Force
}
$arguments=@('--add-opens','java.base/java.lang=ALL-UNNAMED','--add-opens','java.base/java.util=ALL-UNNAMED',
    '--add-opens','java.base/java.io=ALL-UNNAMED','--add-opens','java.base/java.util.zip=ALL-UNNAMED',
    '--add-opens','java.base/java.lang.reflect=ALL-UNNAMED','--add-opens','java.desktop/java.awt.font=ALL-UNNAMED',
    '-jar',('"'+$runtimeJar+'"'),'--spring.profiles.active=local','--spring.config.additional-location=optional:file:src/main/resources/,optional:file:./',('--server.port='+$Port),'--server.address=127.0.0.1',
    '--app.storefront.enabled=true','--app.storefront.secure-cookie=false','--app.local-chat.enabled=false','--app.production-reliability.required=false',
    '--ilink.enabled=false','--app.reminder.enabled=false')
$speechRoot=Join-Path $root '.runtime\speech'
if((Test-Path -LiteralPath (Join-Path $speechRoot 'installation.json')) -and
   (Test-Path -LiteralPath (Join-Path $speechRoot 'venv\Scripts\python.exe'))){
    $speechFfmpeg=(Get-Command ffmpeg -ErrorAction SilentlyContinue).Source
    if($speechFfmpeg){$arguments+=@('--app.storefront.speech.enabled=true',('--app.storefront.speech.ffmpeg="'+$speechFfmpeg+'"'))}
}
if($Showcase){
    $knowledgeEnabled='true'
    if(-not [string]::IsNullOrWhiteSpace($env:FASHION_KNOWLEDGE_ENABLED)){
        $knowledgeEnabled=([bool]::Parse($env:FASHION_KNOWLEDGE_ENABLED)).ToString().ToLowerInvariant()
    }
    $arguments+=@('--app.ai.expert-mode=LLM_CHILDREN','--app.ai.expert-llm-canary-enabled=true',
        ('--app.fashion.knowledge.enabled='+$knowledgeEnabled),
        '--app.ai.expert-local-showcase-enabled=true','--app.ai.route-planner.timeout=45s',
        '--app.ai.planning-reasoning-effort=none','--spring.ai.openai.chat.options.reasoning-effort=none','--app.ai.cost-ledger.enabled=false')
}else{
    $arguments+=@('--app.ai.expert-local-showcase-enabled=false')
}
# The ignored legacy config contains provider keys, while the external embedding setting may refer to
# app.tts.api-key. Secrets are excluded from JARs; preserve existing keys only in the child environment.
$previousDashscope=[Environment]::GetEnvironmentVariable('DASHSCOPE_API_KEY','Process')
$previousTts=[Environment]::GetEnvironmentVariable('TTS_API_KEY','Process')
$previousImagePairKey=[Environment]::GetEnvironmentVariable('STOREFRONT_PREVIEW_IMAGE_KEY','Process')
$previousFallbackKey=[Environment]::GetEnvironmentVariable('IMAGE_FALLBACK_API_KEY','Process')
$previousFallbackEnabled=[Environment]::GetEnvironmentVariable('IMAGE_FALLBACK_ENABLED','Process')
try {
    # DPAPI ciphertext is ignored by Git and decrypted only for the preview child process.
    $fallbackSecretFile=Join-Path $root '.runtime\image-fallback-key.dpapi'
    if([string]::IsNullOrWhiteSpace($previousFallbackKey) -and (Test-Path -LiteralPath $fallbackSecretFile)){
        $fallbackSecure=ConvertTo-SecureString ([System.IO.File]::ReadAllText($fallbackSecretFile).Trim())
        $env:IMAGE_FALLBACK_API_KEY=[System.Net.NetworkCredential]::new('', $fallbackSecure).Password
        $env:IMAGE_FALLBACK_ENABLED='true'
    }
    # IMAGE_API and JUNDAO credentials can coexist. Choose an address/key pair, never mix alias fallbacks.
    if($env:AI_IMAGE_PROVIDER -eq 'openai' -and $env:IMAGE_API_BASE_URL -and $env:IMAGE_API_KEY) {
        $env:STOREFRONT_PREVIEW_IMAGE_KEY=$env:IMAGE_API_KEY
        $arguments+=@(('--openai.image.base-url='+$env:IMAGE_API_BASE_URL),
            '--openai.image.api-key=${STOREFRONT_PREVIEW_IMAGE_KEY}')
        if($env:IMAGE_MODEL){$arguments+=@('--app.ai.image-model='+$env:IMAGE_MODEL)}
    }
    if([string]::IsNullOrWhiteSpace($previousDashscope) -or [string]::IsNullOrWhiteSpace($previousTts)) {
        $fallbackEmbedding=$null
        $fallbackTts=$null
        foreach($configurationFile in @((Join-Path $root 'src\main\resources\application-local.properties'),(Join-Path $root 'application-local.properties'))) {
            if(-not (Test-Path -LiteralPath $configurationFile)){continue}
            foreach($configurationLine in [System.IO.File]::ReadLines($configurationFile)) {
                if($configurationLine -match '^\s*app\.fashion\.semantic\.embedding-api-key\s*=(.*)$') {
                    $candidateEmbedding=$Matches[1].Trim()
                    if(-not [string]::IsNullOrWhiteSpace($candidateEmbedding) -and -not $candidateEmbedding.StartsWith('${') -and $candidateEmbedding -ne 'not-configured') {
                        $fallbackEmbedding=$candidateEmbedding
                    }
                }
                if($configurationLine -match '^\s*app\.tts\.api-key\s*=(.*)$') {
                    $candidateTts=$Matches[1].Trim()
                    if(-not [string]::IsNullOrWhiteSpace($candidateTts) -and -not $candidateTts.StartsWith('${') -and $candidateTts -ne 'not-configured') {
                        $fallbackTts=$candidateTts
                    }
                }
            }
        }
        if($fallbackEmbedding -and [string]::IsNullOrWhiteSpace($previousDashscope)){$env:DASHSCOPE_API_KEY=$fallbackEmbedding}
        if($fallbackTts -and [string]::IsNullOrWhiteSpace($previousTts)){$env:TTS_API_KEY=$fallbackTts}
    }
    $fallbackConfiguredForChild=($env:IMAGE_FALLBACK_ENABLED -eq 'true') -and -not [string]::IsNullOrWhiteSpace($env:IMAGE_FALLBACK_API_KEY)
    $launched=Start-Process -FilePath $java -ArgumentList $arguments -WorkingDirectory $root -WindowStyle Hidden -PassThru `
        -RedirectStandardOutput (Join-Path $runtimeDirectory ('preview-'+$Port+'.out.log')) `
        -RedirectStandardError (Join-Path $runtimeDirectory ('preview-'+$Port+'.err.log'))
}finally{
    [Environment]::SetEnvironmentVariable('IMAGE_FALLBACK_API_KEY',$previousFallbackKey,'Process')
    [Environment]::SetEnvironmentVariable('IMAGE_FALLBACK_ENABLED',$previousFallbackEnabled,'Process')
    [Environment]::SetEnvironmentVariable('DASHSCOPE_API_KEY',$previousDashscope,'Process')
    [Environment]::SetEnvironmentVariable('TTS_API_KEY',$previousTts,'Process')
    [Environment]::SetEnvironmentVariable('STOREFRONT_PREVIEW_IMAGE_KEY',$previousImagePairKey,'Process')
    $fallbackEmbedding=$null;$candidateEmbedding=$null;$fallbackTts=$null;$candidateTts=$null
}
$runtimeMetadata=[ordered]@{PID=$launched.Id;URL=('http://127.0.0.1:'+$Port+'/storefront/');JarSha256=$hash;
    Mode=$(if($Showcase){'LOCAL_SHOWCASE'}else{'LOCAL_PREVIEW'});StartedAt=[DateTimeOffset]::Now.ToString('o');RuntimeJar=$runtimeJar;ImageFallbackConfigured=$fallbackConfiguredForChild}
$runtimeMetadata | ConvertTo-Json | Set-Content -LiteralPath (Join-Path $runtimeDirectory ('preview-'+$Port+'.metadata.json')) -Encoding utf8
[pscustomobject]$runtimeMetadata
