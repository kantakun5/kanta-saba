# Run PreflightVerifier against platform-s0-s3.json + local staged jars.
param(
  [string]$Target = "C:\Users\12100f\Desktop\26.2",
  [string]$EvidenceDir = ""
)

$ErrorActionPreference = "Stop"
$Root = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path
if (-not $EvidenceDir) {
  $EvidenceDir = Join-Path $Root "distribution\spikes\evidence\s0-preflight"
}
New-Item -ItemType Directory -Force -Path $EvidenceDir | Out-Null

$env:JAVA_HOME = "C:\fugu-work\tools\jdk-25"
if (-not (Test-Path "$env:JAVA_HOME\bin\java.exe")) {
  $env:JAVA_HOME = Join-Path $Root "tools\jdk-25"
}
$env:PATH = "$env:JAVA_HOME\bin;$env:PATH"
$env:GRADLE_USER_HOME = "C:\gradle-home-fugu"

Set-Location $Root
& .\gradlew.bat :fugu-preflight:jar --no-daemon
if ($LASTEXITCODE -ne 0) { throw "preflight jar failed" }

# Use a small Java main via gradle test or classpath invoke.
# Prefer dedicated runner class if present; else hash-check in PowerShell + call ArtifactHashVerifier via junit.

$paper = Join-Path $Target "paper.jar"
$vault = Join-Path $Target "plugins\VaultUnlocked-2.20.2.jar"
$core = Join-Path $Target "plugins\FuguCore.jar"
$manifest = Join-Path $Root "distribution\manifests\platform-s0-s3.json"

foreach ($p in @($paper, $vault, $core, $manifest)) {
  if (-not (Test-Path $p)) { throw "Missing $p" }
}

$checks = @()
function Add-Check($id, $ok, $detail) {
  $script:checks += [pscustomobject]@{ id = $id; ok = [bool]$ok; detail = $detail }
  if ($ok) { Write-Host "PASS $id" } else { Write-Host "FAIL $id — $detail" }
}

$paperHash = (Get-FileHash $paper -Algorithm SHA256).Hash.ToLower()
$vaultHash = (Get-FileHash $vault -Algorithm SHA256).Hash.ToLower()
$coreHash = (Get-FileHash $core -Algorithm SHA256).Hash.ToLower()
$manifestObj = Get-Content $manifest -Raw | ConvertFrom-Json

$expectedPaper = ($manifestObj.artifacts | Where-Object { $_.id -eq "paper-server" }).sha256
$expectedVault = ($manifestObj.artifacts | Where-Object { $_.id -eq "vault-unlocked" }).sha256
Add-Check "paper-sha" ($paperHash -eq $expectedPaper) "got=$paperHash expected=$expectedPaper"
Add-Check "vault-sha" ($vaultHash -eq $expectedVault) "got=$vaultHash expected=$expectedVault"
Add-Check "core-present" ($coreHash.Length -eq 64) "sha=$coreHash"

& .\gradlew.bat :fugu-preflight:test --tests dev.fugu.preflight.PreflightVerifierTest --no-daemon
Add-Check "preflight-unit" ($LASTEXITCODE -eq 0) "PreflightVerifierTest"

$payload = [ordered]@{
  capturedAt = (Get-Date).ToString("o")
  paperSha256 = $paperHash
  vaultSha256 = $vaultHash
  fuguCoreSha256 = $coreHash
  checks = $checks
  passed = -not ($checks | Where-Object { -not $_.ok })
}
$out = Join-Path $EvidenceDir "preflight-local.json"
($payload | ConvertTo-Json -Depth 6) | Set-Content -Path $out -Encoding utf8
Write-Host "Wrote $out"
if (-not $payload.passed) { exit 1 }
