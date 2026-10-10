# Enable DiscordSRV jar (if .disabled), ensure config exists, patch BotToken + Channels from secrets file.
param(
  [string]$Target = "C:\Users\12100f\Desktop\26.2",
  [string]$SecretsFile = ""
)

$ErrorActionPreference = "Stop"
$Root = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path
if (-not $SecretsFile) {
  $SecretsFile = Join-Path $Root "distribution\secrets\discordsrv.secrets.ps1"
}
if (-not (Test-Path $SecretsFile)) {
  throw @"
Missing secrets file: $SecretsFile
Copy distribution/secrets/discordsrv.secrets.example.ps1 to discordsrv.secrets.ps1 and fill BotToken + GlobalChannelId.
"@
}

. $SecretsFile
if (-not $BotToken -or $BotToken -match '^PASTE_' -or $BotToken.Trim().Length -lt 20) {
  throw "BotToken not set in $SecretsFile (still placeholder or too short). Edit the file and replace PASTE_... values."
}
if (-not $GlobalChannelId -or $GlobalChannelId -match '1032977622788997120' -or $GlobalChannelId -notmatch '^\d{17,20}$') {
  throw "GlobalChannelId not set in $SecretsFile (need numeric Discord channel ID, 17-20 digits)."
}

$Plugins = Join-Path $Target "plugins"
$disabled = Join-Path $Plugins "DiscordSRV-Build-1.30.5.jar.disabled"
$enabled = Join-Path $Plugins "DiscordSRV-Build-1.30.5.jar"
$pinned = Join-Path $Root "distribution\artifacts\DiscordSRV-Build-1.30.5.jar"

if (Test-Path $disabled) {
  Move-Item $disabled $enabled -Force
  Write-Host "Enabled DiscordSRV jar"
} elseif (-not (Test-Path $enabled)) {
  if (-not (Test-Path $pinned)) { throw "Missing pinned DiscordSRV at $pinned — run pin-discordsrv.ps1" }
  Copy-Item $pinned $enabled -Force
  Write-Host "Copied DiscordSRV jar to plugins"
}

$configDir = Join-Path $Plugins "DiscordSRV"
$config = Join-Path $configDir "config.yml"
if (-not (Test-Path $config)) {
  Write-Host @"
DiscordSRV config.yml not found yet.
1) Start the server once with DiscordSRV.jar present (generates plugins/DiscordSRV/)
2) Stop the server
3) Re-run this script
"@
  exit 2
}

# UTF-8 read (Japanese DiscordSRV config breaks under default Get-Content encoding on Windows PowerShell 5)
$raw = [System.IO.File]::ReadAllText($config)
if ($raw -notmatch '(?m)^BotToken\s*:') {
  throw "BotToken key not found in $config"
}
$raw = [regex]::Replace($raw, '(?m)^BotToken\s*:.*$', "BotToken: `"$BotToken`"")

if ($raw -notmatch '(?m)^Channels\s*:') {
  throw "Channels key not found in $config"
}
$channels = "{`"global`": `"$GlobalChannelId`"}"
$raw = [regex]::Replace($raw, '(?m)^Channels\s*:.*$', "Channels: $channels")

if ($ConsoleChannelId -and $ConsoleChannelId.Trim().Length -gt 0) {
  if ($raw -match '(?m)^DiscordConsoleChannelId\s*:') {
    $raw = [regex]::Replace($raw, '(?m)^DiscordConsoleChannelId\s*:.*$', "DiscordConsoleChannelId: `"$ConsoleChannelId`"")
  }
}

$raw = [regex]::Replace($raw, '(?m)^DiscordChatChannelDiscordToMinecraft\s*:\s*\w+', 'DiscordChatChannelDiscordToMinecraft: true')
$raw = [regex]::Replace($raw, '(?m)^DiscordChatChannelMinecraftToDiscord\s*:\s*\w+', 'DiscordChatChannelMinecraftToDiscord: true')

$utf8 = New-Object System.Text.UTF8Encoding $false
[System.IO.File]::WriteAllText($config, $raw, $utf8)
Write-Host "Patched $config (BotToken + Channels). Restart Paper to apply BotToken."
Write-Host "Reminder: enable Message Content Intent + Server Members Intent on the Discord application."
