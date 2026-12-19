# B-221 Wave1 W1-A COMPLETE_COLD restore (Step0-4, Wave1 local-only commit). PowerShell 5.1 compatible.
# Synthetic/verify-slot targets only in Wave 1. Refuses slot-1 and production always.
param(
  [Parameter(Mandatory=$true)][string]$Target,
  [Parameter(Mandatory=$true)][string]$BackupRoot,
  [string]$CaptureId = "",
  [string]$ArchivePath = "",
  [string]$RunId = "",
  [string]$SupplyDir = "",
  [ValidateSet("local-only")][string]$ControllerMode = "local-only",
  [switch]$InitializeInfraState,
  [switch]$RecoveryMode,
  [switch]$AllowCrossInstance,
  [string]$ApprovalId = ""
)
$ErrorActionPreference = "Stop"
. (Join-Path $PSScriptRoot "lib\infra-common.ps1")

$identity = Resolve-FuguTargetIdentity -Target $Target
Assert-FuguTargetAllowed -Identity $identity
$rootIdentity = Resolve-FuguTargetIdentity -Target $BackupRoot
Assert-FuguTargetAllowed -Identity $rootIdentity
if ([string]::IsNullOrWhiteSpace($RunId)) { $RunId = New-FuguRunId -Prefix "restore" }
foreach ($part in @($RunId)) {
  if ($part -notmatch '^[A-Za-z0-9._-]+$' -or $part -eq "." -or $part -eq "..") { throw "RUN_ID_INVALID: run id contains path characters" }
}
$targetCanonical = $identity.canonicalPath
$backupCanonical = $rootIdentity.canonicalPath
$targetNorm = $identity.normalizedRealPath.TrimEnd('/').ToLowerInvariant()
$backupNorm = $rootIdentity.normalizedRealPath.TrimEnd('/').ToLowerInvariant()
if ($backupNorm -eq $targetNorm -or $backupNorm.StartsWith($targetNorm + "/") -or $targetNorm.StartsWith($backupNorm + "/")) {
  throw "BACKUP_ROOT_OVERLAP: backup root must not overlap the target"
}
$registry = Get-FuguAssetRegistry
$paths = Get-FuguInfraPaths -Target $targetCanonical -BackupRoot $backupCanonical -InstanceId $identity.instanceId

# --- Archive resolution and validation (read-only, before locks) ---
$archiveDir = $null
if (-not [string]::IsNullOrWhiteSpace($ArchivePath)) {
  $archiveDir = ConvertTo-FuguCanonicalPathText -PathText $ArchivePath
  $archNorm = $archiveDir.Replace('\', '/').ToLowerInvariant()
  $capturesNorm = ((Join-Path $backupCanonical "captures").Replace('\', '/')).ToLowerInvariant()
  if (-not ($archNorm -eq $capturesNorm -or $archNorm.StartsWith($capturesNorm + "/"))) { throw "ARCHIVE_OUTSIDE_BACKUP_ROOT: archive path must be under BackupRoot/captures" }
} else {
  if ([string]::IsNullOrWhiteSpace($CaptureId)) { throw "CAPTURE_ID_REQUIRED: -CaptureId or -ArchivePath is required" }
  if ($CaptureId -notmatch '^[A-Za-z0-9._-]+$' -or $CaptureId -eq "." -or $CaptureId -eq "..") { throw "CAPTURE_ID_INVALID: capture id contains path characters" }
  $archiveDir = Join-Path $backupCanonical (Join-Path "captures" $CaptureId)
}
$manifestPath = Join-Path $archiveDir "backup-manifest.json"
$sidecarPath = Join-Path $archiveDir "backup-manifest.sha256.json"
if (-not (Test-Path -LiteralPath $manifestPath -PathType Leaf)) { throw "ARCHIVE_INVALID: backup-manifest.json missing" }
if (-not (Test-Path -LiteralPath $sidecarPath -PathType Leaf)) { throw "ARCHIVE_INVALID: manifest sha sidecar missing" }
$sidecarRead = Read-FuguJsonSafe -Path $sidecarPath
if (-not $sidecarRead.parseOk) { throw "ARCHIVE_INVALID: manifest sha sidecar cannot be parsed" }
$manifestShaActual = Get-FuguSha256HexOfFile -Path $manifestPath
if ($manifestShaActual -cne ([string]$sidecarRead.object.manifestSha256).ToLowerInvariant()) { throw "ARCHIVE_MANIFEST_HASH_MISMATCH: manifest sha256 does not match sidecar" }
$manifestRead = Read-FuguJsonSafe -Path $manifestPath
if (-not $manifestRead.parseOk) { throw "ARCHIVE_INVALID: backup-manifest.json cannot be parsed" }
$manifest = $manifestRead.object
if ([string]$manifest.generationClass -cne "COMPLETE_COLD") { throw "ARCHIVE_NOT_COMPLETE_COLD: generationClass is $($manifest.generationClass)" }
if (-not [string]::IsNullOrWhiteSpace($CaptureId) -and [string]$manifest.captureId -cne $CaptureId) { throw "ARCHIVE_CAPTURE_MISMATCH: manifest captureId differs" }
$CaptureId = [string]$manifest.captureId
$archiveDeployment = ([string]$manifest.deploymentId).ToLowerInvariant()
if ($archiveDeployment -notmatch '^[0-9a-f]{64}$') { throw "ARCHIVE_DEPLOYMENT_INVALID: manifest deploymentId" }
$archiveFilesRoot = Join-Path $archiveDir "files"
$inventorySet = @{}
foreach ($f in @($manifest.files)) {
  $rel = ([string]$f.relPath).Replace('\', '/')
  if ($rel.StartsWith('/')) { throw "ARCHIVE_PATH_INVALID: unsafe relPath in manifest" }
  $relSegs = $rel.Split('/')
  foreach ($seg in $relSegs) {
    if ($seg -eq "" -or $seg -eq "." -or $seg -eq "..") { throw "ARCHIVE_PATH_INVALID: empty/dot/dotdot segment in manifest relPath $rel" }
    if ($seg.EndsWith('.') -or $seg.EndsWith(' ')) { throw "ARCHIVE_PATH_INVALID: trailing dot/space segment in manifest relPath $rel" }
    if ($seg.Contains(':')) { throw "ARCHIVE_PATH_INVALID: colon in manifest relPath segment $rel" }
  }
  $segEq = {
    param([string]$SegText, [string]$Expected)
    return $SegText.Equals($Expected, [System.StringComparison]::OrdinalIgnoreCase)
  }
  $hasControlSeg = $false
  foreach ($seg in $relSegs) {
    if ((& $segEq $seg ".fugu-infra") -or (& $segEq $seg "op.lock") -or (& $segEq $seg "op.lock.owner.json") -or (& $segEq $seg "maintenance.flag") -or (& $segEq $seg "maintenance.lock.json") -or (& $segEq $seg "hwm.lock")) { $hasControlSeg = $true }
  }
  if ($hasControlSeg) { throw "ARCHIVE_CONTROL_PATH_REFUSED: manifest contains control lock segment in $rel" }
  $isAllowedControllerFile = ($rel.Equals("controller/desired-state.json", [System.StringComparison]::OrdinalIgnoreCase) -or $rel.Equals("controller/controller-epoch-proof.json", [System.StringComparison]::OrdinalIgnoreCase))
  if (-not $isAllowedControllerFile) {
    foreach ($seg in $relSegs) {
      if (& $segEq $seg "controller") { throw "ARCHIVE_CONTROL_PATH_REFUSED: manifest contains controller segment in $rel" }
    }
  }
  if ($inventorySet.ContainsKey($rel)) { throw "ARCHIVE_PATH_INVALID: duplicate relPath in manifest $rel" }
  $inventorySet[$rel] = $f
  $abs = Join-Path $archiveFilesRoot ($rel.Replace('/', '\'))
  if (-not (Test-Path -LiteralPath $abs -PathType Leaf)) { throw "ARCHIVE_FILE_MISMATCH: missing archived file $rel" }
  Assert-FuguNoReparsePoint -Path $abs -StopPath $archiveFilesRoot
  $item = Get-Item -LiteralPath $abs
  if ([long]$item.Length -ne [long]$f.size) { throw "ARCHIVE_FILE_MISMATCH: size differs for $rel" }
  if ((Get-FuguSha256HexOfFile -Path $abs) -cne ([string]$f.sha256).ToLowerInvariant()) { throw "ARCHIVE_FILE_MISMATCH: sha256 differs for $rel" }
}
if (Test-Path -LiteralPath $archiveFilesRoot) {
  Assert-FuguNoReparsePoint -Path $archiveFilesRoot -StopPath $archiveDir
  $archivedNow = @(Get-FuguFilesRecursively -Root $archiveFilesRoot)
  foreach ($af in $archivedNow) {
    $relNow = $af.FullName.Substring($archiveFilesRoot.Length).TrimStart('\', '/').Replace('\', '/')
    if (-not $inventorySet.ContainsKey($relNow)) { throw "ARCHIVE_EXTRA_FILE: unmanifested archived file $relNow" }
  }
}
# Cooking empty-journal evidence must be the backup-time stored evidence, never
# synthesized unconditionally at restore time.
if (-not $manifest.PSObject.Properties['cookingValidation'] -or $null -eq $manifest.cookingValidation) { throw "COOKING_EVIDENCE_INVALID: manifest cooking validation is missing" }
if ($manifest.cookingValidation.PSObject.Properties['empty'] -and $manifest.cookingValidation.empty) {
  $cookEv = $null
  if ($manifest.cookingValidation.PSObject.Properties['evidence']) { $cookEv = $manifest.cookingValidation.evidence }
  $cookEvOk = ($manifest.cookingValidation.code -eq "COOKING_JOURNAL_EMPTY_CONDITIONALLY_VALID" -and $null -ne $cookEv -and @("GENUINE_FIRST_RUN", "CLEANUP_HISTORY") -contains [string]$cookEv.kind -and $cookEv.journalAbsentOrZeroConfirmed -eq $true -and $cookEv.journalOnlyPendingLossExcluded -eq $true -and $cookEv.validConsumptionHistoryPreserved -eq $true)
  if (-not $cookEvOk) { throw "COOKING_EVIDENCE_INVALID: empty cooking journal lacks stored backup-time evidence" }
}
$archiveManifestEpoch = [long]$manifest.highestControlEpoch
$archiveDbEpoch = $null
$coreArchAbs = Join-Path $archiveFilesRoot "plugins\FuguCore\fugu-core.db"
if (Test-Path -LiteralPath $coreArchAbs -PathType Leaf) {
  $ep = Get-FuguDbEpochsSafe -DbPath $coreArchAbs
  if ($ep.ok -and $null -ne $ep.dbEpoch) { $archiveDbEpoch = [long]$ep.dbEpoch }
}
$archiveJsonEpoch = $null
$archDesiredAbs = Join-Path $archiveFilesRoot "controller\desired-state.json"
if (Test-Path -LiteralPath $archDesiredAbs -PathType Leaf) {
  $dr = Read-FuguJsonSafe -Path $archDesiredAbs
  if ($dr.parseOk -and $null -ne $dr.object.controlEpoch) { $archiveJsonEpoch = [long]$dr.object.controlEpoch }
}
if ($null -eq $archiveDbEpoch -or $null -eq $archiveJsonEpoch) { throw "ARCHIVE_EPOCH_MISSING: archive epoch sources are incomplete" }
$archiveFloor = [System.Math]::Max([System.Math]::Max($archiveManifestEpoch, $archiveDbEpoch), $archiveJsonEpoch)
$secretResupplyScript = Join-Path $PSScriptRoot "lib\secret-resupply.ps1"
$needsSupply = $false
if ($manifest.PSObject.Properties['maskedInlineSecrets'] -and @($manifest.maskedInlineSecrets).Count -gt 0) { $needsSupply = $true }
if ($manifest.PSObject.Properties['excluded'] -and @($manifest.excluded | Where-Object { [string]$_.category -eq "excluded-resupply-secret" }).Count -gt 0) { $needsSupply = $true }
if ([string]::IsNullOrWhiteSpace($SupplyDir)) {
  if ($needsSupply) { throw "RESUPPLY_REQUIRED: -SupplyDir is required for this archive" }
} else {
  # Validate the supply against the PLANNED final state (archive inventory placed),
  # not the current target: a fresh target has no configs yet, and a managed
  # target still holds pre-restore configs. Build a minimal planned mirror
  # (text configs/bats/properties copied verbatim; jars as name-only placeholders
  # for service detection) in a temporary synthetic directory and validate there.
  $plannedRoot = Join-Path ([System.IO.Path]::GetTempPath()) ("fugu-b221-plan-" + [System.Guid]::NewGuid().ToString("N").Substring(0, 12))
  New-Item -ItemType Directory -Force -Path $plannedRoot | Out-Null
  try {
    if ($manifest.PSObject.Properties['enabledServices']) {
      foreach ($svcName in @($manifest.enabledServices)) {
        $svcDir = $null
        if ([string]$svcName -eq "sidecar-media") { $svcDir = Join-Path $plannedRoot "media-gateway" }
        elseif ([string]$svcName -eq "sidecar-map") { $svcDir = Join-Path $plannedRoot "map-gateway" }
        elseif ([string]$svcName -eq "proposal-worker") { $svcDir = Join-Path $plannedRoot "ai-worker" }
        if ($null -ne $svcDir) { New-Item -ItemType Directory -Force -Path $svcDir | Out-Null }
      }
    }
    foreach ($planRel in @($inventorySet.Keys)) {
      $planRelStr = [string]$planRel
      $isPlanText = ($planRelStr -like "*.yml" -or $planRelStr -like "*.yaml" -or $planRelStr -like "*.properties" -or $planRelStr -like "*.json" -or $planRelStr -like "*.bat" -or $planRelStr -eq "server.properties")
      $isPlanJar = ($planRelStr -like "*.jar")
      if (-not $isPlanText -and -not $isPlanJar) { continue }
      $planDest = Join-Path $plannedRoot ($planRelStr.Replace('/', '\'))
      $planParent = Split-Path -Parent $planDest
      New-Item -ItemType Directory -Force -Path $planParent | Out-Null
      if ($isPlanText) {
        $planSrc = Join-Path $archiveFilesRoot ($planRelStr.Replace('/', '\'))
        [System.IO.File]::WriteAllBytes($planDest, [System.IO.File]::ReadAllBytes($planSrc))
      } else {
        [System.IO.File]::WriteAllBytes($planDest, [byte[]]@())
      }
    }
    $null = & $secretResupplyScript -Target $plannedRoot -SupplyDir $SupplyDir -RunId ("validate-" + $RunId) -ValidateOnly
  } finally {
    if (Test-Path -LiteralPath $plannedRoot) { Remove-Item -LiteralPath $plannedRoot -Recurse -Force -ErrorAction SilentlyContinue }
  }
}

$opLock = $null
$hwmLock = $null
$reservedEpochFinal = $null
$genIdFinal = $null
$publishedOk = $false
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
  if (([string]$maint.state).StartsWith("IN_PROGRESS") -or ([string]$maint.state -eq "CLEAR" -and [string]$maint.runId -eq $RunId)) {
    $isStep4DoneContinuation = (([string]$maint.state -eq "CLEAR") -and $inspect.epochs.PSObject.Properties['hwmCommittedEpoch'])
    if (([string]$maint.state -eq "IN_PROGRESS_RESTORE" -and [string]$maint.runId -eq $RunId) -or $isStep4DoneContinuation) {
      if ([int]$inspect.predicates.C -eq 1) { throw "DIRTY_ABORTED_REFUSED: corrupt state files block continuation" }
      $preStateBindPath = Join-Path $paths.preservedRoot (Join-Path $RunId "pre-state.json")
      $preStateBind = Read-FuguJsonSafe -Path $preStateBindPath
      if (-not $preStateBind.parseOk) { throw "CONTINUATION_ARCHIVE_MISMATCH: preserved pre-state for this run is missing or corrupt" }
      if ([string]$preStateBind.object.captureId -cne $CaptureId) { throw "CONTINUATION_ARCHIVE_MISMATCH: preserved captureId does not match this archive" }
      if (([string]$preStateBind.object.archiveManifestSha256).ToLowerInvariant() -cne $manifestShaActual.ToLowerInvariant()) { throw "CONTINUATION_ARCHIVE_MISMATCH: preserved archive manifest sha does not match this archive" }
      $continuation = $true
      $hwmRead0 = Read-FuguJsonSafe -Path $paths.hwm
      if (-not $hwmRead0.parseOk) { throw "STEP2_CONTINUATION_STATE_INVALID: HWM unreadable" }
      if ([string]$hwmRead0.object.state -eq "RESERVED" -and [string]$hwmRead0.object.reservedRunId -eq $RunId) {
        $reservedEpochFinal = [long]$hwmRead0.object.reservedEpoch
      } elseif ([string]$hwmRead0.object.state -eq "COMMITTED" -and [string]$hwmRead0.object.lastCommittedRunId -eq $RunId) {
        $alreadyCommitted = $true
        $reservedEpochFinal = [long]$hwmRead0.object.committedEpoch
      } else { throw "STEP2_CONTINUATION_STATE_INVALID: HWM does not bind this run" }
    } else {
      throw "STEP2_NEW_RUN_REFUSED: maintenance is in progress by another run"
    }
  }
  if (-not $continuation) {
    $cls = [string]$inspect.classification
    # Entry refusals keep precedence over the instance binding check below.
    if ($cls -eq "LEGACY_ADOPT_CANDIDATE" -and -not $InitializeInfraState) { throw "LEGACY_ADOPT_REQUIRED: -InitializeInfraState is required" }
    if ($cls -eq "HWM_RECOVERY") {
      if (-not $RecoveryMode) { throw "HWM_RECOVERY_REQUIRED: -RecoveryMode and -ApprovalId are required" }
      if ([string]::IsNullOrWhiteSpace($ApprovalId)) { throw "APPROVAL_ID_REQUIRED: HWM recovery requires an approval id" }
    }
    $bootPreBind = Read-FuguJsonSafe -Path $paths.bootstrap
    if ($bootPreBind.parseOk -and [string]$bootPreBind.object.controllerMode -eq "external-controller") {
      throw "EXTERNAL_CONTROLLER_OFF_IN_WAVE1: external controller restore is off in Wave 1"
    }
    if (@("FRESH_INIT", "LEGACY_ADOPT_CANDIDATE", "MANAGED", "HWM_RECOVERY") -notcontains $cls) {
      throw "DIRTY_ABORTED_REFUSED: classification is $cls"
    }
    # Instance binding: a COMPLETE_COLD archive is bound to its source instance.
    # FRESH_INIT targets adopt the archive without a switch; established targets
    # of a different instance require explicit -AllowCrossInstance.
    if ($cls -cne "FRESH_INIT" -and $manifest.PSObject.Properties['instanceId'] -and -not [string]::IsNullOrWhiteSpace([string]$manifest.instanceId)) {
      if (([string]$manifest.instanceId -cne $identity.instanceId) -and -not $AllowCrossInstance) {
        throw "INSTANCE_BINDING_MISMATCH: archive instanceId $($manifest.instanceId) differs from target instanceId $($identity.instanceId); pass -AllowCrossInstance to restore across instances"
      }
    }
    if ($cls -eq "FRESH_INIT") {
      $null = Initialize-FuguInfraState -Target $targetCanonical -BackupRoot $backupCanonical -RunId $RunId -ControllerMode local-only -ArchiveFloorEpoch $archiveFloor
      $inspect = Inspect-FuguInfraState -Target $targetCanonical -BackupRoot $backupCanonical
    } elseif ($cls -eq "LEGACY_ADOPT_CANDIDATE") {
      if (-not $InitializeInfraState) { throw "LEGACY_ADOPT_REQUIRED: -InitializeInfraState is required" }
      $null = Initialize-FuguInfraState -Target $targetCanonical -BackupRoot $backupCanonical -RunId $RunId -ControllerMode local-only -InitializeInfraState
      $inspect = Inspect-FuguInfraState -Target $targetCanonical -BackupRoot $backupCanonical
    } elseif ($cls -eq "MANAGED") {
      $bootstrapRead0 = Read-FuguJsonSafe -Path $paths.bootstrap
      if ($bootstrapRead0.parseOk -and [string]$bootstrapRead0.object.controllerMode -eq "external-controller") {
        throw "EXTERNAL_CONTROLLER_OFF_IN_WAVE1: external controller restore is off in Wave 1"
      }
    } elseif ($cls -eq "HWM_RECOVERY") {
      if (-not $RecoveryMode) { throw "HWM_RECOVERY_REQUIRED: -RecoveryMode and -ApprovalId are required" }
      if ([string]::IsNullOrWhiteSpace($ApprovalId)) { throw "APPROVAL_ID_REQUIRED: HWM recovery requires an approval id" }
      $null = Reconstruct-FuguHwmFloor -Target $targetCanonical -BackupRoot $backupCanonical -ApprovalId $ApprovalId -InspectReportSha256 ([string]$inspect.inspectReportSha256)
      $inspect = Inspect-FuguInfraState -Target $targetCanonical -BackupRoot $backupCanonical
    } else {
      throw "DIRTY_ABORTED_REFUSED: classification is $cls"
    }
    # Step 0: independent reservation first, then HWM RESERVED; then preserved pre-state.
    $reserve = Reserve-FuguControlEpoch -Target $targetCanonical -BackupRoot $backupCanonical -RunId $RunId -ArchiveManifestEpoch $archiveManifestEpoch -ArchiveDbEpoch $archiveDbEpoch -ArchiveJsonEpoch $archiveJsonEpoch
    $reservedEpochFinal = [long]$reserve.reservedControlEpoch
    $preservedRunDir = Join-Path $paths.preservedRoot $RunId
    New-Item -ItemType Directory -Force -Path $preservedRunDir | Out-Null
    $configHashes = [ordered]@{}
    foreach ($relCfg in @("server.properties", "plugins/FuguCore/config.yml", "plugins/DiscordSRV/config.yml")) {
      $cfgAbs = Join-Path $targetCanonical ($relCfg.Replace('/', '\'))
      if (Test-Path -LiteralPath $cfgAbs -PathType Leaf) {
        $destCfg = Join-Path $preservedRunDir (Join-Path "files" ($relCfg.Replace('/', '\')))
        $null = Copy-FuguFileWithInlineMasking -Source $cfgAbs -Dest $destCfg -RelPath $relCfg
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
    # Preserve the prior change-set before Step 1 overwrites it; Step 2 ownership
    # proof reads this preserved copy, not the new change-set.
    $priorChangeSetSha = $null
    if (Test-Path -LiteralPath $paths.changeSet -PathType Leaf) {
      Assert-FuguNoReparsePoint -Path $paths.changeSet -StopPath $targetCanonical
      $priorChangeSetBytes = [System.IO.File]::ReadAllBytes($paths.changeSet)
      $priorChangeSetSha = Get-FuguSha256HexOfBytes -Bytes $priorChangeSetBytes
      $priorDest = Join-Path $preservedRunDir "prior-change-set.json"
      Assert-FuguNoReparsePoint -Path $preservedRunDir -StopPath $backupCanonical
      [System.IO.File]::WriteAllBytes($priorDest, $priorChangeSetBytes)
    }
    $preState = [pscustomobject][ordered]@{
      schemaVersion = 1; runId = $RunId; instanceId = $identity.instanceId; targetClass = $identity.targetClass
      preservedAtUtc = (Get-FuguUtcNowText); reservedControlEpoch = [long]$reservedEpochFinal; preMaxEpoch = [long]$reserve.sourceMaxEpoch
      archiveManifestEpoch = [long]$archiveManifestEpoch; archiveDbEpoch = [long]$archiveDbEpoch; archiveJsonEpoch = [long]$archiveJsonEpoch; archiveFloorEpoch = [long]$archiveFloor
      sources = [pscustomobject][ordered]@{ dbEpoch = $reserve.sources.dbEpoch; jsonEpoch = $reserve.sources.jsonEpoch; hwmCommittedEpoch = $reserve.sources.hwmCommittedEpoch; hwmReservedEpoch = $reserve.sources.hwmReservedEpoch; independentMaxEpoch = $reserve.sources.independentMaxEpoch; preservedMaxEpoch = $reserve.sources.preservedMaxEpoch; manifestMaxEpoch = $reserve.sources.manifestMaxEpoch; ledgerMaxEpoch = $reserve.sources.ledgerMaxEpoch }
      deploymentIdBefore = $(if ($desiredBefore.parseOk) { [string]$desiredBefore.object.deploymentId } else { $archiveDeployment })
      generationIdBefore = $(if ($genBefore.parseOk -and $genBefore.object.PSObject.Properties['generationId']) { [string]$genBefore.object.generationId } else { $null })
      maskedConfigSha256 = $configHashes
      captureId = $CaptureId; archiveManifestSha256 = $manifestShaActual
      priorChangeSetSha256 = $priorChangeSetSha
    }
    Write-FuguJsonCreateNew -Path (Join-Path $preservedRunDir "pre-state.json") -Object $preState
    # Step 1: maintenance lock + desired MAINTENANCE at current epoch/deployment.
    $null = Set-FuguMaintenanceLockState -Target $targetCanonical -State IN_PROGRESS_RESTORE -RunId $RunId
    if ($desiredBefore.exists) {
      $null = Set-FuguMaintenanceDesiredState -Target $targetCanonical -DesiredState MAINTENANCE
    } else {
      $null = Set-FuguMaintenanceDesiredState -Target $targetCanonical -DesiredState MAINTENANCE -InitialDeploymentId $archiveDeployment -InitialEpoch $archiveFloor
    }
    try { $null = Assert-FuguTargetServerStopped -Target $targetCanonical } catch { throw "COLD_STOP_REQUIRED: $($_.Exception.Message)" }
    $null = Assert-FuguOsExclusionEvidence -Target $targetCanonical -RunId $RunId
    $modifiedList = @(); $createdList = @()
    foreach ($rel in @($inventorySet.Keys | Sort-Object)) {
      $destAbs0 = Join-Path $targetCanonical ($rel.Replace('/', '\'))
      if (Test-Path -LiteralPath $destAbs0 -PathType Leaf) { $modifiedList += $rel }
      else { $createdList += [pscustomobject][ordered]@{ relPath = $rel; existedBefore = $false } }
    }
    # Step 1 evacuation (must complete before any placement overwrites targets):
    # copy every modified file's current bytes to preserved/<runId>/files/<rel>
    # (inline-secret configs masked), so a later failure never loses originals.
    $preservedFilesRoot = Join-Path $preservedRunDir "files"
    foreach ($relMod in @($modifiedList)) {
      $srcModAbs = Join-Path $targetCanonical (([string]$relMod).Replace('\', '/').Replace('/', '\'))
      if (-not (Test-Path -LiteralPath $srcModAbs -PathType Leaf)) { throw "PRESERVE_SOURCE_MISSING: modified file vanished before evacuation $relMod" }
      Assert-FuguNoReparsePoint -Path $srcModAbs -StopPath $targetCanonical
      $destModAbs = Join-Path $preservedFilesRoot (([string]$relMod).Replace('/', '\'))
      $parentMod = Split-Path -Parent $destModAbs
      New-Item -ItemType Directory -Force -Path $parentMod | Out-Null
      Assert-FuguNoReparsePoint -Path $destModAbs -StopPath $backupCanonical
      $null = Copy-FuguFileWithInlineMasking -Source $srcModAbs -Dest $destModAbs -RelPath ([string]$relMod)
    }
    $changeSet = [pscustomobject][ordered]@{ schemaVersion = 1; instanceId = $identity.instanceId; state = "IN_PROGRESS_RESTORE"; runId = $RunId; reservedControlEpoch = [long]$reservedEpochFinal; modified = @($modifiedList); created = @($createdList); removed = @(); preserved = [pscustomobject][ordered]@{ preStateRel = ("state/" + $identity.instanceId + "/preserved/" + $RunId + "/pre-state.json"); quarantineRel = ("state/" + $identity.instanceId + "/quarantine/" + $RunId) } }
    Write-FuguJsonAtomicReplace -Path $paths.changeSet -Object $changeSet
    # Evacuation-complete marker: written only after every modified file has
    # been evacuated and the change-set persisted. Its absence on continuation
    # proves placement never started, so evacuation must be redone below.
    $evacuationMarkerPath = Join-Path $preservedRunDir "evacuation-complete"
    Write-FuguTextCreateNew -Path $evacuationMarkerPath -Text ("runId=" + $RunId + "`nreservedControlEpoch=" + [string]$reservedEpochFinal + "`nmodifiedCount=" + [string]@($modifiedList).Count + "`ncompletedAtUtc=" + (Get-FuguUtcNowText) + "`n")
  }
  if ($continuation -and -not $alreadyCommitted) {
    $preservedRunDirCont = Join-Path $paths.preservedRoot $RunId
    $evacuationMarkerCont = Join-Path $preservedRunDirCont "evacuation-complete"
    if (-not (Test-Path -LiteralPath $evacuationMarkerCont -PathType Leaf)) {
      # Interrupted Step 1 (no marker = placement never started): redo the
      # modified-file evacuation and change-set write from the still-original
      # target bytes, then write the marker, before Step 2 overwrites anything.
      Assert-FuguNoReparsePoint -Path $preservedRunDirCont -StopPath $backupCanonical
      $modifiedListCont = @(); $createdListCont = @()
      foreach ($relCont in @($inventorySet.Keys | Sort-Object)) {
        $destAbsCont = Join-Path $targetCanonical (([string]$relCont).Replace('/', '\'))
        if (Test-Path -LiteralPath $destAbsCont -PathType Leaf) { $modifiedListCont += [string]$relCont }
        else { $createdListCont += [pscustomobject][ordered]@{ relPath = [string]$relCont; existedBefore = $false } }
      }
      $preservedFilesRootCont = Join-Path $preservedRunDirCont "files"
      foreach ($relModCont in @($modifiedListCont)) {
        $srcModAbsCont = Join-Path $targetCanonical (([string]$relModCont).Replace('\', '/').Replace('/', '\'))
        if (-not (Test-Path -LiteralPath $srcModAbsCont -PathType Leaf)) { throw "PRESERVE_SOURCE_MISSING: modified file vanished before evacuation $relModCont" }
        Assert-FuguNoReparsePoint -Path $srcModAbsCont -StopPath $targetCanonical
        $destModAbsCont = Join-Path $preservedFilesRootCont (([string]$relModCont).Replace('/', '\'))
        $parentModCont = Split-Path -Parent $destModAbsCont
        New-Item -ItemType Directory -Force -Path $parentModCont | Out-Null
        Assert-FuguNoReparsePoint -Path $destModAbsCont -StopPath $backupCanonical
        $null = Copy-FuguFileWithInlineMasking -Source $srcModAbsCont -Dest $destModAbsCont -RelPath ([string]$relModCont)
      }
      $changeSetCont = [pscustomobject][ordered]@{ schemaVersion = 1; instanceId = $identity.instanceId; state = "IN_PROGRESS_RESTORE"; runId = $RunId; reservedControlEpoch = [long]$reservedEpochFinal; modified = @($modifiedListCont); created = @($createdListCont); removed = @(); preserved = [pscustomobject][ordered]@{ preStateRel = ("state/" + $identity.instanceId + "/preserved/" + $RunId + "/pre-state.json"); quarantineRel = ("state/" + $identity.instanceId + "/quarantine/" + $RunId) } }
      Write-FuguJsonAtomicReplace -Path $paths.changeSet -Object $changeSetCont
      Write-FuguTextCreateNew -Path $evacuationMarkerCont -Text ("runId=" + $RunId + "`nreservedControlEpoch=" + [string]$reservedEpochFinal + "`nmodifiedCount=" + [string]@($modifiedListCont).Count + "`ncompletedAtUtc=" + (Get-FuguUtcNowText) + "`nrecoveredAfterInterruptedStep1=true`n")
    }
  }
  if ($alreadyCommitted) {
    $computedGen = Get-FuguGenerationId -Target $targetCanonical -DeploymentId $archiveDeployment -ManagedRelPaths @($inventorySet.Keys)
    $genIdFinal = [string]$computedGen.generationId
    if ($manifest.PSObject.Properties['generationId'] -and -not [string]::IsNullOrWhiteSpace([string]$manifest.generationId) -and $genIdFinal.ToLowerInvariant() -cne ([string]$manifest.generationId).ToLowerInvariant()) {
      throw "GENERATION_ID_MISMATCH: computed generationId differs from manifest generationId (already-committed continuation)"
    }
  } else {
    # Step 2: owned-surplus quarantine (unknown stops), placement, validation, resupply.
    $assetsNow = Resolve-FuguEffectiveAssets -Target $targetCanonical
    if (@($assetsNow.unresolved).Count -gt 0) { throw "EFFECTIVE_PATH_UNRESOLVED: current target effective paths cannot be resolved" }
    $ownedSurplusFiles = New-Object System.Collections.Generic.List[string]
    $ownedSurplusWorlds = New-Object System.Collections.Generic.List[string]
    foreach ($entry in @($assetsNow.entries)) {
      foreach ($pf in @($entry.presentFiles)) {
        $relPf = [string]$pf
        if (-not $inventorySet.ContainsKey($relPf)) { $ownedSurplusFiles.Add($relPf) }
      }
    }
    $archiveWorldNames = @()
    if ($manifest.PSObject.Properties['worlds']) { $archiveWorldNames = @($manifest.worlds | ForEach-Object { [string]$_.name }) }
    foreach ($w in @($assetsNow.worlds)) {
      if ($archiveWorldNames -notcontains [string]$w.name -and (Test-Path -LiteralPath (Join-Path $targetCanonical $w.name))) {
        $ownedSurplusWorlds.Add([string]$w.name)
      }
    }
    # World-internal surplus: placement must replace world contents exactly, never merge.
    foreach ($awn in @($archiveWorldNames)) {
      $awDir = Join-Path $targetCanonical $awn
      if (-not (Test-Path -LiteralPath $awDir -PathType Container)) { continue }
      Assert-FuguNoReparsePoint -Path $awDir -StopPath $targetCanonical
      foreach ($awf in @(Get-FuguFilesRecursively -Root $awDir)) {
        $awRel = $awf.FullName.Substring($targetCanonical.Length).TrimStart('\', '/').Replace('\', '/')
        if (-not $inventorySet.ContainsKey($awRel)) { $ownedSurplusFiles.Add($awRel) }
      }
    }
    $dbRelsForSidecars = New-Object 'System.Collections.Generic.HashSet[string]' ([System.StringComparer]::OrdinalIgnoreCase)
    foreach ($relDb in @($inventorySet.Keys)) {
      if ($relDb -like "*.db" -or $relDb -like "*.sqlite*") { $null = $dbRelsForSidecars.Add([string]$relDb) }
    }
    foreach ($dbEntryNow in @($assetsNow.entries)) {
      if ($dbEntryNow.category -eq "sqlite" -or $dbEntryNow.category -eq "h2") {
        foreach ($pfDb in @($dbEntryNow.presentFiles)) { $null = $dbRelsForSidecars.Add([string]$pfDb) }
        if ($dbEntryNow.present -and -not [string]::IsNullOrWhiteSpace([string]$dbEntryNow.effectiveRelPath)) { $null = $dbRelsForSidecars.Add([string]$dbEntryNow.effectiveRelPath) }
      }
    }
    foreach ($relDb in @($dbRelsForSidecars)) {
      foreach ($suf in @("-wal", "-shm", "-journal")) {
        $sideRel = ([string]$relDb + $suf)
        $sideAbs = Join-Path $targetCanonical ($sideRel.Replace('/', '\'))
        if (Test-Path -LiteralPath $sideAbs -PathType Leaf) { $ownedSurplusFiles.Add($sideRel) }
      }
    }
    foreach ($h2e in @($registry.h2)) {
      $h2Rel = [string]$h2e.relPath
      $h2Stem = $h2Rel
      if ($h2Stem.EndsWith(".mv.db")) { $h2Stem = $h2Stem.Substring(0, $h2Stem.Length - 6) }
      $h2Sidecars = @()
      if ($h2e.PSObject.Properties['sidecarRelPaths'] -and $null -ne $h2e.sidecarRelPaths) { $h2Sidecars = @($h2e.sidecarRelPaths | ForEach-Object { [string]$_ }) }
      else { $h2Sidecars = @($h2Stem + ".trace.db", $h2Stem + ".lock.db") }
      foreach ($sideRel in $h2Sidecars) {
        if (Test-Path -LiteralPath (Join-Path $targetCanonical ($sideRel.Replace('/', '\'))) -PathType Leaf) { $ownedSurplusFiles.Add($sideRel) }
      }
    }
    $priorChangeSetPath = Join-Path $paths.preservedRoot (Join-Path $RunId "prior-change-set.json")
    $preStateForPrior = Read-FuguJsonSafe -Path (Join-Path $paths.preservedRoot (Join-Path $RunId "pre-state.json"))
    if (-not $preStateForPrior.parseOk) { throw "PRIOR_CHANGE_SET_MISMATCH: preserved pre-state is missing or corrupt" }
    $expectedPriorSha = $null
    if ($preStateForPrior.object.PSObject.Properties['priorChangeSetSha256']) { $expectedPriorSha = $preStateForPrior.object.priorChangeSetSha256 }
    if ([string]::IsNullOrWhiteSpace([string]$expectedPriorSha)) {
      if (Test-Path -LiteralPath $priorChangeSetPath -PathType Leaf) { throw "PRIOR_CHANGE_SET_MISMATCH: unexpected prior-change-set.json for this run" }
    } else {
      if (-not (Test-Path -LiteralPath $priorChangeSetPath -PathType Leaf)) { throw "PRIOR_CHANGE_SET_MISMATCH: preserved prior-change-set.json is missing" }
      $actualPriorSha = Get-FuguSha256HexOfFile -Path $priorChangeSetPath
      if ($actualPriorSha -cne ([string]$expectedPriorSha).ToLowerInvariant()) { throw "PRIOR_CHANGE_SET_MISMATCH: prior-change-set.json sha256 differs from pre-state binding" }
    }
    $oldChangeRead = Read-FuguJsonSafe -Path $(if (Test-Path -LiteralPath $priorChangeSetPath -PathType Leaf) { $priorChangeSetPath } else { $paths.changeSet })
    if ($oldChangeRead.parseOk -and $null -ne $oldChangeRead.object) {
      foreach ($propName in @("modified", "removed")) {
        if ($oldChangeRead.object.PSObject.Properties[$propName]) {
          foreach ($orel in @($oldChangeRead.object.$propName)) {
            $ors = [string]$orel
            if ($ors -is [pscustomobject]) { continue }
            if (-not $inventorySet.ContainsKey($ors) -and (Test-Path -LiteralPath (Join-Path $targetCanonical ($ors.Replace('/', '\'))) -PathType Leaf)) { $ownedSurplusFiles.Add($ors) }
          }
        }
      }
      if ($oldChangeRead.object.PSObject.Properties['created']) {
        foreach ($cent in @($oldChangeRead.object.created)) {
          if ($cent.PSObject.Properties['relPath']) {
            $ors2 = [string]$cent.relPath
            if (-not $inventorySet.ContainsKey($ors2) -and (Test-Path -LiteralPath (Join-Path $targetCanonical ($ors2.Replace('/', '\'))) -PathType Leaf)) { $ownedSurplusFiles.Add($ors2) }
          }
        }
      }
    }
    $secretPresentNow = @{}
    foreach ($pat in @($registry.excludedResupplySecret.patterns)) {
      foreach ($r in @(Expand-FuguRelPattern -Target $targetCanonical -Pattern ([string]$pat))) { $secretPresentNow[$r] = $true }
    }
    foreach ($dtNow in @($assetsNow.dynamicSecretTargets)) {
      if (-not $dtNow.unresolved -and -not [string]::IsNullOrWhiteSpace([string]$dtNow.relPath)) {
        if (Test-Path -LiteralPath (Join-Path $targetCanonical (([string]$dtNow.relPath).Replace('/', '\'))) -PathType Leaf) { $secretPresentNow[[string]$dtNow.relPath] = $true }
      }
    }
    $coveredNow = New-Object System.Collections.Generic.List[string]
    foreach ($k in @($inventorySet.Keys)) { $coveredNow.Add([string]$k) }
    foreach ($entry in @($assetsNow.entries)) { foreach ($pf in @($entry.presentFiles)) { $coveredNow.Add([string]$pf) } }
    foreach ($k in @($secretPresentNow.Keys)) { $coveredNow.Add([string]$k) }
    foreach ($dx in @($registry.excludedDocumented.entries)) {
      foreach ($r in @(Expand-FuguRelPattern -Target $targetCanonical -Pattern ([string]$dx.pattern))) {
        $skipEx = $false
        if ($dx.PSObject.Properties['exceptions']) { foreach ($ex in @($dx.exceptions)) { if (Test-FuguAssetPatternMatch -RelPath $r -Pattern ([string]$ex)) { $skipEx = $true } } }
        if (-not $skipEx) { $coveredNow.Add([string]$r) }
      }
    }
    $unknownNow = @(Get-FuguUnclassifiedAssets -Target $targetCanonical -CoveredRelPaths @($coveredNow))
    $unknownFiltered = @($unknownNow | Where-Object { -not $ownedSurplusFiles.Contains([string]$_) })
    if ($unknownFiltered.Count -gt 0) { throw "UNKNOWN_SURPLUS_STOP: $($unknownFiltered[0])" }
    $quarantineDir = Join-Path $paths.quarantineRoot $RunId
    $removedList = @()
    foreach ($relSurplus in @($ownedSurplusFiles | Sort-Object -Unique)) {
      $srcAbs = Join-Path $targetCanonical ($relSurplus.Replace('/', '\'))
      if (-not (Test-Path -LiteralPath $srcAbs -PathType Leaf)) { continue }
      Assert-FuguNoReparsePoint -Path $srcAbs -StopPath $targetCanonical
      $destAbs = Join-Path $quarantineDir ($relSurplus.Replace('/', '\'))
      Assert-FuguNoReparsePoint -Path (Split-Path -Parent $destAbs) -StopPath $backupCanonical
      New-Item -ItemType Directory -Force -Path (Split-Path -Parent $destAbs) | Out-Null
      Assert-FuguNoReparsePoint -Path $destAbs -StopPath $backupCanonical
      if (Test-Path -LiteralPath $destAbs) { throw "QUARANTINE_CONFLICT: quarantine destination exists" }
      Move-Item -LiteralPath $srcAbs -Destination $destAbs
      $removedList += $relSurplus
    }
    foreach ($wname in @($ownedSurplusWorlds)) {
      $srcW = Join-Path $targetCanonical $wname
      $destW = Join-Path $quarantineDir $wname
      Assert-FuguNoReparsePoint -Path $srcW -StopPath $targetCanonical
      $null = @(Get-FuguFilesRecursively -Root $srcW)
      New-Item -ItemType Directory -Force -Path $quarantineDir | Out-Null
      Assert-FuguNoReparsePoint -Path $destW -StopPath $backupCanonical
      if (Test-Path -LiteralPath $destW) { throw "QUARANTINE_CONFLICT: quarantine world exists" }
      Move-Item -LiteralPath $srcW -Destination $destW
      $removedList += $wname
    }
    if ($removedList.Count -gt 0) {
      $csRead = Read-FuguJsonSafe -Path $paths.changeSet
      if ($csRead.parseOk) {
        $csObj = $csRead.object
        $newCs = [pscustomobject][ordered]@{ schemaVersion = 1; instanceId = $identity.instanceId; state = "IN_PROGRESS_RESTORE"; runId = $RunId; reservedControlEpoch = [long]$reservedEpochFinal; modified = @($csObj.modified); created = @($csObj.created); removed = @($removedList); preserved = $csObj.preserved }
        Write-FuguJsonAtomicReplace -Path $paths.changeSet -Object $newCs
      }
    }
    # Placement from the manifest inventory.
    foreach ($rel in @($inventorySet.Keys | Sort-Object)) {
      $srcAbs = Join-Path $archiveFilesRoot ($rel.Replace('/', '\'))
      $destAbs = Join-Path $targetCanonical ($rel.Replace('/', '\'))
      Assert-FuguNoReparsePoint -Path $srcAbs -StopPath $archiveFilesRoot
      $parentDest = Split-Path -Parent $destAbs
      Assert-FuguNoReparsePoint -Path $parentDest -StopPath $targetCanonical
      New-Item -ItemType Directory -Force -Path $parentDest | Out-Null
      Assert-FuguNoReparsePoint -Path $destAbs -StopPath $targetCanonical
      [System.IO.File]::WriteAllBytes($destAbs, [System.IO.File]::ReadAllBytes($srcAbs))
    }
    # Full post-placement hash verification against the manifest inventory.
    foreach ($rel in @($inventorySet.Keys | Sort-Object)) {
      $placedInv = $inventorySet[$rel]
      $destAbs = Join-Path $targetCanonical ($rel.Replace('/', '\'))
      if (-not (Test-Path -LiteralPath $destAbs -PathType Leaf)) { throw "STEP2_PLACEMENT_HASH_MISMATCH: placed file missing $rel" }
      $placedItem = Get-Item -LiteralPath $destAbs -ErrorAction Stop
      if ([long]$placedItem.Length -ne [long]$placedInv.size) { throw "STEP2_PLACEMENT_HASH_MISMATCH: placed size differs for $rel" }
      if ((Get-FuguSha256HexOfFile -Path $destAbs) -cne ([string]$placedInv.sha256).ToLowerInvariant()) { throw "STEP2_PLACEMENT_HASH_MISMATCH: placed sha256 differs for $rel" }
    }
    # Post-placement required-set verification against the placed target's own
    # effective assets (required sqlite/h2/class-1 files and mandatory worlds).
    $assetsPlaced = Resolve-FuguEffectiveAssets -Target $targetCanonical
    if (@($assetsPlaced.unresolved).Count -gt 0) { throw "EFFECTIVE_PATH_UNRESOLVED: placed effective paths cannot be resolved" }
    foreach ($placedEntry in @($assetsPlaced.entries)) {
      if (-not $placedEntry.requiredEffective) { continue }
      if ($placedEntry.category -eq "sqlite" -or $placedEntry.category -eq "h2") {
        if (-not $placedEntry.present) { throw "PLACED_REQUIRED_MISSING: $($placedEntry.effectiveRelPath)" }
      } elseif ([int]$placedEntry.classification -eq 1) {
        if (@($placedEntry.presentFiles).Count -eq 0) { throw "PLACED_REQUIRED_MISSING: $($placedEntry.relPath)" }
      }
    }
    foreach ($placedWorld in @($assetsPlaced.worlds)) {
      if ($placedWorld.mandatory -and -not $placedWorld.levelDatExists) { throw "PLACED_REQUIRED_MISSING: $($placedWorld.name)/level.dat" }
    }
    # Placement overwrote controller/desired-state.json with the archived ACTIVE copy;
    # re-assert MAINTENANCE (preserving the placed epoch/deployment) until Step 3/4.
    $null = Set-FuguMaintenanceDesiredState -Target $targetCanonical -DesiredState MAINTENANCE
    # DB DDL compat against manifest descriptors.
    $placedDescriptors = @()
    foreach ($md in @($manifest.dbDescriptors)) {
      $relDb = [string]$md.relPath
      $placedAbs = Join-Path $targetCanonical ($relDb.Replace('/', '\'))
      if (-not (Test-Path -LiteralPath $placedAbs -PathType Leaf)) { throw "DB_DDL_MISMATCH: placed db missing $relDb" }
      $pd = Invoke-FuguSqliteOps -ArgumentList @("inspect", $placedAbs, [string]$md.schemaNamespace)
      if ([string]$pd.ddlFingerprintSha256 -cne [string]$md.ddlFingerprintSha256) { throw "DB_DDL_MISMATCH: ddl fingerprint differs for $relDb" }
      if ([string]$pd.userVersion -ne [string]$md.userVersion) { throw "DB_DDL_MISMATCH: user_version differs for $relDb" }
      $pd | Add-Member -NotePropertyName relPath -NotePropertyValue $relDb -Force
      $pd | Add-Member -NotePropertyName id -NotePropertyValue $(if ($md.PSObject.Properties['id']) { [string]$md.id } else { "" }) -Force
      $placedDescriptors += $pd
    }
    $genComputed = Get-FuguGenerationId -Target $targetCanonical -DeploymentId $archiveDeployment -DbDescriptors $placedDescriptors -ManagedRelPaths @($inventorySet.Keys)
    $genIdFinal = [string]$genComputed.generationId
    if ($manifest.PSObject.Properties['generationId'] -and -not [string]::IsNullOrWhiteSpace([string]$manifest.generationId) -and $genIdFinal.ToLowerInvariant() -cne ([string]$manifest.generationId).ToLowerInvariant()) {
      throw "GENERATION_ID_MISMATCH: computed generationId differs from manifest generationId"
    }
    $genStateObj = [pscustomobject][ordered]@{ schemaVersion = 1; instanceId = $identity.instanceId; state = "IN_PROGRESS_RESTORE"; runId = $RunId; deploymentId = $archiveDeployment; generationId = $genIdFinal; controlEpoch = [long]$reservedEpochFinal; updatedAtUtc = (Get-FuguUtcNowText) }
    Write-FuguJsonAtomicReplace -Path $paths.generationState -Object $genStateObj
    # deployment-id consistency across placed configs.
    $configScan = @()
    foreach ($relInv in @($inventorySet.Keys)) { if ($relInv -like "*.yml" -or $relInv -eq "server.properties" -or $relInv -like "*.json") { $configScan += $relInv } }
    foreach ($crel in $configScan) {
      $ctext = [System.IO.File]::ReadAllText((Join-Path $targetCanonical ($crel.Replace('/', '\'))), [System.Text.Encoding]::UTF8)
      foreach ($mm in [regex]::Matches($ctext, '(?im)^\s*deployment[-_]?id\s*[:=]\s*"?([0-9a-fA-F]{64})"?')) {
        if ($mm.Groups[1].Value.ToLowerInvariant() -cne $archiveDeployment) { throw "DEPLOYMENT_ID_MISMATCH: $crel" }
      }
      foreach ($mm2 in [regex]::Matches($ctext, '"deploymentId"\s*:\s*"([0-9a-fA-F]{64})"')) {
        if ($mm2.Groups[1].Value.ToLowerInvariant() -cne $archiveDeployment) { throw "DEPLOYMENT_ID_MISMATCH: $crel" }
      }
    }
    # Cooking + consumed validation in placed state.
    $journalPlaced = Join-Path $targetCanonical "plugins\FuguCooking\cooking-durability-journal.jsonl"
    $cookingPlaced = Join-Path $targetCanonical "plugins\FuguCooking\cooking.db"
    if ((Test-Path -LiteralPath $cookingPlaced -PathType Leaf) -or ($manifest.PSObject.Properties['cookingValidation'] -and $manifest.cookingValidation -and $manifest.cookingValidation.code -ne "COOKING_NOT_INSTALLED")) {
      $evidenceArg2 = "-"
      if ($manifest.PSObject.Properties['cookingValidation'] -and $manifest.cookingValidation.empty) {
        $storedEv = $manifest.cookingValidation.evidence
        $evOkStored = ($null -ne $storedEv -and @("GENUINE_FIRST_RUN", "CLEANUP_HISTORY") -contains [string]$storedEv.kind -and $storedEv.journalAbsentOrZeroConfirmed -eq $true -and $storedEv.journalOnlyPendingLossExcluded -eq $true -and $storedEv.validConsumptionHistoryPreserved -eq $true)
        if (-not $evOkStored) { throw "COOKING_EVIDENCE_INVALID: empty cooking journal lacks stored backup-time evidence" }
        $evObj = [pscustomobject][ordered]@{ kind = [string]$storedEv.kind; journalAbsentOrZeroConfirmed = $true; journalOnlyPendingLossExcluded = $true; validConsumptionHistoryPreserved = $true }
        $evDir = Join-Path $paths.preservedRoot $RunId
        New-Item -ItemType Directory -Force -Path $evDir | Out-Null
        $evPath = Join-Path $evDir "cooking-journal-evidence.json"
        if (-not (Test-Path -LiteralPath $evPath)) { Write-FuguJsonCreateNew -Path $evPath -Object $evObj }
        $evidenceArg2 = $evPath
      }
      $cookRes = Invoke-FuguSqliteOps -ArgumentList @("cooking", $journalPlaced, $cookingPlaced, $evidenceArg2)
      if (-not $cookRes.valid) { throw "COOKING_JOURNAL_INVALID: $($cookRes.code)" }
    }
    $consumedRelPlaced = "media-gateway/media-assets/consumed-jti.tsv"
    if ($null -ne $assetsPlaced -and $assetsPlaced.PSObject.Properties['mediaGateway'] -and $null -ne $assetsPlaced.mediaGateway -and $assetsPlaced.mediaGateway.PSObject.Properties['consumedJtiRel'] -and -not [string]::IsNullOrWhiteSpace([string]$assetsPlaced.mediaGateway.consumedJtiRel)) {
      $consumedRelPlaced = ([string]$assetsPlaced.mediaGateway.consumedJtiRel).Replace('\', '/')
    }
    $consumedPlaced = Join-Path $targetCanonical ($consumedRelPlaced.Replace('/', '\'))
    if (Test-Path -LiteralPath $consumedPlaced -PathType Leaf) {
      $consRes = Invoke-FuguSqliteOps -ArgumentList @("consumed", $consumedPlaced)
      if (-not $consRes.valid) { throw "CONSUMED_JTI_INVALID: placed consumed-jti.tsv syntax check failed" }
    }
    # Reconciliation: pending operation ids and world player counts must match the manifest.
    if ($manifest.PSObject.Properties['reconciliation']) {
      $expectedPending = @{}
      foreach ($pl in @($manifest.reconciliation.pendingLedgers)) { $expectedPending[[string]$pl.relPath] = @($pl.operationIds | Sort-Object) }
      $actualPending = @{}
      foreach ($relInv2 in @($inventorySet.Keys)) {
        $low2 = $relInv2.ToLowerInvariant()
        if ($low2.Contains("pending") -or $expectedPending.ContainsKey($relInv2)) {
          $txt3 = ""
          try { $txt3 = [System.IO.File]::ReadAllText((Join-Path $targetCanonical ($relInv2.Replace('/', '\'))), [System.Text.Encoding]::UTF8) } catch { $txt3 = "" }
          $ops3 = @()
          foreach ($mm3 in [regex]::Matches($txt3, '(?im)^\s*operationId\s*[=:]\s*(\S+)')) { $ops3 += $mm3.Groups[1].Value }
          $actualPending[$relInv2] = @($ops3 | Sort-Object -Unique)
        }
      }
      foreach ($k in @($expectedPending.Keys)) {
        $expStr = (@($expectedPending[$k]) -join ",")
        $actStr = $(if ($actualPending.ContainsKey($k)) { @($actualPending[$k]) -join "," } else { "<missing>" })
        if ($expStr -cne $actStr) { throw "RECONCILIATION_MISMATCH: pending ledger $k" }
      }
      if ($manifest.reconciliation.PSObject.Properties['worldPlayerFiles'] -and $null -ne $manifest.reconciliation.worldPlayerFiles) {
        foreach ($wp in @($manifest.reconciliation.worldPlayerFiles.PSObject.Properties)) {
          $pdDir2 = Join-Path $targetCanonical (Join-Path ([string]$wp.Name) "playerdata")
          $cnt2 = 0
          if (Test-Path -LiteralPath $pdDir2) { $cnt2 = @(Get-ChildItem -LiteralPath $pdDir2 -File -Force -ErrorAction Stop).Count }
          if ($cnt2 -ne [int]$wp.Value) { throw "RECONCILIATION_MISMATCH: world player files $($wp.Name)" }
        }
      }
    }
    # Secret resupply (canonical single path for inline BotToken et al.).
    if (-not [string]::IsNullOrWhiteSpace($SupplyDir)) {
      $null = & $secretResupplyScript -Target $targetCanonical -SupplyDir $SupplyDir -RunId $RunId
    } elseif ($needsSupply) {
      throw "RESUPPLY_REQUIRED: -SupplyDir is required for this archive"
    }
    $scanPlaceholders = @()
    foreach ($relInv3 in @($inventorySet.Keys)) { if ($relInv3 -like "*config.yml" -or $relInv3 -eq "server.properties") { $scanPlaceholders += $relInv3 } }
    foreach ($srel in $scanPlaceholders) {
      $stxt = [System.IO.File]::ReadAllText((Join-Path $targetCanonical ($srel.Replace('/', '\'))), [System.Text.Encoding]::UTF8)
      if ($stxt -match '__RESUPPLY_REQUIRED__') { throw "UNRESUPPLIED_PLACEHOLDER: $srel" }
    }
    # Step 3 entry gate: immediately before commit, re-prove stopped + OS
    # exclusion and re-hash the placed inventory (masked-aware for inline-secret
    # configs, which resupply has rewritten with real values by now).
    try { $null = Assert-FuguTargetServerStopped -Target $targetCanonical } catch { throw "COLD_STOP_REQUIRED: $($_.Exception.Message)" }
    $null = Assert-FuguOsExclusionEvidence -Target $targetCanonical -RunId $RunId
    foreach ($relPre3 in @($inventorySet.Keys | Sort-Object)) {
      $placedInv3 = $inventorySet[$relPre3]
      $destAbs3 = Join-Path $targetCanonical (([string]$relPre3).Replace('/', '\'))
      if (-not (Test-Path -LiteralPath $destAbs3 -PathType Leaf)) { throw "STEP3_PRE_COMMIT_HASH_MISMATCH: placed file missing $relPre3" }
      if (([string]$relPre3).Equals("controller/desired-state.json", [System.StringComparison]::OrdinalIgnoreCase)) {
        # controller/desired-state.json is legitimately rewritten by Step 1/2
        # (MAINTENANCE at the placed epoch/deployment); verify its bound fields
        # instead of the archived ACTIVE bytes.
        $desiredPlaced3 = Read-FuguJsonSafe -Path $destAbs3
        if (-not $desiredPlaced3.parseOk) { throw "STEP3_PRE_COMMIT_HASH_MISMATCH: desired-state cannot be parsed" }
        if ((([string]$desiredPlaced3.object.deploymentId).ToLowerInvariant() -cne $archiveDeployment) -or ([long]$desiredPlaced3.object.controlEpoch -ne [long]$archiveJsonEpoch) -or ([string]$desiredPlaced3.object.desiredState -cne "MAINTENANCE")) {
          throw "STEP3_PRE_COMMIT_HASH_MISMATCH: desired-state binding differs"
        }
        continue
      }
      $maskKeys3 = @(Get-FuguInlineMaskKeysForRelPath -RelPath ([string]$relPre3))
      if ($maskKeys3.Count -gt 0) {
        $placedText3 = [System.IO.File]::ReadAllText($destAbs3, [System.Text.Encoding]::UTF8)
        $masked3 = Mask-FuguInlineSecretsInText -Text $placedText3 -RelPath ([string]$relPre3)
        if ((Get-FuguSha256HexOfText -Text ([string]$masked3.text)) -cne ([string]$placedInv3.sha256).ToLowerInvariant()) {
          throw "STEP3_PRE_COMMIT_HASH_MISMATCH: masked placed sha256 differs for $relPre3"
        }
      } else {
        $placedItem3 = Get-Item -LiteralPath $destAbs3 -ErrorAction Stop
        if ([long]$placedItem3.Length -ne [long]$placedInv3.size) { throw "STEP3_PRE_COMMIT_HASH_MISMATCH: placed size differs for $relPre3" }
        if ((Get-FuguSha256HexOfFile -Path $destAbs3) -cne ([string]$placedInv3.sha256).ToLowerInvariant()) {
          throw "STEP3_PRE_COMMIT_HASH_MISMATCH: placed sha256 differs for $relPre3"
        }
      }
    }
    $genPreCommit = Get-FuguGenerationId -Target $targetCanonical -DeploymentId $archiveDeployment -DbDescriptors $placedDescriptors -ManagedRelPaths @($inventorySet.Keys)
    if ([string]$genPreCommit.generationId -cne ([string]$genIdFinal).ToLowerInvariant()) {
      throw "STEP3_PRE_COMMIT_HASH_MISMATCH: generationId recompute differs"
    }
    # Step 3: Wave1 local-only commit (never calls controller-set-desired.ps1).
    $null = Commit-FuguControlEpoch -Target $targetCanonical -BackupRoot $backupCanonical -RunId $RunId -ReservedEpoch ([long]$reservedEpochFinal) -DeploymentId $archiveDeployment -GenerationId $genIdFinal
  }
  # Step 4: re-verify stopped/OS exclusion immediately before opening, then the
  # same predicate, then ACTIVE -> COMMITTED -> CLEAR.
  try { $null = Assert-FuguTargetServerStopped -Target $targetCanonical } catch { throw "COLD_STOP_REQUIRED: $($_.Exception.Message)" }
  $null = Assert-FuguOsExclusionEvidence -Target $targetCanonical -RunId $RunId
  $null = Complete-FuguGenerationCommit -Target $targetCanonical -BackupRoot $backupCanonical -RunId $RunId -ReservedEpoch ([long]$reservedEpochFinal) -DeploymentId $archiveDeployment -GenerationId $genIdFinal -RecomputeGenerationId
  $publishedOk = $true
} finally {
  if ($null -ne $hwmLock) { Release-FuguHwmLock -Lock $hwmLock }
  if ($null -ne $opLock) { Release-FuguOpLock -Lock $opLock }
}
if ($publishedOk) {
  $entry = [pscustomobject][ordered]@{ schemaVersion = 1; captureId = $CaptureId; kind = "restore"; runId = $RunId; instanceId = $identity.instanceId; targetClass = $identity.targetClass; manifestSha256 = $manifestShaActual; manifestEpoch = [long]$archiveManifestEpoch; controlEpoch = [long]$reservedEpochFinal; generationId = $genIdFinal; deploymentId = $archiveDeployment; generationClass = "COMPLETE_COLD"; fullRestoreVerified = $true; opLockReleasedAtUtc = (Get-FuguUtcNowText); createdAtUtc = (Get-FuguUtcNowText) }
  try {
    $null = Write-FuguVerificationLedgerEntry -BackupRoot $backupCanonical -CaptureId $CaptureId -Kind "restore" -RunId $RunId -Entry $entry
  } catch {
    $ledgerExistingPath = Join-Path $backupCanonical (Join-Path "verification-ledger" (Join-Path $CaptureId (Join-Path "restore" ($RunId + ".json"))))
    $ledgerExisting = Read-FuguJsonSafe -Path $ledgerExistingPath
    if (-not $ledgerExisting.parseOk -or [string]$ledgerExisting.object.runId -cne $RunId -or ([string]$ledgerExisting.object.manifestSha256).ToLowerInvariant() -cne $manifestShaActual.ToLowerInvariant()) { throw }
  }
  Write-Output ([pscustomobject][ordered]@{ ok = $true; generationClass = "COMPLETE_COLD"; captureId = $CaptureId; runId = $RunId; controlEpoch = [long]$reservedEpochFinal; manifestSha256 = $manifestShaActual; generationId = $genIdFinal } | ConvertTo-Json -Depth 10 -Compress)
}
