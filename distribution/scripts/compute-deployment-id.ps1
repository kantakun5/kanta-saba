# Print the canonical server-BOM deployment id for a manifest and staged target.
param(
  [string]$Manifest = "",
  [string]$Target = "C:\Users\12100f\Desktop\26.2"
)

$ErrorActionPreference = "Stop"
. (Join-Path $PSScriptRoot "fugu-env.ps1")
$Root = Get-FuguRepoRoot $PSScriptRoot
if (-not $Manifest) {
  $Manifest = Join-Path $Root "distribution\manifests\platform-s0-s3.json"
}
if (-not (Test-Path -LiteralPath $Manifest)) { throw "Missing manifest $Manifest" }
if (-not (Test-Path -LiteralPath $Target)) { throw "Missing target $Target" }

$JavaHome = Get-FuguJavaHome $Root
$env:JAVA_HOME = $JavaHome
$env:PATH = "$JavaHome\bin;$env:PATH"
$env:GRADLE_USER_HOME = Get-FuguGradleUserHome
$BuildRoot = Get-FuguBuildRoot $Root

Set-Location $Root
& .\gradlew.bat :fugu-preflight:installDist --no-daemon
if ($LASTEXITCODE -ne 0) { throw "preflight build failed" }

$runner = Join-Path $BuildRoot "fugu-preflight\install\fugu-preflight\bin\fugu-preflight.bat"
if (-not (Test-Path -LiteralPath $runner)) { throw "preflight runner missing: $runner" }

$id = & $runner --manifest $Manifest --target $Target --print-deployment-id
$code = $LASTEXITCODE
if ($code -ne 0) { exit $code }
$id = ($id | Select-Object -Last 1).Trim()
if ($id -notmatch '^[0-9a-fA-F]{64}$') { throw "Invalid deployment id: $id" }
Write-Output $id
