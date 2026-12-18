# B-221 Wave1 W1-A COMPLETE_COLD backup. PowerShell 5.1 compatible.
# Synthetic/verify-slot targets only in Wave 1. Refuses slot-1 and production always.
param(
  [Parameter(Mandatory=$true)][string]$Target,
  [Parameter(Mandatory=$true)][string]$BackupRoot,
  [string]$RunId = "",
  [string]$CaptureId = "",
  [ValidateSet("cold", "diagnostic")][string]$Mode = "cold",
  [string]$DiagnosticRelPath = "",
  [string[]]$EnabledServices = @(),
  [string]$CookingJournalEvidencePath = ""
)
$ErrorActionPreference = "Stop"
. (Join-Path $PSScriptRoot "lib\infra-common.ps1")

$identity = Resolve-FuguTargetIdentity -Target $Target
Assert-FuguTargetAllowed -Identity $identity
$rootIdentity = Resolve-FuguTargetIdentity -Target $BackupRoot
Assert-FuguTargetAllowed -Identity $rootIdentity
if ([string]::IsNullOrWhiteSpace($RunId)) { $RunId = New-FuguRunId -Prefix "backup" }
if ([string]::IsNullOrWhiteSpace($CaptureId)) { $CaptureId = "capture-" + [System.DateTime]::UtcNow.ToString("yyyyMMddHHmmss") + "-" + [System.Guid]::NewGuid().ToString("N").Substring(0, 8) }
foreach ($part in @($RunId, $CaptureId)) {
  if ($part -notmatch '^[A-Za-z0-9._-]+$' -or $part -eq "." -or $part -eq "..") { throw "RUN_ID_INVALID: run/capture id contains path characters" }
}
$targetNorm = $identity.normalizedRealPath.TrimEnd('/').ToLowerInvariant()
$backupNorm = $rootIdentity.normalizedRealPath.TrimEnd('/').ToLowerInvariant()
if ($backupNorm -eq $targetNorm -or $backupNorm.StartsWith($targetNorm + "/") -or $targetNorm.StartsWith($backupNorm + "/")) {
  throw "BACKUP_ROOT_OVERLAP: backup root must not overlap the target"
}
$targetCanonical = $identity.canonicalPath
$backupCanonical = $rootIdentity.canonicalPath
$registry = Get-FuguAssetRegistry
$paths = Get-FuguInfraPaths -Target $targetCanonical -BackupRoot $backupCanonical -InstanceId $identity.instanceId

if ($Mode -eq "diagnostic") {
  if ([string]::IsNullOrWhiteSpace($DiagnosticRelPath)) { throw "DIAGNOSTIC_DB_REQUIRED: -DiagnosticRelPath is required for diagnostic mode" }
  $diagEntry = $registry.sqlite | Where-Object { [string]$_.relPath -eq $DiagnosticRelPath } | Select-Object -First 1
  if ($null -eq $diagEntry) { throw "DIAGNOSTIC_DB_NOT_REGISTERED: diagnostic path is not a registered sqlite asset" }
  $srcDb = Join-Path $targetCanonical ($DiagnosticRelPath.Replace('/', '\'))
  if (-not (Test-Path -LiteralPath $srcDb -PathType Leaf)) { throw "MISSING_REQUIRED: diagnostic db missing" }
  $opLockDiag = $null
  $stagingRootDiag = Join-Path $backupCanonical (Join-Path "diagnostic" (Join-Path ".staging" ($CaptureId + "." + $PID + "." + [System.Guid]::NewGuid().ToString("N").Substring(0, 8))))
  $publishedDiag = $false
  $highestDiag = 0
  try {
    try { $opLockDiag = Enter-FuguOpLock -Target $targetCanonical -RunId $RunId } catch { $opLockDiag = $null }
    $destDb = Join-Path $stagingRootDiag (Join-Path "files" ($DiagnosticRelPath.Replace('/', '\')))
    $descriptor = Invoke-FuguSqliteOps -ArgumentList @("snapshot", $srcDb, $destDb, [string]$diagEntry.schemaNamespace)
    if ($null -ne $descriptor.dbEpoch) { $highestDiag = [long]$descriptor.dbEpoch }
    $files = @([pscustomobject][ordered]@{ relPath = $DiagnosticRelPath; size = (Get-Item -LiteralPath $destDb).Length; sha256 = (Get-FuguSha256HexOfFile -Path $destDb) })
    $manifest = [pscustomobject][ordered]@{ schemaVersion = 1; captureId = $CaptureId; generationClass = "HOT_DIAGNOSTIC"; instanceId = $identity.instanceId; targetClass = $identity.targetClass; highestControlEpoch = [long]$highestDiag; files = $files; dbDescriptors = @($descriptor); localSyncCopyStatus = "disabled"; cloudSyncMode = "disabled" }
    Write-FuguJsonCreateNew -Path (Join-Path $stagingRootDiag "backup-manifest.json") -Object $manifest
    $manifestSha = Get-FuguSha256HexOfFile -Path (Join-Path $stagingRootDiag "backup-manifest.json")
    $sidecar = [pscustomobject][ordered]@{ schemaVersion = 1; captureId = $CaptureId; manifestSha256 = $manifestSha }
    Write-FuguJsonCreateNew -Path (Join-Path $stagingRootDiag "backup-manifest.sha256.json") -Object $sidecar
    $destDir = Join-Path $backupCanonical (Join-Path "diagnostic" $CaptureId)
    if (Test-Path -LiteralPath $destDir) { throw "CAPTURE_ALREADY_EXISTS: diagnostic capture already exists" }
    New-Item -ItemType Directory -Force -Path (Split-Path -Parent $destDir) | Out-Null
    [System.IO.Directory]::Move($stagingRootDiag, $destDir)
    $publishedDiag = $true
    $entry = [pscustomobject][ordered]@{ schemaVersion = 1; captureId = $CaptureId; kind = "diagnostic"; runId = $RunId; instanceId = $identity.instanceId; targetClass = $identity.targetClass; manifestSha256 = $manifestSha; manifestEpoch = [long]$highestDiag; generationClass = "HOT_DIAGNOSTIC"; createdAtUtc = (Get-FuguUtcNowText) }
    $null = Write-FuguVerificationLedgerEntry -BackupRoot $backupCanonical -CaptureId $CaptureId -Kind "diagnostic" -RunId $RunId -Entry $entry
    Write-Output ([pscustomobject][ordered]@{ ok = $true; generationClass = "HOT_DIAGNOSTIC"; captureId = $CaptureId; runId = $RunId; manifestSha256 = $manifestSha } | ConvertTo-Json -Depth 10 -Compress)
    return
  } finally {
    if ($null -ne $opLockDiag) { Release-FuguOpLock -Lock $opLockDiag }
    if (-not $publishedDiag -and (Test-Path -LiteralPath $stagingRootDiag)) { Remove-Item -LiteralPath $stagingRootDiag -Recurse -Force -ErrorAction SilentlyContinue }
  }
}

$preInspect = Inspect-FuguInfraState -Target $targetCanonical -BackupRoot $backupCanonical
if ([string]$preInspect.classification -cne "MANAGED") { throw "BACKUP_REQUIRES_MANAGED: classification is $($preInspect.classification)" }
if ([string]$preInspect.maintenanceState -ne "CLEAR") { throw "MAINTENANCE_IN_PROGRESS: maintenance lock is not CLEAR" }
if ($preInspect.epochs.PSObject.Properties['dbEpochReadOk'] -and -not $preInspect.epochs.dbEpochReadOk) { throw "DB_EPOCH_UNREADABLE: fugu-core.db exists but its control epoch cannot be read" }

$opLock = $null
$hwmLock = $null
$stagingRoot = Join-Path $backupCanonical (Join-Path ".staging" ($CaptureId + "." + $PID + "." + [System.Guid]::NewGuid().ToString("N").Substring(0, 8)))
$published = $false
$manifestShaFinal = $null
$highestFinal = $null
$genIdFinal = $null
$depFinal = $null
$fileCountFinal = 0
$captureStarted = Get-FuguUtcNowText
try {
  $opLock = Enter-FuguOpLock -Target $targetCanonical -RunId $RunId
  $hwmLock = Enter-FuguHwmLock -BackupRoot $backupCanonical -InstanceId $identity.instanceId -RunId $RunId
  try { $null = Assert-FuguTargetServerStopped -Target $targetCanonical }
  catch { throw "COLD_STOP_REQUIRED: $($_.Exception.Message)" }
  $osEvidence = Assert-FuguOsExclusionEvidence -Target $targetCanonical -RunId $RunId
  Assert-FuguMaintenanceFlagAbsent -Target $targetCanonical
  $inspect = Inspect-FuguInfraState -Target $targetCanonical -BackupRoot $backupCanonical
  if ([string]$inspect.classification -cne "MANAGED") { throw "BACKUP_REQUIRES_MANAGED: classification is $($inspect.classification)" }
  $epochSources = Get-FuguEpochSources -Target $targetCanonical -BackupRoot $backupCanonical -InspectReport $inspect
  $desiredRead = Read-FuguJsonSafe -Path $paths.desiredState
  if (-not $desiredRead.parseOk) { throw "DESIRED_STATE_CORRUPT: desired-state.json cannot be read" }
  $depFinal = ([string]$desiredRead.object.deploymentId).ToLowerInvariant()
  $assets = Resolve-FuguEffectiveAssets -Target $targetCanonical -EnabledServices $EnabledServices
  if (@($assets.unresolved).Count -gt 0) {
    $ids = (@($assets.unresolved) | ForEach-Object { [string]$_.effectiveRelPath }) -join ","
    throw "EFFECTIVE_PATH_UNRESOLVED: $ids"
  }
  $consumedRelEff = "media-gateway/media-assets/consumed-jti.tsv"
  if ($null -ne $assets.mediaGateway -and $assets.mediaGateway.PSObject.Properties['consumedJtiRel'] -and -not [string]::IsNullOrWhiteSpace([string]$assets.mediaGateway.consumedJtiRel)) {
    $consumedRelEff = [string]$assets.mediaGateway.consumedJtiRel
  }
  foreach ($w in @($assets.worlds)) {
    if ($w.mandatory -and -not $w.levelDatExists) { throw "MISSING_REQUIRED: $($w.name)/level.dat" }
  }
  # Present excluded-secret / excluded-documented inventories (never captured).
  $secretPresent = @{}
  foreach ($pat in @($registry.excludedResupplySecret.patterns)) {
    foreach ($r in @(Expand-FuguRelPattern -Target $targetCanonical -Pattern ([string]$pat))) { $secretPresent[$r] = $true }
  }
  foreach ($dt in @($assets.dynamicSecretTargets)) {
    if (-not $dt.unresolved -and -not [string]::IsNullOrWhiteSpace([string]$dt.relPath)) {
      $dynAbs = Join-Path $targetCanonical (([string]$dt.relPath).Replace('/', '\'))
      if (Test-Path -LiteralPath $dynAbs -PathType Leaf) { $secretPresent[[string]$dt.relPath] = $true }
    }
  }
  $documentedPresent = @{} # rel -> reason
  foreach ($dx in @($registry.excludedDocumented.entries)) {
    $pat = [string]$dx.pattern
    foreach ($r in @(Expand-FuguRelPattern -Target $targetCanonical -Pattern $pat)) {
      $skip = $false
      if ($dx.PSObject.Properties['exceptions']) {
        foreach ($ex in @($dx.exceptions)) { if (Test-FuguAssetPatternMatch -RelPath $r -Pattern ([string]$ex)) { $skip = $true } }
      }
      if (-not $skip -and -not $documentedPresent.ContainsKey($r)) { $documentedPresent[$r] = [string]$dx.reason }
    }
  }
  # Required / zero-byte checks before any capture.
  $covered = New-Object System.Collections.Generic.List[string]
  $captureSingles = @() # sqlite/h2 entries
  $capturePatterns = @()
  foreach ($entry in @($assets.entries)) {
    foreach ($pf in @($entry.presentFiles)) { $covered.Add([string]$pf) }
    if (@($entry.presentFiles).Count -gt 0) { $capturePatterns += $entry }
    if ($entry.category -eq "sqlite" -or $entry.category -eq "h2") {
      if ($entry.requiredEffective -and -not $entry.present) { throw "MISSING_REQUIRED: $($entry.effectiveRelPath)" }
      if ($entry.present) {
        $sz = (Get-Item -LiteralPath $entry.resolvedAbsPath).Length
        if ($sz -eq 0 -and $entry.allowEmptyWhenValid -ne $true) { throw "ZERO_BYTE: $($entry.effectiveRelPath)" }
        $captureSingles += $entry
      }
      $covered.Add([string]$entry.effectiveRelPath)
    } else {
      $isGlob = ([string]$entry.relPath).Contains('*')
      if ([int]$entry.classification -eq 1 -and $entry.requiredEffective -and -not $isGlob -and @($entry.presentFiles).Count -eq 0) {
        throw "MISSING_REQUIRED: $($entry.relPath)"
      }
      if ([int]$entry.classification -eq 1 -and $entry.requiredEffective -and $isGlob -and @($entry.presentFiles).Count -eq 0) {
        throw "MISSING_REQUIRED: $($entry.relPath)"
      }
      foreach ($pf in @($entry.presentFiles)) {
        $absPf = Join-Path $targetCanonical ([string]$pf).Replace('/', '\')
        $len = (Get-Item -LiteralPath $absPf).Length
        $allowEmpty = $entry.allowEmptyWhenValid
        $isCooking = ([string]$pf -eq "plugins/FuguCooking/cooking-durability-journal.jsonl")
        $isConsumed = ([string]$pf).Equals($consumedRelEff, [System.StringComparison]::OrdinalIgnoreCase)
        if ($len -eq 0 -and $allowEmpty -ne $true -and -not $isCooking -and -not $isConsumed) {
          throw "ZERO_BYTE: $pf"
        }
      }
    }
  }
  foreach ($k in @($secretPresent.Keys)) { $covered.Add([string]$k) }
  foreach ($k in @($documentedPresent.Keys)) { $covered.Add([string]$k) }
  $unknown = @(Get-FuguUnclassifiedAssets -Target $targetCanonical -CoveredRelPaths @($covered))
  if ($unknown.Count -gt 0) { throw "UNCLASSIFIED_ASSET: $($unknown[0])" }
  # Placeholder scan on effective configs (source must be runnable).
  $configFilesToScan = @()
  foreach ($entry in @($assets.entries)) {
    if ($entry.category -eq "runtime") { foreach ($pf in @($entry.presentFiles)) { if ([string]$pf -like "*config.yml" -or [string]$pf -eq "server.properties") { $configFilesToScan += [string]$pf } } }
  }
  $externalizedKeys = @("shared-secret", "gateway-shared-secret")
  if ($registry.PSObject.Properties['externalizedSharedSecretKeys'] -and $null -ne $registry.externalizedSharedSecretKeys) { $externalizedKeys = @($registry.externalizedSharedSecretKeys | ForEach-Object { [string]$_ }) }
  foreach ($cf in $configFilesToScan) {
    $txt = [System.IO.File]::ReadAllText((Join-Path $targetCanonical ($cf.Replace('/', '\'))), [System.Text.Encoding]::UTF8)
    if ($txt -match '__RESUPPLY_REQUIRED__') { throw "UNRESUPPLIED_PLACEHOLDER: $cf" }
    foreach ($ek in $externalizedKeys) {
      $ekEsc = [regex]::Escape($ek)
      $em = [regex]::Match($txt, '(?m)^[ \t]*' + $ekEsc + '[ \t]*:[ \t]*(\S[^\r\n]*?)[ \t]*\r?$')
      if ($em.Success) {
        $ev = $em.Groups[1].Value.Trim()
        if ($ev -ne '' -and $ev -ne '""' -and $ev -ne "''" -and $ev -ne '~' -and $ev -ne 'null') {
          throw "EXTERNALIZED_SECRET_INLINE: $cf key $ek has a non-empty inline value"
        }
      }
    }
  }

  $filesRoot = Join-Path $stagingRoot "files"
  New-Item -ItemType Directory -Force -Path $filesRoot | Out-Null
  Assert-FuguNoReparsePoint -Path $filesRoot -StopPath $backupCanonical
  $assertCaptureWindow = {
    try { $null = Assert-FuguTargetServerStopped -Target $targetCanonical } catch { throw "COLD_STOP_REQUIRED: $($_.Exception.Message)" }
    $null = Assert-FuguOsExclusionEvidence -Target $targetCanonical -RunId $RunId
  }
  $captureFingerprints = @()
  $dbSourceChecks = @()
  $dbDescriptors = @()
  $maskedInline = @()
  foreach ($entry in $captureSingles) {
    if ($entry.category -eq "sqlite") {
      $destDb = Join-Path $filesRoot ($entry.effectiveRelPath.Replace('/', '\'))
      $srcShaBefore = Get-FuguSha256HexOfFile -Path ([string]$entry.resolvedAbsPath)
      $descriptor = Invoke-FuguSqliteOps -ArgumentList @("snapshot", $entry.resolvedAbsPath, $destDb, [string]$entry.schemaNamespace)
      $stagedShaAfter = Get-FuguSha256HexOfFile -Path $destDb
      $descriptor | Add-Member -NotePropertyName relPath -NotePropertyValue ([string]$entry.effectiveRelPath) -Force
      $descriptor | Add-Member -NotePropertyName id -NotePropertyValue ([string]$entry.id) -Force
      if ($null -ne $entry.expectedUserVersion -and [int]$descriptor.userVersion -ne [int]$entry.expectedUserVersion) {
        throw "SCHEMA_VERSION_MISMATCH: $($entry.effectiveRelPath) user_version"
      }
      $tableNames = @($descriptor.tables | ForEach-Object { [string]$_.name })
      if ([string]$entry.schemaNamespace -eq "fugu_core.schema_history") {
        if ($tableNames -notcontains "schema_history" -or $tableNames -notcontains "control_contract") { throw "SCHEMA_NAMESPACE_MISSING: fugu-core" }
        if ($null -eq $descriptor.schemaHistoryMax -or [long]$descriptor.schemaHistoryMax -lt 1) { throw "SCHEMA_NAMESPACE_MISSING: fugu-core schema_history empty" }
      }
      if ([string]$entry.schemaNamespace -eq "fugu_lounge.user_version") {
        if ($tableNames -notcontains "lounge_wager_legs" -or $tableNames -notcontains "lounge_claims") { throw "SCHEMA_NAMESPACE_MISSING: lounge V3 tables" }
      }
      if ([string]$entry.schemaNamespace -eq "fugu_map.schema_meta_version") {
        if ($null -eq $descriptor.schemaMetaVersion -or [long]$descriptor.schemaMetaVersion -lt 1) { throw "SCHEMA_NAMESPACE_MISSING: map schema_meta.version" }
      }
      $dbDescriptors += $descriptor
      $dbSourceChecks += [pscustomobject][ordered]@{ relPath = [string]$entry.effectiveRelPath; sourceAbs = [string]$entry.resolvedAbsPath; schemaNamespace = [string]$entry.schemaNamespace; descriptor = $descriptor; sourceSha256 = $srcShaBefore; stagedSha256 = $stagedShaAfter; destAbs = $destDb }
    } else {
      $destFile = Join-Path $filesRoot ($entry.effectiveRelPath.Replace('/', '\'))
      $parentDir = Split-Path -Parent $destFile
      Assert-FuguNoReparsePoint -Path $parentDir -StopPath $backupCanonical
      New-Item -ItemType Directory -Force -Path $parentDir | Out-Null
      Assert-FuguNoReparsePoint -Path $destFile -StopPath $backupCanonical
      [System.IO.File]::WriteAllBytes($destFile, [System.IO.File]::ReadAllBytes($entry.resolvedAbsPath))
      $captureFingerprints += [pscustomobject][ordered]@{ relPath = [string]$entry.effectiveRelPath; sourceAbs = [string]$entry.resolvedAbsPath; destAbs = $destFile; expectedStagedSha256 = (Get-FuguSha256HexOfFile -Path $destFile); masked = $false }
      $stemPath = [string]$entry.resolvedAbsPath
      if ($stemPath.EndsWith(".mv.db")) { $stemPath = $stemPath.Substring(0, $stemPath.Length - 6) }
      foreach ($suf in @(".trace.db", ".lock.db")) {
        $sideSrc = $stemPath + $suf
        if (Test-Path -LiteralPath $sideSrc -PathType Leaf) {
          # H2 sidecars (data.trace.db / data.lock.db for data.mv.db) are cold-only
          # companions: capture only the .mv.db canonically; trace/lock sidecars are
          # regenerable noise and must not be vacuum-mixed. They are covered by the
          # registry sidecarRelPaths for classification purposes.
        }
      }
    }
  }
  & $assertCaptureWindow
  $capturedRelSet = @{}
  foreach ($d in $dbDescriptors) { $capturedRelSet[[string]$d.relPath] = $true }
  foreach ($entry in $capturePatterns) {
    foreach ($pf in @($entry.presentFiles)) {
      $rel = [string]$pf
      if ($secretPresent.ContainsKey($rel)) { continue }
      if ($documentedPresent.ContainsKey($rel)) { continue }
      if ($capturedRelSet.ContainsKey($rel)) { continue }
      $covered.Add($rel)
      $srcAbs = Join-Path $targetCanonical ($rel.Replace('/', '\'))
      $destAbs = Join-Path $filesRoot ($rel.Replace('/', '\'))
      $maskedKeys = @(Copy-FuguFileWithInlineMasking -Source $srcAbs -Dest $destAbs -RelPath $rel)
      foreach ($mk in $maskedKeys) {
        $maskedInline += [pscustomobject][ordered]@{ relPath = $rel; key = [string]$mk; placeholder = "__RESUPPLY_REQUIRED__"; category = "excluded-resupply-secret" }
      }
      $expectedStagedSha = $null
      if (@($maskedKeys).Count -gt 0) {
        $srcTextNow = [System.IO.File]::ReadAllText($srcAbs, [System.Text.Encoding]::UTF8)
        $maskedNow = Mask-FuguInlineSecretsInText -Text $srcTextNow -RelPath $rel
        $expectedStagedSha = Get-FuguSha256HexOfText -Text ([string]$maskedNow.text)
      } else {
        $expectedStagedSha = Get-FuguSha256HexOfFile -Path $srcAbs
      }
      $captureFingerprints += [pscustomobject][ordered]@{ relPath = $rel; sourceAbs = $srcAbs; destAbs = $destAbs; expectedStagedSha256 = $expectedStagedSha; masked = (@($maskedKeys).Count -gt 0) }
    }
  }
  # Also capture present-but-not-required sqlite files that were present on disk (no data loss).
  foreach ($entry in @($assets.entries)) {
    if (($entry.category -eq "sqlite") -and $entry.present -and -not $capturedRelSet.ContainsKey([string]$entry.effectiveRelPath)) {
      $destDb = Join-Path $filesRoot ($entry.effectiveRelPath.Replace('/', '\'))
      $srcShaBefore = Get-FuguSha256HexOfFile -Path ([string]$entry.resolvedAbsPath)
      $descriptor = Invoke-FuguSqliteOps -ArgumentList @("snapshot", $entry.resolvedAbsPath, $destDb, [string]$entry.schemaNamespace)
      $stagedShaAfter = Get-FuguSha256HexOfFile -Path $destDb
      $descriptor | Add-Member -NotePropertyName relPath -NotePropertyValue ([string]$entry.effectiveRelPath) -Force
      $descriptor | Add-Member -NotePropertyName id -NotePropertyValue ([string]$entry.id) -Force
      $dbDescriptors += $descriptor
      $dbSourceChecks += [pscustomobject][ordered]@{ relPath = [string]$entry.effectiveRelPath; sourceAbs = [string]$entry.resolvedAbsPath; schemaNamespace = [string]$entry.schemaNamespace; descriptor = $descriptor; sourceSha256 = $srcShaBefore; stagedSha256 = $stagedShaAfter; destAbs = $destDb }
      $capturedRelSet[[string]$entry.effectiveRelPath] = $true
    }
  }
  & $assertCaptureWindow
  # Worlds (whole directories, excluding root session.lock).
  foreach ($w in @($assets.worlds)) {
    $worldSrc = Join-Path $targetCanonical $w.name
    if (-not (Test-Path -LiteralPath $worldSrc)) { continue }
    Assert-FuguNoReparsePoint -Path $worldSrc -StopPath $targetCanonical
    $wfiles = @(Get-FuguFilesRecursively -Root $worldSrc)
    foreach ($wf in $wfiles) {
      $rel = $wf.FullName.Substring($targetCanonical.Length).TrimStart('\', '/').Replace('\', '/')
      if ($rel -eq ($w.name + "/session.lock")) { continue }
      $destAbs = Join-Path $filesRoot ($rel.Replace('/', '\'))
      $parentDir = Split-Path -Parent $destAbs
      Assert-FuguNoReparsePoint -Path $parentDir -StopPath $backupCanonical
      New-Item -ItemType Directory -Force -Path $parentDir | Out-Null
      Assert-FuguNoReparsePoint -Path $destAbs -StopPath $backupCanonical
      [System.IO.File]::WriteAllBytes($destAbs, [System.IO.File]::ReadAllBytes($wf.FullName))
      $captureFingerprints += [pscustomobject][ordered]@{ relPath = $rel; sourceAbs = $wf.FullName; destAbs = $destAbs; expectedStagedSha256 = (Get-FuguSha256HexOfFile -Path $destAbs); masked = $false }
    }
  }
  & $assertCaptureWindow
  # Cooking journal conditional validation against the staged snapshot pair.
  $cookingSummary = $null
  $cookingEntry = @($assets.entries | Where-Object { $_.relPath -eq "plugins/FuguCooking/cooking-durability-journal.jsonl" }) | Select-Object -First 1
  $cookingDbEntry = @($assets.entries | Where-Object { $_.category -eq "sqlite" -and $_.id -eq "fugu-cooking" }) | Select-Object -First 1
  $cookingRequired = $false
  if ($null -ne $cookingEntry -and ($cookingEntry.requiredEffective -or @($cookingEntry.presentFiles).Count -gt 0)) { $cookingRequired = $true }
  if ($null -ne $cookingDbEntry -and $cookingDbEntry.present) { $cookingRequired = $true }
  if ($cookingRequired) {
    $journalStaged = Join-Path $filesRoot "plugins\FuguCooking\cooking-durability-journal.jsonl"
    $cookingDbStaged = Join-Path $filesRoot "plugins\FuguCooking\cooking.db"
    $evidenceArg = "-"
    if (-not [string]::IsNullOrWhiteSpace($CookingJournalEvidencePath)) {
      $evidenceAbs = ConvertTo-FuguCanonicalPathText -PathText $CookingJournalEvidencePath
      if (-not (Test-Path -LiteralPath $evidenceAbs -PathType Leaf)) { throw "COOKING_EVIDENCE_MISSING: cooking journal evidence file not found" }
      $evidenceArg = $evidenceAbs
    }
    $cookingSummary = Invoke-FuguSqliteOps -ArgumentList @("cooking", $journalStaged, $cookingDbStaged, $evidenceArg)
    if (-not $cookingSummary.valid) {
      $codes = @($cookingSummary.errors | ForEach-Object { [string]$_.code }) -join ","
      throw "COOKING_JOURNAL_INVALID: $($cookingSummary.code) $codes"
    }
  } else {
    $cookingSummary = [pscustomobject][ordered]@{ valid = $true; code = "COOKING_NOT_INSTALLED"; skipped = $true }
  }
  # consumed-jti syntax validation.
  $consumedSummary = $null
  $consumedStaged = Join-Path $filesRoot ($consumedRelEff.Replace('/', '\'))
  $consumedCheckPath = if (Test-Path -LiteralPath $consumedStaged -PathType Leaf) { $consumedStaged } else { Join-Path $targetCanonical ($consumedRelEff.Replace('/', '\')) }
  $consumedSummary = Invoke-FuguSqliteOps -ArgumentList @("consumed", $consumedCheckPath)
  if (-not $consumedSummary.valid) { throw "CONSUMED_JTI_INVALID: consumed-jti.tsv syntax check failed" }
  # Three-way reconciliation summary (pending ledgers x DB descriptors x world player files).
  $pendingLedgers = @()
  foreach ($entry in @($assets.entries)) {
    $relLower = ([string]$entry.relPath).ToLowerInvariant()
    $isPending = ($relLower.Contains("pending") -or [int]$entry.classification -eq 2)
    if (-not $isPending) { continue }
    foreach ($pf in @($entry.presentFiles)) {
      $txt = ""
      try { $txt = [System.IO.File]::ReadAllText((Join-Path $targetCanonical ([string]$pf).Replace('/', '\')), [System.Text.Encoding]::UTF8) } catch { $txt = "" }
      $opIds = @()
      foreach ($mm in [regex]::Matches($txt, '(?im)^\s*operationId\s*[=:]\s*(\S+)')) { $opIds += $mm.Groups[1].Value }
      $pendingLedgers += [pscustomobject][ordered]@{ relPath = [string]$pf; operationIds = @($opIds | Sort-Object -Unique) }
    }
  }
  $worldPlayerFiles = [ordered]@{}
  foreach ($w in @($assets.worlds)) {
    $pdDir = Join-Path $targetCanonical (Join-Path $w.name "playerdata")
    $cnt = 0
    if (Test-Path -LiteralPath $pdDir) { $cnt = @(Get-ChildItem -LiteralPath $pdDir -File -Force -ErrorAction Stop).Count }
    $worldPlayerFiles[[string]$w.name] = $cnt
  }
  $reconciliation = [pscustomobject][ordered]@{ pendingLedgers = $pendingLedgers; worldPlayerFiles = $worldPlayerFiles; cookingDbUnresolvedCounts = $(if ($null -ne $cookingSummary -and $null -ne $cookingSummary.dbUnresolvedCounts) { $cookingSummary.dbUnresolvedCounts } else { $null }) }
  # Post-capture stopped + OS exclusion re-observation.
  try { $null = Assert-FuguTargetServerStopped -Target $targetCanonical } catch { throw "COLD_STOP_REQUIRED: $($_.Exception.Message)" }
  $osEvidence2 = Assert-FuguOsExclusionEvidence -Target $targetCanonical -RunId $RunId
  # End-of-capture source invariance: re-hash every non-DB source (masked-aware) and
  # re-inspect every DB source; any drift means a short-lived write landed in the
  # capture window, so no manifest is published.
  foreach ($fp in @($captureFingerprints)) {
    if (-not (Test-Path -LiteralPath ([string]$fp.sourceAbs) -PathType Leaf)) { throw "COLD_STOP_REQUIRED: SOURCE_CHANGED_DURING_CAPTURE $($fp.relPath) source missing at end check" }
    Assert-FuguNoReparsePoint -Path ([string]$fp.sourceAbs) -StopPath $targetCanonical
    $nowExpectedSha = $null
    if ($fp.masked) {
      $srcTextEnd = [System.IO.File]::ReadAllText(([string]$fp.sourceAbs), [System.Text.Encoding]::UTF8)
      $maskedEnd = Mask-FuguInlineSecretsInText -Text $srcTextEnd -RelPath ([string]$fp.relPath)
      $nowExpectedSha = Get-FuguSha256HexOfText -Text ([string]$maskedEnd.text)
    } else {
      $nowExpectedSha = Get-FuguSha256HexOfFile -Path ([string]$fp.sourceAbs)
    }
    if ($nowExpectedSha -cne ([string]$fp.expectedStagedSha256).ToLowerInvariant()) { throw "COLD_STOP_REQUIRED: SOURCE_CHANGED_DURING_CAPTURE $($fp.relPath)" }
    if (-not (Test-Path -LiteralPath ([string]$fp.destAbs) -PathType Leaf)) { throw "COLD_STOP_REQUIRED: SOURCE_CHANGED_DURING_CAPTURE $($fp.relPath) staged file missing" }
    if ((Get-FuguSha256HexOfFile -Path ([string]$fp.destAbs)) -cne ([string]$fp.expectedStagedSha256).ToLowerInvariant()) { throw "COLD_STOP_REQUIRED: SOURCE_CHANGED_DURING_CAPTURE $($fp.relPath) staged file drifted" }
  }
  foreach ($dcheck in @($dbSourceChecks)) {
    if (-not (Test-Path -LiteralPath ([string]$dcheck.sourceAbs) -PathType Leaf)) { throw "COLD_STOP_REQUIRED: SOURCE_CHANGED_DURING_CAPTURE $($dcheck.relPath) source missing at end check" }
    if ($dcheck.PSObject.Properties['sourceSha256'] -and (Get-FuguSha256HexOfFile -Path ([string]$dcheck.sourceAbs)) -cne ([string]$dcheck.sourceSha256).ToLowerInvariant()) {
      throw "COLD_STOP_REQUIRED: SOURCE_CHANGED_DURING_CAPTURE $($dcheck.relPath) source bytes drifted"
    }
    if ($dcheck.PSObject.Properties['stagedSha256'] -and $dcheck.PSObject.Properties['destAbs']) {
      if (-not (Test-Path -LiteralPath ([string]$dcheck.destAbs) -PathType Leaf) -or (Get-FuguSha256HexOfFile -Path ([string]$dcheck.destAbs)) -cne ([string]$dcheck.stagedSha256).ToLowerInvariant()) {
        throw "COLD_STOP_REQUIRED: SOURCE_CHANGED_DURING_CAPTURE $($dcheck.relPath) staged db drifted"
      }
    }
    $freshDesc = Invoke-FuguSqliteOps -ArgumentList @("inspect", [string]$dcheck.sourceAbs, [string]$dcheck.schemaNamespace)
    $snapDesc = $dcheck.descriptor
    $nsSnap = $(if ($null -ne $snapDesc.namespaceValue) { ConvertTo-FuguCanonicalJsonText -Value $snapDesc.namespaceValue } else { "" })
    $nsFresh = $(if ($null -ne $freshDesc.namespaceValue) { ConvertTo-FuguCanonicalJsonText -Value $freshDesc.namespaceValue } else { "" })
    $dbDrift = $false
    if ([string]$freshDesc.ddlFingerprintSha256 -cne [string]$snapDesc.ddlFingerprintSha256) { $dbDrift = $true }
    if ([string]$freshDesc.userVersion -ne [string]$snapDesc.userVersion) { $dbDrift = $true }
    if ([string]$freshDesc.dbEpoch -ne [string]$snapDesc.dbEpoch) { $dbDrift = $true }
    if ([string]$freshDesc.controlEpoch -ne [string]$snapDesc.controlEpoch) { $dbDrift = $true }
    if ([string]$freshDesc.schemaMetaVersion -ne [string]$snapDesc.schemaMetaVersion) { $dbDrift = $true }
    if ([string]$freshDesc.schemaHistoryMax -ne [string]$snapDesc.schemaHistoryMax) { $dbDrift = $true }
    if ($nsSnap -cne $nsFresh) { $dbDrift = $true }
    if ($dbDrift) { throw "COLD_STOP_REQUIRED: SOURCE_CHANGED_DURING_CAPTURE $($dcheck.relPath) db descriptor drifted" }
  }
  # Tail re-scan of the capture window: a persistent candidate that appeared
  # under plugins/Fugu*/ while capturing (and is neither captured nor covered)
  # means a writer was active in the window; abort rather than publish.
  $coveredTail = New-Object System.Collections.Generic.List[string]
  foreach ($covRel in @($covered)) { $coveredTail.Add([string]$covRel) }
  foreach ($tailStaged in @(Get-FuguFilesRecursively -Root $filesRoot)) {
    $coveredTail.Add($tailStaged.FullName.Substring($filesRoot.Length).TrimStart('\', '/').Replace('\', '/'))
  }
  $unknownTail = @(Get-FuguUnclassifiedAssets -Target $targetCanonical -CoveredRelPaths @($coveredTail))
  if ($unknownTail.Count -gt 0) { throw "COLD_STOP_REQUIRED: SOURCE_CHANGED_DURING_CAPTURE tail unknown $($unknownTail[0])" }
  # generationId and highest epoch. Computed from the staged root so the recorded
  # generation always describes the archived bytes (source==staged was just proven).
  # The managed set is exactly the staged inventory, symmetric with restore.
  $stagedManagedRels = @(Get-FuguFilesRecursively -Root $filesRoot | ForEach-Object { $_.FullName.Substring($filesRoot.Length).TrimStart('\', '/').Replace('\', '/') })
  $gen = Get-FuguGenerationId -Target $filesRoot -DeploymentId $depFinal -DbDescriptors $dbDescriptors -ManagedRelPaths $stagedManagedRels
  $genIdFinal = [string]$gen.generationId
  $coreDesc = $dbDescriptors | Where-Object { [string]$_.id -eq "fugu-core" } | Select-Object -First 1
  $dbEpochVal = if ($null -ne $coreDesc) { $coreDesc.dbEpoch } else { $epochSources.dbEpoch }
  $jsonEpochVal = [long]$desiredRead.object.controlEpoch
  $hwmCommittedVal = $epochSources.hwmCommittedEpoch
  $candidates = @()
  if ($null -ne $dbEpochVal) { $candidates += [long]$dbEpochVal }
  $candidates += $jsonEpochVal
  foreach ($candVal in @($hwmCommittedVal, $epochSources.hwmReservedEpoch, $epochSources.generationEpoch, $epochSources.controllerProofEpoch, $epochSources.independentMaxEpoch, $epochSources.preservedMaxEpoch, $epochSources.manifestMaxEpoch, $epochSources.ledgerMaxEpoch)) {
    if ($null -ne $candVal) { $candidates += [long]$candVal }
  }
  if ($candidates.Count -eq 0) { throw "EPOCH_SOURCE_MISSING: no control epoch source" }
  $highestFinal = ($candidates | Measure-Object -Maximum).Maximum
  $epochSourcesObj = [pscustomobject][ordered]@{ dbEpoch = $dbEpochVal; jsonEpoch = $jsonEpochVal; hwmCommittedEpoch = $hwmCommittedVal; hwmReservedEpoch = $epochSources.hwmReservedEpoch; generationEpoch = $epochSources.generationEpoch; proofEpoch = $epochSources.controllerProofEpoch; preservedMaxEpoch = $epochSources.preservedMaxEpoch; independentMaxEpoch = $epochSources.independentMaxEpoch; manifestMaxEpoch = $epochSources.manifestMaxEpoch; ledgerMaxEpoch = $epochSources.ledgerMaxEpoch }
  # Inventory of staged files.
  $inventory = @()
  Assert-FuguNoReparsePoint -Path $filesRoot -StopPath $backupCanonical
  $stagedFiles = @(Get-FuguFilesRecursively -Root $filesRoot | Sort-Object FullName)
  foreach ($sf in $stagedFiles) {
    $rel = $sf.FullName.Substring($filesRoot.Length).TrimStart('\', '/').Replace('\', '/')
    $inventory += [pscustomobject][ordered]@{ relPath = $rel; size = [long]$sf.Length; sha256 = (Get-FuguSha256HexOfFile -Path $sf.FullName) }
  }
  $excludedList = @()
  foreach ($k in @($secretPresent.Keys | Sort-Object)) {
    $excludedList += [pscustomobject][ordered]@{ relPath = [string]$k; category = "excluded-resupply-secret"; reason = "RESUPPLY_SECRET_NOT_CAPTURED" }
  }
  foreach ($mk in $maskedInline) { $excludedList += $mk }
  foreach ($k in @($documentedPresent.Keys | Sort-Object)) {
    $excludedList += [pscustomobject][ordered]@{ relPath = [string]$k; category = "excluded-documented"; reason = [string]$documentedPresent[$k] }
  }
  $fileCountFinal = @($inventory).Count
  $manifest = [pscustomobject][ordered]@{
    schemaVersion = 1
    captureId = $CaptureId
    generationClass = "COMPLETE_COLD"
    mode = "cold"
    targetClass = $identity.targetClass
    instanceId = $identity.instanceId
    canonicalTargetPath = $targetCanonical
    generationId = $genIdFinal
    deploymentId = $depFinal
    highestControlEpoch = [long]$highestFinal
    epochSources = $epochSourcesObj
    captureStartedAtUtc = $captureStarted
    captureCompletedAtUtc = (Get-FuguUtcNowText)
    stopEvidence = [pscustomobject][ordered]@{ assertionsPassed = 2; osExclusionMethod = "op-lock-continuous+cim-process-scan"; nonParticipatingWriters = 0; permittedTargetClass = $identity.targetClass }
    opLockEvidence = [pscustomobject][ordered]@{ runId = $RunId; acquired = $true; continuousHold = $true }
    enabledServices = @($assets.enabledServices)
    worlds = @($assets.worlds | ForEach-Object { [pscustomobject][ordered]@{ name = [string]$_.name; mandatory = [bool]$_.mandatory } })
    files = $inventory
    dbDescriptors = $dbDescriptors
    cookingValidation = $cookingSummary
    consumedJtiValidation = $consumedSummary
    reconciliation = $reconciliation
    excluded = $excludedList
    maskedInlineSecrets = @($maskedInline)
    localSyncCopyStatus = "disabled"
    cloudSyncMode = "disabled"
  }
  $manifestPath = Join-Path $stagingRoot "backup-manifest.json"
  Write-FuguJsonCreateNew -Path $manifestPath -Object $manifest
  $manifestShaFinal = Get-FuguSha256HexOfFile -Path $manifestPath
  $sidecar = [pscustomobject][ordered]@{ schemaVersion = 1; captureId = $CaptureId; manifestSha256 = $manifestShaFinal; generationId = $genIdFinal; highestControlEpoch = [long]$highestFinal }
  Write-FuguJsonCreateNew -Path (Join-Path $stagingRoot "backup-manifest.sha256.json") -Object $sidecar
  $capturesDir = Join-Path $backupCanonical "captures"
  $destCapture = Join-Path $capturesDir $CaptureId
  if (Test-Path -LiteralPath $destCapture) { throw "CAPTURE_ALREADY_EXISTS: capture already exists" }
  New-Item -ItemType Directory -Force -Path $capturesDir | Out-Null
  [System.IO.Directory]::Move($stagingRoot, $destCapture)
  $published = $true
} finally {
  if ($null -ne $hwmLock) { Release-FuguHwmLock -Lock $hwmLock }
  if ($null -ne $opLock) { Release-FuguOpLock -Lock $opLock }
  if (-not $published -and (Test-Path -LiteralPath $stagingRoot)) { Remove-Item -LiteralPath $stagingRoot -Recurse -Force -ErrorAction SilentlyContinue }
}
if ($published) {
  $entry = [pscustomobject][ordered]@{ schemaVersion = 1; captureId = $CaptureId; kind = "backup"; runId = $RunId; instanceId = $identity.instanceId; targetClass = $identity.targetClass; manifestSha256 = $manifestShaFinal; manifestEpoch = [long]$highestFinal; generationId = $genIdFinal; deploymentId = $depFinal; generationClass = "COMPLETE_COLD"; opLockReleasedAtUtc = (Get-FuguUtcNowText); remoteReadbackVerified = $false; localSyncCopyStatus = "disabled"; createdAtUtc = (Get-FuguUtcNowText) }
  $null = Write-FuguVerificationLedgerEntry -BackupRoot $backupCanonical -CaptureId $CaptureId -Kind "backup" -RunId $RunId -Entry $entry
  Write-Output ([pscustomobject][ordered]@{ ok = $true; generationClass = "COMPLETE_COLD"; captureId = $CaptureId; runId = $RunId; manifestSha256 = $manifestShaFinal; generationId = $genIdFinal; highestControlEpoch = [long]$highestFinal; fileCount = [long]$fileCountFinal } | ConvertTo-Json -Depth 10 -Compress)
}
