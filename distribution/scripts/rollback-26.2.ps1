# Safely roll back Fugu plugins, traders.yml, and desired-state.json from a pre-stage backup.
# B-221 Wave2 (W2-C): same exclusion + stopped-check + Step 0-4 contract as stage.
# Never touches player DBs (fugu-core.db contents), playerdata, bags.yml, secrets, or ai-worker.
# Interruption after Step 1 leaves maintenance IN_PROGRESS_ROLLBACK (persistent closure);
# a different run must never take over an unfinished frame.
param(
  [Parameter(Mandatory=$true)][string]$Target,
  [string]$BackupDir = "",
  [switch]$AllowProduction,
  [switch]$DryRun,
  [string]$BackupRoot = "",
  [string]$RunId = "",
  [switch]$InitializeInfraState
)

$ErrorActionPreference = "Stop"
. (Join-Path $PSScriptRoot "lib\infra-common.ps1")

if (-not [string]::IsNullOrWhiteSpace($Target)) {
  $Target = [System.IO.Path]::GetFullPath($ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($Target))
}
if (-not [string]::IsNullOrWhiteSpace($BackupDir)) {
  $BackupDir = [System.IO.Path]::GetFullPath($ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($BackupDir))
}

# Do not rely on a Japanese string literal here: Windows PowerShell 5.1 reads a BOM-less
# UTF-8 script as ANSI. "26.2 - " catches the production folder name; the byte check also
# catches the UTF-8 bytes of the Japanese copy suffix.
function Test-ProductionPath([string]$PathText) {
  $resolved = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($PathText)
  $full = [System.IO.Path]::GetFullPath($resolved)
  foreach ($piece in @($PathText, $full) + @($full -split "[\\/]")) {
    if ([string]::IsNullOrEmpty($piece)) { continue }
    if ($piece.StartsWith("26.2 - ")) { return $true }
  }
  $bytes = [System.Text.Encoding]::UTF8.GetBytes($full)
  $needle = [byte[]](0xE3, 0x82, 0xB3, 0xE3, 0x83, 0x94, 0xE3, 0x83, 0xBC)
  for ($i = 0; $i -le $bytes.Length - $needle.Length; $i++) {
    $match = $true
    for ($j = 0; $j -lt $needle.Length; $j++) {
      if ($bytes[$i + $j] -ne $needle[$j]) { $match = $false; break }
    }
    if ($match) { return $true }
  }
  return $false
}

function Test-AllowedRollbackRelPath([string]$RelPath) {
  if ([string]::IsNullOrWhiteSpace($RelPath)) { return $false }
  if ($RelPath.Contains([string][char]0) -or $RelPath.Contains("\") -or $RelPath.Contains(":")) { return $false }
  if ($RelPath -match '[\x00-\x1F\x7F]') { return $false }
  if ([System.IO.Path]::IsPathRooted($RelPath)) { return $false }
  $parts = $RelPath -split '/'
  foreach ($p in $parts) {
    if ([string]::IsNullOrEmpty($p) -or $p -eq "." -or $p -eq "..") { return $false }
    if ($p.EndsWith(".") -or $p.EndsWith(" ")) { return $false }
  }
  if ($RelPath -match '^plugins/Fugu[A-Za-z0-9._-]*\.jar$') {
    if ($RelPath.Contains("..")) { return $false }
    return $true
  }
  if ($RelPath -eq 'controller/desired-state.json') { return $true }
  if ($RelPath -eq 'plugins/FuguVillagerBridge/traders.yml') { return $true }
  return $false
}

function Test-PathUnderRoot([string]$RootPath, [string]$ChildPath) {
  $rootFull = [System.IO.Path]::GetFullPath($RootPath).TrimEnd('\', '/') + "\"
  $childFull = [System.IO.Path]::GetFullPath($ChildPath)
  return $childFull.StartsWith($rootFull, [System.StringComparison]::OrdinalIgnoreCase)
}

function Test-RollbackRemovedRelSafe([string]$RelPath) {
  # Prior change-set `created` entries eligible for rollback removal (moved to
  # quarantine/<runId>/, never hard-deleted). Control paths, DBs, playerdata,
  # bags and secrets are never eligible; anything doubtful stays put.
  if ([string]::IsNullOrWhiteSpace($RelPath)) { return $false }
  $rel = $RelPath.Replace('\', '/')
  if ($rel.StartsWith('/') -or $rel.Contains(':') -or ($rel -match '[\x00-\x1F\x7F]')) { return $false }
  foreach ($seg in ($rel -split '/')) {
    if ([string]::IsNullOrEmpty($seg) -or $seg -eq "." -or $seg -eq "..") { return $false }
    if ($seg.EndsWith(".") -or $seg.EndsWith(" ")) { return $false }
  }
  if (Test-FuguRelPathHasControlSegment -RelPath $rel) { return $false }
  $lower = $rel.ToLowerInvariant()
  if ($lower -eq "server.properties") { return $false }
  if ($lower -like "*.db" -or $lower -like "*-wal" -or $lower -like "*-shm" -or $lower -like "*-journal") { return $false }
  if ($lower -like "*/playerdata/*" -or $lower -eq "plugins/fugubags/bags.yml") { return $false }
  if ($lower -like "*.secret" -or $lower -like "secrets/*" -or $lower -like "*api-key*txt" -or $lower -like "*shared-secret*") { return $false }
  if ($lower -like "controller/*") { return $false }
  if ($lower -like ".fugu-infra/*") { return $false }
  return $true
}

function Mask-RollbackPreservedServerProperties {
  param([Parameter(Mandatory=$true)][string]$PreservedPath)
  # Same evidence masking as stage: Paper management credentials in the
  # PRESERVED copy are replaced with the resupply placeholder key-wise.
  # The live target file is never touched. Values are never logged.
  if (-not (Test-Path -LiteralPath $PreservedPath -PathType Leaf)) { return }
  $text = [System.IO.File]::ReadAllText($PreservedPath, [System.Text.Encoding]::UTF8)
  $masked = [regex]::Replace($text, '(?m)^([ \t]*(?:management-server-secret|management-server-tls-keystore-password)[ \t]*=)[^\r\n]*', '$1__RESUPPLY_REQUIRED__')
  if ($masked -cne $text) {
    [System.IO.File]::WriteAllText($PreservedPath, $masked, (New-Object System.Text.UTF8Encoding $false))
  }
}

if ((Test-ProductionPath $Target) -and (-not $AllowProduction)) {
  throw "REFUSAL: Target '$Target' looks like production. Pass -AllowProduction to roll back production."
}
if (-not (Test-Path -LiteralPath $Target -PathType Container)) {
  throw "Missing target directory: $Target"
}
$identity = Resolve-FuguTargetIdentity -Target $Target
if ($identity.targetClass -eq "VERIFY_SLOT_1_PROTECTED") {
  throw "SLOT1_REFUSED: VERIFY_SLOT_1_PROTECTED target is never rolled back by B-221 tooling"
}
if ($identity.targetClass -eq "UNKNOWN_REFUSED") {
  throw "TARGET_REFUSED: target class UNKNOWN_REFUSED is not an infra target"
}
if ($identity.targetClass -eq "PRODUCTION_PROTECTED" -and -not $AllowProduction) {
  throw "REFUSAL: Target '$Target' is production. Pass -AllowProduction to roll back production."
}
$targetCanonical = $identity.canonicalPath

if ([string]::IsNullOrWhiteSpace($BackupDir)) {
  $backupsRoot = Join-Path $targetCanonical "plugin-backups"
  if (-not (Test-Path -LiteralPath $backupsRoot -PathType Container)) {
    throw "Missing backup root directory: $backupsRoot"
  }
  $latest = Get-ChildItem -LiteralPath $backupsRoot -Directory -Filter "stage-*" |
    Sort-Object Name -Descending | Select-Object -First 1
  if (-not $latest) {
    throw "No stage-* backup directories found under $backupsRoot"
  }
  $BackupDir = [System.IO.Path]::GetFullPath($latest.FullName)
}
if (-not (Test-Path -LiteralPath $BackupDir -PathType Container)) {
  throw "Missing backup directory: $BackupDir"
}

$manifestPath = Join-Path $BackupDir "manifest.json"
if (-not (Test-Path -LiteralPath $manifestPath -PathType Leaf)) {
  throw "Missing backup manifest: $manifestPath"
}
$manifestSha = Get-FuguSha256HexOfFile -Path $manifestPath
$manifest = ([System.IO.File]::ReadAllText($manifestPath, [System.Text.Encoding]::UTF8)) | ConvertFrom-Json
if ($null -eq $manifest -or $null -eq $manifest.files) {
  throw "Invalid backup manifest (missing files array): $manifestPath"
}
$manifestEntries = @($manifest.files)
if ($manifestEntries.Count -eq 0) {
  throw "REFUSAL: Backup manifest has empty files list: $manifestPath"
}

$verifiedFiles = @()
$desiredEntry = $null
foreach ($entry in $manifestEntries) {
  $rel = ([string]$entry.relPath).Trim()
  if (-not (Test-AllowedRollbackRelPath $rel)) {
    throw "REFUSAL: Disallowed relPath in backup manifest: '$rel'"
  }
  $expectedHash = ([string]$entry.sha256).Trim().ToLowerInvariant()
  if ($expectedHash -notmatch '^[0-9a-f]{64}$') {
    throw "REFUSAL: Invalid sha256 in manifest for '$rel': '$expectedHash'"
  }
  $srcPath = [System.IO.Path]::GetFullPath((Join-Path $BackupDir ($rel.Replace('/', '\'))))
  if (-not (Test-PathUnderRoot $BackupDir $srcPath)) {
    throw "REFUSAL: Source path escapes backup root for '$rel': $srcPath"
  }
  if (-not (Test-Path -LiteralPath $srcPath -PathType Leaf)) {
    throw "REFUSAL: Missing backup file for '$rel': $srcPath"
  }
  $item = Get-Item -LiteralPath $srcPath
  if ($entry.PSObject.Properties['size'] -and $null -ne $entry.size) {
    if ([long]$item.Length -ne [long]$entry.size) {
      throw "REFUSAL: Size mismatch for '$rel': actual=$($item.Length) expected=$($entry.size)"
    }
  }
  $actualHash = (Get-FileHash -LiteralPath $srcPath -Algorithm SHA256).Hash.ToLowerInvariant()
  if ($actualHash -ne $expectedHash) {
    throw "REFUSAL: SHA-256 mismatch for '$rel': actual=$actualHash expected=$expectedHash"
  }
  $dstPath = [System.IO.Path]::GetFullPath((Join-Path $targetCanonical ($rel.Replace('/', '\'))))
  if (-not (Test-PathUnderRoot $targetCanonical $dstPath)) {
    throw "REFUSAL: Destination path escapes target root for '$rel': $dstPath"
  }
  $record = [pscustomobject]@{
    relPath = $rel
    srcPath = $srcPath
    dstPath = $dstPath
    sha256  = $actualHash
    size    = [long]$item.Length
  }
  if ($rel -eq 'controller/desired-state.json') {
    $desiredEntry = $record
  } else {
    $verifiedFiles += $record
  }
}

$bakDepId = $null
$bakState = "ACTIVE"
[Nullable[long]]$bakEpoch = $null
if ($null -ne $desiredEntry) {
  $desiredRaw = [System.IO.File]::ReadAllText($desiredEntry.srcPath, [System.Text.Encoding]::UTF8)
  $desiredObj = $desiredRaw | ConvertFrom-Json
  if ($null -eq $desiredObj -or [string]::IsNullOrWhiteSpace([string]$desiredObj.deploymentId)) {
    throw "REFUSAL: Backup desired-state.json missing deploymentId"
  }
  $bakDepId = ([string]$desiredObj.deploymentId).Trim()
  if ($bakDepId -notmatch '^[0-9a-fA-F]{64}$') {
    throw "REFUSAL: Backup desired-state.json has invalid deploymentId: $bakDepId"
  }
  $bakDepId = $bakDepId.ToLowerInvariant()
  if ($desiredObj.PSObject.Properties['desiredState'] -and -not [string]::IsNullOrWhiteSpace([string]$desiredObj.desiredState)) {
    $candState = ([string]$desiredObj.desiredState).Trim()
    if ($candState -eq "ACTIVE" -or $candState -eq "MAINTENANCE") {
      $bakState = $candState
    } else {
      throw "REFUSAL: Backup desired-state.json has invalid desiredState: $candState"
    }
  }
  if ($desiredObj.PSObject.Properties['controlEpoch'] -and $null -ne $desiredObj.controlEpoch) {
    try { $bakEpoch = [long]$desiredObj.controlEpoch } catch { $bakEpoch = $null }
  }
}

Write-Host "VERIFY-OK backup=$BackupDir files=$($verifiedFiles.Count) hasDesired=$($null -ne $desiredEntry)"
if ($DryRun) {
  Write-Host "DRY-RUN: no target files modified (Step 0-4 skipped)."
  foreach ($f in $verifiedFiles) {
    Write-Host "  restore $($f.relPath) ($($f.size) bytes, sha256=$($f.sha256))"
  }
  if ($null -ne $desiredEntry) {
    Write-Host "  apply desired-state via controller-set-desired.ps1 Step 3 (deploymentId=$bakDepId, reserved epoch, then Step 4 opens)"
  }
  exit 0
}

# ---- Infra Step 0-4 (locks -> stopped -> init -> reserve/preserve -> maintenance
# -> placement/quarantine -> controller Step 3 -> Step 4 open). ----
$pathsBoot = Get-FuguInfraPaths -Target $targetCanonical -InstanceId $identity.instanceId
$bootRead = Read-FuguJsonSafe -Path $pathsBoot.bootstrap
$backupCanonical = ""
if (-not [string]::IsNullOrWhiteSpace($BackupRoot)) {
  $backupCanonical = ConvertTo-FuguCanonicalPathText -PathText $BackupRoot
  if ($bootRead.parseOk -and -not [string]::IsNullOrWhiteSpace([string]$bootRead.object.backupRoot)) {
    $bootCanonical = ConvertTo-FuguCanonicalPathText -PathText ([string]$bootRead.object.backupRoot)
    if ($bootCanonical.Replace('\', '/').TrimEnd('/').ToLowerInvariant() -cne $backupCanonical.Replace('\', '/').TrimEnd('/').ToLowerInvariant()) {
      throw "BACKUP_ROOT_MISMATCH: -BackupRoot differs from instance-bootstrap.json.backupRoot"
    }
  }
} elseif ($bootRead.parseOk -and -not [string]::IsNullOrWhiteSpace([string]$bootRead.object.backupRoot)) {
  $backupCanonical = ConvertTo-FuguCanonicalPathText -PathText ([string]$bootRead.object.backupRoot)
}
if ([string]::IsNullOrWhiteSpace($backupCanonical)) {
  throw "BACKUP_ROOT_REQUIRED: pass -BackupRoot <path> (external infra state root) or initialize infra state first"
}
$backupIdentity = Resolve-FuguTargetIdentity -Target $backupCanonical
$targetNorm = $identity.normalizedRealPath.TrimEnd('/').ToLowerInvariant()
$backupNorm = $backupIdentity.normalizedRealPath.TrimEnd('/').ToLowerInvariant()
if ($backupNorm -eq $targetNorm -or $backupNorm.StartsWith($targetNorm + "/") -or $targetNorm.StartsWith($backupNorm + "/")) {
  throw "BACKUP_ROOT_OVERLAP: backup root must not overlap the target"
}
if ([string]::IsNullOrWhiteSpace($RunId)) { $RunId = New-FuguRunId -Prefix "rollback" }
Assert-FuguRunIdValid -Value $RunId
$paths = Get-FuguInfraPaths -Target $targetCanonical -BackupRoot $backupCanonical -InstanceId $identity.instanceId
$setDesired = Join-Path $PSScriptRoot "controller-set-desired.ps1"
if (-not (Test-Path -LiteralPath $setDesired -PathType Leaf)) {
  throw "Missing $setDesired"
}

$opLock = $null
$hwmLock = $null
$step1Done = $false
try {
  $opLock = Enter-FuguOpLock -Target $targetCanonical -RunId $RunId
  $hwmLock = Enter-FuguHwmLock -BackupRoot $backupCanonical -InstanceId $identity.instanceId -RunId $RunId
  try { $null = Assert-FuguTargetServerStopped -Target $targetCanonical } catch { throw "COLD_STOP_REQUIRED: $($_.Exception.Message)" }
  $null = Assert-FuguOsExclusionEvidence -Target $targetCanonical -RunId $RunId
  Assert-FuguMaintenanceFlagAbsent -Target $targetCanonical
  $inspect = Inspect-FuguInfraState -Target $targetCanonical -BackupRoot $backupCanonical
  $maint = Get-FuguMaintenanceLockState -Target $targetCanonical
  if ($maint.corrupt) { throw "DIRTY_ABORTED_REFUSED: maintenance lock is corrupt" }
  $continuation = $false
  $alreadyCommitted = $false
  [Nullable[long]]$reservedEpoch = $null
  $preState = $null
  $preservedRunDir = Join-Path $paths.preservedRoot $RunId
  if (([string]$maint.state).StartsWith("IN_PROGRESS")) {
    if ([string]$maint.state -eq "IN_PROGRESS_ROLLBACK" -and [string]$maint.runId -eq $RunId) {
      $prePath = Join-Path $preservedRunDir "pre-state.json"
      $preRead = Read-FuguJsonSafe -Path $prePath
      if (-not $preRead.parseOk) { throw "CONTINUATION_PRESTATE_MISSING: preserved pre-state for this run is missing or corrupt" }
      if ([string]$preRead.object.instanceId -cne $identity.instanceId -or [string]$preRead.object.runId -cne $RunId) {
        throw "CONTINUATION_PRESTATE_MISMATCH: preserved pre-state does not bind this run"
      }
      $preState = $preRead.object
      $hwmRead0 = Read-FuguJsonSafe -Path $paths.hwm
      if (-not $hwmRead0.parseOk) { throw "STEP2_CONTINUATION_STATE_INVALID: HWM unreadable" }
      if ([string]$hwmRead0.object.state -eq "RESERVED" -and [string]$hwmRead0.object.reservedRunId -eq $RunId) {
        $reservedEpoch = [long]$hwmRead0.object.reservedEpoch
      } elseif ([string]$hwmRead0.object.state -eq "COMMITTED" -and [string]$hwmRead0.object.lastCommittedRunId -eq $RunId) {
        $alreadyCommitted = $true
        $reservedEpoch = [long]$hwmRead0.object.committedEpoch
      } else {
        throw "STEP2_CONTINUATION_STATE_INVALID: HWM does not bind this run"
      }
      if ($preState.PSObject.Properties['reservedControlEpoch'] -and $null -ne $preState.reservedControlEpoch -and [long]$preState.reservedControlEpoch -ne [long]$reservedEpoch) {
        throw "CONTINUATION_EPOCH_MISMATCH: preserved reserved epoch differs from HWM"
      }
      $continuation = $true
    } else {
      throw "STEP2_NEW_RUN_REFUSED (DIRTY_ABORTED): maintenance is $($maint.state) by run $($maint.runId); a new Step 0 must not start over an unfinished frame"
    }
  }
  # Plan deployment: backup desired-state wins; otherwise keep the current one.
  $planDepId = $bakDepId
  if (-not $planDepId) {
    $curDesired = Read-FuguJsonSafe -Path $paths.desiredState
    if ($curDesired.parseOk -and $curDesired.object.PSObject.Properties['deploymentId']) {
      $planDepId = ([string]$curDesired.object.deploymentId).Trim().ToLowerInvariant()
    }
  }
  if (-not $planDepId -or $planDepId -notmatch '^[0-9a-f]{64}$') {
    throw "PLAN_DEPLOYMENT_MISSING: neither backup nor current desired-state.json carries a deploymentId"
  }
  if (-not $continuation) {
    $cls = [string]$inspect.classification
    if ($cls -eq "FRESH_INIT") {
      $floor = 0
      if ($null -ne $bakEpoch) { $floor = [long]$bakEpoch }
      $null = Initialize-FuguInfraState -Target $targetCanonical -BackupRoot $backupCanonical -RunId $RunId -ArchiveFloorEpoch $floor
      $inspect = Inspect-FuguInfraState -Target $targetCanonical -BackupRoot $backupCanonical
    } elseif ($cls -eq "LEGACY_ADOPT_CANDIDATE") {
      if (-not $InitializeInfraState) { throw "LEGACY_ADOPT_REQUIRED: -InitializeInfraState is required to adopt this target" }
      $null = Initialize-FuguInfraState -Target $targetCanonical -BackupRoot $backupCanonical -RunId $RunId -InitializeInfraState
      $inspect = Inspect-FuguInfraState -Target $targetCanonical -BackupRoot $backupCanonical
    } elseif ($cls -eq "MANAGED") {
      # Established managed target; bootstrap binding was resolved above.
    } elseif ($cls -eq "HWM_RECOVERY") {
      throw "HWM_RECOVERY_REQUIRED: external HWM is missing; reconstruct via the separate recovery subject before rollback"
    } else {
      throw "DIRTY_ABORTED_REFUSED: classification is $cls"
    }
    # Step 0: independent reservation + HWM RESERVED, then preserved pre-state.
    $reserveArgs = @{ Target = $targetCanonical; BackupRoot = $backupCanonical; RunId = $RunId }
    if ($null -ne $bakEpoch) { $reserveArgs["ArchiveManifestEpoch"] = [long]$bakEpoch }
    $reserve = Reserve-FuguControlEpoch @reserveArgs
    $reservedEpoch = [long]$reserve.reservedControlEpoch
    New-Item -ItemType Directory -Force -Path $preservedRunDir | Out-Null
    $configHashes = [ordered]@{}
    foreach ($relCfg in @("server.properties", "plugins/FuguCore/config.yml", "plugins/DiscordSRV/config.yml")) {
      $cfgAbs = Join-Path $targetCanonical ($relCfg.Replace('/', '\'))
      if (Test-Path -LiteralPath $cfgAbs -PathType Leaf) {
        $destCfg = Join-Path $preservedRunDir (Join-Path "files" ($relCfg.Replace('/', '\')))
        $null = Copy-FuguFileWithInlineMasking -Source $cfgAbs -Dest $destCfg -RelPath $relCfg
        if ($relCfg -eq "server.properties") {
          Mask-RollbackPreservedServerProperties -PreservedPath $destCfg
        }
        $configHashes[$relCfg] = (Get-FuguSha256HexOfFile -Path $destCfg)
      }
    }
    foreach ($relState in @("controller/desired-state.json", ".fugu-infra/generation-state.json")) {
      $srcState = Join-Path $targetCanonical ($relState.Replace('/', '\'))
      if (Test-Path -LiteralPath $srcState -PathType Leaf) {
        $destState = Join-Path $preservedRunDir (Join-Path "files" ($relState.Replace('/', '\')))
        $parentState = Split-Path -Parent $destState
        New-Item -ItemType Directory -Force -Path $parentState | Out-Null
        [System.IO.File]::WriteAllBytes($destState, [System.IO.File]::ReadAllBytes($srcState))
      }
    }
    $desiredBefore = Read-FuguJsonSafe -Path $paths.desiredState
    $genBefore = Read-FuguJsonSafe -Path $paths.generationState
    $priorChangeSetSha = $null
    if (Test-Path -LiteralPath $paths.changeSet -PathType Leaf) {
      Assert-FuguNoReparsePoint -Path $paths.changeSet -StopPath $targetCanonical
      $priorBytes = [System.IO.File]::ReadAllBytes($paths.changeSet)
      $priorChangeSetSha = Get-FuguSha256HexOfBytes -Bytes $priorBytes
      Assert-FuguNoReparsePoint -Path $preservedRunDir -StopPath $backupCanonical
      [System.IO.File]::WriteAllBytes((Join-Path $preservedRunDir "prior-change-set.json"), $priorBytes)
    }
    $preState = [pscustomobject][ordered]@{
      schemaVersion = 1; runId = $RunId; instanceId = $identity.instanceId; targetClass = $identity.targetClass
      preservedAtUtc = (Get-FuguUtcNowText); reservedControlEpoch = [long]$reservedEpoch; preMaxEpoch = [long]$reserve.sourceMaxEpoch
      sources = [pscustomobject][ordered]@{ dbEpoch = $reserve.sources.dbEpoch; jsonEpoch = $reserve.sources.jsonEpoch; hwmCommittedEpoch = $reserve.sources.hwmCommittedEpoch; hwmReservedEpoch = $reserve.sources.hwmReservedEpoch; independentMaxEpoch = $reserve.sources.independentMaxEpoch; preservedMaxEpoch = $reserve.sources.preservedMaxEpoch; manifestMaxEpoch = $reserve.sources.manifestMaxEpoch; ledgerMaxEpoch = $reserve.sources.ledgerMaxEpoch }
      deploymentIdBefore = $(if ($desiredBefore.parseOk) { [string]$desiredBefore.object.deploymentId } else { $null })
      generationIdBefore = $(if ($genBefore.parseOk -and $genBefore.object.PSObject.Properties['generationId']) { [string]$genBefore.object.generationId } else { $null })
      maskedConfigSha256 = $configHashes
      priorChangeSetSha256 = $priorChangeSetSha
      backupDir = $BackupDir; backupManifestSha256 = $manifestSha; plannedDeploymentId = $planDepId
    }
    Write-FuguJsonCreateNew -Path (Join-Path $preservedRunDir "pre-state.json") -Object $preState
  }
  # Step 1: maintenance lock + desired MAINTENANCE at the current epoch/deployment.
  $null = Set-FuguMaintenanceLockState -Target $targetCanonical -State IN_PROGRESS_ROLLBACK -RunId $RunId
  $step1Done = $true
  $desiredNow = Read-FuguJsonSafe -Path $paths.desiredState
  if ($desiredNow.exists) {
    $null = Set-FuguMaintenanceDesiredState -Target $targetCanonical -DesiredState MAINTENANCE
  } else {
    $initEpoch = 0
    if ($preState.PSObject.Properties['preMaxEpoch'] -and $null -ne $preState.preMaxEpoch) { $initEpoch = [long]$preState.preMaxEpoch }
    $null = Set-FuguMaintenanceDesiredState -Target $targetCanonical -DesiredState MAINTENANCE -InitialDeploymentId $planDepId -InitialEpoch $initEpoch
  }
  try { $null = Assert-FuguTargetServerStopped -Target $targetCanonical } catch { throw "COLD_STOP_REQUIRED: $($_.Exception.Message)" }
  $null = Assert-FuguOsExclusionEvidence -Target $targetCanonical -RunId $RunId
  # Change-set: placement set + prior-created removal set (ownership proved).
  $placementRels = @()
  foreach ($f in $verifiedFiles) { $placementRels += [string]$f.relPath }
  if ($null -ne $desiredEntry) { $placementRels += "controller/desired-state.json" }
  $placementSet = @{}
  foreach ($r in $placementRels) { $placementSet[$r] = $true }
  $removedRels = @()
  $priorChangeRead = $null
  $priorChangePath = Join-Path $preservedRunDir "prior-change-set.json"
  if (Test-Path -LiteralPath $priorChangePath -PathType Leaf) {
    $priorChangeRead = Read-FuguJsonSafe -Path $priorChangePath
  } elseif (-not $continuation -and (Test-Path -LiteralPath $paths.changeSet -PathType Leaf)) {
    $priorChangeRead = Read-FuguJsonSafe -Path $paths.changeSet
  }
  if ($null -ne $priorChangeRead) {
    if (-not $priorChangeRead.parseOk) { throw "PRIOR_CHANGE_SET_CORRUPT: prior change-set.json cannot be parsed" }
    $priorObj = $priorChangeRead.object
    if ($priorObj.PSObject.Properties['instanceId'] -and [string]$priorObj.instanceId -cne $identity.instanceId) {
      throw "PRIOR_CHANGE_SET_MISMATCH: prior change-set instanceId differs"
    }
    if ($priorObj.PSObject.Properties['created']) {
      foreach ($cEntry in @($priorObj.created)) {
        $cRel = ""
        if ($cEntry -is [string]) { $cRel = ([string]$cEntry).Replace('\', '/') }
        elseif ($cEntry.PSObject.Properties['relPath']) { $cRel = ([string]$cEntry.relPath).Replace('\', '/') }
        if ([string]::IsNullOrWhiteSpace($cRel)) { continue }
        if ($placementSet.ContainsKey($cRel)) { continue }
        if (-not (Test-RollbackRemovedRelSafe -RelPath $cRel)) { continue }
        if ($removedRels -notcontains $cRel) { $removedRels += $cRel }
      }
    }
  }
  $evacuationMarker = Join-Path $preservedRunDir "evacuation-complete"
  $reuseChangeSet = $false
  if ($continuation -and (Test-Path -LiteralPath $evacuationMarker -PathType Leaf)) {
    $csNow = Read-FuguJsonSafe -Path $paths.changeSet
    if ($csNow.parseOk -and [string]$csNow.object.state -eq "IN_PROGRESS_ROLLBACK" -and [string]$csNow.object.runId -eq $RunId) {
      $reuseChangeSet = $true
      $removedRels = @()
      if ($csNow.object.PSObject.Properties['removed']) {
        foreach ($rEntry in @($csNow.object.removed)) {
          $rRelRaw = ""
          if ($rEntry -is [string]) { $rRelRaw = [string]$rEntry }
          elseif ($rEntry.PSObject.Properties['relPath']) { $rRelRaw = [string]$rEntry.relPath }
          $rRel = $rRelRaw.Replace('\', '/')
          if ([string]::IsNullOrWhiteSpace($rRel) -or $placementSet.ContainsKey($rRel) -or -not (Test-RollbackRemovedRelSafe -RelPath $rRel)) {
            throw "REFUSAL: unsafe removed relPath in change-set on resume: '$rRelRaw'"
          }
          $removedRels += $rRel
        }
      }
    }
  }
  if (-not $reuseChangeSet) {
    $modifiedList = @(); $createdList = @()
    foreach ($rel in @($placementRels | Sort-Object)) {
      $destAbs0 = Join-Path $targetCanonical ($rel.Replace('/', '\'))
      if (Test-Path -LiteralPath $destAbs0 -PathType Leaf) { $modifiedList += $rel }
      else { $createdList += [pscustomobject][ordered]@{ relPath = $rel; existedBefore = $false } }
    }
    $preservedFilesRoot = Join-Path $preservedRunDir "files"
    foreach ($relMod in @($modifiedList)) {
      if ($relMod -eq "controller/desired-state.json") { continue }
      $srcModAbs = Join-Path $targetCanonical (([string]$relMod).Replace('/', '\'))
      if (-not (Test-Path -LiteralPath $srcModAbs -PathType Leaf)) { throw "PRESERVE_SOURCE_MISSING: modified file vanished before evacuation $relMod" }
      Assert-FuguNoReparsePoint -Path $srcModAbs -StopPath $targetCanonical
      $destModAbs = Join-Path $preservedFilesRoot (([string]$relMod).Replace('/', '\'))
      $parentMod = Split-Path -Parent $destModAbs
      New-Item -ItemType Directory -Force -Path $parentMod | Out-Null
      Assert-FuguNoReparsePoint -Path $destModAbs -StopPath $backupCanonical
      $null = Copy-FuguFileWithInlineMasking -Source $srcModAbs -Dest $destModAbs -RelPath ([string]$relMod)
      if (([string]$relMod).Replace('\', '/') -eq "server.properties") {
        Mask-RollbackPreservedServerProperties -PreservedPath $destModAbs
      }
    }
    $changeSet = [pscustomobject][ordered]@{ schemaVersion = 1; instanceId = $identity.instanceId; state = "IN_PROGRESS_ROLLBACK"; runId = $RunId; reservedControlEpoch = [long]$reservedEpoch; modified = @($modifiedList); created = @($createdList); removed = @($removedRels); preserved = [pscustomobject][ordered]@{ preStateRel = ("state/" + $identity.instanceId + "/preserved/" + $RunId + "/pre-state.json"); quarantineRel = ("state/" + $identity.instanceId + "/quarantine/" + $RunId) } }
    Write-FuguJsonAtomicReplace -Path $paths.changeSet -Object $changeSet
    if (-not (Test-Path -LiteralPath $evacuationMarker -PathType Leaf)) {
      Write-FuguTextCreateNew -Path $evacuationMarker -Text ("runId=" + $RunId + "`nreservedControlEpoch=" + [string]$reservedEpoch + "`nmodifiedCount=" + [string]@($modifiedList).Count + "`ncompletedAtUtc=" + (Get-FuguUtcNowText) + "`n")
    }
  }
  # Step 2: place verified files, quarantine prior-created removals, verify hashes.
  foreach ($f in $verifiedFiles) {
    $parent = Split-Path -Parent $f.dstPath
    if (-not (Test-Path -LiteralPath $parent)) {
      New-Item -ItemType Directory -Force -Path $parent | Out-Null
    }
    Copy-Item -LiteralPath $f.srcPath -Destination $f.dstPath -Force
    $placedHash = (Get-FileHash -LiteralPath $f.dstPath -Algorithm SHA256).Hash.ToLowerInvariant()
    if ($placedHash -ne $f.sha256) { throw "STEP2_HASH_MISMATCH: placed file hash differs for $($f.relPath)" }
    Write-Host "Restored $($f.relPath)"
  }
  $quarantineRoot = Join-Path $paths.quarantineRoot $RunId
  foreach ($relRemoved in @($removedRels)) {
    $removedAbs = Join-Path $targetCanonical (([string]$relRemoved).Replace('/', '\'))
    if (-not (Test-PathUnderRoot $targetCanonical $removedAbs)) { throw "REFUSAL: removal path escapes target root for '$relRemoved'" }
    if (Test-Path -LiteralPath $removedAbs -PathType Leaf) {
      $quarDest = Join-Path $quarantineRoot (([string]$relRemoved).Replace('/', '\'))
      $quarParent = Split-Path -Parent $quarDest
      New-Item -ItemType Directory -Force -Path $quarParent | Out-Null
      Assert-FuguNoReparsePoint -Path $quarParent -StopPath $backupCanonical
      Move-Item -LiteralPath $removedAbs -Destination $quarDest -Force
      Write-Host "Quarantined stage-created $($relRemoved)"
    }
  }
  foreach ($f in $verifiedFiles) {
    if ($f.relPath -like "*.yml" -or $f.relPath -like "*.yaml" -or $f.relPath -like "*.json") {
      $ctext = [System.IO.File]::ReadAllText($f.dstPath, [System.Text.Encoding]::UTF8)
      foreach ($mm in [regex]::Matches($ctext, '(?im)^\s*deployment[-_]?id\s*[:=]\s*"?([0-9a-fA-F]{64})"?')) {
        if ($mm.Groups[1].Value.ToLowerInvariant() -cne $planDepId) { throw "DEPLOYMENT_ID_MISMATCH: $($f.relPath)" }
      }
      foreach ($mm2 in [regex]::Matches($ctext, '"deploymentId"\s*:\s*"([0-9a-fA-F]{64})"')) {
        if ($mm2.Groups[1].Value.ToLowerInvariant() -cne $planDepId) { throw "DEPLOYMENT_ID_MISMATCH: $($f.relPath)" }
      }
    }
  }
  # generationId follows the single frozen definition (no change-set narrowing).
  $genComputed = Get-FuguGenerationId -Target $targetCanonical -DeploymentId $planDepId
  $genIdFinal = ([string]$genComputed.generationId).ToLowerInvariant()
  $genStateObj = [pscustomobject][ordered]@{ schemaVersion = 1; instanceId = $identity.instanceId; state = "IN_PROGRESS_ROLLBACK"; runId = $RunId; deploymentId = $planDepId; generationId = $genIdFinal; controlEpoch = [long]$reservedEpoch; updatedAtUtc = (Get-FuguUtcNowText) }
  Write-FuguJsonAtomicReplace -Path $paths.generationState -Object $genStateObj
  # Step 3: controller commit via child process (op.lock inherited by token;
  # hwm.lock is dropped and reacquired around the child so it can take its own).
  try { $null = Assert-FuguTargetServerStopped -Target $targetCanonical } catch { throw "COLD_STOP_REQUIRED: $($_.Exception.Message)" }
  $null = Assert-FuguOsExclusionEvidence -Target $targetCanonical -RunId $RunId
  if (-not $alreadyCommitted) {
    Release-FuguHwmLock -Lock $hwmLock
    $hwmLock = $null
    try {
      & powershell -NoProfile -ExecutionPolicy Bypass -File $setDesired `
        -Target $targetCanonical -RunId $RunId -ControlEpoch ([string]$reservedEpoch) `
        -DeploymentId $planDepId -DesiredState MAINTENANCE -BackupRoot $backupCanonical -GenerationId $genIdFinal
      if ($LASTEXITCODE -ne 0) {
        throw "controller-set-desired.ps1 failed during rollback Step 3 (exit=$LASTEXITCODE)"
      }
    } finally {
      $hwmLock = Enter-FuguHwmLock -BackupRoot $backupCanonical -InstanceId $identity.instanceId -RunId $RunId
    }
  } else {
    $desiredDone = Read-FuguJsonSafe -Path $paths.desiredState
    if (-not $desiredDone.parseOk -or ([string]$desiredDone.object.deploymentId).ToLowerInvariant() -cne $planDepId -or [long]$desiredDone.object.controlEpoch -ne [long]$reservedEpoch) {
      throw "STEP3_ALREADY_COMMITTED_MISMATCH: desired-state does not bind the committed epoch"
    }
  }
  # Step 4: same predicate opens (ACTIVE -> generation COMMITTED -> maintenance CLEAR).
  try { $null = Assert-FuguTargetServerStopped -Target $targetCanonical } catch { throw "COLD_STOP_REQUIRED: $($_.Exception.Message)" }
  $null = Assert-FuguOsExclusionEvidence -Target $targetCanonical -RunId $RunId
  $null = Complete-FuguGenerationCommit -Target $targetCanonical -BackupRoot $backupCanonical -RunId $RunId -ReservedEpoch ([long]$reservedEpoch) -DeploymentId $planDepId -GenerationId $genIdFinal -RecomputeGenerationId
} catch {
  if ($step1Done) {
    Write-Host "ROLLBACK_ABORTED: maintenance remains closed (IN_PROGRESS_ROLLBACK runId=$RunId); resume with the same -RunId or the separate recovery subject"
  }
  throw
} finally {
  if ($null -ne $hwmLock) { Release-FuguHwmLock -Lock $hwmLock }
  if ($null -ne $opLock) { Release-FuguOpLock -Lock $opLock }
}

Write-Host "ROLLBACK-OK target=$Target backup=$BackupDir"
