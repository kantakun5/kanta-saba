# Run PreflightVerifier against the real platform manifest + staged jars.
# The verifier is a Java entry point (dev.fugu.preflight.PreflightMain), not a PowerShell hash check.
param(
  [string]$Target = "C:\Users\12100f\Desktop\26.2",
  [string]$EvidenceDir = "",
  [string]$Manifest = "",
  [string]$ConfigPath = "",
  [string]$ExpectDeploymentId = "",
  [string]$ExpectClientContractId = "",
  [string]$ReleaseTarget = ""
)

$ErrorActionPreference = "Stop"
$Root = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path
if (-not $EvidenceDir) {
  $EvidenceDir = Join-Path $Root "distribution\spikes\evidence\s0-preflight"
}
New-Item -ItemType Directory -Force -Path $EvidenceDir | Out-Null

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

# Runtime identity comes from the canonical manifest. The client contract id still comes from
# the staged Core config. An explicit -ExpectDeploymentId overrides the computed value.
$configCandidates = @()
if ($ConfigPath) { $configCandidates += $ConfigPath }
$configCandidates += (Join-Path $Target "plugins\FuguCore\config.yml")
$configCandidates += (Join-Path $Root "fugu-core-plugin\src\main\resources\config.yml")
$configFile = $configCandidates | Where-Object { Test-Path -LiteralPath $_ } | Select-Object -First 1
if (-not $configFile) { throw "No FuguCore config.yml found for runtime identity" }
$configText = Get-Content -LiteralPath $configFile -Raw -Encoding UTF8
if (-not $ExpectClientContractId) {
  if ($configText -match '(?m)^\s*client-contract-id:\s*([^\r\n#]+)') {
    $ExpectClientContractId = $Matches[1].Trim().Trim('"').Trim("'")
  }
}
if (-not $ExpectClientContractId) { throw "client-contract-id is missing from $configFile" }
if (-not $ExpectDeploymentId) {
  $compute = Join-Path $PSScriptRoot "compute-deployment-id.ps1"
  if (-not (Test-Path -LiteralPath $compute)) { throw "Missing $compute" }
  $ExpectDeploymentId = (& $compute -Manifest $Manifest -Target $Target | Select-Object -Last 1).Trim()
}
if ($ExpectDeploymentId -notmatch '^[0-9a-fA-F]{64}$') {
  throw "deployment id must be canonical 64 hex (got $ExpectDeploymentId)"
}

Set-Location $Root
& .\gradlew.bat :fugu-preflight:test :fugu-preflight:installDist --no-daemon
if ($LASTEXITCODE -ne 0) { throw "preflight build/test failed" }

$runner = Join-Path $env:LOCALAPPDATA "Temp\fugu-build\fugu-preflight\install\fugu-preflight\bin\fugu-preflight.bat"
if (-not (Test-Path -LiteralPath $runner)) { throw "preflight runner missing: $runner" }

$out = Join-Path $EvidenceDir "preflight-local.json"
$runnerArgs = @(
  "--manifest", $Manifest,
  "--target", $Target,
  "--evidence", $out,
  "--expect-deployment-id", $ExpectDeploymentId,
  "--expect-client-contract-id", $ExpectClientContractId
)
if ($ReleaseTarget) { $runnerArgs += @("--release-target", $ReleaseTarget) }
& $runner @runnerArgs
$code = $LASTEXITCODE
Write-Host "Wrote $out (config=$configFile)"
if ($code -ne 0) { exit 1 }
