# Manual DiscordSRV initial-setup helper ONLY (B-221 Wave1 W1-A).
# Restore-time BotToken resupply is canonically handled by
# distribution/scripts/lib/secret-resupply.ps1; restore never calls this file.
# Both -Target and -SecretsFile are mandatory. slot-1 and production are refused.
# Windows PowerShell 5.1 compatible.
param(
  [Parameter(Mandatory=$true)][string]$Target,
  [Parameter(Mandatory=$true)][string]$SecretsFile,
  [string]$RunId = ""
)
$ErrorActionPreference = "Stop"
. (Join-Path $PSScriptRoot "lib\infra-common.ps1")

$identity = Resolve-FuguTargetIdentity -Target $Target
Assert-FuguTargetAllowed -Identity $identity
if ([string]::IsNullOrWhiteSpace($RunId)) { $RunId = New-FuguRunId -Prefix "discordsrv-manual" }
$secretsAbs = ConvertTo-FuguCanonicalPathText -PathText $SecretsFile
if (-not (Test-Path -LiteralPath $secretsAbs -PathType Leaf)) { throw "SECRETS_FILE_MISSING: secrets file not found" }

$BotToken = $null
$GlobalChannelId = $null
$ConsoleChannelId = $null
. $secretsAbs
if ([string]::IsNullOrWhiteSpace([string]$BotToken) -or ([string]$BotToken) -match '^PASTE_' -or ([string]$BotToken).Trim().Length -lt 20) {
  throw "BOT_TOKEN_INVALID: BotToken is missing, placeholder, or too short in the secrets file"
}
if ([string]::IsNullOrWhiteSpace([string]$GlobalChannelId) -or ([string]$GlobalChannelId) -notmatch '^\d{17,20}$') {
  throw "GLOBAL_CHANNEL_INVALID: GlobalChannelId must be a numeric Discord channel ID"
}

$lock = Enter-FuguOpLock -Target $identity.canonicalPath -RunId $RunId
try {
  $Root = [System.IO.Path]::GetFullPath((Join-Path $PSScriptRoot "..\.."))
  $Plugins = Join-Path $identity.canonicalPath "plugins"
  $jarState = Get-FuguDiscordSrvJarState -Target $identity.canonicalPath
  if ($jarState.ambiguous) { throw "DISCORDSRV_JAR_AMBIGUOUS: multiple DiscordSRV-Build jars resolve in plugins" }
  if ($jarState.enabled) {
    # Already enabled under its uniquely resolved DiscordSRV-Build-*.jar name.
  } elseif (@($jarState.disabledRelPaths).Count -eq 1) {
    $disabledRel = [string](@($jarState.disabledRelPaths))[0]
    $disabledAbs = Join-Path $identity.canonicalPath ($disabledRel.Replace('/', '\'))
    $enabledName = (Split-Path -Leaf $disabledAbs)
    if ($enabledName.EndsWith(".disabled")) { $enabledName = $enabledName.Substring(0, $enabledName.Length - ".disabled".Length) }
    $enabledAbs = Join-Path $Plugins $enabledName
    Assert-FuguNoReparsePoint -Path $disabledAbs -StopPath $identity.canonicalPath
    Move-Item -LiteralPath $disabledAbs -Destination $enabledAbs -Force
  } else {
    $artifactsDir = Join-Path $Root "distribution\artifacts"
    $pinnedCandidates = @()
    if (Test-Path -LiteralPath $artifactsDir -PathType Container) {
      $pinnedCandidates = @(Get-ChildItem -LiteralPath $artifactsDir -File -Filter $jarState.pattern -ErrorAction Stop)
    }
    if ($pinnedCandidates.Count -eq 0) { throw "DISCORDSRV_JAR_MISSING: pinned DiscordSRV jar not found under distribution artifacts" }
    if ($pinnedCandidates.Count -gt 1) { throw "DISCORDSRV_JAR_AMBIGUOUS: multiple pinned DiscordSRV jars in distribution artifacts" }
    New-Item -ItemType Directory -Force -Path $Plugins | Out-Null
    Copy-Item -LiteralPath $pinnedCandidates[0].FullName -Destination (Join-Path $Plugins $pinnedCandidates[0].Name) -Force
  }
  $configDir = Join-Path $Plugins "DiscordSRV"
  $config = Join-Path $configDir "config.yml"
  if (-not (Test-Path -LiteralPath $config -PathType Leaf)) {
    throw "DISCORDSRV_CONFIG_MISSING: start the server once to generate plugins/DiscordSRV/config.yml, stop it, then rerun"
  }
  $raw = [System.IO.File]::ReadAllText($config, [System.Text.Encoding]::UTF8)
  # Count and replacement MUST use the same indent-tolerant patterns so an
  # indented BotToken/Channels line is counted and rewritten identically.
  $botLinePattern = '^[ \t]*BotToken[ \t]*:'
  $chanLinePattern = '^[ \t]*Channels[ \t]*:'
  $botReplacePattern = '(?m)^[ \t]*BotToken[ \t]*:.*$'
  $chanReplacePattern = '(?m)^[ \t]*Channels[ \t]*:.*$'
  $activeLines = @($raw -split "`r?`n" | Where-Object { -not $_.TrimStart().StartsWith('#') })
  $botCount = @($activeLines | Where-Object { $_ -match $botLinePattern }).Count
  if ($botCount -eq 0) { throw "MISSING_TARGET_KEY: BotToken" }
  if ($botCount -gt 1) { throw "DUPLICATE_TARGET_KEY: BotToken" }
  $chanCount = @($activeLines | Where-Object { $_ -match $chanLinePattern }).Count
  if ($chanCount -eq 0) { throw "MISSING_TARGET_KEY: Channels" }
  if ($chanCount -gt 1) { throw "DUPLICATE_TARGET_KEY: Channels" }
  $escDollar = { param([string]$Value) return ([string]$Value).Replace('$', '$$') }
  $tokenEsc = & $escDollar (([string]$BotToken).Replace('\', '\\').Replace('"', '\"'))
  $raw = [regex]::Replace($raw, $botReplacePattern, ('BotToken: "' + $tokenEsc + '"'))
  $channels = "{`"global`": `"$( & $escDollar ([string]$GlobalChannelId))`"}" 
  $raw = [regex]::Replace($raw, $chanReplacePattern, ("Channels: " + $channels))
  if ($ConsoleChannelId -and ([string]$ConsoleChannelId).Trim().Length -gt 0) {
    if ($raw -match '(?m)^[ \t]*DiscordConsoleChannelId[ \t]*:') {
      $raw = [regex]::Replace($raw, '(?m)^[ \t]*DiscordConsoleChannelId[ \t]*:.*$', ('DiscordConsoleChannelId: "' + (& $escDollar ([string]$ConsoleChannelId)) + '"'))
    }
  }
  $raw = [regex]::Replace($raw, '(?m)^[ \t]*DiscordChatChannelDiscordToMinecraft[ \t]*:[ \t]*\w+', 'DiscordChatChannelDiscordToMinecraft: true')
  $raw = [regex]::Replace($raw, '(?m)^[ \t]*DiscordChatChannelMinecraftToDiscord[ \t]*:[ \t]*\w+', 'DiscordChatChannelMinecraftToDiscord: true')
  $bytes = (New-Object System.Text.UTF8Encoding $false).GetBytes($raw)
  Write-FuguBytesAtomicReplace -Path $config -Bytes $bytes
  Write-Output '{"ok":true,"patched":"plugins/DiscordSRV/config.yml"}'
} finally {
  Release-FuguOpLock -Lock $lock
}
