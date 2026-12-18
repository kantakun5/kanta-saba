# B-221 Wave3 Lane W3-F safe maintenance tool (PowerShell 5.1 compatible, ASCII only).
# G3 technical line only: synthetic / verify-slot targets by default. slot-1 is
# always refused. Production-class paths are refused unless -AllowProduction is
# given explicitly (production contact is a non-goal of G3; the switch exists so
# the refusal is explicit, mirroring stage-prod -AllowProduction separation).
#
# Actions (-Action, mandatory):
#   checkpoint    WAL checkpoint for one registry-owned sqlite DB under op.lock.
#                 PRAGMA journal_mode is queried first; non-WAL is
#                 CHECKPOINT_NOT_APPLICABLE (never a fake (0,0,0) success).
#                 wal_checkpoint 3-column result (busy, log, checkpointed) is
#                 re-validated here: busy != 0 or log != checkpointed is
#                 CHECKPOINT_INCOMPLETE; negative log/checkpointed is
#                 CHECKPOINT_NOT_APPLICABLE. Default mode PASSIVE. TRUNCATE is
#                 refused unless -AllowTruncate is given AND the target server
#                 is proven stopped under op.lock (maintenance window only).
#   rotate-cold   COMPLETE_COLD generation rotation under <BackupRoot>/captures.
#                 A generation is deletable only when ALL hold: manifest and
#                 sidecar fully valid, not pinned, not within the newest
#                 -ColdKeepNewest generations, not the last healthy generation,
#                 not the newest awaiting confirmation, and a strictly newer
#                 same-instance COMPLETE_COLD successor has an independent
#                 full-restore ledger entry (kind=restore,
#                 fullRestoreVerified=true, bound to that successor's
#                 manifestSha256 and manifestEpoch). VerifyOnly / backup /
#                 diagnostic ledger entries never count as successor proof.
#   rotate-stage  plugin-backups/stage-* rotation (separate criteria from
#                 COMPLETE_COLD): pinned, current (newest), previous (2nd) and
#                 the newest -StageKeepNewest generations are protected.
#   verify-only   Read-only non-starting integrity verification of one capture
#                 (manifest/sidecar SHA, generationClass, instanceId/captureId,
#                 every manifest file size+SHA, extra-file scan, DB descriptors
#                 via sqlite-ops inspect on a temp COPY of the DB plus its
#                 -wal/-shm/-journal sidecars; the capture tree is never opened
#                 in place, so no -shm/-wal is created or rewritten there and
#                 repeated runs are idempotent). The result is NEVER
#                 full-restore evidence and must not be used as a deletion
#                 successor proof (output carries restoreEvidence=false).
#                 Read lock policy (R2 SubQ P2-17): verify-only and rotate
#                 audits intentionally do NOT take op.lock. Captures are
#                 immutable after atomic publish and audits never mutate; a
#                 concurrent apply revalidates successor proof and manifests
#                 under op.lock, and a racing verify can only fail closed
#                 (capture disappearing mid-read), never wrongly pass a
#                 deletion decision. Taking op.lock would also create lock
#                 files in the target, breaking read-only purity.
#   clean-temp    Deterministic %LOCALAPPDATA%\Temp\fugu-build sweep. All
#                 active worktrees from `git worktree list --porcelain` (or an
#                 injected -WorktreeListPath file) are reverse-computed with
#                 the Get-FuguBuildRoot slug-hash8 algorithm and fully
#                 excluded. Only direct children matching <slug>-<hash8>,
#                 non-reparse, older than -TempMinAgeHours, lock-free and not
#                 referenced by running java/gradle/powershell/pwsh command
#                 lines are deletable. CIM failure / worktree-list failure /
#                 process reference means enumerate-only (never delete).
#
# Deletion safety contract:
#   - Deletion NEVER happens by default. rotate-* and clean-temp delete only
#     with explicit -Apply. -DryRun always wins over -Apply (audit only).
#   - Apply rotations run under op.lock (immediate OP_LOCK_BUSY refusal when
#     held by another run) and are fail-closed on free-space shortage:
#     -MinFreeBytes is an explicit caller policy (default 0 = disabled, echoed
#     in every output; G3 training must pass it explicitly). When the injected
#     or real free space is below -MinFreeBytes the run stops with
#     FREE_SPACE_INSUFFICIENT / severity CRITICAL and deletes nothing.
#     -FreeBytesOverride (>=0) injects the free-space reading for tests so no
#     real disk is filled.
#   - Absolute protections: last healthy COMPLETE_COLD, pinned generations,
#     newest awaiting confirmation, quarantine/, .staging/.tmp trees,
#     reparse points and ownership-unknown entries are never deleted.
#   - Ledger integrity on capture deletion: Inspect-FuguInfraState requires
#     every active verification-ledger entry to reference an existing capture
#     manifest. Therefore, before deleting a capture, its whole
#     verification-ledger/<captureId>/ subtree is EVACUATED (moved, not
#     deleted) to <BackupRoot>/state/<instanceId>/retired-ledger/<captureId>/
#     (CreateNew semantics: a pre-existing retired destination aborts the run
#     before any deletion). Evidence is preserved outside the active ledger
#     scan root, and a post-delete Inspect proves no corruption.
#
# Pin definitions (documented, all mechanisms coexist):
#   - COMPLETE_COLD: -PinnedCaptureIds <id...>, a marker file
#     <BackupRoot>/captures/<captureId>/maintenance.pin, a captureId of the
#     form pre-deploy-* (master plan section 7.1), or manifest "pinned": true.
#   - stage-*: -PinnedStageNames <name...> and/or marker file
#     <Target>/plugin-backups/<stage>/maintenance.pin, and/or
#     "pinned": true in that stage manifest.json.
#
# Generation ordering (never directory mtime alone):
#   - stage-*: rank key is manifest createdAtUtc parsed as a UTC DateTime,
#     then the stage- directory-name timestamp (yyyyMMdd-HHmmss, local naive
#     converted to UTC, optional -N suffix), then directory mtime only as a
#     last resort. Creating maintenance.pin therefore cannot change rank,
#     current/previous, or the newest-10 retention set.
#   - COMPLETE_COLD: highestControlEpoch, then captureCompletedAtUtc parsed
#     as a UTC DateTime (timezone offsets honored; unparseable dates are
#     DATE_INVALID_PROTECTED and never count as a newer successor).
#
# Fixture-injection gate (R1 F-06): -BuildRoot, -WorktreeListPath,
# -ProcessCommandLinesPath, -RepoRoot, -FreeBytesOverride, -NowUtc and
# -ForceCimFailure are test seams. Using any of them without the explicit
# -TestFixtureOnly switch is refused (TEST_FIXTURE_ONLY_REQUIRED). With
# -TestFixtureOnly, clean-temp refuses the real %LOCALAPPDATA%\Temp\fugu-build
# root (and refuses to run there without an explicit synthetic -BuildRoot).
# A future -NowUtc (beyond +5min skew) is refused (NOW_UTC_FUTURE_REFUSED).
# FUGU_BUILD_ROOT (SubQ P2-12, R2 P2-03): when set, Get-FuguBuildRoot
# short-circuits to that single root for every worktree, so reverse computation
# alone cannot prove exclusion; the env root path and its leaf name are added
# to the exclusion set (ENV_BUILD_ROOT_PROTECTED), an uninterpretable
# (non-rooted) value forces enumerate-only, and any overlap between the env
# root and the scan root (equal, ancestor, or inside the scan root/a
# candidate) also forces enumerate-only with zero deletions.
# FUGU_BUILD_LEGACY=1 (SubQ P2-15) likewise forces enumerate-only because the
# legacy shared root makes per-worktree reverse exclusion inaccurate.
#
# Explicit policy defaults echoed in every structured output (no hidden values):
#   -ColdKeepNewest  = 1   (newest COMPLETE_COLD always awaits confirmation)
#   -StageKeepNewest = 10  (frozen manifest value: newest 10 stage generations)
#   -TempMinAgeHours = 24  (frozen manifest value: fugu-build entries >24h)
#   -MinFreeBytes    = 0   (audit only; -Apply rotation REQUIRES > 0 explicit,
#                           else MIN_FREE_BYTES_REQUIRED fail-closed)
#   -CheckpointMode  = PASSIVE
#
# Out of scope: log rotation (master plan 7.1 logs/*.log.gz, crash-reports,
# playit/watchdog logs) is NOT implemented here; it needs its own batch/policy
# outside the B-221f two-file ownership.
param(
  [Parameter(Mandatory=$true)][ValidateSet("checkpoint","rotate-cold","rotate-stage","verify-only","clean-temp")][string]$Action,
  [string]$Target = "",
  [string]$BackupRoot = "",
  [string]$CaptureId = "",
  [string]$DbRelPath = "",
  [string]$DbPath = "",
  [ValidateSet("PASSIVE","FULL","RESTART","TRUNCATE")][string]$CheckpointMode = "PASSIVE",
  [switch]$AllowTruncate,
  [switch]$DryRun,
  [switch]$Apply,
  [switch]$AllowProduction,
  [string]$RunId = "",
  [int]$ColdKeepNewest = 1,
  [int]$StageKeepNewest = 10,
  [long]$MinFreeBytes = 0,
  [long]$FreeBytesOverride = -1,
  [string[]]$PinnedCaptureIds = @(),
  [string[]]$PinnedStageNames = @(),
  [string]$BuildRoot = "",
  [string]$WorktreeListPath = "",
  [string]$RepoRoot = "",
  [int]$TempMinAgeHours = 24,
  [string]$NowUtc = "",
  [switch]$ForceCimFailure,
  [string]$ProcessCommandLinesPath = "",
  [switch]$TestFixtureOnly
)
$ErrorActionPreference = "Stop"
. (Join-Path $PSScriptRoot "lib\infra-common.ps1")

if ($ColdKeepNewest -lt 1) { throw "POLICY_INVALID: -ColdKeepNewest must be >= 1" }
if ($StageKeepNewest -lt 1) { throw "POLICY_INVALID: -StageKeepNewest must be >= 1" }
if ($TempMinAgeHours -lt 0) { throw "POLICY_INVALID: -TempMinAgeHours must be >= 0" }
if ($MinFreeBytes -lt 0) { throw "POLICY_INVALID: -MinFreeBytes must be >= 0" }
if ($FreeBytesOverride -lt -1) { throw "POLICY_INVALID: -FreeBytesOverride must be >= -1" }
if ([string]::IsNullOrWhiteSpace($RunId)) { $RunId = New-FuguRunId -Prefix "maint" }
Assert-FuguRunIdValid -Value $RunId
$script:MaintRunId = $RunId
$script:MaintEffectiveApply = ($Apply -and -not $DryRun)
# R1 F-06: fixture-injection parameters are test seams and are refused unless
# -TestFixtureOnly is given explicitly. A future -NowUtc is refused outright.
$script:MaintFixtureParamsUsed = @()
if (-not [string]::IsNullOrWhiteSpace($BuildRoot)) { $script:MaintFixtureParamsUsed += "-BuildRoot" }
if (-not [string]::IsNullOrWhiteSpace($WorktreeListPath)) { $script:MaintFixtureParamsUsed += "-WorktreeListPath" }
if (-not [string]::IsNullOrWhiteSpace($ProcessCommandLinesPath)) { $script:MaintFixtureParamsUsed += "-ProcessCommandLinesPath" }
if (-not [string]::IsNullOrWhiteSpace($RepoRoot)) { $script:MaintFixtureParamsUsed += "-RepoRoot" }
if (-not [string]::IsNullOrWhiteSpace($NowUtc)) { $script:MaintFixtureParamsUsed += "-NowUtc" }
if ($FreeBytesOverride -ge 0) { $script:MaintFixtureParamsUsed += "-FreeBytesOverride" }
if ($ForceCimFailure) { $script:MaintFixtureParamsUsed += "-ForceCimFailure" }
if ($script:MaintFixtureParamsUsed.Count -gt 0 -and -not $TestFixtureOnly) {
  throw "TEST_FIXTURE_ONLY_REQUIRED: fixture injection parameter(s) $($script:MaintFixtureParamsUsed -join ',') require explicit -TestFixtureOnly"
}
if (-not [string]::IsNullOrWhiteSpace($NowUtc)) {
  $parsedNow = $null
  try { $parsedNow = [System.DateTimeOffset]::Parse($NowUtc, [System.Globalization.CultureInfo]::InvariantCulture).UtcDateTime } catch { throw "NOW_UTC_INVALID: -NowUtc cannot be parsed" }
  if ($parsedNow -gt [System.DateTime]::UtcNow.AddMinutes(5)) { throw "NOW_UTC_FUTURE_REFUSED: -NowUtc must not be in the future (5min skew allowed)" }
}

function Get-MaintPropValue {
  param($Obj, [string[]]$Names)
  if ($null -eq $Obj) { return $null }
  foreach ($n in $Names) {
    try {
      if ($Obj.PSObject.Properties[$n]) { return $Obj.$n }
    } catch {}
  }
  return $null
}
function ConvertTo-MaintUtcTicks {
  param($Value)
  if ($null -eq $Value -or [string]::IsNullOrWhiteSpace([string]$Value)) { return $null }
  try {
    $dto = [System.DateTimeOffset]::Parse([string]$Value, [System.Globalization.CultureInfo]::InvariantCulture)
    return [long]$dto.UtcDateTime.Ticks
  } catch { return $null }
}
function Test-MaintRelPathSafe {
  param($RelRaw)
  if ($null -eq $RelRaw) { return $false }
  $rel = [string]$RelRaw
  if ([string]::IsNullOrWhiteSpace($rel)) { return $false }
  if ($rel -match '[\x00-\x1F\x7F]') { return $false }
  if ($rel.StartsWith("/") -or $rel.StartsWith("\")) { return $false }
  if ($rel -match '^[A-Za-z]:') { return $false }
  $norm = $rel.Replace('\', '/')
  foreach ($seg in $norm.Split('/')) {
    if ($seg -eq "" -or $seg -eq "." -or $seg -eq "..") { return $false }
    if ($seg.Contains(":")) { return $false }
  }
  return $true
}
function Get-MaintEmptyRelatedCount {
  param([array]$Processes)
  $count = 0
  foreach ($pr in @($Processes)) {
    $pn = ([string](Get-MaintPropValue -Obj $pr -Names @("name"))).ToLowerInvariant()
    $relevant = ($pn -like "java*") -or ($pn -like "gradle*") -or ($pn -like "powershell*") -or ($pn -like "pwsh*")
    if (-not $relevant) { continue }
    $cmdVal = Get-MaintPropValue -Obj $pr -Names @("commandLine")
    if ($null -eq $cmdVal -or [string]::IsNullOrWhiteSpace([string]$cmdVal)) { $count++ }
  }
  return [int]$count
}
function ConvertTo-MaintNormLower {
  param([string]$PathText)
  if ([string]::IsNullOrWhiteSpace($PathText)) { return "" }
  $full = $PathText
  try { $full = ConvertTo-FuguCanonicalPathText -PathText $PathText } catch { try { $full = [System.IO.Path]::GetFullPath($PathText) } catch {} }
  $norm = $full.Replace('\', '/')
  if ($norm.Length -gt 3) { $norm = $norm.TrimEnd('/') }
  return $norm.ToLowerInvariant()
}
function Assert-MaintIdentityAllowed {
  param($Identity, [string]$Label)
  if ([string]$Identity.targetClass -eq "VERIFY_SLOT_1_PROTECTED") {
    throw "SLOT1_REFUSED: $Label is verify slot-1 (Desktop\26.2), which maintenance tooling never touches"
  }
  if ([string]$Identity.targetClass -eq "PRODUCTION_PROTECTED") {
    if (-not $AllowProduction) { throw "PRODUCTION_REFUSED: $Label is a production path; pass explicit -AllowProduction only in a separately approved production run (G3 non-goal)" }
    return
  }
  if (-not $Identity.isAllowed) {
    throw "TARGET_REFUSED: $Label class $($Identity.targetClass) is not an allowed synthetic/verify-slot target"
  }
}
function Assert-MaintLockClear {
  param([Parameter(Mandatory=$true)][string]$TargetCanonical)
  # R2 SubQ P2-16: apply operations must refuse while maintenance.lock.json
  # reports any non-CLEAR state (or is corrupt). Missing lock file = CLEAR.
  $maintState = $null
  if (Get-Command Get-FuguMaintenanceLockState -ErrorAction SilentlyContinue) {
    $maintState = Get-FuguMaintenanceLockState -Target $TargetCanonical
  } else {
    $maintState = [pscustomobject][ordered]@{ exists = $false; state = "CLEAR"; corrupt = $false }
  }
  if ($maintState.corrupt) { throw "MAINTENANCE_LOCK_REFUSED: maintenance.lock.json is corrupt" }
  if ($maintState.exists -and [string]$maintState.state -cne "CLEAR") {
    throw "MAINTENANCE_LOCK_REFUSED: maintenance.lock.json state is $($maintState.state) (not CLEAR)"
  }
}
function Test-MaintPathUnderRoot {
  param([string]$ChildNorm, [string]$RootNorm)
  if ([string]::IsNullOrEmpty($ChildNorm) -or [string]::IsNullOrEmpty($RootNorm)) { return $false }
  return ($ChildNorm -eq $RootNorm -or $ChildNorm.StartsWith($RootNorm + "/", [System.StringComparison]::Ordinal))
}
function Get-MaintFreeBytes {
  param([string]$PathForDrive)
  if ($FreeBytesOverride -ge 0) { return [long]$FreeBytesOverride }
  try {
    $full = [System.IO.Path]::GetFullPath($PathForDrive)
    $root = [System.IO.Path]::GetPathRoot($full)
    $drive = New-Object System.IO.DriveInfo($root)
    return [long]$drive.AvailableFreeSpace
  } catch { return [long]-1 }
}
function Split-MaintCsvList {
  param([string[]]$Values)
  $out = New-Object System.Collections.Generic.List[string]
  foreach ($v in @($Values)) {
    foreach ($part in ([string]$v -split ",")) {
      $t = $part.Trim()
      if (-not [string]::IsNullOrEmpty($t)) { $out.Add($t) }
    }
  }
  return @($out.ToArray())
}
function Remove-MaintSafeTree {
  param([Parameter(Mandatory=$true)][string]$Root, [Parameter(Mandatory=$true)][string]$AllowedParent)
  $rootFull = [System.IO.Path]::GetFullPath($Root)
  if ($rootFull.Length -gt 3) { $rootFull = $rootFull.TrimEnd('\', '/') }
  $parentFull = [System.IO.Path]::GetFullPath($AllowedParent)
  if ($parentFull.Length -gt 3) { $parentFull = $parentFull.TrimEnd('\', '/') }
  $rootParent = Split-Path -Parent $rootFull
  if (-not [string]::Equals($rootParent.TrimEnd('\', '/'), $parentFull.TrimEnd('\', '/'), [System.StringComparison]::OrdinalIgnoreCase)) {
    throw "SAFE_DELETE_REFUSED: delete root parent does not equal the allowed parent"
  }
  $rootItem = Get-Item -LiteralPath $rootFull -Force -ErrorAction Stop
  if (Test-FuguItemIsReparsePoint -Item $rootItem) { throw "REPARSE_POINT_REFUSED: delete root is a reparse point" }
  Assert-FuguNoReparsePoint -Path $rootFull -StopPath $parentFull
  if ($rootItem.PSIsContainer) {
    # Pre-scan must prove the whole tree reparse-free before any byte is removed.
    $treeFiles = @(Get-FuguFilesRecursively -Root $rootFull)
    # Exclusive-open pre-check: a locked file must fail BEFORE any deletion in
    # this tree (no partial tree loss; caller rollback stays possible).
    foreach ($tf in $treeFiles) {
      $tfStream = $null
      try {
        $tfStream = New-Object System.IO.FileStream($tf.FullName, [System.IO.FileMode]::Open, [System.IO.FileAccess]::Read, [System.IO.FileShare]::None)
      } catch { throw "SAFE_DELETE_LOCKED: file is locked, tree deletion refused before any removal" } finally { if ($null -ne $tfStream) { $tfStream.Dispose() } }
    }
    [System.IO.Directory]::Delete($rootFull, $true)
  } else {
    [System.IO.File]::Delete($rootFull)
  }
  if (Test-Path -LiteralPath $rootFull) { throw "SAFE_DELETE_FAILED: path still exists after deletion" }
}
function Test-MaintTreeExclusiveOpenable {
  param([Parameter(Mandatory=$true)][string]$Root)
  $files = @()
  try { $files = @(Get-FuguFilesRecursively -Root $Root) } catch { return [pscustomobject][ordered]@{ ok = $false; lockedRel = $null; error = ([string]$_.Exception.Message) } }
  foreach ($f in $files) {
    $stream = $null
    try {
      $stream = New-Object System.IO.FileStream($f.FullName, [System.IO.FileMode]::Open, [System.IO.FileAccess]::Read, [System.IO.FileShare]::None)
    } catch {
      return [pscustomobject][ordered]@{ ok = $false; lockedRel = [string]$f.Name; error = "LOCKED" }
    } finally { if ($null -ne $stream) { $stream.Dispose() } }
  }
  return [pscustomobject][ordered]@{ ok = $true; lockedRel = $null; error = $null }
}
function Read-MaintCaptureManifest {
  param([Parameter(Mandatory=$true)][string]$CaptureDir)
  $errors = New-Object System.Collections.Generic.List[string]
  $manifestPath = Join-Path $CaptureDir "backup-manifest.json"
  $sidecarPath = Join-Path $CaptureDir "backup-manifest.sha256.json"
  $manifest = $null
  $manifestSha = $null
  $sidecar = $null
  $leaf = Split-Path -Leaf ($CaptureDir.TrimEnd('\', '/'))
  if (-not (Test-Path -LiteralPath $manifestPath -PathType Leaf)) { $errors.Add("MANIFEST_MISSING") }
  if (-not (Test-Path -LiteralPath $sidecarPath -PathType Leaf)) { $errors.Add("SIDECAR_MISSING") }
  if ($errors.Count -eq 0) {
    try { $manifestSha = Get-FuguSha256HexOfFile -Path $manifestPath } catch { $errors.Add("MANIFEST_UNREADABLE") }
    $sideRead = Read-FuguJsonSafe -Path $sidecarPath
    if (-not $sideRead.parseOk) { $errors.Add("SIDECAR_UNPARSEABLE") } else { $sidecar = $sideRead.object }
    $manRead = Read-FuguJsonSafe -Path $manifestPath
    if (-not $manRead.parseOk) { $errors.Add("MANIFEST_UNPARSEABLE") } else { $manifest = $manRead.object }
  }
  if ($null -ne $manifest -and $null -ne $sidecar) {
    $sideSha = Get-MaintPropValue -Obj $sidecar -Names @("manifestSha256")
    if ([string]::IsNullOrWhiteSpace([string]$sideSha)) { $errors.Add("SIDECAR_SHA_MISSING") }
    elseif ([string]$sideSha -cne ([string]$manifestSha).ToLowerInvariant()) { $errors.Add("SIDECAR_SHA_MISMATCH") }
    $sideCap = Get-MaintPropValue -Obj $sidecar -Names @("captureId")
    if ($null -ne $sideCap -and [string]$sideCap -cne $leaf) { $errors.Add("SIDECAR_CAPTURE_MISMATCH") }
    $sideGen = Get-MaintPropValue -Obj $sidecar -Names @("generationId")
    $manGen = Get-MaintPropValue -Obj $manifest -Names @("generationId")
    if ($null -ne $sideGen -and $null -ne $manGen -and ([string]$sideGen).ToLowerInvariant() -cne ([string]$manGen).ToLowerInvariant()) { $errors.Add("SIDECAR_GENERATION_MISMATCH") }
    $sideEpoch = Get-MaintPropValue -Obj $sidecar -Names @("highestControlEpoch")
    $manEpoch = Get-MaintPropValue -Obj $manifest -Names @("highestControlEpoch")
    if ($null -ne $sideEpoch -and $null -ne $manEpoch) {
      try { if ([long]$sideEpoch -ne [long]$manEpoch) { $errors.Add("SIDECAR_EPOCH_MISMATCH") } } catch { $errors.Add("EPOCH_INVALID") }
    }
  }
  if ($null -ne $manifest) {
    $capId = Get-MaintPropValue -Obj $manifest -Names @("captureId")
    if ([string]::IsNullOrWhiteSpace([string]$capId)) { $errors.Add("CAPTURE_ID_MISSING") }
    elseif ([string]$capId -cne $leaf) { $errors.Add("CAPTURE_ID_MISMATCH") }
    $inst = Get-MaintPropValue -Obj $manifest -Names @("instanceId")
    if ([string]::IsNullOrWhiteSpace([string]$inst)) { $errors.Add("INSTANCE_ID_MISSING") }
    $genClass = Get-MaintPropValue -Obj $manifest -Names @("generationClass")
    if ([string]::IsNullOrWhiteSpace([string]$genClass)) { $errors.Add("GENERATION_CLASS_MISSING") }
    $epochVal = Get-MaintPropValue -Obj $manifest -Names @("highestControlEpoch")
    if ($null -eq $epochVal) { $errors.Add("EPOCH_MISSING") }
    else { try { if ([long]$epochVal -lt 0) { $errors.Add("EPOCH_INVALID") } } catch { $errors.Add("EPOCH_INVALID") } }
  }
  return [pscustomobject][ordered]@{ valid = ($errors.Count -eq 0); errors = @($errors.ToArray()); manifest = $manifest; sidecar = $sidecar; manifestSha256 = $manifestSha; manifestPath = $manifestPath }
}
function Get-MaintLedgerEntries {
  param([Parameter(Mandatory=$true)][string]$BackupCanonical, [Parameter(Mandatory=$true)][string]$CaptureId)
  $root = Join-Path $BackupCanonical (Join-Path "verification-ledger" $CaptureId)
  $out = New-Object System.Collections.Generic.List[object]
  if (-not (Test-Path -LiteralPath $root)) { return @() }
  $files = @(Get-FuguFilesRecursively -Root $root | Where-Object { $_.Name -like "*.json" })
  foreach ($lf in $files) {
    $r = Read-FuguJsonSafe -Path $lf.FullName
    $kindFromPath = Split-Path -Leaf (Split-Path -Parent $lf.FullName)
    $out.Add([pscustomobject][ordered]@{ path = $lf.FullName; fileName = $lf.Name; parseOk = [bool]$r.parseOk; object = $(if ($r.parseOk) { $r.object } else { $null }); kindFromPath = $kindFromPath })
  }
  return @($out.ToArray())
}
function Test-MaintSuccessorVerified {
  param([Parameter(Mandatory=$true)]$Candidate, [Parameter(Mandatory=$true)][array]$ValidGenerations, [Parameter(Mandatory=$true)][string]$BackupCanonical)
  foreach ($gen in @($ValidGenerations)) {
    if ([string]$gen.instanceId -cne [string]$Candidate.instanceId) { continue }
    if ([string]$gen.captureId -ceq [string]$Candidate.captureId) { continue }
    # R1 SubQ P2-10: an unparseable completion date can never be a successor.
    if ($null -eq (Get-MaintPropValue -Obj $gen -Names @("completedTicks"))) { continue }
    $isNewer = $false
    if ([long]$gen.epoch -gt [long]$Candidate.epoch) { $isNewer = $true }
    elseif ([long]$gen.epoch -eq [long]$Candidate.epoch) {
      # Compare parsed UTC ticks, never raw strings (TZ offsets honored).
      $genTicks = Get-MaintPropValue -Obj $gen -Names @("completedTicks")
      $candTicks = Get-MaintPropValue -Obj $Candidate -Names @("completedTicks")
      if ($null -ne $genTicks -and $null -ne $candTicks -and [long]$genTicks -gt [long]$candTicks) { $isNewer = $true }
    }
    if (-not $isNewer) { continue }
    $entries = @(Get-MaintLedgerEntries -BackupCanonical $BackupCanonical -CaptureId ([string]$gen.captureId))
    foreach ($le in $entries) {
      if (-not $le.parseOk -or $null -eq $le.object) { continue }
      # R1 F-03: kind is mandatory, must equal the path folder
      # (verification-ledger/<captureId>/<kind>/), and runId is mandatory and
      # must match the ledger file name <runId>.json. Any missing/mismatched
      # binding is simply not successor evidence.
      $kind = Get-MaintPropValue -Obj $le.object -Names @("kind")
      if ($null -eq $kind -or [string]::IsNullOrWhiteSpace([string]$kind)) { continue }
      if ([string]$kind -cne "restore") { continue }
      if ([string]$kind -ine [string]$le.kindFromPath) { continue }
      $eRun = Get-MaintPropValue -Obj $le.object -Names @("runId")
      if ($null -eq $eRun -or [string]::IsNullOrWhiteSpace([string]$eRun)) { continue }
      if ([string]$le.fileName -cne ([string]$eRun + ".json")) { continue }
      # Only a real restore ledger entry counts. verify-only/backup/diagnostic
      # entries are never full-restore evidence, even if a stray flag is set.
      $verified = Get-MaintPropValue -Obj $le.object -Names @("fullRestoreVerified")
      if ($verified -ne $true) { continue }
      $eInst = Get-MaintPropValue -Obj $le.object -Names @("instanceId")
      if ([string]$eInst -cne [string]$gen.instanceId) { continue }
      $eCap = Get-MaintPropValue -Obj $le.object -Names @("captureId")
      if ([string]$eCap -cne [string]$gen.captureId) { continue }
      $eSha = Get-MaintPropValue -Obj $le.object -Names @("manifestSha256")
      if (([string]$eSha).ToLowerInvariant() -cne ([string]$gen.manifestSha256).ToLowerInvariant()) { continue }
      $eEpoch = Get-MaintPropValue -Obj $le.object -Names @("manifestEpoch")
      try { if ([long]$eEpoch -ne [long]$gen.epoch) { continue } } catch { continue }
      return [pscustomobject][ordered]@{ verified = $true; successorCaptureId = [string]$gen.captureId; evidenceRunId = [string]$eRun }
    }
  }
  return [pscustomobject][ordered]@{ verified = $false; successorCaptureId = $null; evidenceRunId = $null }
}
function Get-MaintColdPlan {
  param([Parameter(Mandatory=$true)][string]$BackupCanonical, [Parameter(Mandatory=$true)][string]$InstanceId)
  $capturesDir = Join-Path $BackupCanonical "captures"
  $entries = New-Object System.Collections.Generic.List[object]
  $invalidSameOrUnknown = 0
  $validGens = New-Object System.Collections.Generic.List[object]
  if (Test-Path -LiteralPath $capturesDir -PathType Container) {
    Assert-FuguNoReparsePoint -Path $capturesDir -StopPath $BackupCanonical
    $children = @(Get-ChildItem -LiteralPath $capturesDir -Force -ErrorAction Stop)
    foreach ($child in $children) {
      $name = [string]$child.Name
      if (-not $child.PSIsContainer) { continue }
      if ($name.StartsWith(".") -or $name -like "*.tmp") {
        $entries.Add([pscustomobject][ordered]@{ captureId = $name; deletable = $false; reasons = @("STAGING_PROTECTED"); successorVerified = $false; successorCaptureId = $null; epoch = $null })
        continue
      }
      if (Test-FuguItemIsReparsePoint -Item $child) {
        $entries.Add([pscustomobject][ordered]@{ captureId = $name; deletable = $false; reasons = @("REPARSE_POINT_PROTECTED"); successorVerified = $false; successorCaptureId = $null; epoch = $null })
        continue
      }
      if ($name -notmatch '^[A-Za-z0-9._-]+$' -or $name -eq "." -or $name -eq "..") {
        $entries.Add([pscustomobject][ordered]@{ captureId = $name; deletable = $false; reasons = @("INVALID_CAPTURE_ID_PROTECTED"); successorVerified = $false; successorCaptureId = $null; epoch = $null })
        continue
      }
      $info = Read-MaintCaptureManifest -CaptureDir $child.FullName
      if (-not $info.valid) {
        $manInst = $null
        if ($null -ne $info.manifest) { $manInst = Get-MaintPropValue -Obj $info.manifest -Names @("instanceId") }
        if ($null -eq $manInst -or [string]$manInst -ceq $InstanceId) { $invalidSameOrUnknown++ }
        elseif ([string]$manInst -cne $InstanceId) {
          $entries.Add([pscustomobject][ordered]@{ captureId = $name; deletable = $false; reasons = @("OTHER_INSTANCE_IGNORED"); successorVerified = $false; successorCaptureId = $null; epoch = $null })
          continue
        }
        $entries.Add([pscustomobject][ordered]@{ captureId = $name; deletable = $false; reasons = @("MANIFEST_INVALID") + @($info.errors); successorVerified = $false; successorCaptureId = $null; epoch = $null })
        continue
      }
      $man = $info.manifest
      $genClass = [string](Get-MaintPropValue -Obj $man -Names @("generationClass"))
      $manInst = [string](Get-MaintPropValue -Obj $man -Names @("instanceId"))
      if ($genClass -cne "COMPLETE_COLD") {
        $entries.Add([pscustomobject][ordered]@{ captureId = $name; deletable = $false; reasons = @("NOT_COMPLETE_COLD"); successorVerified = $false; successorCaptureId = $null; epoch = $null })
        continue
      }
      if ($manInst -cne $InstanceId) {
        $entries.Add([pscustomobject][ordered]@{ captureId = $name; deletable = $false; reasons = @("OTHER_INSTANCE_IGNORED"); successorVerified = $false; successorCaptureId = $null; epoch = $null })
        continue
      }
      $completed = Get-MaintPropValue -Obj $man -Names @("captureCompletedAtUtc")
      if ($null -eq $completed) { $completed = "" }
      $validGens.Add([pscustomobject][ordered]@{ captureId = $name; dir = $child.FullName; epoch = [long](Get-MaintPropValue -Obj $man -Names @("highestControlEpoch")); completedAtUtc = [string]$completed; completedTicks = (ConvertTo-MaintUtcTicks -Value $completed); instanceId = $manInst; manifestSha256 = [string]$info.manifestSha256; generationId = $(Get-MaintPropValue -Obj $man -Names @("generationId")); manifestPinned = $((Get-MaintPropValue -Obj $man -Names @("pinned")) -eq $true) })
    }
  }
  $sorted = @($validGens.ToArray() | Sort-Object @{ Expression = { [long]$_.epoch }; Descending = $true }, @{ Expression = { if ($null -eq $_.completedTicks) { [long]0 } else { [long]$_.completedTicks } }; Descending = $true }, @{ Expression = { [string]$_.captureId }; Descending = $true })
  $pinnedSet = @{}
  foreach ($p in @(Split-MaintCsvList -Values $PinnedCaptureIds)) { $pinnedSet[$p] = $true }
  $lastHealthyId = $null
  if ($sorted.Count -gt 0) { $lastHealthyId = [string]$sorted[0].captureId }
  $resultEntries = New-Object System.Collections.Generic.List[object]
  foreach ($e0 in $entries) { $resultEntries.Add($e0) }
  for ($i = 0; $i -lt $sorted.Count; $i++) {
    $gen = $sorted[$i]
    $reasons = New-Object System.Collections.Generic.List[string]
    $isPinned = ($pinnedSet.ContainsKey([string]$gen.captureId)) -or (Test-Path -LiteralPath (Join-Path $gen.dir "maintenance.pin") -PathType Leaf) -or ([string]$gen.captureId).ToLowerInvariant().StartsWith("pre-deploy-") -or ($gen.manifestPinned -eq $true)
    if ($null -eq $gen.completedTicks) { $reasons.Add("DATE_INVALID_PROTECTED") }
    if ($i -lt $ColdKeepNewest) { $reasons.Add("KEEP_NEWEST") }
    if ($i -eq 0) { $reasons.Add("NEWEST_AWAITING_CONFIRMATION") }
    if ([string]$gen.captureId -ceq [string]$lastHealthyId) { $reasons.Add("LAST_HEALTHY") }
    if ($isPinned) { $reasons.Add("PINNED") }
    $succ = Test-MaintSuccessorVerified -Candidate $gen -ValidGenerations @($validGens.ToArray()) -BackupCanonical $BackupCanonical
    $deletable = $false
    if ($reasons.Count -eq 0) {
      if ($succ.verified) { $deletable = $true } else { $reasons.Add("NO_VERIFIED_SUCCESSOR") }
    }
    $resultEntries.Add([pscustomobject][ordered]@{ captureId = [string]$gen.captureId; deletable = [bool]$deletable; reasons = @($reasons.ToArray()); successorVerified = [bool]$succ.verified; successorCaptureId = $succ.successorCaptureId; successorEvidenceRunId = $succ.evidenceRunId; epoch = [long]$gen.epoch; pinned = [bool]$isPinned; dir = [string]$gen.dir })
  }
  return [pscustomobject][ordered]@{ entries = @($resultEntries.ToArray()); validGenerations = @($validGens.ToArray()); invalidSameOrUnknown = [int]$invalidSameOrUnknown; capturesDir = $capturesDir }
}
function Get-MaintStagePlan {
  param([Parameter(Mandatory=$true)][string]$TargetCanonical)
  $stageRoot = Join-Path $TargetCanonical "plugin-backups"
  $pinnedSet = @{}
  foreach ($p in @(Split-MaintCsvList -Values $PinnedStageNames)) { $pinnedSet[$p] = $true }
  $items = New-Object System.Collections.Generic.List[object]
  if (Test-Path -LiteralPath $stageRoot -PathType Container) {
    Assert-FuguNoReparsePoint -Path $stageRoot -StopPath $TargetCanonical
    $children = @(Get-ChildItem -LiteralPath $stageRoot -Directory -Force -ErrorAction Stop | Where-Object { $_.Name -like "stage-*" })
    foreach ($child in $children) {
      $name = [string]$child.Name
      $reasons = New-Object System.Collections.Generic.List[string]
      $manifestPinned = $false
      $manifestOk = $true
      $createdRaw = $null
      if (Test-FuguItemIsReparsePoint -Item $child) { $reasons.Add("REPARSE_POINT_PROTECTED") }
      else {
        $manPath = Join-Path $child.FullName "manifest.json"
        if (-not (Test-Path -LiteralPath $manPath -PathType Leaf)) { $manifestOk = $false; $reasons.Add("MANIFEST_MISSING") }
        else {
          $mr = Read-FuguJsonSafe -Path $manPath
          if (-not $mr.parseOk) { $manifestOk = $false; $reasons.Add("MANIFEST_INVALID") }
          else {
            $pv = Get-MaintPropValue -Obj $mr.object -Names @("pinned")
            if ($pv -eq $true) { $manifestPinned = $true }
            $createdRaw = Get-MaintPropValue -Obj $mr.object -Names @("createdAtUtc")
          }
        }
      }
      $isPinned = ($pinnedSet.ContainsKey($name)) -or $manifestPinned -or (Test-Path -LiteralPath (Join-Path $child.FullName "maintenance.pin") -PathType Leaf)
      # R1 F-01 rank key priority: manifest createdAtUtc (parsed UTC) ->
      # directory-name timestamp (+ optional -N suffix) -> mtime (last resort).
      # R2 P2-04: -N suffix is a numeric tie-break regardless of key source
      # (createdAtUtc ties order by suffix number, so -10 beats -2).
      $orderKeySuffix = [long]0
      if ($name -match '^stage-\d{8}-\d{6}(?:-(\d+))?$' -and $Matches[1]) { try { $orderKeySuffix = [long]$Matches[1] } catch { $orderKeySuffix = [long]0 } }
      $orderKeyTicks = ConvertTo-MaintUtcTicks -Value $createdRaw
      $orderKeySource = $(if ($null -ne $orderKeyTicks) { "manifest-createdAtUtc" } else { "none" })
      if ($null -eq $orderKeyTicks -and $name -match '^stage-(\d{8}-\d{6})(?:-\d+)?$') {
        $nameTs = $Matches[1]
        try {
          $ldt = [System.DateTime]::ParseExact($nameTs, "yyyyMMdd-HHmmss", [System.Globalization.CultureInfo]::InvariantCulture)
          $ldtLocal = [System.DateTime]::SpecifyKind($ldt, [System.DateTimeKind]::Local)
          $orderKeyTicks = [long]$ldtLocal.ToUniversalTime().Ticks
          $orderKeySource = "name-timestamp"
        } catch { $orderKeyTicks = $null }
      }
      if ($null -eq $orderKeyTicks) {
        $orderKeyTicks = [long]$child.LastWriteTimeUtc.Ticks
        $orderKeySource = "mtime"
      }
      $items.Add([pscustomobject][ordered]@{ name = $name; dir = $child.FullName; lastWriteUtc = $child.LastWriteTimeUtc; orderKeyTicks = [long]$orderKeyTicks; orderKeySuffix = [long]$orderKeySuffix; orderKeySource = [string]$orderKeySource; preReasons = @($reasons.ToArray()); pinned = [bool]$isPinned; manifestOk = [bool]$manifestOk })
    }
  }
  $sorted = @($items.ToArray() | Sort-Object @{ Expression = { [long]$_.orderKeyTicks }; Descending = $true }, @{ Expression = { [long]$_.orderKeySuffix }; Descending = $true }, @{ Expression = { [string]$_.name }; Descending = $true })
  $result = New-Object System.Collections.Generic.List[object]
  $rank = -1
  for ($i = 0; $i -lt $sorted.Count; $i++) {
    $it = $sorted[$i]
    $reasons = New-Object System.Collections.Generic.List[string]
    foreach ($r in @($it.preReasons)) { $reasons.Add([string]$r) }
    # Reparse/ownership-unknown and corrupt/missing-manifest entries are
    # protected but never consume a generation rank slot (current/previous/
    # keep-newest count valid generations only, R2 P2-02).
    if (@($it.preReasons) -notcontains "REPARSE_POINT_PROTECTED" -and $it.manifestOk) {
      $rank++
      if ($rank -lt $StageKeepNewest) { $reasons.Add("KEEP_NEWEST") }
      if ($rank -eq 0) { $reasons.Add("CURRENT") }
      if ($rank -eq 1) { $reasons.Add("PREVIOUS") }
    }
    if ($it.pinned) { $reasons.Add("PINNED") }
    $result.Add([pscustomobject][ordered]@{ name = [string]$it.name; deletable = ($reasons.Count -eq 0); reasons = @($reasons.ToArray()); pinned = [bool]$it.pinned; orderKeySource = [string]$it.orderKeySource; dir = [string]$it.dir })
  }
  return [pscustomobject][ordered]@{ entries = @($result.ToArray()); stageRoot = $stageRoot }
}
function Get-MaintWorktreePaths {
  param([string]$RepoRootValue)
  if (-not [string]::IsNullOrWhiteSpace($WorktreeListPath)) {
    try {
      $text = [System.IO.File]::ReadAllText($WorktreeListPath, [System.Text.Encoding]::UTF8)
    } catch { return [pscustomobject][ordered]@{ ok = $false; paths = @(); reason = "WORKTREE_LIST_FAILED" } }
    $paths = New-Object System.Collections.Generic.List[string]
    foreach ($line in ($text -split "`r?`n")) {
      if ($line.StartsWith("worktree ")) { $p = $line.Substring(9).Trim(); if (-not [string]::IsNullOrEmpty($p)) { $paths.Add($p) } }
    }
    if ($paths.Count -eq 0) { return [pscustomobject][ordered]@{ ok = $false; paths = @(); reason = "WORKTREE_LIST_FAILED" } }
    return [pscustomobject][ordered]@{ ok = $true; paths = @($paths.ToArray()); reason = $null }
  }
  $repo = $RepoRootValue
  if ([string]::IsNullOrWhiteSpace($repo)) {
    try { $repo = Get-FuguRepoRoot } catch { $repo = Join-Path $PSScriptRoot "..\.." }
  }
  try {
    $psi = New-Object System.Diagnostics.ProcessStartInfo
    $psi.FileName = "git"
    $psi.Arguments = "-c core.quotepath=false -C `"$repo`" worktree list --porcelain"
    $psi.RedirectStandardOutput = $true; $psi.RedirectStandardError = $true; $psi.UseShellExecute = $false; $psi.CreateNoWindow = $true
    $psi.StandardOutputEncoding = [System.Text.Encoding]::UTF8; $psi.StandardErrorEncoding = [System.Text.Encoding]::UTF8
    $proc = [System.Diagnostics.Process]::Start($psi)
    $stdout = $proc.StandardOutput.ReadToEnd()
    $null = $proc.StandardError.ReadToEnd()
    $proc.WaitForExit()
    if ($proc.ExitCode -ne 0) { return [pscustomobject][ordered]@{ ok = $false; paths = @(); reason = "WORKTREE_LIST_FAILED" } }
    $paths = New-Object System.Collections.Generic.List[string]
    foreach ($line in ($stdout -split "`r?`n")) {
      if ($line.StartsWith("worktree ")) { $p = $line.Substring(9).Trim(); if (-not [string]::IsNullOrEmpty($p)) { $paths.Add($p) } }
    }
    if ($paths.Count -eq 0) { return [pscustomobject][ordered]@{ ok = $false; paths = @(); reason = "WORKTREE_LIST_FAILED" } }
    return [pscustomobject][ordered]@{ ok = $true; paths = @($paths.ToArray()); reason = $null }
  } catch { return [pscustomobject][ordered]@{ ok = $false; paths = @(); reason = "WORKTREE_LIST_FAILED" } }
}
function Get-MaintBuildDirName {
  param([Parameter(Mandatory=$true)][string]$WorktreePath)
  $real = $WorktreePath
  if (Get-Command Resolve-FuguRealPath -ErrorAction SilentlyContinue) {
    try { $real = Resolve-FuguRealPath $WorktreePath } catch { $real = $WorktreePath }
  }
  $norm = ([string]$real).Replace('\', '/').TrimEnd('/').ToLowerInvariant()
  $hashFull = Get-FuguSha256HexOfText -Text $norm
  $hash8 = $hashFull.Substring(0, 8)
  $leaf = ($norm -split "/")[-1]
  $slug = ($leaf -replace '[^a-zA-Z0-9_-]', '').ToLowerInvariant()
  if ([string]::IsNullOrEmpty($slug)) { $slug = "root" }
  if ($slug.Length -gt 24) { $slug = $slug.Substring(0, 24) }
  return ($slug + "-" + $hash8)
}
function Get-MaintProcessList {
  if ($ForceCimFailure) {
    return [pscustomobject][ordered]@{ ok = $false; processes = @(); reason = "CIM_INJECTED_FAILURE"; emptyRelatedCount = [long]0 }
  }
  if (-not [string]::IsNullOrWhiteSpace($ProcessCommandLinesPath)) {
    try {
      $raw = [System.IO.File]::ReadAllText($ProcessCommandLinesPath, [System.Text.Encoding]::UTF8)
      $parsed = $raw | ConvertFrom-Json
      $list = $null
      if ($parsed -is [System.Array]) { $list = $parsed }
      else {
        $inner = Get-MaintPropValue -Obj $parsed -Names @("processes")
        if ($null -ne $inner) { $list = @($inner) } else { $list = @($parsed) }
      }
      $out = New-Object System.Collections.Generic.List[object]
      foreach ($pr in @($list)) {
        $nm = Get-MaintPropValue -Obj $pr -Names @("Name", "name")
        $cmd = Get-MaintPropValue -Obj $pr -Names @("CommandLine", "commandLine")
        $pidVal = Get-MaintPropValue -Obj $pr -Names @("ProcessId", "processId", "pid", "Pid")
        $out.Add([pscustomobject][ordered]@{ name = $(if ($null -eq $nm) { "" } else { [string]$nm }); commandLine = $(if ($null -eq $cmd) { "" } else { [string]$cmd }); pid = $pidVal })
      }
      return [pscustomobject][ordered]@{ ok = $true; processes = @($out.ToArray()); reason = $null; emptyRelatedCount = [long](Get-MaintEmptyRelatedCount -Processes @($out.ToArray())) }
    } catch { return [pscustomobject][ordered]@{ ok = $false; processes = @(); reason = "CIM_INJECTED_SOURCE_FAILED"; emptyRelatedCount = [long]0 } }
  }
  try {
    $procs = @(Get-CimInstance Win32_Process -ErrorAction Stop)
    $out = New-Object System.Collections.Generic.List[object]
    foreach ($pr in $procs) {
      $out.Add([pscustomobject][ordered]@{ name = [string]$pr.Name; commandLine = [string]$pr.CommandLine; pid = $pr.ProcessId })
    }
    return [pscustomobject][ordered]@{ ok = $true; processes = @($out.ToArray()); reason = $null; emptyRelatedCount = [long](Get-MaintEmptyRelatedCount -Processes @($out.ToArray())) }
  } catch { return [pscustomobject][ordered]@{ ok = $false; processes = @(); reason = "CIM_FAILED"; emptyRelatedCount = [long]0 } }
}
function Resolve-MaintTargetAndBackup {
  param([bool]$NeedTarget, [bool]$NeedBackup)
  $ctx = [ordered]@{ identity = $null; targetCanonical = ""; backupCanonical = ""; backupIdentity = $null }
  if ($NeedTarget) {
    if ([string]::IsNullOrWhiteSpace($Target)) { throw "TARGET_REQUIRED: -Target is required for -Action $Action" }
    $identity = Resolve-FuguTargetIdentity -Target $Target
    Assert-MaintIdentityAllowed -Identity $identity -Label "target"
    $ctx["identity"] = $identity
    $ctx["targetCanonical"] = [string]$identity.canonicalPath
  }
  if ($NeedBackup) {
    if ([string]::IsNullOrWhiteSpace($BackupRoot)) { throw "BACKUP_ROOT_REQUIRED: -BackupRoot is required for -Action $Action" }
    $rootIdentity = Resolve-FuguTargetIdentity -Target $BackupRoot
    Assert-MaintIdentityAllowed -Identity $rootIdentity -Label "backup root"
    $ctx["backupIdentity"] = $rootIdentity
    $ctx["backupCanonical"] = [string]$rootIdentity.canonicalPath
  }
  if ($NeedTarget -and $NeedBackup) {
    $tNorm = ([string]$ctx["identity"].normalizedRealPath).TrimEnd('/').ToLowerInvariant()
    $bNorm = ([string]$ctx["backupIdentity"].normalizedRealPath).TrimEnd('/').ToLowerInvariant()
    if ($tNorm -eq $bNorm -or $bNorm.StartsWith($tNorm + "/") -or $tNorm.StartsWith($bNorm + "/")) {
      throw "BACKUP_ROOT_OVERLAP: backup root must not overlap the target"
    }
  }
  return [pscustomobject]$ctx
}
function Invoke-MaintCheckpoint {
  $ctx = Resolve-MaintTargetAndBackup -NeedTarget $true -NeedBackup $false
  $identity = $ctx.identity
  $targetCanonical = [string]$ctx.targetCanonical
  $rel = ""
  if (-not [string]::IsNullOrWhiteSpace($DbPath)) {
    $dbFull = ""
    try { $dbFull = ConvertTo-FuguCanonicalPathText -PathText $DbPath } catch { throw "DB_PATH_INVALID: -DbPath cannot be canonicalized" }
    $dbNorm = ConvertTo-MaintNormLower -PathText $dbFull
    $tNorm = ConvertTo-MaintNormLower -PathText $targetCanonical
    if (-not (Test-MaintPathUnderRoot -ChildNorm $dbNorm -RootNorm $tNorm) -or $dbNorm -eq $tNorm) { throw "DB_OUTSIDE_TARGET: -DbPath must be inside -Target" }
    $rel = $dbNorm.Substring($tNorm.Length).TrimStart('/')
  } elseif (-not [string]::IsNullOrWhiteSpace($DbRelPath)) {
    $rel = $DbRelPath.Trim().TrimStart('\', '/').Replace('\', '/')
  } else { throw "DB_REQUIRED: -DbRelPath or -DbPath is required for checkpoint" }
  if ($rel -match "(^|/)\.\.(/|$)" -or $rel.Contains(":")) { throw "DB_REL_INVALID: unsafe db relative path" }
  # Registry ownership (effective-path aware, with registry fallback).
  $registry = Get-FuguAssetRegistry
  $owned = @{}
  try {
    $eff = Resolve-FuguEffectiveAssets -Target $targetCanonical
    foreach ($en in @($eff.entries)) {
      if ([string]$en.category -eq "sqlite" -and -not [string]::IsNullOrWhiteSpace([string]$en.effectiveRelPath)) {
        $k = ([string]$en.effectiveRelPath).Replace('\', '/').ToLowerInvariant()
        $owned[$k] = [pscustomobject][ordered]@{ id = [string]$en.id; schemaNamespace = [string]$en.schemaNamespace }
      }
    }
    foreach ($en in @($eff.entries)) {
      if ([string]$en.category -eq "sqlite" -and $en.resolvedAbsPath) {
        try {
          $ak = ConvertTo-MaintNormLower -PathText ([string]$en.resolvedAbsPath)
          $tn = ConvertTo-MaintNormLower -PathText $targetCanonical
          if (Test-MaintPathUnderRoot -ChildNorm $ak -RootNorm $tn) { $owned[$ak.Substring($tn.Length).TrimStart('/')] = [pscustomobject][ordered]@{ id = [string]$en.id; schemaNamespace = [string]$en.schemaNamespace } }
        } catch {}
      }
    }
  } catch {}
  foreach ($e in @($registry.sqlite)) {
    $k = ([string]$e.relPath).Replace('\', '/').ToLowerInvariant()
    if (-not $owned.ContainsKey($k)) { $owned[$k] = [pscustomobject][ordered]@{ id = [string]$e.id; schemaNamespace = [string]$e.schemaNamespace } }
  }
  $relLower = $rel.ToLowerInvariant()
  if (-not $owned.ContainsKey($relLower)) { throw "DB_NOT_REGISTERED: db relPath is not a registry-owned sqlite asset (effective path aware)" }
  $ownerEntry = $owned[$relLower]
  $dbAbs = Join-Path $targetCanonical ($rel.Replace('/', '\'))
  if (-not (Test-Path -LiteralPath $dbAbs -PathType Leaf)) { throw "DB_MISSING: registered db file is missing" }
  Assert-FuguNoReparsePoint -Path $dbAbs -StopPath $targetCanonical
  if ($CheckpointMode -ceq "TRUNCATE" -and -not $AllowTruncate) {
    throw "TRUNCATE_REFUSED: TRUNCATE checkpoint requires explicit -AllowTruncate in a maintenance window (stopped target under op.lock); default PASSIVE refused to force"
  }
  $resultCode = "CHECKPOINT_NOT_APPLICABLE"
  $journalMode = $null; $busy = $null; $log = $null; $checkpointed = $null; $ok = $false
  $lock = Enter-FuguOpLock -Target $targetCanonical -RunId $RunId
  try {
    Assert-FuguMaintenanceFlagAbsent -Target $targetCanonical
    Assert-MaintLockClear -TargetCanonical $targetCanonical
    $insp = Invoke-FuguSqliteOps -ArgumentList @("inspect", $dbAbs, [string]$ownerEntry.schemaNamespace)
    $journalMode = Get-MaintPropValue -Obj $insp -Names @("journalMode")
    if ([string]::IsNullOrEmpty([string]$journalMode) -or ([string]$journalMode).ToLowerInvariant() -cne "wal") {
      $resultCode = "CHECKPOINT_NOT_APPLICABLE"
    } else {
      if ($CheckpointMode -ceq "TRUNCATE") {
        try { $null = Assert-FuguTargetServerStopped -Target $targetCanonical } catch { throw "TRUNCATE_REQUIRES_STOPPED: $($_.Exception.Message)" }
      }
      $cp = Invoke-FuguSqliteOps -ArgumentList @("checkpoint", $dbAbs, $CheckpointMode)
      $hasBusy = ($null -ne (Get-MaintPropValue -Obj $cp -Names @("busy")))
      $hasLog = ($null -ne (Get-MaintPropValue -Obj $cp -Names @("log")))
      $hasCk = ($null -ne (Get-MaintPropValue -Obj $cp -Names @("checkpointed")))
      if (-not ($hasBusy -and $hasLog -and $hasCk)) {
        $resultCode = "CHECKPOINT_INCOMPLETE"
      } else {
        try { $busy = [long](Get-MaintPropValue -Obj $cp -Names @("busy")); $log = [long](Get-MaintPropValue -Obj $cp -Names @("log")); $checkpointed = [long](Get-MaintPropValue -Obj $cp -Names @("checkpointed")) } catch { $resultCode = "CHECKPOINT_INCOMPLETE" }
        if ($resultCode -ceq "CHECKPOINT_NOT_APPLICABLE") {
          if ($log -lt 0 -or $checkpointed -lt 0) { $resultCode = "CHECKPOINT_NOT_APPLICABLE" }
          elseif ($busy -ne 0 -or $log -ne $checkpointed) { $resultCode = "CHECKPOINT_INCOMPLETE" }
          elseif ((Get-MaintPropValue -Obj $cp -Names @("ok")) -ne $true) { $resultCode = "CHECKPOINT_INCOMPLETE" }
          else { $resultCode = "CHECKPOINT_OK"; $ok = $true }
        }
        if ($resultCode -ceq "CHECKPOINT_INCOMPLETE" -and $null -ne $log -and ($log -lt 0 -or $checkpointed -lt 0)) { $resultCode = "CHECKPOINT_NOT_APPLICABLE" }
      }
    }
  } finally { Release-FuguOpLock -Lock $lock }
  $exitCode = $(if ($ok) { 0 } else { 2 })
  $out = [pscustomobject][ordered]@{ ok = [bool]$ok; action = "checkpoint"; code = $resultCode; journalMode = $journalMode; busy = $busy; log = $log; checkpointed = $checkpointed; checkpointMode = $CheckpointMode; truncateAllowed = [bool]$AllowTruncate; dbRelPath = $relLower; dbId = [string]$ownerEntry.id; targetClass = [string]$identity.targetClass; instanceId = [string]$identity.instanceId; runId = $RunId }
  return [pscustomobject][ordered]@{ output = $out; exitCode = [int]$exitCode }
}
function Invoke-MaintVerifyOnly {
  $ctx = Resolve-MaintTargetAndBackup -NeedTarget $(-not [string]::IsNullOrWhiteSpace($Target)) -NeedBackup $true
  $backupCanonical = [string]$ctx.backupCanonical
  $identity = $ctx.identity
  if ([string]::IsNullOrWhiteSpace($CaptureId)) { throw "CAPTURE_ID_REQUIRED: -CaptureId is required for verify-only" }
  Assert-FuguRunIdValid -Value $CaptureId -Label "CaptureId"
  $errors = New-Object System.Collections.Generic.List[string]
  $captureDir = Join-Path $backupCanonical (Join-Path "captures" $CaptureId)
  if (-not (Test-Path -LiteralPath $captureDir -PathType Container)) {
    $alt = Join-Path $backupCanonical (Join-Path "diagnostic" $CaptureId)
    if (Test-Path -LiteralPath $alt -PathType Container) { $captureDir = $alt } else { $errors.Add("CAPTURE_MISSING") }
  }
  $manifest = $null; $manifestSha = $null; $info = $null
  if ($errors.Count -eq 0) {
    try {
      $capItem = Get-Item -LiteralPath $captureDir -Force -ErrorAction Stop
      if (Test-FuguItemIsReparsePoint -Item $capItem) { $errors.Add("REPARSE_POINT_REFUSED") }
      Assert-FuguNoReparsePoint -Path $captureDir -StopPath $backupCanonical
    } catch { $errors.Add("REPARSE_POINT_REFUSED") }
  }
  if ($errors.Count -eq 0) {
    $info = Read-MaintCaptureManifest -CaptureDir $captureDir
    foreach ($e in @($info.errors)) { $errors.Add([string]$e) }
    $manifest = $info.manifest; $manifestSha = $info.manifestSha256
  }
  $fileCount = 0; $dbSummaries = New-Object System.Collections.Generic.List[object]
  if ($null -ne $manifest) {
    $manInst = Get-MaintPropValue -Obj $manifest -Names @("instanceId")
    if ($null -ne $identity -and -not [string]::IsNullOrWhiteSpace([string]$manInst) -and [string]$manInst -cne [string]$identity.instanceId) { $errors.Add("INSTANCE_MISMATCH") }
    # R1 F-04: capture-root extras fail. Allowed direct children are exactly
    # files/, backup-manifest.json, backup-manifest.sha256.json, maintenance.pin.
    try {
      $allowedRootNames = @("files", "backup-manifest.json", "backup-manifest.sha256.json", "maintenance.pin")
      foreach ($rootChild in @(Get-ChildItem -LiteralPath $captureDir -Force -ErrorAction Stop)) {
        if ($allowedRootNames -notcontains [string]$rootChild.Name) { $errors.Add("EXTRA_FILE") }
      }
    } catch { $errors.Add("EXTRA_FILE") }
    $filesRoot = Join-Path $captureDir "files"
    $fileList = Get-MaintPropValue -Obj $manifest -Names @("files")
    if ($null -eq $fileList) { $errors.Add("FILES_MISSING") }
    else {
      $seen = @{}
      foreach ($f in @($fileList)) {
        $fileCount++
        $relRaw = Get-MaintPropValue -Obj $f -Names @("relPath")
        $rel = ([string]$relRaw).Replace('\', '/')
        if (-not (Test-MaintRelPathSafe -RelRaw $relRaw)) { $errors.Add("FILE_RELPATH_INVALID"); continue }
        if ($seen.ContainsKey($rel)) { $errors.Add("FILE_DUPLICATE"); continue }
        $seen[$rel] = $true
        $abs = Join-Path $filesRoot ($rel.Replace('/', '\'))
        if (-not (Test-Path -LiteralPath $abs -PathType Leaf)) { $errors.Add("FILE_MISSING"); continue }
        try { Assert-FuguNoReparsePoint -Path $abs -StopPath $filesRoot } catch { $errors.Add("REPARSE_POINT_REFUSED"); continue }
        $item = Get-Item -LiteralPath $abs -Force -ErrorAction Stop
        $expSize = Get-MaintPropValue -Obj $f -Names @("size")
        $expSha = Get-MaintPropValue -Obj $f -Names @("sha256")
        try { if ([long]$expSize -ne [long]$item.Length) { $errors.Add("FILE_SIZE_MISMATCH") } } catch { $errors.Add("FILE_SIZE_MISMATCH") }
        try {
          $actualSha = Get-FuguSha256HexOfFile -Path $abs
          if ($actualSha -cne ([string]$expSha).ToLowerInvariant()) { $errors.Add("FILE_SHA_MISMATCH") }
        } catch { $errors.Add("FILE_UNREADABLE") }
      }
      if (Test-Path -LiteralPath $filesRoot -PathType Container) {
        try {
          Assert-FuguNoReparsePoint -Path $filesRoot -StopPath $captureDir
          foreach ($af in @(Get-FuguFilesRecursively -Root $filesRoot)) {
            $rnow = $af.FullName.Substring($filesRoot.Length).TrimStart('\', '/').Replace('\', '/')
            if (-not $seen.ContainsKey($rnow)) { $errors.Add("EXTRA_FILE") }
          }
        } catch { $errors.Add("REPARSE_POINT_REFUSED") }
      }
    }
    $descsPresent = $manifest.PSObject.Properties['dbDescriptors']
    $descs = if ($descsPresent) { $manifest.dbDescriptors } else { $null }
    if (-not $descsPresent -or $null -eq $descs) { $errors.Add("DB_DESCRIPTORS_MISSING") }
    if ($null -ne $descs) {
      foreach ($d in @($descs)) {
        $drelRaw = Get-MaintPropValue -Obj $d -Names @("relPath")
        $drel = ([string]$drelRaw).Replace('\', '/')
        if (-not (Test-MaintRelPathSafe -RelRaw $drelRaw)) {
          $errors.Add("DB_RELPATH_INVALID")
          $dbSummaries.Add([pscustomobject][ordered]@{ relPath = $drel; journalMode = $null; integrityOk = $false })
          continue
        }
        $dabs = Join-Path $captureDir (Join-Path "files" ($drel.Replace('/', '\')))
        $dabsNorm = ConvertTo-MaintNormLower -PathText $dabs
        $filesNormV = ConvertTo-MaintNormLower -PathText $filesRoot
        if (-not (Test-MaintPathUnderRoot -ChildNorm $dabsNorm -RootNorm $filesNormV) -or $dabsNorm -eq $filesNormV) {
          $errors.Add("DB_RELPATH_INVALID")
          $dbSummaries.Add([pscustomobject][ordered]@{ relPath = $drel; journalMode = $null; integrityOk = $false })
          continue
        }
        $jm = $null; $integOk = $false
        # R2 P1: never open the capture DB in place. SQLite would create/update
        # -shm/-wal inside the capture tree (non-idempotent, breaks the SHA
        # binding of bundled sidecars). Copy the DB plus any -wal/-shm/-journal
        # sidecars to a per-descriptor temp dir and inspect the copy only.
        $tmpInspectDir = Join-Path ([System.IO.Path]::GetTempPath()) ("fugu-verifyonly-" + [System.Guid]::NewGuid().ToString("N"))
        try {
          New-Item -ItemType Directory -Force -Path $tmpInspectDir | Out-Null
          $tmpDbPath = Join-Path $tmpInspectDir (Split-Path -Leaf $dabs)
          Copy-Item -LiteralPath $dabs -Destination $tmpDbPath -Force -ErrorAction Stop
          foreach ($sideSuf in @("-wal", "-shm", "-journal")) {
            $sideSrc = $dabs + $sideSuf
            if (Test-Path -LiteralPath $sideSrc -PathType Leaf) { Copy-Item -LiteralPath $sideSrc -Destination ($tmpDbPath + $sideSuf) -Force -ErrorAction Stop }
          }
          $di = Invoke-FuguSqliteOps -ArgumentList @("inspect", $tmpDbPath, [string](Get-MaintPropValue -Obj $d -Names @("schemaNamespace")) )
          $jm = Get-MaintPropValue -Obj $di -Names @("journalMode")
          $integOk = ((Get-MaintPropValue -Obj $di -Names @("integrityOk")) -eq $true)
          if (-not $integOk) { $errors.Add("DB_INTEGRITY_FAILED") }
          $expDdl = Get-MaintPropValue -Obj $d -Names @("ddlFingerprintSha256")
          if (-not [string]::IsNullOrWhiteSpace([string]$expDdl) -and ([string](Get-MaintPropValue -Obj $di -Names @("ddlFingerprintSha256"))).ToLowerInvariant() -cne ([string]$expDdl).ToLowerInvariant()) { $errors.Add("DB_DESCRIPTOR_MISMATCH") }
          $expUv = Get-MaintPropValue -Obj $d -Names @("userVersion")
          if ($null -ne $expUv -and [string](Get-MaintPropValue -Obj $di -Names @("userVersion")) -cne [string]$expUv) { $errors.Add("DB_DESCRIPTOR_MISMATCH") }
        } catch { $errors.Add("DB_INSPECT_FAILED") } finally {
          if (Test-Path -LiteralPath $tmpInspectDir) { Remove-Item -LiteralPath $tmpInspectDir -Recurse -Force -ErrorAction SilentlyContinue }
        }
        $dbSummaries.Add([pscustomobject][ordered]@{ relPath = $drel; journalMode = $jm; integrityOk = [bool]$integOk })
      }
    }
  }
  $pass = ($errors.Count -eq 0)
  $genId = $null; $epochVal = $null; $instOut = $null; $genClassOut = $null
  if ($null -ne $manifest) {
    $genId = Get-MaintPropValue -Obj $manifest -Names @("generationId")
    $epochVal = Get-MaintPropValue -Obj $manifest -Names @("highestControlEpoch")
    $instOut = Get-MaintPropValue -Obj $manifest -Names @("instanceId")
    $genClassOut = Get-MaintPropValue -Obj $manifest -Names @("generationClass")
  }
  $out = [pscustomobject][ordered]@{
    ok = [bool]$pass; result = $(if ($pass) { "PASS" } else { "FAIL" }); action = "verify-only"
    captureId = $CaptureId; manifestSha256 = $manifestSha; generationId = $genId
    highestControlEpoch = $(if ($null -eq $epochVal) { $null } else { try { [long]$epochVal } catch { $null } })
    highEpoch = $(if ($null -eq $epochVal) { $null } else { try { [long]$epochVal } catch { $null } })
    instanceId = $instOut; generationClass = $genClassOut; fileCount = [long]$fileCount
    dbDescriptors = @($dbSummaries.ToArray()); errors = @($errors.ToArray())
    restoreEvidence = $false; fullRestoreVerified = $false; evidenceClass = "VERIFY_ONLY_NOT_RESTORE_EVIDENCE"
    note = "VerifyOnly is non-starting metadata/file integrity checking only; it is NOT full-restore evidence and must never substitute successor fullRestoreVerified proof for deletion."
  }
  return [pscustomobject][ordered]@{ output = $out; exitCode = $(if ($pass) { 0 } else { 2 }) }
}
function Invoke-MaintRotateCold {
  $ctx = Resolve-MaintTargetAndBackup -NeedTarget $true -NeedBackup $true
  $identity = $ctx.identity; $targetCanonical = [string]$ctx.targetCanonical; $backupCanonical = [string]$ctx.backupCanonical
  $instanceId = [string]$identity.instanceId
  $policy = [pscustomobject][ordered]@{ coldKeepNewest = [long]$ColdKeepNewest; minFreeBytes = [long]$MinFreeBytes }
  if (-not $script:MaintEffectiveApply) {
    $plan = Get-MaintColdPlan -BackupCanonical $backupCanonical -InstanceId $instanceId
    $entriesOut = @($plan.entries | ForEach-Object { [pscustomobject][ordered]@{ captureId = $_.captureId; deletable = [bool]$_.deletable; reasons = @($_.reasons); successorVerified = [bool]$_.successorVerified; successorCaptureId = $_.successorCaptureId; highestControlEpoch = $_.epoch; pinned = $(if ($_.PSObject.Properties['pinned']) { [bool]$_.pinned } else { $false }) } })
    $freeNow = Get-MaintFreeBytes -PathForDrive $backupCanonical
    $blockedAudit = $null
    if ($MinFreeBytes -gt 0 -and $freeNow -ge 0 -and $freeNow -lt $MinFreeBytes) { $blockedAudit = "FREE_SPACE_INSUFFICIENT" }
    elseif ($MinFreeBytes -gt 0 -and $freeNow -lt 0) { $blockedAudit = "FREE_SPACE_UNPROVEN" }
    $out = [pscustomobject][ordered]@{ ok = ($null -eq $blockedAudit); action = "rotate-cold"; mode = "audit"; apply = $false; dryRun = [bool]$DryRun; runId = $RunId; targetClass = [string]$identity.targetClass; instanceId = $instanceId; policy = $policy; freeBytes = [long]$freeNow; freeBytesOverride = [long]$FreeBytesOverride; blockedCode = $blockedAudit; severity = $(if ($null -ne $blockedAudit) { "CRITICAL" } else { $null }); entries = @($entriesOut); deletableCaptureIds = @($entriesOut | Where-Object { $_.deletable } | ForEach-Object { $_.captureId }); deletedCaptureIds = @(); retiredLedgerCaptureIds = @(); note = "Audit/dry-run only: nothing was deleted. Deletion requires explicit -Apply." }
    if ($null -ne $blockedAudit) {
      Write-Output ("CRITICAL: FREE_SPACE_FAIL_CLOSED code=" + $blockedAudit + " freeBytes=" + [string]$freeNow + " minFreeBytes=" + [string]$MinFreeBytes + " deleted=0")
      return [pscustomobject][ordered]@{ output = $out; exitCode = 2 }
    }
    return [pscustomobject][ordered]@{ output = $out; exitCode = 0 }
  }
  if ($MinFreeBytes -le 0) { throw "MIN_FREE_BYTES_REQUIRED: explicit -MinFreeBytes (>0) is required for -Apply rotation (fail-closed); audit mode may omit it" }
  $lock = Enter-FuguOpLock -Target $targetCanonical -RunId $RunId
  $deleted = New-Object System.Collections.Generic.List[string]
  $retired = New-Object System.Collections.Generic.List[string]
  $blocked = $null; $postCorrupt = $false; $postClass = $null
  try {
    Assert-FuguMaintenanceFlagAbsent -Target $targetCanonical
    Assert-MaintLockClear -TargetCanonical $targetCanonical
    $plan = Get-MaintColdPlan -BackupCanonical $backupCanonical -InstanceId $instanceId
    if ($plan.invalidSameOrUnknown -gt 0) { throw "MANIFEST_INVALID_FAIL_CLOSED: same-instance (or ownership-unknown) capture manifest/sidecar failed validation; nothing deleted" }
    $freeNow = Get-MaintFreeBytes -PathForDrive $backupCanonical
    if ($MinFreeBytes -gt 0 -and $freeNow -ge 0 -and $freeNow -lt $MinFreeBytes) {
      $blocked = "FREE_SPACE_INSUFFICIENT"
    } elseif ($MinFreeBytes -gt 0 -and $freeNow -lt 0) {
      $blocked = "FREE_SPACE_UNPROVEN"
    }
    if ($null -eq $blocked) {
      $candidates = @($plan.entries | Where-Object { $_.deletable } | Sort-Object @{ Expression = { [long]$_.epoch } })
      # R1 F-07 preflight: validate EVERY candidate (capture tree scannable and
      # reparse-free, ledger/retired parents reparse-free, retired destination
      # free) before any mutation is attempted.
      $retiredRoot = Join-Path $backupCanonical (Join-Path "state" (Join-Path $instanceId "retired-ledger"))
      $evacPlan = New-Object System.Collections.Generic.List[object]
      foreach ($cand in $candidates) {
        $capDirPC = [string]$cand.dir
        $capIdPC = [string]$cand.captureId
        if (-not (Test-Path -LiteralPath $capDirPC -PathType Container)) { throw "ROTATE_PREFLIGHT_FAILED: capture dir missing for $capIdPC; nothing deleted" }
        $capItemPC = Get-Item -LiteralPath $capDirPC -Force -ErrorAction Stop
        if (Test-FuguItemIsReparsePoint -Item $capItemPC) { throw "ROTATE_PREFLIGHT_FAILED: capture is a reparse point for $capIdPC; nothing deleted" }
        try { $null = @(Get-FuguFilesRecursively -Root $capDirPC) } catch { throw "ROTATE_PREFLIGHT_FAILED: capture tree unscannable/reparse for $capIdPC; nothing deleted" }
        $ledDirPC = Join-Path $backupCanonical (Join-Path "verification-ledger" $capIdPC)
        $destLedPC = Join-Path $retiredRoot $capIdPC
        $hasLedgerPC = [bool](Test-Path -LiteralPath $ledDirPC)
        if ($hasLedgerPC) {
          try {
            Assert-FuguNoReparsePoint -Path $ledDirPC -StopPath $backupCanonical
            if (Test-Path -LiteralPath $retiredRoot) { Assert-FuguNoReparsePoint -Path $retiredRoot -StopPath $backupCanonical }
          } catch { throw "ROTATE_PREFLIGHT_FAILED: ledger/retired parent reparse check failed for $capIdPC; nothing deleted" }
          if (Test-Path -LiteralPath $destLedPC) { throw "LEDGER_RETIRE_CONFLICT: retired ledger destination already exists for capture $capIdPC; nothing deleted" }
        }
        $evacPlan.Add([pscustomobject][ordered]@{ captureId = $capIdPC; dir = $capDirPC; ledgerDir = $ledDirPC; destLedgerDir = $destLedPC; hasLedger = [bool]$hasLedgerPC })
      }
      # Execution with rollback: if a later deletion fails, ledgers evacuated
      # for captures that were NOT deleted are moved back to the active ledger
      # root so Inspect stays healthy for the survivors.
      $evacuated = New-Object System.Collections.Generic.List[object]
      try {
        foreach ($ep in $evacPlan) {
          $capId = [string]$ep.captureId
          if ($ep.hasLedger) {
            Assert-FuguNoReparsePoint -Path ([string]$ep.ledgerDir) -StopPath $backupCanonical
            $destParent = Split-Path -Parent ([string]$ep.destLedgerDir)
            New-Item -ItemType Directory -Force -Path $destParent | Out-Null
            Assert-FuguNoReparsePoint -Path $destParent -StopPath $backupCanonical
            [System.IO.Directory]::Move([string]$ep.ledgerDir, [string]$ep.destLedgerDir)
            $retired.Add($capId)
            $evacuated.Add($ep)
          }
          Remove-MaintSafeTree -Root ([string]$ep.dir) -AllowedParent $plan.capturesDir
          $deleted.Add($capId)
        }
      } catch {
        $deleteErr = $_
        foreach ($ep in $evacuated) {
          if (Test-Path -LiteralPath ([string]$ep.dir)) {
            try {
              $origParent = Split-Path -Parent ([string]$ep.ledgerDir)
              New-Item -ItemType Directory -Force -Path $origParent | Out-Null
              if (-not (Test-Path -LiteralPath ([string]$ep.ledgerDir)) -and (Test-Path -LiteralPath ([string]$ep.destLedgerDir))) {
                [System.IO.Directory]::Move([string]$ep.destLedgerDir, [string]$ep.ledgerDir)
              }
            } catch {}
          }
        }
        throw "ROTATE_DELETE_FAILED_ROLLBACK: $($deleteErr.Exception.Message) (already-deleted captures stay deleted; ledgers of surviving captures were rolled back to the active ledger root)"
      }
      if ($deleted.Count -gt 0) {
        try {
          $inspPost = Inspect-FuguInfraState -Target $targetCanonical -BackupRoot $backupCanonical
          $postClass = [string]$inspPost.classification
          if ($inspPost.manifestCorrupt -or $inspPost.ledgerCorrupt) { $postCorrupt = $true }
        } catch { $postCorrupt = $true }
      }
    }
    $entriesOut2 = @($plan.entries | ForEach-Object { [pscustomobject][ordered]@{ captureId = $_.captureId; deletable = [bool]$_.deletable; reasons = @($_.reasons); successorVerified = [bool]$_.successorVerified; successorCaptureId = $_.successorCaptureId; highestControlEpoch = $_.epoch; pinned = $(if ($_.PSObject.Properties['pinned']) { [bool]$_.pinned } else { $false }) } })
    $freeAfter = Get-MaintFreeBytes -PathForDrive $backupCanonical
    $isOk = ($null -eq $blocked -and -not $postCorrupt)
    $out = [pscustomobject][ordered]@{ ok = [bool]$isOk; action = "rotate-cold"; mode = "apply"; apply = $true; dryRun = $false; runId = $RunId; targetClass = [string]$identity.targetClass; instanceId = $instanceId; policy = $policy; freeBytes = [long]$freeAfter; freeBytesOverride = [long]$FreeBytesOverride; blockedCode = $blocked; severity = $(if ($null -ne $blocked) { "CRITICAL" } else { $null }); entries = @($entriesOut2); deletableCaptureIds = @($entriesOut2 | Where-Object { $_.deletable } | ForEach-Object { $_.captureId }); deletedCaptureIds = @($deleted.ToArray()); retiredLedgerCaptureIds = @($retired.ToArray()); retiredLedgerRootRel = ("state/" + $instanceId + "/retired-ledger"); postInspectClassification = $postClass; postInspectCorrupt = [bool]$postCorrupt }
    if ($null -ne $blocked) {
      Write-Output ("CRITICAL: FREE_SPACE_FAIL_CLOSED code=" + $blocked + " freeBytes=" + [string]$freeAfter + " minFreeBytes=" + [string]$MinFreeBytes + " deleted=0")
      return [pscustomobject][ordered]@{ output = $out; exitCode = 2 }
    }
    return [pscustomobject][ordered]@{ output = $out; exitCode = $(if ($isOk) { 0 } else { 2 }) }
  } finally { Release-FuguOpLock -Lock $lock }
}
function Invoke-MaintRotateStage {
  $ctx = Resolve-MaintTargetAndBackup -NeedTarget $true -NeedBackup $false
  $identity = $ctx.identity; $targetCanonical = [string]$ctx.targetCanonical
  $instanceId = [string]$identity.instanceId
  $policy = [pscustomobject][ordered]@{ stageKeepNewest = [long]$StageKeepNewest; minFreeBytes = [long]$MinFreeBytes }
  if (-not $script:MaintEffectiveApply) {
    $plan = Get-MaintStagePlan -TargetCanonical $targetCanonical
    $entriesOut = @($plan.entries | ForEach-Object { [pscustomobject][ordered]@{ name = $_.name; deletable = [bool]$_.deletable; reasons = @($_.reasons); pinned = [bool]$_.pinned; orderKeySource = $(if ($_.PSObject.Properties['orderKeySource']) { [string]$_.orderKeySource } else { $null }) } })
    $freeNow = Get-MaintFreeBytes -PathForDrive $targetCanonical
    $blockedAudit = $null
    if ($MinFreeBytes -gt 0 -and ($freeNow -lt 0 -or $freeNow -lt $MinFreeBytes)) { $blockedAudit = "FREE_SPACE_INSUFFICIENT" }
    $out = [pscustomobject][ordered]@{ ok = ($null -eq $blockedAudit); action = "rotate-stage"; mode = "audit"; apply = $false; dryRun = [bool]$DryRun; runId = $RunId; targetClass = [string]$identity.targetClass; instanceId = $instanceId; policy = $policy; freeBytes = [long]$freeNow; blockedCode = $blockedAudit; severity = $(if ($null -ne $blockedAudit) { "CRITICAL" } else { $null }); entries = @($entriesOut); deletableStageNames = @($entriesOut | Where-Object { $_.deletable } | ForEach-Object { $_.name }); deletedStageNames = @(); note = "Audit/dry-run only: nothing was deleted. Pin = -PinnedStageNames, maintenance.pin marker, or manifest pinned=true." }
    if ($null -ne $blockedAudit) {
      Write-Output ("CRITICAL: FREE_SPACE_FAIL_CLOSED code=" + $blockedAudit + " freeBytes=" + [string]$freeNow + " minFreeBytes=" + [string]$MinFreeBytes + " deleted=0")
      return [pscustomobject][ordered]@{ output = $out; exitCode = 2 }
    }
    return [pscustomobject][ordered]@{ output = $out; exitCode = 0 }
  }
  if ($MinFreeBytes -le 0) { throw "MIN_FREE_BYTES_REQUIRED: explicit -MinFreeBytes (>0) is required for -Apply rotation (fail-closed); audit mode may omit it" }
  $lock = Enter-FuguOpLock -Target $targetCanonical -RunId $RunId
  $deleted = New-Object System.Collections.Generic.List[string]
  $blocked = $null
  try {
    Assert-FuguMaintenanceFlagAbsent -Target $targetCanonical
    Assert-MaintLockClear -TargetCanonical $targetCanonical
    $plan = Get-MaintStagePlan -TargetCanonical $targetCanonical
    $freeNow = Get-MaintFreeBytes -PathForDrive $targetCanonical
    if ($MinFreeBytes -gt 0 -and ($freeNow -lt 0 -or $freeNow -lt $MinFreeBytes)) { $blocked = "FREE_SPACE_INSUFFICIENT" }
    if ($null -eq $blocked) {
      foreach ($cand in @($plan.entries | Where-Object { $_.deletable })) {
        Remove-MaintSafeTree -Root ([string]$cand.dir) -AllowedParent $plan.stageRoot
        $deleted.Add([string]$cand.name)
      }
    }
    $entriesOut2 = @($plan.entries | ForEach-Object { [pscustomobject][ordered]@{ name = $_.name; deletable = [bool]$_.deletable; reasons = @($_.reasons); pinned = [bool]$_.pinned; orderKeySource = $(if ($_.PSObject.Properties['orderKeySource']) { [string]$_.orderKeySource } else { $null }) } })
    $freeAfter = Get-MaintFreeBytes -PathForDrive $targetCanonical
    $out = [pscustomobject][ordered]@{ ok = ($null -eq $blocked); action = "rotate-stage"; mode = "apply"; apply = $true; dryRun = $false; runId = $RunId; targetClass = [string]$identity.targetClass; instanceId = [string]$identity.instanceId; policy = $policy; freeBytes = [long]$freeAfter; blockedCode = $blocked; severity = $(if ($null -ne $blocked) { "CRITICAL" } else { $null }); entries = @($entriesOut2); deletableStageNames = @($entriesOut2 | Where-Object { $_.deletable } | ForEach-Object { $_.name }); deletedStageNames = @($deleted.ToArray()) }
    if ($null -ne $blocked) {
      Write-Output ("CRITICAL: FREE_SPACE_FAIL_CLOSED code=" + $blocked + " freeBytes=" + [string]$freeAfter + " minFreeBytes=" + [string]$MinFreeBytes + " deleted=0")
      return [pscustomobject][ordered]@{ output = $out; exitCode = 2 }
    }
    return [pscustomobject][ordered]@{ output = $out; exitCode = 0 }
  } finally { Release-FuguOpLock -Lock $lock }
}
function Invoke-MaintCleanTemp {
  $buildRootFull = ""
  if (-not [string]::IsNullOrWhiteSpace($BuildRoot)) {
    try { $buildRootFull = ConvertTo-FuguCanonicalPathText -PathText $BuildRoot } catch { throw "BUILD_ROOT_INVALID: -BuildRoot cannot be canonicalized" }
  } else {
    $lad = $env:LOCALAPPDATA
    if ([string]::IsNullOrWhiteSpace($lad)) { $lad = "C:/Users/12100f/AppData/Local" }
    $buildRootFull = [System.IO.Path]::GetFullPath((Join-Path $lad "Temp\fugu-build"))
  }
  $buildNorm = ConvertTo-MaintNormLower -PathText $buildRootFull
  $isProdBuild = $false
  if (Get-Command Test-FuguIsProductionPath -ErrorAction SilentlyContinue) { try { $isProdBuild = Test-FuguIsProductionPath $buildRootFull } catch { $isProdBuild = $false } }
  if ($isProdBuild -and -not $AllowProduction) { throw "PRODUCTION_REFUSED: build root is a production path; -AllowProduction required (G3 non-goal)" }
  $slot1Norms = @("c:/users/12100f/desktop/26.2")
  if (-not [string]::IsNullOrWhiteSpace($env:USERPROFILE)) { $slot1Norms += (ConvertTo-MaintNormLower -PathText (Join-Path $env:USERPROFILE "Desktop\26.2")) }
  foreach ($s1 in $slot1Norms) { if ($buildNorm -eq $s1 -or $buildNorm.StartsWith($s1 + "/")) { throw "SLOT1_REFUSED: build root is under verify slot-1" } }
  # R1 F-06: fixture mode must never address the real fugu-build root.
  if ($TestFixtureOnly) {
    $ladFixture = $env:LOCALAPPDATA
    if ([string]::IsNullOrWhiteSpace($ladFixture)) { $ladFixture = "C:/Users/12100f/AppData/Local" }
    $realDefaultNorm = ConvertTo-MaintNormLower -PathText ([System.IO.Path]::GetFullPath((Join-Path $ladFixture "Temp\fugu-build")))
    if ([string]::IsNullOrWhiteSpace($BuildRoot)) { throw "TEST_FIXTURE_ONLY_REFUSED: fixture clean-temp requires an explicit synthetic -BuildRoot (real Temp\fugu-build is never a fixture target)" }
    if ($buildNorm -eq $realDefaultNorm -or (Test-MaintPathUnderRoot -ChildNorm $buildNorm -RootNorm $realDefaultNorm) -or (Test-MaintPathUnderRoot -ChildNorm $realDefaultNorm -RootNorm $buildNorm)) {
      throw "TEST_FIXTURE_ONLY_REFUSED: -BuildRoot overlaps the real Temp\fugu-build root"
    }
  }
  $now = [System.DateTime]::UtcNow
  if (-not [string]::IsNullOrWhiteSpace($NowUtc)) {
    try { $now = [System.DateTimeOffset]::Parse($NowUtc, [System.Globalization.CultureInfo]::InvariantCulture).UtcDateTime } catch { throw "NOW_UTC_INVALID: -NowUtc cannot be parsed" }
  }
  $cutoff = $now.AddHours(-[double]$TempMinAgeHours)
  $wt = Get-MaintWorktreePaths -RepoRootValue $RepoRoot
  $excludedNames = @{}
  $excludedList = New-Object System.Collections.Generic.List[string]
  if ($wt.ok) {
    foreach ($wp in @($wt.paths)) {
      $bn = Get-MaintBuildDirName -WorktreePath ([string]$wp)
      $excludedNames[$bn.ToLowerInvariant()] = $true
      $excludedList.Add($bn)
    }
  }
  # R1 SubQ P2-12: FUGU_BUILD_ROOT short-circuits Get-FuguBuildRoot for every
  # worktree, so reverse computation cannot prove exclusion. Add the env root
  # (path + leaf name) to the exclusion set on the safe side; an uninterpretable
  # (non-rooted) value forces enumerate-only.
  $envBuildPresent = (-not [string]::IsNullOrWhiteSpace([string]$env:FUGU_BUILD_ROOT))
  $envBuildNorms = @{}
  $envBuildUninterpretable = $false
  if ($envBuildPresent) {
    if (-not [System.IO.Path]::IsPathRooted([string]$env:FUGU_BUILD_ROOT)) { $envBuildUninterpretable = $true }
    else {
      try {
        $envNormTmp = ConvertTo-MaintNormLower -PathText ([string]$env:FUGU_BUILD_ROOT)
        if ([string]::IsNullOrWhiteSpace($envNormTmp)) { $envBuildUninterpretable = $true }
        else {
          $envBuildNorms[$envNormTmp] = $true
          $envLeafTmp = Split-Path -Leaf $envNormTmp
          if (-not [string]::IsNullOrEmpty([string]$envLeafTmp)) { $excludedNames[([string]$envLeafTmp).ToLowerInvariant()] = $true }
        }
      } catch { $envBuildUninterpretable = $true }
    }
  }
  # R2 P2-03: env root overlapping the scan root in either direction (equal,
  # ancestor, or inside the scan root / a candidate) forces enumerate-only;
  # reverse exclusion is not provably complete in those shapes.
  $envOverlapGlobal = $false
  if ($envBuildNorms.Count -gt 0) {
    foreach ($envKeyOV in @($envBuildNorms.Keys)) {
      $eNormOV = [string]$envKeyOV
      if ($eNormOV -eq $buildNorm -or (Test-MaintPathUnderRoot -ChildNorm $buildNorm -RootNorm $eNormOV) -or (Test-MaintPathUnderRoot -ChildNorm $eNormOV -RootNorm $buildNorm)) { $envOverlapGlobal = $true }
    }
  }
  # R2 SubQ P2-15: FUGU_BUILD_LEGACY=1 makes Get-FuguBuildRoot return one shared
  # root for every worktree, so per-worktree reverse exclusion is inaccurate.
  $legacyMode = ([string]$env:FUGU_BUILD_LEGACY).Trim() -eq "1"
  $procInfo = Get-MaintProcessList
  $emptyRelatedCountVal = Get-MaintPropValue -Obj $procInfo -Names @("emptyRelatedCount")
  $procUnprovenEmpty = ($null -ne $emptyRelatedCountVal -and [int]$emptyRelatedCountVal -gt 0)
  $enumerateOnly = $false
  $enumReasons = New-Object System.Collections.Generic.List[string]
  if (-not $script:MaintEffectiveApply) { $enumerateOnly = $true; $enumReasons.Add("AUDIT_MODE") }
  if (-not $wt.ok) { $enumerateOnly = $true; $enumReasons.Add("WORKTREE_LIST_FAILED") }
  if (-not $procInfo.ok) { $enumerateOnly = $true; $enumReasons.Add("CIM_FAILED_ENUMERATE_ONLY") }
  if ($procUnprovenEmpty) { $enumerateOnly = $true; $enumReasons.Add("CIM_EMPTY_COMMANDLINE_ENUMERATE_ONLY") }
  if ($envBuildUninterpretable) { $enumerateOnly = $true; $enumReasons.Add("FUGU_BUILD_ROOT_UNINTERPRETABLE_ENUMERATE_ONLY") }
  if ($envOverlapGlobal) { $enumerateOnly = $true; $enumReasons.Add("FUGU_BUILD_ROOT_OVERLAP_ENUMERATE_ONLY") }
  if ($legacyMode) { $enumerateOnly = $true; $enumReasons.Add("FUGU_BUILD_LEGACY_ENUMERATE_ONLY") }
  $unprovenGlobal = (-not $wt.ok) -or (-not $procInfo.ok) -or $procUnprovenEmpty -or $envBuildUninterpretable -or $envOverlapGlobal -or $legacyMode
  $entries = New-Object System.Collections.Generic.List[object]
  $deleted = New-Object System.Collections.Generic.List[string]
  if (Test-Path -LiteralPath $buildRootFull -PathType Container) {
    $rootItem = Get-Item -LiteralPath $buildRootFull -Force -ErrorAction Stop
    if (Test-FuguItemIsReparsePoint -Item $rootItem) { throw "REPARSE_POINT_REFUSED: build root itself is a reparse point" }
    $children = @(Get-ChildItem -LiteralPath $buildRootFull -Directory -Force -ErrorAction Stop | Sort-Object Name)
    foreach ($child in $children) {
      $name = [string]$child.Name
      $reasons = New-Object System.Collections.Generic.List[string]
      $refPids = New-Object System.Collections.Generic.List[object]
      $isReparse = Test-FuguItemIsReparsePoint -Item $child
      if ($isReparse) { $reasons.Add("REPARSE_POINT_PROTECTED") }
      if ($name -cne $name.ToLowerInvariant() -or $name -notmatch '^[a-z0-9_-]+-[0-9a-f]{8}$') { $reasons.Add("NAME_FORMAT_PROTECTED") }
      if ($excludedNames.ContainsKey($name.ToLowerInvariant())) { $reasons.Add("ACTIVE_WORKTREE_PROTECTED") }
      if ($envBuildNorms.Count -gt 0) {
        $candNormEnv = ConvertTo-MaintNormLower -PathText $child.FullName
        foreach ($envKey in @($envBuildNorms.Keys)) {
          if ($candNormEnv -eq [string]$envKey -or ([string]$envKey).StartsWith($candNormEnv + "/", [System.StringComparison]::Ordinal)) { $reasons.Add("ENV_BUILD_ROOT_PROTECTED"); break }
        }
      }
      if ($child.LastWriteTimeUtc -ge $cutoff) { $reasons.Add("TOO_NEW") }
      $filesInside = @()
      $treeOk = $true
      if (-not $isReparse) {
        try { $filesInside = @(Get-FuguFilesRecursively -Root $child.FullName) } catch { $treeOk = $false; $reasons.Add("INTERNAL_REPARSE_OR_UNREADABLE_PROTECTED") }
      }
      if ($treeOk -and -not $isReparse) {
        $lockCheck = Test-MaintTreeExclusiveOpenable -Root $child.FullName
        if (-not $lockCheck.ok) { $reasons.Add("LOCKED_PROTECTED") }
      }
      if ($procInfo.ok) {
        $candNorm = ConvertTo-MaintNormLower -PathText $child.FullName
        foreach ($pr in @($procInfo.processes)) {
          $pn = ([string]$pr.name).ToLowerInvariant()
          $relevant = ($pn -like "java*") -or ($pn -like "gradle*") -or ($pn -like "powershell*") -or ($pn -like "pwsh*")
          if (-not $relevant) { continue }
          $cmdNorm = ([string]$pr.commandLine).Replace('\', '/').ToLowerInvariant()
          if (-not [string]::IsNullOrEmpty($cmdNorm) -and $cmdNorm.Contains($candNorm)) {
            $refPids.Add([pscustomobject][ordered]@{ pid = $pr.pid; name = [string]$pr.name })
          }
        }
        if ($refPids.Count -gt 0) { $reasons.Add("PROCESS_REFERENCE_PROTECTED") }
      }
      # R1 F-02: unproven gates (CIM empty command lines / CIM failure /
      # worktree-list failure / uninterpretable env root) make every entry
      # non-deletable, not merely would-delete suppressed.
      if ($unprovenGlobal) { $reasons.Add("UNPROVEN_PROTECTED") }
      $deletable = ($reasons.Count -eq 0)
      $entries.Add([pscustomobject][ordered]@{ name = $name; deletable = [bool]$deletable; deleted = $false; reasons = @($reasons.ToArray()); referencingProcesses = @($refPids.ToArray()); dir = $child.FullName; lastWriteUtc = $child.LastWriteTimeUtc.ToString("o", [System.Globalization.CultureInfo]::InvariantCulture) })
    }
  }
  $willDelete = $false
  if ($script:MaintEffectiveApply -and -not $enumerateOnly) {
    $willDelete = $true
    foreach ($en in @($entries.ToArray())) {
      if (-not $en.deletable) { continue }
      # Re-verify immediately before deletion (name, exclusion, reparse, lock).
      $itemNow = Get-Item -LiteralPath ([string]$en.dir) -Force -ErrorAction Stop
      if (Test-FuguItemIsReparsePoint -Item $itemNow) { $en.reasons = @($en.reasons) + "REPARSE_POINT_PROTECTED"; $en.deletable = $false; continue }
      if ($excludedNames.ContainsKey(([string]$en.name).ToLowerInvariant())) { $en.reasons = @($en.reasons) + "ACTIVE_WORKTREE_PROTECTED"; $en.deletable = $false; continue }
      $lockNow = Test-MaintTreeExclusiveOpenable -Root ([string]$en.dir)
      if (-not $lockNow.ok) { $en.reasons = @($en.reasons) + "LOCKED_PROTECTED"; $en.deletable = $false; continue }
      Remove-MaintSafeTree -Root ([string]$en.dir) -AllowedParent $buildRootFull
      $deleted.Add([string]$en.name)
      $en.deleted = $true
    }
  }
  $entriesOut = New-Object System.Collections.Generic.List[object]
  foreach ($en in @($entries.ToArray())) {
    $wasDeleted = ($deleted.ToArray() -contains [string]$en.name)
    $entriesOut.Add([pscustomobject][ordered]@{ name = [string]$en.name; deletable = [bool]$en.deletable; wouldDelete = [bool]($en.deletable -and $willDelete -and -not $wasDeleted); deleted = [bool]$wasDeleted; reasons = @($en.reasons); referencingProcesses = @($en.referencingProcesses); lastWriteUtc = [string]$en.lastWriteUtc })
  }
  $out = [pscustomobject][ordered]@{
    ok = $true; action = "clean-temp"; mode = $(if ($script:MaintEffectiveApply) { "apply" } else { "audit" }); apply = [bool]$script:MaintEffectiveApply; dryRun = [bool]$DryRun
    runId = $RunId; policy = [pscustomobject][ordered]@{ tempMinAgeHours = [long]$TempMinAgeHours }
    enumerateOnly = [bool]$enumerateOnly; enumerateReasons = @($enumReasons.ToArray())
    worktreeListOk = [bool]$wt.ok; activeWorktreeCount = [long]@($wt.paths).Count; excludedBuildDirNames = @($excludedList.ToArray())
    cimOk = [bool]$procInfo.ok; cimReason = $procInfo.reason; cimEmptyRelatedCount = [long]$(if ($null -eq $emptyRelatedCountVal) { 0 } else { [int]$emptyRelatedCountVal }); fuguBuildRootEnvPresent = [bool]$envBuildPresent; fuguBuildRootEnvApplied = [bool]($envBuildPresent -and -not $envBuildUninterpretable); fuguBuildRootEnvOverlap = [bool]$envOverlapGlobal; fuguBuildLegacyMode = [bool]$legacyMode
    entries = @($entriesOut.ToArray()); deletedNames = @($deleted.ToArray())
    note = "Enumerate-only (no deletion) when audit mode, worktree-list failure, or CIM/process-scan failure applies."
  }
  return [pscustomobject][ordered]@{ output = $out; exitCode = 0 }
}

$maintResult = $null
switch ($Action) {
  "checkpoint" { $maintResult = Invoke-MaintCheckpoint }
  "rotate-cold" { $maintResult = Invoke-MaintRotateCold }
  "rotate-stage" { $maintResult = Invoke-MaintRotateStage }
  "verify-only" { $maintResult = Invoke-MaintVerifyOnly }
  "clean-temp" { $maintResult = Invoke-MaintCleanTemp }
}
Write-Output ($maintResult.output | ConvertTo-Json -Depth 20 -Compress)
exit [int]$maintResult.exitCode
