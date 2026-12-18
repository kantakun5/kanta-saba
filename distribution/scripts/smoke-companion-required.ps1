# Companion-required toggle helper (B-200: configuration-phase hello wired; default is companion-required=true)
# Usage:
#   1) Stop the server
#   2) powershell -File ...\smoke-companion-required.ps1 -Target <verify-dir> -Enable
#   3) Start server: vanilla client is kicked with "[Fugu Companion required: MISSING_MOD]" before world join,
#      while FuguCompanion Fabric client passes configuration-phase hello ("CONFIGURE accept")
#   4) To disable temporarily on verify slot: -Restore
#
# B-221c: -Target is mandatory. The slot-1 default is abolished; the target is
# classified with Resolve-FuguTargetIdentity and slot-1/production/unknown
# targets are refused. The write runs under the .fugu-infra/ op.lock gate
# (Enter-FuguOpLock also honours a parent-held FUGU_OP_LOCK_TOKEN re-entry).

param(
  [Parameter(Mandatory = $true)][string]$Target,
  [switch]$Enable,
  [switch]$Restore
)

$ErrorActionPreference = "Stop"
if ($Enable -eq $Restore) {
  throw "Specify exactly one of -Enable or -Restore"
}

$InfraCommon = Join-Path $PSScriptRoot "lib\infra-common.ps1"
if (-not (Test-Path -LiteralPath $InfraCommon)) { throw "REFUSAL: infra-common.ps1 not found; .fugu-infra gate unavailable" }
. $InfraCommon

$identity = Resolve-FuguTargetIdentity -Target $Target
Assert-FuguTargetAllowed -Identity $identity
$Target = $identity.canonicalPath
Assert-FuguMaintenanceFlagAbsent -Target $Target
$maintState = Get-FuguMaintenanceLockState -Target $Target
if ($maintState.corrupt) { throw "REFUSAL: maintenance lock is corrupt" }
if ($maintState.exists -and ([string]$maintState.state -ne "CLEAR")) { throw "REFUSAL: maintenance lock is not CLEAR (state=$($maintState.state))" }

$script:OpLock = Enter-FuguOpLock -Target $Target -RunId (New-FuguRunId -Prefix "smoke-companion")
$config = Join-Path $Target "plugins\FuguCore\config.yml"
try {
  if (-not (Test-Path $config)) { throw "Missing $config" }

  $text = Get-Content $config -Raw
  $utf8NoBom = New-Object System.Text.UTF8Encoding $false
  if ($Enable) {
    if ($text -notmatch "companion-required:\s*") {
      throw "companion-required key missing in config.yml"
    }
    $text = [regex]::Replace($text, "companion-required:\s*\w+", "companion-required: true")
    [System.IO.File]::WriteAllText($config, $text, $utf8NoBom)
    Write-Host "SET companion-required=true - restart server, vanilla join should be kicked, then run -Restore"
  } else {
    $text = [regex]::Replace($text, "companion-required:\s*\w+", "companion-required: false")
    [System.IO.File]::WriteAllText($config, $text, $utf8NoBom)
    Write-Host "RESTORED companion-required=false - restart and confirm join works"
  }
} finally {
  Release-FuguOpLock -Lock $script:OpLock
}
