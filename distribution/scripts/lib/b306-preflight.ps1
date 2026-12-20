# B-306 live preflight pure functions (ASCII only, PowerShell 5.1 compatible).
# Dot-source this file. These functions compute only; they never write files,
# never print config values or IDs, and never launch external commands. File
# system checks are read-only (leaf existence, hashes, jar presence). Callers
# remain responsible for reparse-point assertions and for turning a failed
# result code into a refusal. All result codes are fixed suffixes:
# discord-srv-artifact, gate-config, destination-mismatch, block-webhooks,
# fugu-hub-artifact, ok.

function Get-B306LineList {
  param([Parameter(Mandatory = $true)][AllowEmptyString()][string]$Text)
  return @($Text -split "`r`n|`n|`r")
}

function Get-B306TopLevelEntriesFromText {
  param([Parameter(Mandatory = $true)][AllowEmptyString()][string]$Text)
  $lines = @(Get-B306LineList -Text $Text)
  $entries = New-Object System.Collections.Generic.List[object]
  $seen = @{}
  $hasEntry = $false
  $keyPattern = '^("[^"]+"|[A-Za-z0-9_.\-]+)[ \t]*:(?:[ \t]+(.*))?[ \t]*$'
  for ($i = 0; $i -lt $lines.Count; $i++) {
    $line = [string]$lines[$i]
    if ($line -match '^[ \t]*\t') { return $null }
    $trimmed = $line.Trim()
    if ($trimmed.Length -eq 0) { continue }
    if ($trimmed.StartsWith('#')) { continue }
    if ($trimmed -eq '---' -or $trimmed -eq '...') { continue }
    if ($trimmed.StartsWith('%')) { continue }
    if ($line.StartsWith(' ') -or $line.StartsWith("`t")) {
      if (-not $hasEntry) { return $null }
      continue
    }
    if ($line -match '^-[ \t]' -or $line.TrimEnd() -eq '-') { continue }
    if ($trimmed.StartsWith('}') -or $trimmed.StartsWith(']') -or $trimmed.StartsWith(',')) { continue }
    if ($line -notmatch $keyPattern) { return $null }
    $rawKey = [string]$Matches[1]
    $rawValue = ""
    if ($null -ne $Matches[2]) { $rawValue = ([string]$Matches[2]).Trim() }
    $key = $rawKey.Trim()
    if ($key.StartsWith('"') -and $key.EndsWith('"') -and $key.Length -ge 2) {
      $key = $key.Substring(1, $key.Length - 2)
    }
    $lower = $key.ToLowerInvariant()
    if ($seen.ContainsKey($lower)) { return $null }
    $seen[$lower] = $true
    $entries.Add([pscustomobject][ordered]@{ Key = $key; RawValue = $rawValue; LineIndex = $i })
    $hasEntry = $true
  }
  if ($entries.Count -eq 0) { return $null }
  return ,@($entries.ToArray())
}

function ConvertFrom-B306SimpleQuotedValue {
  param([Parameter(Mandatory = $true)][AllowEmptyString()][string]$RawValue)
  $rawTrim = $RawValue.Trim()
  if ($rawTrim.Length -lt 2 -or $rawTrim[0] -ne '"') { return $null }
  $closeIdx = -1
  for ($i = 1; $i -lt $rawTrim.Length; $i++) {
    $ch = $rawTrim[$i]
    if ($ch -eq '\') { return $null }
    $code = [int]$ch
    if ($code -lt 32 -or $code -eq 127) { return $null }
    if ($ch -eq '"') { $closeIdx = $i; break }
  }
  if ($closeIdx -lt 0) { return $null }
  $inner = $rawTrim.Substring(1, $closeIdx - 1)
  $rest = $rawTrim.Substring($closeIdx + 1)
  $comment = ""
  if ($rest.Trim().Length -gt 0) {
    $cm = [regex]::Match($rest, '^[ \t]+(#.*)$')
    if (-not $cm.Success) { return $null }
    $comment = $cm.Groups[1].Value.TrimEnd()
  }
  return [pscustomobject][ordered]@{ Inner = $inner; TrailingComment = $comment }
}

function ConvertFrom-B306PlainValueToken {
  param([Parameter(Mandatory = $true)][AllowEmptyString()][string]$RawValue)
  $rawTrim = $RawValue.Trim()
  if ($rawTrim.Length -eq 0) { return $null }
  if ($rawTrim.StartsWith('"')) {
    $parsed = ConvertFrom-B306SimpleQuotedValue -RawValue $rawTrim
    if ($null -eq $parsed) { return $null }
    return [string]$parsed.Inner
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

function Get-B306GateIdFromEntries {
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
  return (ConvertFrom-B306PlainValueToken -RawValue ([string]$exact[0].RawValue))
}

function Get-B306GateApprovalIds {
  param([Parameter(Mandatory = $true)][AllowEmptyString()][string]$Text)
  $entries = Get-B306TopLevelEntriesFromText -Text $Text
  if ($null -eq $entries) { return $null }
  $guildId = Get-B306GateIdFromEntries -Entries $entries -Key "player-chat-webhook-approved-guild-id"
  $channelId = Get-B306GateIdFromEntries -Entries $entries -Key "player-chat-webhook-approved-channel-id"
  if ([string]$guildId -notmatch '^[0-9]{17,20}$' -or [string]$channelId -notmatch '^[0-9]{17,20}$') { return $null }
  if ([string]$guildId -ceq [string]$channelId) { return $null }
  return [pscustomobject][ordered]@{ GuildId = [string]$guildId; ChannelId = [string]$channelId }
}

function Get-B306ChannelsGlobalValueFromText {
  param([Parameter(Mandatory = $true)][AllowEmptyString()][string]$Text)
  $entries = Get-B306TopLevelEntriesFromText -Text $Text
  if ($null -eq $entries) { return $null }
  $exact = @()
  foreach ($entry in @($entries)) {
    if (([string]$entry.Key) -ceq "Channels") { $exact += $entry }
  }
  if ($exact.Count -ne 1) { return $null }
  $chan = $exact[0]
  $rawTrim = ([string]$chan.RawValue).Trim()
  $isBlockHeading = ($rawTrim.Length -eq 0 -or $rawTrim.StartsWith('#'))
  if (-not $isBlockHeading) {
    if (-not $rawTrim.StartsWith('{')) { return $null }
    $keyMatches = [regex]::Matches($rawTrim, '"global"\s*:')
    if ($keyMatches.Count -ne 1) { return $null }
    $vm = [regex]::Match($rawTrim, '"global"\s*:\s*"([^"]*)"')
    if (-not $vm.Success) { return $null }
    return $vm.Groups[1].Value
  }
  $lines = @(Get-B306LineList -Text $Text)
  $values = New-Object System.Collections.Generic.List[string]
  $childIndent = -1
  for ($i = [int]$chan.LineIndex + 1; $i -lt $lines.Count; $i++) {
    $line = [string]$lines[$i]
    $trimmed = $line.Trim()
    if ($trimmed.Length -eq 0) { continue }
    if ($trimmed.StartsWith('#')) { continue }
    $indent = 0
    while ($indent -lt $line.Length -and $line[$indent] -eq ' ') { $indent++ }
    if ($indent -eq 0) { break }
    if ($childIndent -lt 0) { $childIndent = $indent }
    if ($indent -lt $childIndent) { break }
    $gm = [regex]::Match($trimmed, '^(?:"global"|global)[ \t]*:(?:[ \t]+(.*))?[ \t]*$')
    if (-not $gm.Success) { continue }
    if ($indent -gt $childIndent) { return $null }
    $vRaw = ""
    if ($gm.Groups[1].Success) { $vRaw = ([string]$gm.Groups[1].Value).Trim() }
    if ($vRaw.Length -eq 0) { return $null }
    $val = ConvertFrom-B306PlainValueToken -RawValue $vRaw
    if ($null -eq $val) { return $null }
    $values.Add([string]$val)
  }
  if ($values.Count -ne 1) { return $null }
  return [string]$values[0]
}

function Test-B306BlockWebhooksTrue {
  param([Parameter(Mandatory = $true)][AllowEmptyString()][string]$Text)
  $entries = Get-B306TopLevelEntriesFromText -Text $Text
  if ($null -eq $entries) { return $false }
  $bwExact = @()
  $bwVariant = @()
  foreach ($entry in @($entries)) {
    $k = [string]$entry.Key
    if ($k -ceq "DiscordChatChannelBlockWebhooks") { $bwExact += $entry }
    elseif ($k.ToLowerInvariant() -eq "discordchatchannelblockwebhooks") { $bwVariant += $entry }
  }
  if ($bwVariant.Count -gt 0 -or $bwExact.Count -ne 1) { return $false }
  $bwRaw = ([string]$bwExact[0].RawValue).Trim()
  $bwTok = [regex]::Match($bwRaw, '^([^\s#]+)(?:[ \t]+#.*)?$')
  if (-not $bwTok.Success) { return $false }
  return ($bwTok.Groups[1].Value -ceq "true")
}

function Get-B306Sha256HexOfFile {
  param([Parameter(Mandatory = $true)][string]$Path)
  $bytes = [System.IO.File]::ReadAllBytes($Path)
  $sha = [System.Security.Cryptography.SHA256]::Create()
  try { $hash = $sha.ComputeHash($bytes) }
  finally { $sha.Dispose() }
  return ([System.BitConverter]::ToString($hash) -replace '-', '').ToLowerInvariant()
}

function Test-B306DiscordSrvArtifact {
  param(
    [Parameter(Mandatory = $true)][string]$TargetJarPath,
    [Parameter(Mandatory = $true)][string]$ReferenceJarPath
  )
  try {
    if (-not (Test-Path -LiteralPath $TargetJarPath -PathType Leaf)) { return $false }
    if (-not (Test-Path -LiteralPath $ReferenceJarPath -PathType Leaf)) { return $false }
    $targetSha = Get-B306Sha256HexOfFile -Path $TargetJarPath
    $referenceSha = Get-B306Sha256HexOfFile -Path $ReferenceJarPath
    return ($targetSha -eq $referenceSha)
  } catch { return $false }
}

function Test-B306HubJarPresent {
  param([Parameter(Mandatory = $true)][string]$PluginsDir)
  try {
    if (-not (Test-Path -LiteralPath $PluginsDir -PathType Container)) { return $false }
    $candidates = @(Get-ChildItem -LiteralPath $PluginsDir -Filter "FuguDiscordHub*.jar" -ErrorAction Stop)
    foreach ($cand in $candidates) {
      if ($cand.PSIsContainer) { continue }
      if (Test-Path -LiteralPath ([string]$cand.FullName) -PathType Leaf) { return $true }
    }
    return $false
  } catch { return $false }
}

function Test-B306LivePreflightData {
  param(
    [Parameter(Mandatory = $true)][string]$TargetJarPath,
    [Parameter(Mandatory = $true)][string]$ReferenceJarPath,
    $HubConfigText,
    [Parameter(Mandatory = $true)][AllowEmptyString()][string]$DiscordSrvText,
    [Parameter(Mandatory = $true)][string]$PluginsDir
  )
  if (-not (Test-B306DiscordSrvArtifact -TargetJarPath $TargetJarPath -ReferenceJarPath $ReferenceJarPath)) {
    return [pscustomobject][ordered]@{ Ok = $false; Code = "discord-srv-artifact" }
  }
  if ($null -eq $HubConfigText) {
    return [pscustomobject][ordered]@{ Ok = $false; Code = "gate-config" }
  }
  $ids = Get-B306GateApprovalIds -Text ([string]$HubConfigText)
  if ($null -eq $ids) {
    return [pscustomobject][ordered]@{ Ok = $false; Code = "gate-config" }
  }
  $globalValue = Get-B306ChannelsGlobalValueFromText -Text $DiscordSrvText
  if ($null -eq $globalValue -or ([string]$globalValue -cne [string]$ids.ChannelId)) {
    return [pscustomobject][ordered]@{ Ok = $false; Code = "destination-mismatch" }
  }
  if (-not (Test-B306BlockWebhooksTrue -Text $DiscordSrvText)) {
    return [pscustomobject][ordered]@{ Ok = $false; Code = "block-webhooks" }
  }
  if (-not (Test-B306HubJarPresent -PluginsDir $PluginsDir)) {
    return [pscustomobject][ordered]@{ Ok = $false; Code = "fugu-hub-artifact" }
  }
  return [pscustomobject][ordered]@{ Ok = $true; Code = "ok" }
}
