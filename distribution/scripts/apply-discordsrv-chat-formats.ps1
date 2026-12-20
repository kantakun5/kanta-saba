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
# B-306: opt-in -EnableWebhookChatAvatar (synthetic-isolated targets only) and
# -EnableLiveWebhookChatAvatar (verify slot-2/3 only, with live preflight)
# additionally set the six DiscordSRV Webhook chat keys in one candidate
# (schemaVersion=2 manifest). No-switch runs keep the exact B-285 behaviour
# above, including existing webhook key values. Enabling runs preserve both
# config.yml and messages.yml originals plus a prepare record before any
# replace, recheck each generation immediately before its replace, hold the
# op.lock until each readback, and stop as NONSUCCESS/PARTIAL on any partial
# or unknown outcome (no auto-restore, no re-apply). The v1/v2 -Restore is
# config.yml only and is not a whole-transaction rollback: it never restores
# messages.yml. This script performs no network or Discord operations and
# launches no external commands.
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
  [string]$RestoreManifest = "",
  [switch]$EnableWebhookChatAvatar,
  [switch]$EnableLiveWebhookChatAvatar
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

# B-306 helpers (enabling modes only). Refusals carry fixed codes plus at most
# a key name; raw config values are never included in messages or output.
$script:B306AvatarUrlApproved = @(
  "",
  "https://crafthead.net/helm/{username}/{size}",
  "https://crafthead.net/helm/{username}/{size}#{texture}",
  "https://crafthead.net/helm/{uuid-nodashes}/{size}#{texture}"
)
$script:B306AvatarUrlDesired = "https://crafthead.net/helm/{username}/{size}"
$script:B306TargetKeys = @(
  "DiscordChatChannelBlockBots",
  "Experiment_WebhookChatMessageDelivery",
  "Experiment_WebhookChatMessageFormat",
  "Experiment_WebhookChatMessageUsernameFormat",
  "Experiment_WebhookChatMessageUsernameFromDiscord",
  "Experiment_WebhookChatMessageAvatarFromDiscord",
  "AvatarUrl"
)
$script:B306OriginalStateLabels = @("absent", "true", "false", "empty", "quoted-string", "approved-crafthead")

function Get-B306Definitions {
  return @(
    [pscustomobject][ordered]@{ Key = "DiscordChatChannelBlockBots"; Kind = "bool"; DesiredBool = $true; DesiredString = "" },
    [pscustomobject][ordered]@{ Key = "Experiment_WebhookChatMessageDelivery"; Kind = "bool"; DesiredBool = $true; DesiredString = "" },
    [pscustomobject][ordered]@{ Key = "Experiment_WebhookChatMessageFormat"; Kind = "string"; DesiredBool = $false; DesiredString = "%message%" },
    [pscustomobject][ordered]@{ Key = "Experiment_WebhookChatMessageUsernameFormat"; Kind = "string"; DesiredBool = $false; DesiredString = "%username%" },
    [pscustomobject][ordered]@{ Key = "Experiment_WebhookChatMessageUsernameFromDiscord"; Kind = "bool"; DesiredBool = $false; DesiredString = "" },
    [pscustomobject][ordered]@{ Key = "Experiment_WebhookChatMessageAvatarFromDiscord"; Kind = "bool"; DesiredBool = $false; DesiredString = "" },
    [pscustomobject][ordered]@{ Key = "AvatarUrl"; Kind = "string"; DesiredBool = $false; DesiredString = $script:B306AvatarUrlDesired }
  )
}

function Throw-B306TypeAnomaly {
  param([Parameter(Mandatory = $true)][string]$Key)
  if ($Key -ceq "DiscordChatChannelBlockBots") {
    throw "REFUSAL: B285_CONFIG_TYPE_ANOMALY DiscordChatChannelBlockBots"
  }
  throw "REFUSAL: B306_CONFIG_TYPE_ANOMALY $Key"
}

function Split-B306BoolValue {
  param([Parameter(Mandatory = $true)][AllowEmptyString()][string]$RawValue, [Parameter(Mandatory = $true)][string]$Key)
  $rawTrim = $RawValue.Trim()
  if ($rawTrim.Length -eq 0) { Throw-B306TypeAnomaly -Key $Key }
  if ($rawTrim.StartsWith('"') -or $rawTrim.StartsWith("'")) { Throw-B306TypeAnomaly -Key $Key }
  $tok = [regex]::Match($rawTrim, '^([^\s#]+)(?:[ \t]+#.*)?$')
  if (-not $tok.Success) { Throw-B306TypeAnomaly -Key $Key }
  $lower = $tok.Groups[1].Value.ToLowerInvariant()
  if ($lower -ne "true" -and $lower -ne "false") { Throw-B306TypeAnomaly -Key $Key }
  return [pscustomobject][ordered]@{
    TokenLower = $lower
    TrailingComment = (Get-B285TrailingComment -RawValue $RawValue)
  }
}

function Split-B306QuotedStringValue {
  param([Parameter(Mandatory = $true)][AllowEmptyString()][string]$RawValue, [Parameter(Mandatory = $true)][string]$Key)
  $rawTrim = $RawValue.Trim()
  if ($rawTrim.Length -lt 2 -or $rawTrim[0] -ne '"') { throw "REFUSAL: B306_CONFIG_TYPE_ANOMALY $Key" }
  $closeIdx = -1
  for ($i = 1; $i -lt $rawTrim.Length; $i++) {
    $ch = $rawTrim[$i]
    if ($ch -eq '\') { throw "REFUSAL: B306_CONFIG_TYPE_ANOMALY $Key" }
    $code = [int]$ch
    if ($code -lt 32 -or $code -eq 127) { throw "REFUSAL: B306_CONFIG_TYPE_ANOMALY $Key" }
    if ($ch -eq '"') { $closeIdx = $i; break }
  }
  if ($closeIdx -lt 0) { throw "REFUSAL: B306_CONFIG_TYPE_ANOMALY $Key" }
  $inner = $rawTrim.Substring(1, $closeIdx - 1)
  $rest = $rawTrim.Substring($closeIdx + 1)
  $comment = ""
  if ($rest.Trim().Length -gt 0) {
    $cm = [regex]::Match($rest, '^[ \t]+(#.*)$')
    if (-not $cm.Success) { throw "REFUSAL: B306_CONFIG_TYPE_ANOMALY $Key" }
    $comment = $cm.Groups[1].Value.TrimEnd()
  }
  return [pscustomobject][ordered]@{ Inner = $inner; TrailingComment = $comment }
}

function Get-B306TargetInfos {
  param($Entries, $Definitions)
  $infos = New-Object System.Collections.Generic.List[object]
  foreach ($def in @($Definitions)) {
    $defKey = [string]$def.Key
    $defLower = $defKey.ToLowerInvariant()
    $exact = @()
    $variant = @()
    foreach ($entry in @($Entries)) {
      $k = [string]$entry.Key
      if ($k -ceq $defKey) { $exact += $entry }
      elseif ($k.ToLowerInvariant() -eq $defLower) { $variant += $entry }
    }
    if ($variant.Count -gt 0) { throw "REFUSAL: B285_CONFIG_DUPLICATE_KEY $defKey" }
    if ($exact.Count -gt 1) { throw "REFUSAL: B285_CONFIG_DUPLICATE_KEY $defKey" }
    if ($exact.Count -eq 0) {
      $infos.Add([pscustomobject][ordered]@{ Key = $defKey; Kind = [string]$def.Kind; Present = $false; LineIndex = -1; StateLabel = "absent"; BoolLower = ""; Inner = ""; TrailingComment = "" })
      continue
    }
    $entry0 = $exact[0]
    $raw = [string]$entry0.RawValue
    if ([string]$def.Kind -eq "bool") {
      $parsed = Split-B306BoolValue -RawValue $raw -Key $defKey
      $infos.Add([pscustomobject][ordered]@{ Key = $defKey; Kind = "bool"; Present = $true; LineIndex = [int]$entry0.LineIndex; StateLabel = [string]$parsed.TokenLower; BoolLower = [string]$parsed.TokenLower; Inner = ""; TrailingComment = [string]$parsed.TrailingComment })
    } else {
      $parsed = Split-B306QuotedStringValue -RawValue $raw -Key $defKey
      $inner = [string]$parsed.Inner
      if ($defKey -ceq "AvatarUrl") {
        $approved = $false
        foreach ($cand in $script:B306AvatarUrlApproved) {
          if ($inner -ceq [string]$cand) { $approved = $true }
        }
        if (-not $approved) { throw "REFUSAL: B306_CONFIG_AVATAR_URL_UNEXPECTED" }
      }
      $label = "quoted-string"
      if ($inner.Length -eq 0) { $label = "empty" }
      elseif ($defKey -ceq "AvatarUrl") { $label = "approved-crafthead" }
      $infos.Add([pscustomobject][ordered]@{ Key = $defKey; Kind = "string"; Present = $true; LineIndex = [int]$entry0.LineIndex; StateLabel = $label; BoolLower = ""; Inner = $inner; TrailingComment = [string]$parsed.TrailingComment })
    }
  }
  return @($infos.ToArray())
}

function Get-B306DesiredLine {
  param($Definition, $Info)
  $suffix = ""
  if (-not [string]::IsNullOrWhiteSpace([string]$Info.TrailingComment)) { $suffix = " " + [string]$Info.TrailingComment }
  if ([string]$Definition.Kind -eq "bool") {
    $word = "false"
    if ([bool]$Definition.DesiredBool) { $word = "true" }
    return ([string]$Definition.Key + ": " + $word + $suffix)
  }
  return ([string]$Definition.Key + ": " + '"' + [string]$Definition.DesiredString + '"' + $suffix)
}

function Test-B306CandidateInfosMatch {
  param($Infos, $Definitions)
  foreach ($def in @($Definitions)) {
    $found = $null
    foreach ($info in @($Infos)) {
      if ([string]$info.Key -ceq [string]$def.Key) { $found = $info }
    }
    if ($null -eq $found -or -not ([bool]$found.Present)) { return $false }
    if ([string]$def.Kind -eq "bool") {
      $word = "false"
      if ([bool]$def.DesiredBool) { $word = "true" }
      if ([string]$found.BoolLower -cne $word) { return $false }
    } elseif ([string]$found.Inner -cne [string]$def.DesiredString) {
      return $false
    }
  }
  return $true
}

function Test-B306NonTargetEntriesEqual {
  param($Original, $Candidate, $Definitions)
  $targetLower = @{}
  foreach ($def in @($Definitions)) { $targetLower[([string]$def.Key).ToLowerInvariant()] = $true }
  $origMap = @{}
  foreach ($entry in @($Original)) {
    $k = ([string]$entry.Key).ToLowerInvariant()
    if (-not $targetLower.ContainsKey($k)) { $origMap[$k] = [string]$entry.RawValue }
  }
  $candMap = @{}
  foreach ($entry in @($Candidate)) {
    $k = ([string]$entry.Key).ToLowerInvariant()
    if (-not $targetLower.ContainsKey($k)) { $candMap[$k] = [string]$entry.RawValue }
  }
  if ($origMap.Count -ne $candMap.Count) { return $false }
  foreach ($k in @($origMap.Keys)) {
    if (-not $candMap.ContainsKey($k)) { return $false }
    if ([string]$origMap[$k] -cne [string]$candMap[$k]) { return $false }
  }
  return $true
}

function Get-B306GateIdValue {
  param($Entries, [Parameter(Mandatory = $true)][string]$Key)
  $exact = @()
  $variant = @()
  $lower = $Key.ToLowerInvariant()
  foreach ($entry in @($Entries)) {
    $k = [string]$entry.Key
    if ($k -ceq $Key) { $exact += $entry }
    elseif ($k.ToLowerInvariant() -eq $lower) { $variant += $entry }
  }
  if ($variant.Count -gt 0 -or $exact.Count -ne 1) { return $null }
  $rawTrim = ([string]$exact[0].RawValue).Trim()
  if ($rawTrim.Length -eq 0) { return $null }
  if ($rawTrim.StartsWith('"')) {
    try {
      $parsedGate = Split-B306QuotedStringValue -RawValue $rawTrim -Key $Key
      return [string]$parsedGate.Inner
    } catch { return $null }
  }
  if ($rawTrim.StartsWith("'")) {
    $closeIdx = $rawTrim.IndexOf("'", 1)
    if ($closeIdx -lt 0) { return $null }
    $rest = $rawTrim.Substring($closeIdx + 1)
    if ($rest.Trim().Length -gt 0 -and $rest -notmatch '^[ \t]+#.*$') { return $null }
    return $rawTrim.Substring(1, $closeIdx - 1)
  }
  $tok = [regex]::Match($rawTrim, '^([^\s#]+)(?:[ \t]+#.*)?$')
  if (-not $tok.Success) { return $null }
  return $tok.Groups[1].Value
}

function Get-B306ChannelsGlobalValue {
  param($Entries, [Parameter(Mandatory = $true)][string]$Text)
  $exact = @()
  foreach ($entry in @($Entries)) {
    if (([string]$entry.Key) -ceq "Channels") { $exact += $entry }
  }
  if ($exact.Count -ne 1) { return $null }
  $chan = $exact[0]
  $rawTrim = ([string]$chan.RawValue).Trim()
  if ($rawTrim.Length -gt 0) {
    if (-not $rawTrim.StartsWith('{')) { return $null }
    $keyMatches = [regex]::Matches($rawTrim, '"global"\s*:')
    if ($keyMatches.Count -ne 1) { return $null }
    $vm = [regex]::Match($rawTrim, '"global"\s*:\s*"([^"]*)"')
    if (-not $vm.Success) { return $null }
    return $vm.Groups[1].Value
  }
  $lines = @(Get-B285LineList -Text $Text)
  $values = New-Object System.Collections.Generic.List[string]
  for ($i = [int]$chan.LineIndex + 1; $i -lt $lines.Count; $i++) {
    $line = [string]$lines[$i]
    $trimmed = $line.Trim()
    if ($trimmed.Length -eq 0) { continue }
    if ($trimmed.StartsWith('#')) { continue }
    if (-not $line.StartsWith(' ')) { break }
    $gm = [regex]::Match($trimmed, '^(?:"global"|global)[ \t]*:(?:[ \t]+(.*))?[ \t]*$')
    if (-not $gm.Success) { continue }
    $vRaw = ""
    if ($gm.Groups[1].Success) { $vRaw = ([string]$gm.Groups[1].Value).Trim() }
    if ($vRaw.Length -eq 0) { return $null }
    $val = $null
    if ($vRaw.StartsWith('"')) {
      try { $val = [string](Split-B306QuotedStringValue -RawValue $vRaw -Key "Channels.global").Inner }
      catch { return $null }
    } elseif ($vRaw.StartsWith("'")) {
      $closeIdx = $vRaw.IndexOf("'", 1)
      if ($closeIdx -lt 0) { return $null }
      $rest = $vRaw.Substring($closeIdx + 1)
      if ($rest.Trim().Length -gt 0 -and $rest -notmatch '^[ \t]+#.*$') { return $null }
      $val = $vRaw.Substring(1, $closeIdx - 1)
    } else {
      $tm = [regex]::Match($vRaw, '^([^\s#]+)(?:[ \t]+#.*)?$')
      if (-not $tm.Success) { return $null }
      $val = $tm.Groups[1].Value
    }
    $values.Add([string]$val)
  }
  if ($values.Count -ne 1) { return $null }
  return [string]$values[0]
}

function Invoke-B306LivePreflight {
  param([Parameter(Mandatory = $true)][string]$Target, $Entries, [Parameter(Mandatory = $true)][string]$Text)
  $targetJar = Join-Path $Target "plugins\DiscordSRV-Build-1.30.5.jar"
  $repoJar = Join-Path $PSScriptRoot "..\artifacts\DiscordSRV-Build-1.30.5.jar"
  try {
    if (-not (Test-Path -LiteralPath $targetJar -PathType Leaf)) { throw "REFUSAL: B306_LIVE_PREFLIGHT discord-srv-artifact" }
    if (-not (Test-Path -LiteralPath $repoJar -PathType Leaf)) { throw "REFUSAL: B306_LIVE_PREFLIGHT discord-srv-artifact" }
    Assert-FuguNoReparsePoint -Path $targetJar -StopPath $Target
    $targetJarSha = Get-FuguSha256HexOfFile -Path $targetJar
    $repoJarSha = Get-FuguSha256HexOfFile -Path $repoJar
    if ($targetJarSha -ne $repoJarSha) { throw "REFUSAL: B306_LIVE_PREFLIGHT discord-srv-artifact" }
  } catch {
    $preflightMsg = $_.Exception.Message
    if ($preflightMsg.StartsWith("REFUSAL: B306_LIVE_PREFLIGHT") -or $preflightMsg.StartsWith("REPARSE_POINT_REFUSED")) { throw $preflightMsg }
    throw "REFUSAL: B306_LIVE_PREFLIGHT discord-srv-artifact"
  }
  $hubConfig = Join-Path $Target "plugins\FuguDiscordHub\config.yml"
  $guildId = $null
  $channelId = $null
  try {
    if (-not (Test-Path -LiteralPath $hubConfig -PathType Leaf)) { throw "REFUSAL: B306_LIVE_PREFLIGHT gate-config" }
    Assert-FuguNoReparsePoint -Path $hubConfig -StopPath $Target
    $hubBytes = [System.IO.File]::ReadAllBytes($hubConfig)
    $hubText = Read-B285StrictUtf8Text -Bytes $hubBytes
    $hubEntries = @(Get-B285TopLevelEntries -Text $hubText)
    $guildId = Get-B306GateIdValue -Entries $hubEntries -Key "player-chat-webhook-approved-guild-id"
    $channelId = Get-B306GateIdValue -Entries $hubEntries -Key "player-chat-webhook-approved-channel-id"
  } catch {
    $preflightMsg = $_.Exception.Message
    if ($preflightMsg.StartsWith("REFUSAL: B306_LIVE_PREFLIGHT") -or $preflightMsg.StartsWith("REPARSE_POINT_REFUSED")) { throw $preflightMsg }
    throw "REFUSAL: B306_LIVE_PREFLIGHT gate-config"
  }
  if ([string]$guildId -notmatch '^[0-9]{17,20}$' -or [string]$channelId -notmatch '^[0-9]{17,20}$' -or ([string]$guildId -ceq [string]$channelId)) {
    throw "REFUSAL: B306_LIVE_PREFLIGHT gate-config"
  }
  $globalValue = Get-B306ChannelsGlobalValue -Entries $Entries -Text $Text
  if ($null -eq $globalValue -or ([string]$globalValue -cne [string]$channelId)) {
    throw "REFUSAL: B306_LIVE_PREFLIGHT destination-mismatch"
  }
  $bwExact = @()
  $bwVariant = @()
  foreach ($entry in @($Entries)) {
    $k = [string]$entry.Key
    if ($k -ceq "DiscordChatChannelBlockWebhooks") { $bwExact += $entry }
    elseif ($k.ToLowerInvariant() -eq "discordchatchannelblockwebhooks") { $bwVariant += $entry }
  }
  if ($bwVariant.Count -gt 0 -or $bwExact.Count -ne 1) {
    throw "REFUSAL: B306_LIVE_PREFLIGHT block-webhooks"
  }
  $bwRaw = ([string]$bwExact[0].RawValue).Trim()
  $bwTok = [regex]::Match($bwRaw, '^([^\s#]+)(?:[ \t]+#.*)?$')
  if (-not $bwTok.Success -or ($bwTok.Groups[1].Value -cne "true")) {
    throw "REFUSAL: B306_LIVE_PREFLIGHT block-webhooks"
  }
  $pluginsDir = Join-Path $Target "plugins"
  $hubJarCount = 0
  try {
    if (Test-Path -LiteralPath $pluginsDir -PathType Container) {
      $candidates = @(Get-ChildItem -LiteralPath $pluginsDir -Filter "FuguDiscordHub*.jar" -ErrorAction Stop)
      foreach ($cand in $candidates) {
        if ($cand.PSIsContainer) { continue }
        if (Test-Path -LiteralPath $cand.FullName -PathType Leaf) {
          Assert-FuguNoReparsePoint -Path ([string]$cand.FullName) -StopPath $Target
          $hubJarCount++
        }
      }
    }
  } catch {
    $preflightMsg = $_.Exception.Message
    if ($preflightMsg.StartsWith("REPARSE_POINT_REFUSED")) { throw $preflightMsg }
    throw "REFUSAL: B306_LIVE_PREFLIGHT fugu-hub-artifact"
  }
  if ($hubJarCount -lt 1) {
    throw "REFUSAL: B306_LIVE_PREFLIGHT fugu-hub-artifact"
  }
}

if ($EnableWebhookChatAvatar -and $EnableLiveWebhookChatAvatar) {
  throw "REFUSAL: B306_SWITCH_CONFLICT both-enable-switches"
}
if (($EnableWebhookChatAvatar -or $EnableLiveWebhookChatAvatar) -and $Restore) {
  throw "REFUSAL: B306_SWITCH_WITH_RESTORE enable-switch-with-restore"
}
$enableMode = ($EnableWebhookChatAvatar -or $EnableLiveWebhookChatAvatar)
$targetMode = ""
if ($EnableLiveWebhookChatAvatar) { $targetMode = "live" }
elseif ($EnableWebhookChatAvatar) { $targetMode = "synthetic" }

$idCheck = Resolve-FuguTargetIdentity -Target $Target
if ($EnableWebhookChatAvatar -and ([string]$idCheck.targetClass -cne "SYNTHETIC_ISOLATED")) {
  throw "REFUSAL: B306_SYNTHETIC_TARGET_REFUSED synthetic-isolated-only"
}
if ($EnableLiveWebhookChatAvatar -and ([string]$idCheck.targetClass -cne "VERIFY_SLOT_2") -and ([string]$idCheck.targetClass -cne "VERIFY_SLOT_3")) {
  throw "REFUSAL: B306_LIVE_TARGET_REFUSED verify-slot-2-or-3-only"
}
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
    # Schema v1 (B-285 single key) and schema v2 (B-306 seven keys) manifests
    # are both supported; neither restores messages.yml.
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
    $schemaNum = $null
    if ($manifest.schemaVersion -is [int] -or $manifest.schemaVersion -is [long]) {
      $schemaNum = [long]$manifest.schemaVersion
    }
    $restoreIsV2 = $false
    if ($null -ne $schemaNum -and $schemaNum -eq 1 -and
        [string]$manifest.kind -ceq "b285-discordsrv-config" -and
        [string]$manifest.relPath -ceq "plugins/DiscordSRV/config.yml" -and
        [string]$manifest.key -ceq "DiscordChatChannelBlockBots") {
      $restoreIsV2 = $false
    } elseif ($null -ne $schemaNum -and $schemaNum -eq 2 -and
        [string]$manifest.kind -ceq "b306-discordsrv-webhook-chat-config" -and
        [string]$manifest.relPath -ceq "plugins/DiscordSRV/config.yml") {
      $restoreIsV2 = $true
      $modeOk = ([string]$manifest.targetMode -ceq "synthetic" -or [string]$manifest.targetMode -ceq "live")
      $keysOk = $false
      if ($null -ne $manifest.targetKeys -and $manifest.targetKeys -isnot [string]) {
        $keyList = @($manifest.targetKeys | ForEach-Object { [string]$_ })
        if ($keyList.Count -eq 7) {
          $keySet = New-Object 'System.Collections.Generic.HashSet[string]' ([System.StringComparer]::Ordinal)
          foreach ($kk in $keyList) { [void]$keySet.Add($kk) }
          if ($keySet.Count -eq 7) {
            $keysOk = $true
            foreach ($expK in $script:B306TargetKeys) {
              if (-not $keySet.Contains([string]$expK)) { $keysOk = $false }
            }
          }
        }
      }
      $statesOk = $false
      if ($null -ne $manifest.originalStates -and $manifest.originalStates -isnot [string]) {
        $stateProps = @($manifest.originalStates.PSObject.Properties)
        if ($stateProps.Count -eq 7) {
          $stateSet = New-Object 'System.Collections.Generic.HashSet[string]' ([System.StringComparer]::Ordinal)
          foreach ($sp in $stateProps) { [void]$stateSet.Add([string]$sp.Name) }
          if ($stateSet.Count -eq 7) {
            $statesOk = $true
            foreach ($expK in $script:B306TargetKeys) {
              if (-not $stateSet.Contains([string]$expK)) { $statesOk = $false }
            }
            if ($statesOk) {
              foreach ($sp in $stateProps) {
                $labelOk = $false
                foreach ($lab in $script:B306OriginalStateLabels) {
                  if (([string]$sp.Value) -ceq [string]$lab) { $labelOk = $true }
                }
                if (-not $labelOk) { $statesOk = $false }
              }
            }
          }
        }
      }
      if (-not $modeOk -or -not $keysOk -or -not $statesOk) {
        throw "REFUSAL: B285_RESTORE_MANIFEST_ANOMALY unexpected-kind"
      }
    } else {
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
      if ($restoreIsV2) {
        Write-Host "DiscordSRV config already at pre-B306 bytes (config.yml only; messages.yml not restored): $config"
      } else {
        Write-Host "DiscordSRV config already at pre-B285 bytes: $config"
      }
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
      if ($restoreIsV2) {
        Write-Host "Restored DiscordSRV config to pre-B306 bytes (config.yml only; messages.yml not restored): $config (manifest: $manifestFull)"
      } else {
        Write-Host "Restored DiscordSRV config to pre-B285 bytes: $config (manifest: $manifestFull)"
      }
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

    $messagesOriginalBytes = $null
    if ($enableMode) {
      if (-not (Test-Path -LiteralPath $messages -PathType Leaf)) {
        throw "REFUSAL: B306_MESSAGES_SYNTAX_ANOMALY not-a-leaf-file"
      }
      Assert-FuguNoReparsePoint -Path $messages -StopPath $Target
      $messagesOriginalBytes = [System.IO.File]::ReadAllBytes($messages)
    }

    if ($enableMode) {
      # B-306 enabling transaction. Phase 1 validates both candidates with no
      # writes. Only then are originals preserved (create-new backups for each
      # changed file plus a prepare record holding both files' hashes) before
      # the config.yml replace and then the messages.yml replace, each with an
      # immediate generation recheck and an independent readback under the
      # same op.lock. Any partial or unknown outcome stops as
      # NONSUCCESS/PARTIAL with backups and manifest preserved; nothing is
      # auto-restored or re-applied, and no success is printed. The config
      # manifest restore stays config.yml only (see -Restore above).
      if (-not (Test-Path -LiteralPath $config)) {
        throw "REFUSAL: B306_CONFIG_MISSING DiscordSRV-config"
      }
      if (-not (Test-Path -LiteralPath $config -PathType Leaf)) {
        throw "REFUSAL: B285_CONFIG_SYNTAX_ANOMALY not-a-leaf-file"
      }
      Assert-FuguNoReparsePoint -Path $config -StopPath $Target
      $configOriginalBytes = [System.IO.File]::ReadAllBytes($config)
      $configOriginalText = Read-B285StrictUtf8Text -Bytes $configOriginalBytes
      $configOriginalEntries = @(Get-B285TopLevelEntries -Text $configOriginalText)
      if ($EnableLiveWebhookChatAvatar) {
        Invoke-B306LivePreflight -Target $Target -Entries $configOriginalEntries -Text $configOriginalText
      }
      $definitions = @(Get-B306Definitions)
      $targetInfos = @(Get-B306TargetInfos -Entries $configOriginalEntries -Definitions $definitions)
      $nl = "`n"
      if ($configOriginalText.Contains("`r`n")) { $nl = "`r`n" }
      $cfgLines = @(Get-B285LineList -Text $configOriginalText)
      foreach ($info in $targetInfos) {
        if (-not $info.Present) { continue }
        $defMatch = $null
        foreach ($candidateDef in $definitions) {
          if ([string]$candidateDef.Key -ceq [string]$info.Key) { $defMatch = $candidateDef }
        }
        $cfgLines[[int]$info.LineIndex] = (Get-B306DesiredLine -Definition $defMatch -Info $info)
      }
      $configCandidateText = $cfgLines -join $nl
      foreach ($info in $targetInfos) {
        if ($info.Present) { continue }
        $defMatch = $null
        foreach ($candidateDef in $definitions) {
          if ([string]$candidateDef.Key -ceq [string]$info.Key) { $defMatch = $candidateDef }
        }
        if (-not $configCandidateText.EndsWith($nl)) { $configCandidateText = $configCandidateText + $nl }
        $configCandidateText = $configCandidateText + (Get-B306DesiredLine -Definition $defMatch -Info $info) + $nl
      }
      $configCandidateEntries = @(Get-B285TopLevelEntries -Text $configCandidateText)
      $configCandidateInfos = @(Get-B306TargetInfos -Entries $configCandidateEntries -Definitions $definitions)
      if (-not (Test-B306CandidateInfosMatch -Infos $configCandidateInfos -Definitions $definitions)) {
        throw "REFUSAL: B306_CANDIDATE_CHECK_FAILED target-values"
      }
      if (-not (Test-B306NonTargetEntriesEqual -Original $configOriginalEntries -Candidate $configCandidateEntries -Definitions $definitions)) {
        throw "REFUSAL: B306_CANDIDATE_CHECK_FAILED non-target-keys"
      }
      $configCandidateBytes = $utf8.GetBytes($configCandidateText)
      $configOriginalSha = Get-FuguSha256HexOfBytes -Bytes $configOriginalBytes
      $configCandidateSha = Get-FuguSha256HexOfBytes -Bytes $configCandidateBytes
      $configChanged = ($configCandidateSha -ne $configOriginalSha)
      $messagesOriginalSha = Get-FuguSha256HexOfBytes -Bytes $messagesOriginalBytes
      $messagesChanged = ($text -ne $before)
      $messagesCandidateBytes = $messagesOriginalBytes
      $messagesCandidateSha = $messagesOriginalSha
      if ($messagesChanged) {
        $messagesCandidateBytes = $utf8.GetBytes($text)
        $messagesCandidateSha = Get-FuguSha256HexOfBytes -Bytes $messagesCandidateBytes
      }
      if (-not $configChanged -and -not $messagesChanged) {
        Write-Host "DiscordSRV webhook chat avatar already configured: $config"
        Write-Host "DiscordSRV chat formats already patched: $messages"
      } else {
        $stampRun = New-FuguRunId -Prefix "b306-cfg"
        $configBackupPath = Join-Path $backupRoot ("config.yml." + $stampRun + ".bak")
        $configManifestPath = Join-Path $backupRoot ("config.yml." + $stampRun + ".manifest.json")
        $messagesBackupPath = Join-Path $backupRoot ("messages.yml." + $stampRun + ".bak")
        $preparePath = Join-Path $backupRoot ("config.yml." + $stampRun + ".prepare.json")
        $createdPaths = New-Object System.Collections.Generic.List[string]
        $replaceAttempted = $false
        try {
          $preConfigSha = Get-FuguSha256HexOfBytes -Bytes ([System.IO.File]::ReadAllBytes($config))
          if ($preConfigSha -ne $configOriginalSha) { throw "REFUSAL: B306_GENERATION_MISMATCH config-original-changed" }
          $preMessagesSha = Get-FuguSha256HexOfBytes -Bytes ([System.IO.File]::ReadAllBytes($messages))
          if ($preMessagesSha -ne $messagesOriginalSha) { throw "REFUSAL: B306_GENERATION_MISMATCH messages-original-changed" }
          if ($configChanged) {
            Write-FuguBytesCreateNew -Path $configBackupPath -Bytes $configOriginalBytes
            $createdPaths.Add($configBackupPath)
          }
          if ($messagesChanged) {
            Write-FuguBytesCreateNew -Path $messagesBackupPath -Bytes $messagesOriginalBytes
            $createdPaths.Add($messagesBackupPath)
          }
          if ($configChanged) {
            $statesOrdered = [ordered]@{}
            foreach ($info in $targetInfos) { $statesOrdered[[string]$info.Key] = [string]$info.StateLabel }
            $manifestObj = [pscustomobject][ordered]@{
              schemaVersion = 2
              kind = "b306-discordsrv-webhook-chat-config"
              runId = $stampRun
              targetCanonicalPath = $Target
              relPath = "plugins/DiscordSRV/config.yml"
              targetMode = $targetMode
              targetKeys = @($script:B306TargetKeys)
              originalStates = [pscustomobject]$statesOrdered
              appliedAtUtc = Get-FuguUtcNowText
              originalSha256 = $configOriginalSha
              candidateSha256 = $configCandidateSha
              backupFileName = Split-Path -Leaf $configBackupPath
            }
            Write-FuguJsonCreateNew -Path $configManifestPath -Object $manifestObj
            $createdPaths.Add($configManifestPath)
          }
          $configBackupNameForPrepare = ""
          if ($configChanged) { $configBackupNameForPrepare = Split-Path -Leaf $configBackupPath }
          $messagesBackupNameForPrepare = ""
          if ($messagesChanged) { $messagesBackupNameForPrepare = Split-Path -Leaf $messagesBackupPath }
          $prepareObj = [pscustomobject][ordered]@{
            schemaVersion = 2
            kind = "b306-discordsrv-webhook-chat-prepare"
            runId = $stampRun
            targetCanonicalPath = $Target
            targetMode = $targetMode
            configRelPath = "plugins/DiscordSRV/config.yml"
            configOriginalSha256 = $configOriginalSha
            configCandidateSha256 = $configCandidateSha
            configBackupFileName = $configBackupNameForPrepare
            messagesRelPath = "plugins/DiscordSRV/messages.yml"
            messagesOriginalSha256 = $messagesOriginalSha
            messagesCandidateSha256 = $messagesCandidateSha
            messagesBackupFileName = $messagesBackupNameForPrepare
            preparedAtUtc = Get-FuguUtcNowText
          }
          Write-FuguJsonCreateNew -Path $preparePath -Object $prepareObj
          $createdPaths.Add($preparePath)
          if ($configChanged) {
            $nowConfigSha = Get-FuguSha256HexOfBytes -Bytes ([System.IO.File]::ReadAllBytes($config))
            if ($nowConfigSha -ne $configOriginalSha) { throw "REFUSAL: B306_GENERATION_MISMATCH config-original-changed" }
            $replaceAttempted = $true
            Write-FuguBytesAtomicReplace -Path $config -Bytes $configCandidateBytes
            $readBytes = [System.IO.File]::ReadAllBytes($config)
            if ((Get-FuguSha256HexOfBytes -Bytes $readBytes) -ne $configCandidateSha) {
              throw "NONSUCCESS/PARTIAL: B306_CONFIG_READBACK_FAILED hash-mismatch; left as placed, no auto-restore (backup: $configBackupPath; manifest: $configManifestPath; prepare: $preparePath)"
            }
            $readText = Read-B285StrictUtf8Text -Bytes $readBytes
            $readEntries = @(Get-B285TopLevelEntries -Text $readText)
            $readInfos = @(Get-B306TargetInfos -Entries $readEntries -Definitions $definitions)
            if (-not (Test-B306CandidateInfosMatch -Infos $readInfos -Definitions $definitions)) {
              throw "NONSUCCESS/PARTIAL: B306_CONFIG_READBACK_FAILED target-values; left as placed, no auto-restore (backup: $configBackupPath; manifest: $configManifestPath; prepare: $preparePath)"
            }
            if (-not (Test-B306NonTargetEntriesEqual -Original $configOriginalEntries -Candidate $readEntries -Definitions $definitions)) {
              throw "NONSUCCESS/PARTIAL: B306_CONFIG_READBACK_FAILED non-target-keys; left as placed, no auto-restore (backup: $configBackupPath; manifest: $configManifestPath; prepare: $preparePath)"
            }
          }
          if ($messagesChanged) {
            $nowMessagesSha = Get-FuguSha256HexOfBytes -Bytes ([System.IO.File]::ReadAllBytes($messages))
            if ($nowMessagesSha -ne $messagesOriginalSha) {
              if ($configChanged) {
                throw "NONSUCCESS/PARTIAL: B306_MESSAGES_GENERATION_MISMATCH messages-original-changed; config already replaced, no auto-restore (prepare: $preparePath)"
              }
              throw "REFUSAL: B306_GENERATION_MISMATCH messages-original-changed"
            }
            $replaceAttempted = $true
            Write-FuguBytesAtomicReplace -Path $messages -Bytes $messagesCandidateBytes
            $readMessagesBytes = [System.IO.File]::ReadAllBytes($messages)
            if ((Get-FuguSha256HexOfBytes -Bytes $readMessagesBytes) -ne $messagesCandidateSha) {
              throw "NONSUCCESS/PARTIAL: B306_MESSAGES_READBACK_FAILED hash-mismatch; left as placed, no auto-restore (backup: $messagesBackupPath; prepare: $preparePath)"
            }
          }
          $finalConfigSha = Get-FuguSha256HexOfBytes -Bytes ([System.IO.File]::ReadAllBytes($config))
          $expectedConfigSha = $configOriginalSha
          if ($configChanged) { $expectedConfigSha = $configCandidateSha }
          if ($finalConfigSha -ne $expectedConfigSha) {
            throw "NONSUCCESS/PARTIAL: B306_FINAL_READBACK_FAILED config; left as placed, no auto-restore (prepare: $preparePath)"
          }
          $finalMessagesSha = Get-FuguSha256HexOfBytes -Bytes ([System.IO.File]::ReadAllBytes($messages))
          $expectedMessagesSha = $messagesOriginalSha
          if ($messagesChanged) { $expectedMessagesSha = $messagesCandidateSha }
          if ($finalMessagesSha -ne $expectedMessagesSha) {
            throw "NONSUCCESS/PARTIAL: B306_FINAL_READBACK_FAILED messages; left as placed, no auto-restore (prepare: $preparePath)"
          }
        } catch {
          $failureMessage = $_.Exception.Message
          if ($failureMessage.StartsWith("NONSUCCESS")) { throw $failureMessage }
          if ($replaceAttempted) {
            throw "NONSUCCESS/PARTIAL: B306_TRANSACTION_UNKNOWN replace-or-readback outcome unknown; preserved backups not auto-restored (prepare: $preparePath)"
          }
          $cleanupPaths = @(@($createdPaths) + $configBackupPath + $configManifestPath + $messagesBackupPath + $preparePath)
          foreach ($createdPath in $cleanupPaths) {
            try { if (Test-Path -LiteralPath $createdPath -PathType Leaf) { [System.IO.File]::Delete($createdPath) } } catch {}
          }
          if ($failureMessage.StartsWith("REFUSAL:") -or $failureMessage.StartsWith("REPARSE_POINT_REFUSED")) { throw $failureMessage }
          throw "REFUSAL: B306_PREPARE_ANOMALY create-new-failed"
        }
        if ($configChanged) {
          Write-Host "Patched DiscordSRV webhook chat avatar settings in DiscordSRV config: $config (backup: $configBackupPath; manifest: $configManifestPath; prepare: $preparePath; config manifest restore is config.yml only and does not restore messages.yml)"
        } else {
          Write-Host "DiscordSRV webhook chat avatar already configured: $config"
        }
        if ($messagesChanged) {
          Write-Host "Patched DiscordSRV chat formats: $messages (original backup: $messagesBackupPath)"
        } else {
          Write-Host "DiscordSRV chat formats already patched: $messages"
        }
      }
    } else {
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
  }
} finally {
  Release-FuguOpLock -Lock $script:OpLock
}
