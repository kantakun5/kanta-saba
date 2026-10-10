# Capture S0-S3 polish evidence (companion config, login reward logs, vault exclusive).
param(
  [string]$Target = "C:\Users\12100f\Desktop\26.2",
  [string]$EvidenceDir = ""
)

$ErrorActionPreference = "Stop"
$Root = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path
if (-not $EvidenceDir) {
  $EvidenceDir = Join-Path $Root "distribution\spikes\evidence\s0-s3-polish"
}
New-Item -ItemType Directory -Force -Path $EvidenceDir | Out-Null

$config = Join-Path $Target "plugins\FuguCore\config.yml"
$log = Join-Path $Target "logs\latest.log"
$cfgText = if (Test-Path $config) { Get-Content $config -Raw } else { "" }
$logText = if (Test-Path $log) { Get-Content $log -Raw } else { "" }

$companionDefault = $cfgText -match "companion-required:\s*false"
$loginEnabled = $cfgText -match "login-reward-enabled:\s*true"
$vaultExclusive = $cfgText -match "vault-exclusive:\s*true"
$loginLog = $logText -match "login-reward player="
$vaultReg = $logText -match "Registered FuguCore as Vault Economy"
$active = $logText -match "controller snapshot ACTIVE"

$payload = [ordered]@{
  capturedAt = (Get-Date).ToString("o")
  companionRequiredDefaultFalse = $companionDefault
  loginRewardEnabled = $loginEnabled
  vaultExclusive = $vaultExclusive
  loginRewardSeenInLog = [bool]$loginLog
  vaultRegisteredInLog = [bool]$vaultReg
  controllerActiveInLog = [bool]$active
  note = "companion-required=true vanilla kick is a manual smoke (set true, restart, join, restore false)"
}
$out = Join-Path $EvidenceDir "polish-snapshot.json"
($payload | ConvertTo-Json -Depth 5) | Set-Content -Path $out -Encoding utf8
Write-Host "Wrote $out"
$payload | ConvertTo-Json -Depth 5
