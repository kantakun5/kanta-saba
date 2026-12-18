# Write controller/desired-state.json for FuguCore boot adopt (S1).
# B-221 Wave2 (W2-C): -ForceEpoch abolished. Epoch transitions go through the
# external HWM (instance-bootstrap.json.backupRoot / -BackupRoot) with
# proof-history archival. Two lifecycles:
#   - stage Step 3 (-RunId given): parent holds op.lock and reserved the epoch;
#     strict HWM RESERVED match is required before any write.
#   - standalone (no -RunId) on a MANAGED target: this script takes op.lock +
#     hwm.lock itself, reserves on deployment change, commits, and opens.
# Bare SYNTHETIC_ISOLATED fixtures without bootstrap/HWM keep the legacy
# auto-numbering only with explicit -AllowUnbootstrappedSynthetic.
# Always UTF-8 without BOM (Windows PowerShell utf8 adds BOM and breaks Jackson).
param(
  [Parameter(Mandatory=$true)][string]$Target,
  [string]$DeploymentId = "",
  [string]$Manifest = "",
  [Nullable[long]]$ControlEpoch = $null,
  [ValidateSet("ACTIVE", "MAINTENANCE")]
  [string]$DesiredState = "ACTIVE",
  [string]$RunId = "",
  [string]$BackupRoot = "",
  [string]$GenerationId = "",
  [string]$ExternalProofPath = "",
  [switch]$AllowUnbootstrappedSynthetic
)

$ErrorActionPreference = "Stop"
if ($args.Count -gt 0) {
  throw "UNKNOWN_PARAMETER: $($args -join ' ') (note: -ForceEpoch is abolished in B-221 Wave2)"
}
. (Join-Path $PSScriptRoot "lib\infra-common.ps1")

if (-not [string]::IsNullOrWhiteSpace($Target)) {
  $Target = [System.IO.Path]::GetFullPath($ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($Target))
}
if (-not [string]::IsNullOrWhiteSpace($Manifest)) {
  $Manifest = [System.IO.Path]::GetFullPath($ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($Manifest))
}
if (-not [string]::IsNullOrWhiteSpace($BackupRoot)) {
  $BackupRoot = ConvertTo-FuguCanonicalPathText -PathText $BackupRoot
}
if (-not [string]::IsNullOrWhiteSpace($ExternalProofPath)) {
  $ExternalProofPath = [System.IO.Path]::GetFullPath($ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($ExternalProofPath))
}

# Identity gate BEFORE any compute-deployment-id (Gradle/preflight) execution:
# slot-1 and unknown targets are always refused; production is refused outside
# the stage Step 3 lifecycle (stage itself gates production via -AllowProduction).
$preIdentity = Resolve-FuguTargetIdentity -Target $Target
if ($preIdentity.targetClass -eq "VERIFY_SLOT_1_PROTECTED") {
  throw "SLOT1_REFUSED: VERIFY_SLOT_1_PROTECTED target is never written by controller-set-desired.ps1"
}
if ($preIdentity.targetClass -eq "UNKNOWN_REFUSED") {
  throw "TARGET_REFUSED: target class UNKNOWN_REFUSED is not an infra target"
}
if ($preIdentity.targetClass -eq "PRODUCTION_PROTECTED" -and [string]::IsNullOrWhiteSpace($RunId)) {
  throw "PRODUCTION_REFUSED: production target requires the stage Step 3 lifecycle (-RunId with inherited op.lock token)"
}

if (-not $DeploymentId) {
  $compute = Join-Path $PSScriptRoot "compute-deployment-id.ps1"
  if (-not (Test-Path -LiteralPath $compute)) { throw "Missing $compute" }
  $DeploymentId = (& $compute -Manifest $Manifest -Target $Target | Select-Object -Last 1).Trim()
}
$DeploymentId = $DeploymentId.Trim()
if ($DeploymentId -notmatch '^[0-9a-fA-F]{64}$') {
  throw "deployment id must be canonical 64 hex (got $DeploymentId)"
}
$DeploymentId = $DeploymentId.ToLowerInvariant()
if (-not [string]::IsNullOrWhiteSpace($GenerationId)) {
  if ($GenerationId.Trim() -notmatch '^[0-9a-fA-F]{64}$') { throw "generation id must be canonical 64 hex" }
  $GenerationId = $GenerationId.Trim().ToLowerInvariant()
}

$identity = Resolve-FuguTargetIdentity -Target $Target
$targetCanonical = $identity.canonicalPath
$pathsNoBackup = Get-FuguInfraPaths -Target $targetCanonical -InstanceId $identity.instanceId
$desiredPath = $pathsNoBackup.desiredState

function Resolve-ControllerBackupRoot {
  param([string]$ExplicitBackupRoot)
  $boot = Read-FuguJsonSafe -Path $pathsNoBackup.bootstrap
  $bootRoot = ""
  if ($boot.exists) {
    if (-not $boot.parseOk) { throw "BOOTSTRAP_READ_FAILED: instance bootstrap cannot be read" }
    if (-not $boot.object.PSObject.Properties['backupRoot'] -or [string]::IsNullOrWhiteSpace([string]$boot.object.backupRoot)) {
      throw "BOOTSTRAP_BACKUP_ROOT_MISSING: instance-bootstrap.json has no backupRoot"
    }
    $bootRoot = ConvertTo-FuguCanonicalPathText -PathText ([string]$boot.object.backupRoot)
  }
  if (-not [string]::IsNullOrWhiteSpace($ExplicitBackupRoot)) {
    $explicitCanonical = ConvertTo-FuguCanonicalPathText -PathText $ExplicitBackupRoot
    if (-not [string]::IsNullOrWhiteSpace($bootRoot)) {
      $a = $bootRoot.Replace('\', '/').TrimEnd('/').ToLowerInvariant()
      $b = $explicitCanonical.Replace('\', '/').TrimEnd('/').ToLowerInvariant()
      if ($a -cne $b) { throw "BACKUP_ROOT_MISMATCH: -BackupRoot differs from instance-bootstrap.json.backupRoot" }
    }
    return $explicitCanonical
  }
  return $bootRoot
}

function Read-ControlContractDeployment {
  param([string]$DbPath)
  $dbDeployment = $null
  [Nullable[long]]$dbEpoch = $null
  if (Test-Path -LiteralPath $DbPath) {
    $nodeCmd = Get-Command node -ErrorAction SilentlyContinue
    if (-not $nodeCmd) {
      throw "node executable not found on PATH; cannot read $DbPath"
    }
    $nodeScript = @'
const { DatabaseSync } = require('node:sqlite');
const dbPath = process.argv[1];
let db;
try {
  db = new DatabaseSync(dbPath, { readOnly: true });
  const tbl = db.prepare(`SELECT name FROM sqlite_master WHERE type='table' AND name='control_contract'`).get();
  if (!tbl) {
    process.stdout.write(JSON.stringify({ deploymentId: null, controlEpoch: null }));
  } else {
    const row = db.prepare('SELECT deployment_id, control_epoch FROM control_contract WHERE id = 1').get();
    if (!row) {
      process.stdout.write(JSON.stringify({ deploymentId: null, controlEpoch: null }));
    } else {
      process.stdout.write(JSON.stringify({
        deploymentId: row.deployment_id ?? null,
        controlEpoch: row.control_epoch ?? null
      }));
    }
  }
} finally {
  if (db) {
    try { db.close(); } catch (_) {}
  }
}
'@
    $dbRaw = & $nodeCmd.Source --no-warnings -e $nodeScript $DbPath
    if ($LASTEXITCODE -ne 0) {
      throw "Failed to read control_contract from $DbPath (exit=$LASTEXITCODE)"
    }
    $dbInfoText = ($dbRaw | Out-String).Trim()
    if ([string]::IsNullOrWhiteSpace($dbInfoText)) {
      throw "Empty output while reading control_contract from $DbPath"
    }
    $dbInfo = $dbInfoText | ConvertFrom-Json
    if ($null -eq $dbInfo) {
      throw "Failed to parse JSON output while reading control_contract from $DbPath"
    }
    if ($dbInfo.PSObject.Properties['deploymentId'] -and -not [string]::IsNullOrWhiteSpace([string]$dbInfo.deploymentId)) {
      $dbDeployment = ([string]$dbInfo.deploymentId).Trim()
    }
    if ($dbInfo.PSObject.Properties['controlEpoch'] -and $null -ne $dbInfo.controlEpoch) {
      $dbEpoch = [long]$dbInfo.controlEpoch
    }
  }
  return [pscustomobject][ordered]@{ deploymentId = $dbDeployment; controlEpoch = $dbEpoch }
}

$bootstrapExists = Test-Path -LiteralPath $pathsNoBackup.bootstrap -PathType Leaf
$dbPath = Join-Path $targetCanonical "plugins\FuguCore\fugu-core.db"

if (-not [string]::IsNullOrWhiteSpace($RunId)) {
  # ---- Stage Step 3 lifecycle: parent holds op.lock (token) and reserved the epoch. ----
  Assert-FuguRunIdValid -Value $RunId
  if ($DesiredState -cne "MAINTENANCE") {
    throw "STAGE_MODE_DESIREDSTATE_INVALID: Step 3 commits under MAINTENANCE; Step 4 opens (got $DesiredState)"
  }
  if ($null -eq $ControlEpoch) {
    throw "UNRESERVED_EPOCH_REJECTED: stage Step 3 requires -ControlEpoch <reservedEpoch>"
  }
  if ($identity.targetClass -eq "VERIFY_SLOT_1_PROTECTED" -or $identity.targetClass -eq "UNKNOWN_REFUSED") {
    throw "$($identity.targetClass): TARGET_REFUSED stage Step 3 requires an infra target"
  }
  $backupCanonical = Resolve-ControllerBackupRoot -ExplicitBackupRoot $BackupRoot
  if ([string]::IsNullOrWhiteSpace($backupCanonical)) {
    throw "BOOTSTRAP_MISSING: stage Step 3 requires instance-bootstrap.json (or -BackupRoot with bootstrap)"
  }
  $paths = Get-FuguInfraPaths -Target $targetCanonical -BackupRoot $backupCanonical -InstanceId $identity.instanceId
  $inherited = Get-FuguInheritedOpLockInfo -Target $targetCanonical
  $heldInProcess = $script:FuguHeldLocks.ContainsKey($paths.opLock.ToLowerInvariant())
  if ($null -eq $inherited -and -not $heldInProcess) {
    throw "OP_LOCK_TOKEN_MISSING: stage Step 3 requires inherited FUGU_OP_LOCK_TOKEN from the op.lock holder"
  }
  if ($null -ne $inherited -and [string]$inherited.runId -cne $RunId) {
    throw "LOCK_OWNER_MISMATCH: inherited op.lock runId differs from -RunId"
  }
  $opLock = Enter-FuguOpLock -Target $targetCanonical -RunId $RunId
  $hwmLock = $null
  try {
    if ([string]$opLock.runId -cne $RunId) { throw "LOCK_OWNER_MISMATCH: op.lock runId differs from -RunId" }
    $hwmLock = Enter-FuguHwmLock -BackupRoot $backupCanonical -InstanceId $identity.instanceId -RunId $RunId
    $hwmRead = Read-FuguJsonSafe -Path $paths.hwm
    if (-not $hwmRead.parseOk) { throw "HWM_READ_FAILED: epoch HWM cannot be read" }
    $hwm = $hwmRead.object
    if ([string]$hwm.state -cne "RESERVED" -or $null -eq $hwm.reservedEpoch -or [long]$hwm.reservedEpoch -ne [long]$ControlEpoch -or [string]$hwm.reservedRunId -cne $RunId) {
      throw "HWM_RESERVED_MISMATCH (UNRESERVED_EPOCH_REJECTED): external HWM does not hold RESERVED epoch $($ControlEpoch) for runId $RunId"
    }
    $commitArgs = @{
      Target = $targetCanonical; BackupRoot = $backupCanonical; RunId = $RunId
      ReservedEpoch = [long]$ControlEpoch; DeploymentId = $DeploymentId
    }
    if (-not [string]::IsNullOrWhiteSpace($GenerationId)) { $commitArgs["GenerationId"] = $GenerationId }
    if (-not [string]::IsNullOrWhiteSpace($ExternalProofPath)) { $commitArgs["ExternalProofPath"] = $ExternalProofPath }
    $commit = Commit-FuguControlEpoch @commitArgs
    Write-Host "Wrote $desiredPath (UTF-8 no BOM, controlEpoch=$($commit.controlEpoch), reason=stage-commit, proofSha256=$($commit.proofSha256))"
  } finally {
    if ($null -ne $hwmLock) { Release-FuguHwmLock -Lock $hwmLock }
    Release-FuguOpLock -Lock $opLock
  }
  Get-Content -LiteralPath $desiredPath
  return
}

if ($bootstrapExists) {
  # ---- Standalone lifecycle on a MANAGED target: own op.lock + hwm.lock. ----
  Assert-FuguTargetAllowed -Identity $identity
  $backupCanonical = Resolve-ControllerBackupRoot -ExplicitBackupRoot $BackupRoot
  if ([string]::IsNullOrWhiteSpace($backupCanonical)) {
    throw "BOOTSTRAP_BACKUP_ROOT_MISSING: instance-bootstrap.json has no backupRoot"
  }
  $paths = Get-FuguInfraPaths -Target $targetCanonical -BackupRoot $backupCanonical -InstanceId $identity.instanceId
  $bootRead = Read-FuguJsonSafe -Path $paths.bootstrap
  if (-not $bootRead.parseOk) { throw "BOOTSTRAP_READ_FAILED: instance bootstrap cannot be read" }
  $controllerMode = [string]$bootRead.object.controllerMode
  # Resume-open reuses the in-progress controller run so lock/epoch bindings match.
  $maintPeek = Get-FuguMaintenanceLockState -Target $targetCanonical
  $lockRunId = ""
  $resumeOpen = $false
  if (-not $maintPeek.corrupt -and [string]$maintPeek.state -eq "IN_PROGRESS_CONTROLLER" -and -not [string]::IsNullOrWhiteSpace([string]$maintPeek.runId)) {
    $lockRunId = [string]$maintPeek.runId
    $resumeOpen = $true
  } else {
    $lockRunId = New-FuguRunId -Prefix "controller"
  }
  $opLock = Enter-FuguOpLock -Target $targetCanonical -RunId $lockRunId
  $hwmLock = $null
  try {
    $hwmLock = Enter-FuguHwmLock -BackupRoot $backupCanonical -InstanceId $identity.instanceId -RunId $lockRunId
    Assert-FuguMaintenanceFlagAbsent -Target $targetCanonical
    $inspect = Inspect-FuguInfraState -Target $targetCanonical -BackupRoot $backupCanonical
    if ([string]$inspect.classification -cne "MANAGED") {
      throw "DIRTY_ABORTED_REFUSED: classification is $($inspect.classification); standalone controller requires MANAGED"
    }
    $maint = Get-FuguMaintenanceLockState -Target $targetCanonical
    if ($maint.corrupt) { throw "DIRTY_ABORTED_REFUSED: maintenance lock is corrupt" }
    if ([string]$maint.state -ne "CLEAR" -and -not $resumeOpen) {
      throw "MAINTENANCE_IN_PROGRESS: standalone controller cannot take over run $($maint.runId) (state $($maint.state))"
    }
    if ($null -ne $ControlEpoch) {
      throw "UNRESERVED_EPOCH_REJECTED: standalone execution accepts no arbitrary -ControlEpoch; deployment changes reserve via the external HWM"
    }
    $hwmRead = Read-FuguJsonSafe -Path $paths.hwm
    if (-not $hwmRead.parseOk) { throw "HWM_READ_FAILED: epoch HWM cannot be read" }
    $hwm = $hwmRead.object
    if ([string]$hwm.state -eq "RESERVED") {
      throw "HWM_RESERVED_BY_OTHER_RUN: HWM is RESERVED by run $($hwm.reservedRunId); standalone controller refuses to take over"
    }
    [long]$committedEpoch = [long]$hwm.committedEpoch
    $desiredRead = Read-FuguJsonSafe -Path $paths.desiredState
    $curDeployment = $null
    [Nullable[long]]$jsonEpoch = $null
    if ($desiredRead.exists) {
      if (-not $desiredRead.parseOk -or $null -ne (Test-FuguDesiredObjectValid -Obj $desiredRead.object)) {
        throw "DESIRED_STATE_CORRUPT: desired-state.json is corrupt"
      }
      $curDeployment = ([string]$desiredRead.object.deploymentId).ToLowerInvariant()
      $jsonEpoch = [long]$desiredRead.object.controlEpoch
    } else {
      $dbInfo = Read-ControlContractDeployment -DbPath $dbPath
      if ($dbInfo.deploymentId) { $curDeployment = ([string]$dbInfo.deploymentId).Trim().ToLowerInvariant() }
    }
    if (-not $curDeployment) {
      throw "CURRENT_DEPLOYMENT_MISSING: neither desired-state.json nor fugu-core.db carries a deploymentId"
    }
    if ($curDeployment -ceq $DeploymentId) {
      # Same deployment: state switch only, committedEpoch is preserved.
      if ($resumeOpen) {
        if ($DesiredState -cne "ACTIVE") {
          $objMaint = [pscustomobject][ordered]@{ deploymentId = $DeploymentId; controlEpoch = $committedEpoch; desiredState = "MAINTENANCE" }
          Write-FuguJsonAtomicReplace -Path $paths.desiredState -Object $objMaint
          Write-Host "Wrote $desiredPath (UTF-8 no BOM, controlEpoch=$committedEpoch, reason=unchanged-maintenance, currentEpoch=$committedEpoch)"
          Get-Content -LiteralPath $desiredPath
          return
        }
        $genRead = Read-FuguJsonSafe -Path $paths.generationState
        if (-not $genRead.parseOk -or [string]$genRead.object.state -cne "IN_PROGRESS_CONTROLLER" -or [string]$genRead.object.runId -cne $lockRunId) {
          throw "GENERATION_STATE_MISMATCH: resume-open requires generation-state IN_PROGRESS_CONTROLLER for this run"
        }
        $resumeGenId = [string]$genRead.object.generationId
        $null = Complete-FuguGenerationCommit -Target $targetCanonical -BackupRoot $backupCanonical -RunId $lockRunId -ReservedEpoch $committedEpoch -DeploymentId $DeploymentId -GenerationId $resumeGenId -RecomputeGenerationId
        Write-Host "Wrote $desiredPath (UTF-8 no BOM, controlEpoch=$committedEpoch, reason=resume-open, currentEpoch=$committedEpoch)"
        Get-Content -LiteralPath $desiredPath
        return
      }
      $objSame = [pscustomobject][ordered]@{ deploymentId = $DeploymentId; controlEpoch = $committedEpoch; desiredState = $DesiredState }
      Write-FuguJsonAtomicReplace -Path $paths.desiredState -Object $objSame
      Write-Host "Wrote $desiredPath (UTF-8 no BOM, controlEpoch=$committedEpoch, reason=unchanged, currentEpoch=$committedEpoch)"
      Get-Content -LiteralPath $desiredPath
      return
    }
    # Deployment change: reserve -> maintenance close -> generation -> commit -> open.
    if ($controllerMode -cne "local-only") {
      throw "EXTERNAL_CONTROLLER_MANAGED_EXTERNALLY: standalone controller cannot forge external proofs; use stage Step 3 with -ExternalProofPath"
    }
    $reserve = Reserve-FuguControlEpoch -Target $targetCanonical -BackupRoot $backupCanonical -RunId $lockRunId
    [long]$reservedEpoch = [long]$reserve.reservedControlEpoch
    try {
      $null = Set-FuguMaintenanceLockState -Target $targetCanonical -State IN_PROGRESS_CONTROLLER -RunId $lockRunId
      if ($desiredRead.exists) {
        $null = Set-FuguMaintenanceDesiredState -Target $targetCanonical -DesiredState MAINTENANCE
      } else {
        $null = Set-FuguMaintenanceDesiredState -Target $targetCanonical -DesiredState MAINTENANCE -InitialDeploymentId $curDeployment -InitialEpoch $committedEpoch
      }
      $genComputed = Get-FuguGenerationId -Target $targetCanonical -DeploymentId $DeploymentId
      $genIdFinal = ([string]$genComputed.generationId).ToLowerInvariant()
      $genObj = [pscustomobject][ordered]@{ schemaVersion = 1; instanceId = $identity.instanceId; state = "IN_PROGRESS_CONTROLLER"; runId = $lockRunId; deploymentId = $DeploymentId; generationId = $genIdFinal; controlEpoch = $reservedEpoch; updatedAtUtc = (Get-FuguUtcNowText) }
      Write-FuguJsonAtomicReplace -Path $paths.generationState -Object $genObj
      $commitArgs = @{
        Target = $targetCanonical; BackupRoot = $backupCanonical; RunId = $lockRunId
        ReservedEpoch = $reservedEpoch; DeploymentId = $DeploymentId; GenerationId = $genIdFinal
      }
      $commit = Commit-FuguControlEpoch @commitArgs
      if ($DesiredState -eq "ACTIVE") {
        $null = Complete-FuguGenerationCommit -Target $targetCanonical -BackupRoot $backupCanonical -RunId $lockRunId -ReservedEpoch $reservedEpoch -DeploymentId $DeploymentId -GenerationId $genIdFinal -RecomputeGenerationId
      }
      Write-Host "Wrote $desiredPath (UTF-8 no BOM, controlEpoch=$reservedEpoch, reason=incremented, currentEpoch=$committedEpoch, proofSha256=$($commit.proofSha256))"
    } catch {
      Write-Host "CONTROLLER_ABORTED: deployment change aborted; maintenance remains closed (IN_PROGRESS_CONTROLLER runId=$lockRunId)"
      throw
    }
    Get-Content -LiteralPath $desiredPath
    return
  } finally {
    if ($null -ne $hwmLock) { Release-FuguHwmLock -Lock $hwmLock }
    Release-FuguOpLock -Lock $opLock
  }
}

# ---- Bare synthetic legacy path: SYNTHETIC_ISOLATED + B0/H0 + explicit opt-in only. ----
if ($identity.targetClass -cne "SYNTHETIC_ISOLATED") {
  throw "LEGACY_ADOPT_REQUIRED: bootstrap is missing for target class $($identity.targetClass); initialize infra state via stage/rollback (-InitializeInfraState) first"
}
if (-not $AllowUnbootstrappedSynthetic) {
  throw "LEGACY_ADOPT_REQUIRED: bootstrap is missing; bare synthetic auto-numbering requires explicit -AllowUnbootstrappedSynthetic (SYNTHETIC_ISOLATED only)"
}
if (-not [string]::IsNullOrWhiteSpace($BackupRoot)) {
  $barePaths = Get-FuguInfraPaths -Target $targetCanonical -BackupRoot $BackupRoot -InstanceId $identity.instanceId
  if (Test-Path -LiteralPath $barePaths.hwm -PathType Leaf) {
    throw "DIRTY_ABORTED_REFUSED: external HWM exists without bootstrap (B0H1); bare synthetic path refused"
  }
}
$bareRunId = New-FuguRunId -Prefix "controller-bare"
$bareLock = Enter-FuguOpLock -Target $targetCanonical -RunId $bareRunId
try {
  $jsonDeployment = $null
  [Nullable[long]]$jsonEpoch = $null
  if (Test-Path -LiteralPath $desiredPath) {
    $rawJson = [System.IO.File]::ReadAllText($desiredPath, [System.Text.Encoding]::UTF8)
    if (-not [string]::IsNullOrWhiteSpace($rawJson)) {
      $parsed = $rawJson | ConvertFrom-Json
      if ($null -ne $parsed) {
        if ($parsed.PSObject.Properties['deploymentId'] -and -not [string]::IsNullOrWhiteSpace([string]$parsed.deploymentId)) {
          $jsonDeployment = ([string]$parsed.deploymentId).Trim()
        }
        if ($parsed.PSObject.Properties['controlEpoch'] -and $null -ne $parsed.controlEpoch) {
          $jsonEpoch = [long]$parsed.controlEpoch
        }
      }
    }
  }
  $dbInfo = Read-ControlContractDeployment -DbPath $dbPath
  $dbDeployment = $dbInfo.deploymentId
  $dbEpoch = $dbInfo.controlEpoch
  [long]$curEpoch = 0
  if ($null -ne $dbEpoch -and $dbEpoch -gt $curEpoch) { $curEpoch = $dbEpoch }
  if ($null -ne $jsonEpoch -and $jsonEpoch -gt $curEpoch) { $curEpoch = $jsonEpoch }
  $curDeployment = $null
  if ($dbDeployment) {
    $curDeployment = $dbDeployment
  } elseif ($jsonDeployment) {
    $curDeployment = $jsonDeployment
  }
  # Any explicitly supplied -ControlEpoch is an unreserved epoch here: the bare
  # synthetic path has no HWM RESERVED record to match, so it is always refused
  # (no downgrade-guard acceptance). Omit -ControlEpoch for legacy auto-numbering.
  if ($null -ne $ControlEpoch) {
    throw "UNRESERVED_EPOCH_REJECTED: bare synthetic path accepts no explicit -ControlEpoch (no HWM reservation exists to match)"
  }
  [long]$nextEpoch = 1
  $reason = "initial"
  if ($curEpoch -le 0) {
    $nextEpoch = 1
    $reason = "initial"
  } elseif ($curDeployment -and ($curDeployment -ceq $DeploymentId)) {
    $nextEpoch = $curEpoch
    $reason = "unchanged"
  } else {
    $nextEpoch = $curEpoch + 1
    $reason = "incremented"
  }
  $objBare = [pscustomobject][ordered]@{ deploymentId = $DeploymentId; controlEpoch = $nextEpoch; desiredState = $DesiredState }
  Write-FuguJsonAtomicReplace -Path $desiredPath -Object $objBare
  Write-Host "Wrote $desiredPath (UTF-8 no BOM, controlEpoch=$nextEpoch, reason=$reason, currentEpoch=$curEpoch)"
  Get-Content -LiteralPath $desiredPath
} finally {
  Release-FuguOpLock -Lock $bareLock
}
