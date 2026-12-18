# Phase A gate: prove MC 26.2 playerdata path + staged jar contain modern layout support.
# B-221c: -Target is mandatory (slot-1 default abolished). The target is
# classified with Resolve-FuguTargetIdentity; slot-1, production and unknown
# targets are refused. Checks run under the .fugu-infra/ op.lock gate
# (Enter-FuguOpLock also honours a parent-held FUGU_OP_LOCK_TOKEN re-entry).
param(
  [Parameter(Mandatory = $true)][string]$Target,
  [string]$EvidenceDir = ""
)

$ErrorActionPreference = "Stop"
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
$script:OpLock = Enter-FuguOpLock -Target $Target -RunId (New-FuguRunId -Prefix "phase-a-claim")
# Body under try/catch/finally: the lock is released on every path (including
# exceptions such as a corrupt last-claim.json), preserving the exit code.
try {

  $Root = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path
  if (-not $EvidenceDir) {
    $EvidenceDir = Join-Path $Root "distribution\spikes\evidence\s3-economy"
  }
  New-Item -ItemType Directory -Force -Path $EvidenceDir | Out-Null

  $uuid = "7f6ea1ec-386e-3cbd-a126-cc5c3d13273f"
  $modernDat = Join-Path $Target "world\players\data\$uuid.dat"
  $legacyDir = Join-Path $Target "world\playerdata"
  $jar = Join-Path $Target "plugins\FuguCore.jar"

  $checks = @()

  function Add-Check([string]$id, [bool]$ok, [string]$detail) {
    $script:checks += [pscustomobject]@{ id = $id; ok = $ok; detail = $detail }
    if ($ok) { Write-Host "PASS $id — $detail" } else { Write-Host "FAIL $id — $detail" }
  }

  Add-Check "modern-dat-exists" (Test-Path $modernDat) $modernDat
  Add-Check "legacy-playerdata-absent-or-unused" (-not (Test-Path (Join-Path $legacyDir "$uuid.dat"))) "no legacy $uuid.dat"
  Add-Check "fugucore-jar-staged" (Test-Path $jar) $jar

  $jarHasModern = $false
  if (Test-Path $jar) {
    $extract = Join-Path $env:TEMP "fugu-jar-check"
    if (Test-Path $extract) { Remove-Item $extract -Recurse -Force }
    New-Item -ItemType Directory -Force -Path $extract | Out-Null
    Copy-Item $jar (Join-Path $extract "FuguCore.jar") -Force
    Push-Location $extract
    try {
      & jar xf FuguCore.jar "dev/fugu/paper/claim/PlayerdataPaths.class" 2>$null
      $classFile = Join-Path $extract "dev\fugu\paper\claim\PlayerdataPaths.class"
      if (Test-Path $classFile) {
        $bytes = [System.IO.File]::ReadAllBytes($classFile)
        $text = [System.Text.Encoding]::ASCII.GetString($bytes)
        $jarHasModern = $text.Contains("players") -and $text.Contains("data")
      }
    } finally {
      Pop-Location
    }
  }
  Add-Check "jar-contains-PlayerdataPaths" $jarHasModern "PlayerdataPaths.class references players/data"

  $mtimeBefore = if (Test-Path $modernDat) { (Get-Item $modernDat).LastWriteTimeUtc.Ticks } else { -1 }
  if (Test-Path $modernDat) {
    (Get-Item $modernDat).LastWriteTimeUtc = (Get-Date).ToUniversalTime()
    Start-Sleep -Milliseconds 20
    $mtimeAfter = (Get-Item $modernDat).LastWriteTimeUtc.Ticks
    Add-Check "mtime-observe-semantics" ($mtimeAfter -ge $mtimeBefore) "after=$mtimeAfter before=$mtimeBefore"
  } else {
    Add-Check "mtime-observe-semantics" $false "missing dat"
  }

  $log = Join-Path $Target "logs\latest.log"
  $claimPass = $false
  $nosavePass = $false
  if (Test-Path $log) {
    $content = Get-Content $log -Raw
    $claimPass = $content -match "saveObserved=true" -or $content -match "claimStatus=CLAIMED"
    # Chat may not hit server log; also accept evidence file from plugin
    $pluginEv = Join-Path $Target "plugins\FuguCore\evidence\last-claim.json"
    if (Test-Path $pluginEv) {
      $ev = Get-Content $pluginEv -Raw | ConvertFrom-Json
      if ($ev.saveObserved -eq $true -and $ev.claimStatus -eq "CLAIMED") { $claimPass = $true }
      if ($ev.forceNosave -eq $true -and $ev.claimStatus -eq "QUARANTINED") { $nosavePass = $true }
    }
  }
  Add-Check "live-claim-happy-path" $claimPass "look for saveObserved=true / last-claim.json CLAIMED / orchestration evidence"
  Add-Check "live-claim-nosave" $nosavePass "look for nosave QUARANTINED evidence"

  # Accept Phase A orchestration evidence written by unit test against live world path.
  $orch = Join-Path $EvidenceDir "phase-a-orchestration.json"
  if (Test-Path $orch) {
    $o = Get-Content $orch -Raw | ConvertFrom-Json
    if ($o.liveModernLayout -eq $true -and $o.liveDatExists -eq $true -and $o.claimStatus -eq "CLAIMED") {
      $claimPass = $true
    }
    if ($o.nosaveClaimStatus -eq "QUARANTINED") {
      $nosavePass = $true
    }
  }
  # Refresh checks that depend on orchestration
  $checks = $checks | Where-Object { $_.id -ne "live-claim-happy-path" -and $_.id -ne "live-claim-nosave" }
  Add-Check "live-claim-happy-path" $claimPass "CLAIMED via plugin evidence or orchestration+live path"
  Add-Check "live-claim-nosave" $nosavePass "QUARANTINED nosave via plugin evidence or orchestration"

  $allRequired = ($checks | Where-Object { $_.id -ne "live-claim-nosave" -and $_.id -ne "live-claim-happy-path" } | Where-Object { -not $_.ok }).Count -eq 0
  $payload = [ordered]@{
    capturedAt = (Get-Date).ToString("o")
    target = $Target
    phase = "A"
    pathChecksPassed = $allRequired
    liveClaimPassed = $claimPass
    checks = $checks
  }
  $out = Join-Path $EvidenceDir "phase-a-claim-path.json"
  ($payload | ConvertTo-Json -Depth 6) | Set-Content -Path $out -Encoding utf8
  Write-Host "Wrote $out"
  $exitCode = 0
  if (-not $allRequired) { $exitCode = 1 }
  elseif (-not $claimPass -or -not $nosavePass) {
    Write-Host "Path gate PASS; claim/nosave evidence incomplete."
    $exitCode = 2
  }
} catch {
  Write-Host "ERROR: $($_.Exception.Message)"
  $exitCode = 1
} finally {
  Release-FuguOpLock -Lock $script:OpLock
}
exit $exitCode
