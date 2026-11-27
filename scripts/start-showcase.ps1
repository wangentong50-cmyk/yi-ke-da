param([switch]$Restart,[string]$JarPath)
$ErrorActionPreference='Stop'
$root=Split-Path -Parent $PSScriptRoot
if([string]::IsNullOrWhiteSpace($JarPath)){$JarPath=Join-Path $root 'target\ykd-summer-0.0.1-SNAPSHOT.jar'}
$jar=$JarPath
if(-not (Test-Path -LiteralPath $jar)){throw 'Build the current application first: mvn -q verify'}
& (Join-Path $PSScriptRoot 'start-storefront-preview.ps1') -JarPath $jar -Showcase -Restart:$Restart
