# Patch DiscordSRV chat formats so Fugu's D-068 line is not prefixed twice and Discord
# usernames (not nicknames) are used. Safe to run repeatedly.
# B-285: also sets DiscordChatChannelBlockBots: true in the target's DiscordSRV
# config.yml (top-level key only). The config is strictly validated (UTF-8,
# duplicate top-level keys, boolean type) and refused unchanged on any anomaly.
# A change preserves the original bytes under .fugu-infra/b285-discordsrv
# (create-new backup plus a hashes-only manifest), rechecks the original hash
# inside the op.lock boundary, atomically replaces, and readback-verifies
# the target value and all non-target top-level keys. A second run is a no-op. -Restore together
# with -RestoreManifest puts back the pre-B285 bytes only while the current
# file is still the exact applied candidate generation; later/manual changes
# are refused, never overwritten. This script performs no Discord/external
# operations and never prints tokens, channel IDs, or raw Discord IDs.
# Keep this file ASCII-only: Windows PowerShell 5.1 reads a BOM-less .ps1 as ANSI.
# B-221c: -Target is mandatory (slot-1 default abolished). The target is
# classified with Resolve-FuguTargetIdentity; slot-1 and unknown targets are
# refused. Production targets require an explicit -AllowProduction in this
# invocation (stage passes it only for its production target). The write runs
# under the .fugu-infra/ op.lock gate (Enter-FuguOpLock also honours a
# parent-held FUGU_OP_LOCK_TOKEN re-entry). During a parent operation such as
# stage Step 1 (maintenance IN_PROGRESS_*), a validated inherited parent lock
# is honoured; a standalone run still requires maintenance CLEAR.
param(
  [Parameter(Mandatory = $true)][string]$Target,
  [switch]$AllowProduction,
  [switch]$Restore,
  [string]$RestoreManifest = ""
)

$ErrorActionPreference = "Stop"
$InfraCommon = Join-Path $PSScriptRoot "lib\infra-common.ps1"
if (-not (Test-Path -LiteralPath $InfraCommon)) { throw "REFUSAL: infra-common.ps1 not found; .fugu-infra gate unavailable" }
. $InfraCommon

# B-285 helpers (config.yml only). All refusals use fixed codes only: values
# from config.yml are never included in messages or output.
function Read-B285StrictUtf8Text {
  param([Parameter(Mandatory = $true)][byte[]]$Bytes)
  if ($Bytes.Length -ge 3 -and $Bytes[0] -eq 0xEF -and $Bytes[1] -eq 0xBB -and $Bytes[2] -eq 0xBF) {
    throw "REFUSAL: B285_CONFIG_ENCODING_ANOMALY utf8-bom"
  }
  $strict = New-Object System.Text.UTF8Encoding($false, $true)
  $decoded = $null
  try { $decoded = $strict.GetString($Bytes) } catch { throw "REFUSAL: B285_CONFIG_ENCODING_ANOMALY invalid-utf8" }
  if ($decoded -match '[\x00-\x08\x0B\x0C\x0E-\x1F\x7F\uFFFD\uFEFF]') {
    throw "REFUSAL: B285_CONFIG_ENCODING_ANOMALY control-or-replacement-char"
  }
  if ([string]::IsNullOrWhiteSpace($decoded)) {
    throw "REFUSAL: B285_CONFIG_SYNTAX_ANOMALY empty"
  }
  $hasCrlf = $decoded.Contains("`r`n")
  $rest = $decoded.Replace("`r`n", "")
  if ($hasCrlf -and ($rest.Contains("`n") -or $rest.Contains("`r"))) {
    throw "REFUSAL: B285_CONFIG_SYNTAX_ANOMALY mixed-line-endings"
  }
  if (-not $hasCrlf -and $decoded.Contains("`r")) {
    throw "REFUSAL: B285_CONFIG_SYNTAX_ANOMALY mixed-line-endings"
  }
  return $decoded
}

function Get-B285LineList {
  param([Parameter(Mandatory = $true)][string]$Text)
  return @($Text -split "`r`n|`n|`r")
}

function Get-B285TopLevelEntries {
  param([Parameter(Mandatory = $true)][string]$Text)
  $lines = @(Get-B285LineList -Text $Text)
  $entries = New-Object System.Collections.Generic.List[object]
  $seen = @{}
  $hasEntry = $false
  $keyPattern = '^("[^"]+"|[A-Za-z0-9_.\-]+)[ \t]*:(?:[ \t]+(.*))?[ \t]*$'
  for ($i = 0; $i -lt $lines.Count; $i++) {
    $line = [string]$lines[$i]
    if ($line -match '^[ \t]*\t') {
      throw "REFUSAL: B285_CONFIG_SYNTAX_ANOMALY tab-indentation"
    }
    $trimmed = $line.Trim()
    if ($trimmed.Length -eq 0) { continue }
    if ($trimmed.StartsWith('#')) { continue }
    if ($trimmed -eq '---' -or $trimmed -eq '...') { continue }
    if ($trimmed.StartsWith('%')) { continue }
    if ($line.StartsWith(' ') -or $line.StartsWith("`t")) {
      if (-not $hasEntry) {
        throw "REFUSAL: B285_CONFIG_SYNTAX_ANOMALY indented-before-first-top-level-entry"
      }
      continue
    }
    if ($line -match '^-[ \t]' -or $line.TrimEnd() -eq '-') { continue }
    if ($trimmed.StartsWith('}') -or $trimmed.StartsWith(']') -or $trimmed.StartsWith(',')) { continue }
    if ($line -notmatch $keyPattern) {
      throw "REFUSAL: B285_CONFIG_SYNTAX_ANOMALY unrecognised-top-level-line"
    }
    $rawKey = [string]$Matches[1]
    $rawValue = ""
    if ($null -ne $Matches[2]) { $rawValue = ([string]$Matches[2]).Trim() }
    $key = $rawKey.Trim()
    if ($key.StartsWith('"') -and $key.EndsWith('"') -and $key.Length -ge 2) {
      $key = $key.Substring(1, $key.Length - 2)
    }
    $lower = $key.ToLowerInvariant()
    if ($seen.ContainsKey($lower)) {
      throw "REFUSAL: B285_CONFIG_DUPLICATE_KEY duplicate-top-level-key"
    }
    $seen[$lower] = $true
    $entries.Add([pscustomobject][ordered]@{ Key = $key; RawValue = $rawValue; LineIndex = $i })
    $hasEntry = $true
  }
  if ($entries.Count -eq 0) {
    throw "REFUSAL: B285_CONFIG_SYNTAX_ANOMALY no-top-level-entries"
  }
  return @($entries.ToArray())
}

function Get-B285TargetState {
  param($Entries)
  $found = @()
  foreach ($entry in @($Entries)) {
    if (([string]$entry.Key).ToLowerInvariant() -eq "discordchatchannelblockbots") { $found += $entry }
  }
  if ($found.Count -gt 1) { throw "REFUSAL: B285_CONFIG_DUPLICATE_KEY DiscordChatChannelBlockBots" }
  if ($found.Count -eq 0) { return "absent" }
  $raw = [string]$found[0].RawValue
  if ([string]::IsNullOrWhiteSpace($raw)) {
    throw "REFUSAL: B285_CONFIG_TYPE_ANOMALY DiscordChatChannelBlockBots"
  }
  if ($raw.StartsWith('"') -or $raw.StartsWith("'")) {
    throw "REFUSAL: B285_CONFIG_TYPE_ANOMALY DiscordChatChannelBlockBots"
  }
  $tok = [regex]::Match($raw, '^([^\s#]+)(?:[ \t]+#.*)?$')
  if (-not $tok.Success) {
    throw "REFUSAL: B285_CONFIG_TYPE_ANOMALY DiscordChatChannelBlockBots"
  }
  $token = $tok.Groups[1].Value.ToLowerInvariant()
  if ($token -eq "true") { return "true" }
  if ($token -eq "false") { return "false" }
  throw "REFUSAL: B285_CONFIG_TYPE_ANOMALY DiscordChatChannelBlockBots"
}

function Get-B285TrailingComment {
  param([string]$RawValue)
  if ([string]::IsNullOrEmpty($RawValue)) { return "" }
  $cm = [regex]::Match($RawValue, '[ \t]+(#.*)$')
  if ($cm.Success) { return $cm.Groups[1].Value.TrimEnd() }
  return ""
}

function Test-B285NonTargetEntriesEqual {
  param($Original, $Candidate)
  $origMap = @{}
  foreach ($entry in @($Original)) {
    $k = ([string]$entry.Key).ToLowerInvariant()
    if ($k -ne "discordchatchannelblockbots") { $origMap[$k] = [string]$entry.RawValue }
  }
  $candMap = @{}
  foreach ($entry in @($Candidate)) {
    $k = ([string]$entry.Key).ToLowerInvariant()
    if ($k -ne "discordchatchannelblockbots") { $candMap[$k] = [string]$entry.RawValue }
  }
  if ($origMap.Count -ne $candMap.Count) { return $false }
  foreach ($k in @($origMap.Keys)) {
    if (-not $candMap.ContainsKey($k)) { return $false }
    if ([string]$origMap[$k] -cne [string]$candMap[$k]) { return $false }
  }
  return $true
}

function Get-B285NormalizedPathKey {
  param([Parameter(Mandatory = $true)][string]$Path)
  $full = [System.IO.Path]::GetFullPath($Path)
  return $full.Replace('/', '\').TrimEnd('\').ToLowerInvariant()
}

$idCheck = Resolve-FuguTargetIdentity -Target $Target
if ($idCheck.targetClass -eq "PRODUCTION_PROTECTED") {
  # Production separation: only an explicit -AllowProduction in this
  # invocation may write to a production target (stage passes it solely for
  # its production target). Slot-1 and unknown classes stay refused below.
  if (-not $AllowProduction) {
    throw "REFUSAL: production path refused without explicit -AllowProduction in this invocation: $Target"
  }
} else {
  Assert-FuguTargetAllowed -Identity $idCheck
}
$Target = $idCheck.canonicalPath
Assert-FuguMaintenanceFlagAbsent -Target $Target
$maintState = Get-FuguMaintenanceLockState -Target $Target
if ($maintState.corrupt) { throw "REFUSAL: maintenance lock is corrupt" }
if ($maintState.exists -and ([string]$maintState.state -ne "CLEAR")) {
  # Parent re-entry (stage Step 1 sets IN_PROGRESS_STAGE while holding
  # op.lock): honour IN_PROGRESS_* only when the parent op.lock inheritance
  # validates through infra-common (owner record + ancestry). The token
  # string alone never passes; Enter-FuguOpLock below re-validates and joins
  # the parent lock. Standalone runs (no valid inheritance) stay refused.
  $inherited = $null
  if (-not [string]::IsNullOrWhiteSpace($env:FUGU_OP_LOCK_TOKEN)) {
    $inherited = Get-FuguInheritedOpLockInfo -Target $Target
  }
  if ($null -eq $inherited) {
    throw "REFUSAL: maintenance lock is not CLEAR (state=$($maintState.state)) and no valid parent op.lock inheritance (FUGU_OP_LOCK_TOKEN re-entry required)"
  }
}

if ($Restore -and [string]::IsNullOrWhiteSpace($RestoreManifest)) {
  throw "REFUSAL: -Restore requires -RestoreManifest <path>"
}
if (-not $Restore -and -not [string]::IsNullOrWhiteSpace($RestoreManifest)) {
  throw "REFUSAL: -RestoreManifest requires -Restore"
}

$script:OpLock = Enter-FuguOpLock -Target $Target -RunId (New-FuguRunId -Prefix "apply-formats")
try {
  $utf8 = New-Object System.Text.UTF8Encoding($false)
  $config = Join-Path $Target "plugins\DiscordSRV\config.yml"
  $backupRoot = Join-Path $Target ".fugu-infra\b285-discordsrv"

  if ($Restore) {
    # Generation-bound restore of config.yml only (messages.yml untouched).
    $manifestFull = $null
    try { $manifestFull = [System.IO.Path]::GetFullPath($RestoreManifest) } catch {
      throw "REFUSAL: B285_RESTORE_MANIFEST_ANOMALY invalid-path"
    }
    $backupRootFull = [System.IO.Path]::GetFullPath($backupRoot).TrimEnd('\', '/') + '\'
    if (-not $manifestFull.StartsWith($backupRootFull, [System.StringComparison]::OrdinalIgnoreCase)) {
      throw "REFUSAL: B285_RESTORE_MANIFEST_ANOMALY outside-target-backup-dir"
    }
    if (-not (Test-Path -LiteralPath $manifestFull -PathType Leaf)) {
      throw "REFUSAL: B285_RESTORE_MANIFEST_ANOMALY not-found"
    }
    Assert-FuguNoReparsePoint -Path $manifestFull -StopPath $Target
    $manifestText = [System.IO.File]::ReadAllText($manifestFull, [System.Text.Encoding]::UTF8)
    $manifest = $null
    try { $manifest = $manifestText | ConvertFrom-Json } catch {
      throw "REFUSAL: B285_RESTORE_MANIFEST_ANOMALY parse-failed"
    }
    $schemaVersionOk = $false
    if ($manifest.schemaVersion -is [int] -or $manifest.schemaVersion -is [long]) {
      $schemaVersionOk = ([long]$manifest.schemaVersion -eq 1)
    }
    if ([string]$manifest.kind -ne "b285-discordsrv-config" -or -not $schemaVersionOk -or
        [string]$manifest.relPath -ne "plugins/DiscordSRV/config.yml" -or
        [string]$manifest.key -ne "DiscordChatChannelBlockBots") {
      throw "REFUSAL: B285_RESTORE_MANIFEST_ANOMALY unexpected-kind"
    }
    $origSha = ([string]$manifest.originalSha256).ToLowerInvariant()
    $candSha = ([string]$manifest.candidateSha256).ToLowerInvariant()
    if ($origSha -notmatch '^[0-9a-f]{64}$' -or $candSha -notmatch '^[0-9a-f]{64}$') {
      throw "REFUSAL: B285_RESTORE_MANIFEST_ANOMALY bad-hash"
    }
    $manifestTargetKey = $null
    try { $manifestTargetKey = Get-B285NormalizedPathKey -Path ([string]$manifest.targetCanonicalPath) } catch {
      throw "REFUSAL: B285_RESTORE_TARGET_MISMATCH invalid-target"
    }
    if ($manifestTargetKey -ne (Get-B285NormalizedPathKey -Path $Target)) {
      throw "REFUSAL: B285_RESTORE_TARGET_MISMATCH different-target"
    }
    $backupName = [string]$manifest.backupFileName
    if ([string]::IsNullOrWhiteSpace($backupName) -or $backupName -notmatch '^config\.yml\.[A-Za-z0-9._-]+\.bak$') {
      throw "REFUSAL: B285_RESTORE_MANIFEST_ANOMALY bad-backup-name"
    }
    $backupPath = Join-Path $backupRoot $backupName
    if (-not (Test-Path -LiteralPath $backupPath -PathType Leaf)) {
      throw "REFUSAL: B285_RESTORE_BACKUP_ANOMALY not-found"
    }
    Assert-FuguNoReparsePoint -Path $backupPath -StopPath $Target
    $backupBytes = [System.IO.File]::ReadAllBytes($backupPath)
    if ((Get-FuguSha256HexOfBytes -Bytes $backupBytes) -ne $origSha) {
      throw "REFUSAL: B285_RESTORE_BACKUP_ANOMALY hash-mismatch"
    }
    if (-not (Test-Path -LiteralPath $config -PathType Leaf)) {
      throw "REFUSAL: B285_RESTORE_REFUSED config-missing"
    }
    Assert-FuguNoReparsePoint -Path $config -StopPath $Target
    $currentBytes = [System.IO.File]::ReadAllBytes($config)
    $currentSha = Get-FuguSha256HexOfBytes -Bytes $currentBytes
    if ($currentSha -eq $origSha) {
      Write-Host "DiscordSRV config already at pre-B285 bytes: $config"
    } elseif ($currentSha -eq $candSha) {
      # Final generation recheck and atomic replace in this same op.lock boundary.
      $recheckBytes = [System.IO.File]::ReadAllBytes($config)
      $recheckSha = Get-FuguSha256HexOfBytes -Bytes $recheckBytes
      if ($recheckSha -ne $candSha) {
        throw "REFUSAL: B285_RESTORE_REFUSED generation-changed"
      }
      Write-FuguBytesAtomicReplace -Path $config -Bytes $backupBytes
      $restoreReadBytes = [System.IO.File]::ReadAllBytes($config)
      $readSha = Get-FuguSha256HexOfBytes -Bytes $restoreReadBytes
      if ($readSha -ne $origSha) {
        throw "NONSUCCESS: B285_RESTORE readback hash mismatch; left as placed, no auto re-apply (manifest: $manifestFull)"
      }
      Write-Host "Restored DiscordSRV config to pre-B285 bytes: $config (manifest: $manifestFull)"
    } else {
      throw "REFUSAL: B285_RESTORE_REFUSED generation-differs-later-changes-preserved"
    }
  } else {
    # Phase 1 (no writes): messages candidate, then config validation/candidate.
    $messages = Join-Path $Target "plugins\DiscordSRV\messages.yml"
    if (-not (Test-Path -LiteralPath $messages)) {
      throw "Missing $messages (start DiscordSRV once first)"
    }

    $text = [System.IO.File]::ReadAllText($messages, [System.Text.Encoding]::UTF8)
    $before = $text
    $gt = [char]0x00BB
    $reply = ([char]0x3078).ToString() + [char]0x306E + [char]0x8FD4 + [char]0x4FE1

    $text = [regex]::Replace(
      $text,
      '(?m)^MinecraftChatToDiscordMessageFormat\s*:.*$',
      'MinecraftChatToDiscordMessageFormat: "%message%"')
    $text = [regex]::Replace(
      $text,
      '(?m)^MinecraftChatToDiscordMessageFormatNoPrimaryGroup\s*:.*$',
      'MinecraftChatToDiscordMessageFormatNoPrimaryGroup: "%message%"')
    $text = [regex]::Replace(
      $text,
      '(?m)^DiscordToMinecraftChatMessageFormat\s*:.*$',
      "DiscordToMinecraftChatMessageFormat: `"[<aqua>Discord</aqua> | %toprolecolor%%toprolealias%<reset>] %username%%reply% $gt %message%`"")
    $text = [regex]::Replace(
      $text,
      '(?m)^DiscordToMinecraftChatMessageFormatNoRole\s*:.*$',
      "DiscordToMinecraftChatMessageFormatNoRole: `"[<aqua>Discord</aqua>] %username%%reply% $gt %message%`"")
    $text = [regex]::Replace(
      $text,
      '(?m)^DiscordToMinecraftMessageReplyFormat\s*:.*$',
      "DiscordToMinecraftMessageReplyFormat: `" (%username% $reply)`"")

    $configSkip = $false
    $configState = $null
    $configOriginalBytes = $null
    $configOriginalSha = $null
    $configCandidateBytes = $null
    $configCandidateSha = $null
    $configOriginalEntries = @()
    if (-not (Test-Path -LiteralPath $config)) {
      # Legacy partial targets (messages.yml only) keep working; real
      # DiscordSRV installs always have config.yml beside messages.yml.
      Write-Host "DiscordSRV config.yml not found; skipping DiscordChatChannelBlockBots patch: $config"
      $configSkip = $true
    } elseif (-not (Test-Path -LiteralPath $config -PathType Leaf)) {
      throw "REFUSAL: B285_CONFIG_SYNTAX_ANOMALY not-a-leaf-file"
    } else {
      Assert-FuguNoReparsePoint -Path $config -StopPath $Target
      $configOriginalBytes = [System.IO.File]::ReadAllBytes($config)
      $configOriginalText = Read-B285StrictUtf8Text -Bytes $configOriginalBytes
      $configOriginalEntries = @(Get-B285TopLevelEntries -Text $configOriginalText)
      $configState = Get-B285TargetState -Entries $configOriginalEntries
      $configOriginalSha = Get-FuguSha256HexOfBytes -Bytes $configOriginalBytes
      $nl = "`n"
      if ($configOriginalText.Contains("`r`n")) { $nl = "`r`n" }
      $configCandidateText = $configOriginalText
      if ($configState -eq "false") {
        $cfgLines = @(Get-B285LineList -Text $configOriginalText)
        $targetIndex = -1
        $targetRaw = ""
        foreach ($entry in $configOriginalEntries) {
          if (([string]$entry.Key).ToLowerInvariant() -eq "discordchatchannelblockbots") {
            $targetIndex = [int]$entry.LineIndex
            $targetRaw = [string]$entry.RawValue
          }
        }
        if ($targetIndex -lt 0) { throw "REFUSAL: B285_CONFIG_INTERNAL_ANOMALY target-line-not-found" }
        $newLine = "DiscordChatChannelBlockBots: true"
        $trailing = Get-B285TrailingComment -RawValue $targetRaw
        if (-not [string]::IsNullOrWhiteSpace($trailing)) { $newLine = $newLine + " " + $trailing }
        $cfgLines[$targetIndex] = $newLine
        $configCandidateText = $cfgLines -join $nl
      } elseif ($configState -eq "absent") {
        if (-not $configCandidateText.EndsWith($nl)) { $configCandidateText = $configCandidateText + $nl }
        $configCandidateText = $configCandidateText + "DiscordChatChannelBlockBots: true" + $nl
      }
      $configCandidateEntries = @(Get-B285TopLevelEntries -Text $configCandidateText)
      if ((Get-B285TargetState -Entries $configCandidateEntries) -ne "true") {
        throw "REFUSAL: B285_CANDIDATE_CHECK_FAILED target-value"
      }
      if (-not (Test-B285NonTargetEntriesEqual -Original $configOriginalEntries -Candidate $configCandidateEntries)) {
        throw "REFUSAL: B285_CANDIDATE_CHECK_FAILED non-target-keys"
      }
      $configCandidateBytes = $utf8.GetBytes($configCandidateText)
      $configCandidateSha = Get-FuguSha256HexOfBytes -Bytes $configCandidateBytes
    }

    # Phase 2: config apply (generation recheck before creating the backup
    # and manifest, recheck again immediately before the atomic replace,
    # readback verify). Any failure here stops before messages.yml is
    # written and never auto-restores over later changes.
    if (-not $configSkip -and $configCandidateSha -ne $configOriginalSha) {
      $stampRun = New-FuguRunId -Prefix "b285-cfg"
      $configBackupPath = Join-Path $backupRoot ("config.yml." + $stampRun + ".bak")
      $configManifestPath = Join-Path $backupRoot ("config.yml." + $stampRun + ".manifest.json")
      $preBytes = [System.IO.File]::ReadAllBytes($config)
      $preSha = Get-FuguSha256HexOfBytes -Bytes $preBytes
      if ($preSha -ne $configOriginalSha) {
        throw "REFUSAL: B285_CONFIG_GENERATION_MISMATCH original-changed-since-validation"
      }
      try {
        Write-FuguBytesCreateNew -Path $configBackupPath -Bytes $configOriginalBytes
        $manifestObj = [pscustomobject][ordered]@{
          schemaVersion = 1
          kind = "b285-discordsrv-config"
          runId = $stampRun
          targetCanonicalPath = $Target
          relPath = "plugins/DiscordSRV/config.yml"
          key = "DiscordChatChannelBlockBots"
          originalValue = $configState
          appliedAtUtc = Get-FuguUtcNowText
          originalSha256 = $configOriginalSha
          candidateSha256 = $configCandidateSha
          backupFileName = Split-Path -Leaf $configBackupPath
        }
        Write-FuguJsonCreateNew -Path $configManifestPath -Object $manifestObj
      } catch {
        try { if (Test-Path -LiteralPath $configBackupPath -PathType Leaf) { [System.IO.File]::Delete($configBackupPath) } } catch {}
        try { if (Test-Path -LiteralPath $configManifestPath -PathType Leaf) { [System.IO.File]::Delete($configManifestPath) } } catch {}
        throw
      }
      $nowBytes = [System.IO.File]::ReadAllBytes($config)
      $nowSha = Get-FuguSha256HexOfBytes -Bytes $nowBytes
      if ($nowSha -ne $configOriginalSha) {
        try { if (Test-Path -LiteralPath $configBackupPath -PathType Leaf) { [System.IO.File]::Delete($configBackupPath) } } catch {}
        try { if (Test-Path -LiteralPath $configManifestPath -PathType Leaf) { [System.IO.File]::Delete($configManifestPath) } } catch {}
        throw "REFUSAL: B285_CONFIG_GENERATION_MISMATCH original-changed-since-validation"
      }
      Write-FuguBytesAtomicReplace -Path $config -Bytes $configCandidateBytes
      $readBytes = [System.IO.File]::ReadAllBytes($config)
      if ((Get-FuguSha256HexOfBytes -Bytes $readBytes) -ne $configCandidateSha) {
        throw "NONSUCCESS: B285_CONFIG_READBACK_FAILED hash mismatch; left as placed, no auto-restore (backup: $configBackupPath; manifest: $configManifestPath)"
      }
      $readText = Read-B285StrictUtf8Text -Bytes $readBytes
      $readEntries = @(Get-B285TopLevelEntries -Text $readText)
      if ((Get-B285TargetState -Entries $readEntries) -ne "true") {
        throw "NONSUCCESS: B285_CONFIG_READBACK_FAILED target-value; left as placed, no auto-restore (backup: $configBackupPath; manifest: $configManifestPath)"
      }
      if (-not (Test-B285NonTargetEntriesEqual -Original $configOriginalEntries -Candidate $readEntries)) {
        throw "NONSUCCESS: B285_CONFIG_READBACK_FAILED non-target-keys; left as placed, no auto-restore (backup: $configBackupPath; manifest: $configManifestPath)"
      }
      Write-Host "Patched DiscordChatChannelBlockBots in DiscordSRV config: $config (backup: $configBackupPath; manifest: $configManifestPath)"
    } elseif (-not $configSkip) {
      Write-Host "DiscordChatChannelBlockBots already true: $config"
    }

    # Phase 3: messages.yml write (existing behaviour).
    if ($text -eq $before) {
      Write-Host "DiscordSRV chat formats already patched: $messages"
    } else {
      [System.IO.File]::WriteAllText($messages, $text, $utf8)
      Write-Host "Patched DiscordSRV chat formats: $messages"
    }
  }
} finally {
  Release-FuguOpLock -Lock $script:OpLock
}
