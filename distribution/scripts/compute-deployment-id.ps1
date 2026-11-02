# Print the canonical server-BOM deployment id for a manifest and staged target.
param(
  [string]$Manifest = "",
  [string]$Target = "C:\Users\12100f\Desktop\26.2"
)

$ErrorActionPreference = "Stop"
$Root = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path
if (-not $Manifest) {
  $Manifest = Join-Path $Root "distribution\manifests\platform-s0-s3.json"
}
if (-not (Test-Path -LiteralPath $Manifest)) { throw "Missing manifest $Manifest" }
if (-not (Test-Path -LiteralPath $Target)) { throw "Missing target $Target" }

$env:JAVA_HOME = "C:\fugu-work\tools\jdk-25"
if (-not (Test-Path "$env:JAVA_HOME\bin\java.exe")) {
  $env:JAVA_HOME = Join-Path $Root "tools\jdk-25"
}
if (-not (Test-Path "$env:JAVA_HOME\bin\java.exe")) { throw "Missing JDK 25" }
$env:PATH = "$env:JAVA_HOME\bin;$env:PATH"
$env:GRADLE_USER_HOME = "C:\gradle-home-fugu"

Set-Location $Root
& .\gradlew.bat :fugu-preflight:installDist --no-daemon
if ($LASTEXITCODE -ne 0) { throw "preflight build failed" }

$runner = Join-Path $env:LOCALAPPDATA "Temp\fugu-build\fugu-preflight\install\fugu-preflight\bin\fugu-preflight.bat"
if (-not (Test-Path -LiteralPath $runner)) { throw "preflight runner missing: $runner" }

$id = & $runner --manifest $Manifest --target $Target --print-deployment-id
$code = $LASTEXITCODE
if ($code -ne 0) { exit $code }
$id = ($id | Select-Object -Last 1).Trim()
if ($id -notmatch '^[0-9a-fA-F]{64}$') { throw "Invalid deployment id: $id" }
Write-Output $id
