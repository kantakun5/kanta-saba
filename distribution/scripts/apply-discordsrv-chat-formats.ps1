# Patch DiscordSRV chat formats so Fugu's D-068 line is not prefixed twice and Discord
# usernames (not nicknames) are used. Safe to run repeatedly.
# Keep this file ASCII-only: Windows PowerShell 5.1 reads a BOM-less .ps1 as ANSI.
param(
  [string]$Target = "C:\Users\12100f\Desktop\26.2",
  [switch]$AllowProduction
)

$ErrorActionPreference = "Stop"
function Test-ProductionPath([string]$PathText) {
  $full = [System.IO.Path]::GetFullPath($PathText)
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
if (-not $AllowProduction -and (Test-ProductionPath $Target)) {
  throw "REFUSAL: production path refused. Pass -AllowProduction only when B-092 explicitly allows it."
}
$messages = Join-Path $Target "plugins\DiscordSRV\messages.yml"
if (-not (Test-Path -LiteralPath $messages)) {
  throw "Missing $messages (start DiscordSRV once first)"
}

$utf8 = New-Object System.Text.UTF8Encoding($false)
$text = [System.IO.File]::ReadAllText($messages, [System.Text.Encoding]::UTF8)
$before = $text
$gt = [char]0x00BB
$reply = ([char]0x3078).ToString() + [char]0x306E + [char]0x8FD4 + [char]0x4FE1

$text = [regex]::Replace(
  $text,
  '(?m)^MinecraftChatToDiscordMessageFormat\s*:.*$',
  'MinecraftChatToDiscordMessageFormat: "**%primarygroup%** %message%"')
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

if ($text -eq $before) {
  Write-Host "DiscordSRV chat formats already patched: $messages"
  return
}
[System.IO.File]::WriteAllText($messages, $text, $utf8)
Write-Host "Patched DiscordSRV chat formats: $messages"
